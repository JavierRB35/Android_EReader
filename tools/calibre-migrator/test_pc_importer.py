import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import uuid
import zipfile

from pc_importer import import_selection, read_catalogue, PENDING, publish_new, ensure_original
from unittest.mock import patch


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def write_state(root, books=(), receipts=(), deleted=(), seq=1, owner='a'*32):
    tech = root / "_Sincronizacion"
    tech.mkdir(exist_ok=True)
    snap = {"manifest":{"app":"biblioteca-ia","formatVersion":2},
            "books":list(books),"deletedBooks":[{"hash":h,"deletedAt":1} for h in deleted]}
    raw = json.dumps({"version":2,"snapshot":json.dumps(snap),"originals":list(receipts)}).encode()
    file = tech / f"bia-state-{owner}-{seq}-{sha(raw)}-{uuid.uuid4()}.json"
    file.write_bytes(raw)
    return file


def epub(path, title, author, body):
    path.parent.mkdir(parents=True,exist_ok=True)
    with zipfile.ZipFile(path,"w") as archive:
        archive.writestr("mimetype","application/epub+zip")
        archive.writestr("META-INF/container.xml",'<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
        archive.writestr("content.opf",f'<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>{title}</dc:title><dc:creator>{author}</dc:creator><dc:subject>Historia</dc:subject><dc:description>Argumento</dc:description></metadata><manifest><item id="text" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="text"/></spine></package>')
        archive.writestr("chapter.xhtml",f"<html><body>{body}</body></html>")
    return path


class PcImporterTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.base = Path(self.temp.name)
        self.root = self.base / "Drive"
        self.root.mkdir()
        self.state = write_state(self.root)
        self.tech = self.root / "_Sincronizacion"
    def tearDown(self):
        self.temp.cleanup()

    def test_metadata_handoff_dedup_and_collision(self):
        first = epub(self.base/"A"/"Libro.epub","Título A","Autor A","A")
        second = epub(self.base/"B"/"Libro.epub","Título B","Autor B","B")
        duplicate = self.base/"A"/"Renamed.epub"
        duplicate.write_bytes(first.read_bytes())
        old_state = self.state.read_bytes()
        result = import_selection([first,second,duplicate],self.root)
        self.assertEqual((result["copied"],result["queued"],result["duplicate"]),(2,2,1))
        self.assertEqual((self.root/"Libro.epub").read_bytes(),first.read_bytes())
        self.assertEqual((self.root/"Libro (2).epub").read_bytes(),second.read_bytes())
        self.assertEqual(self.state.read_bytes(),old_state)
        package = self.tech/result["packages"][0]
        self.assertEqual(PENDING.fullmatch(package.name).group(1),sha(package.read_bytes()))
        with zipfile.ZipFile(package) as z:
            self.assertEqual(z.namelist(),["biblioteca.json"])
            manifest = json.loads(z.read("biblioteca.json"))
        self.assertEqual({b["title"] for b in manifest["books"]},{"Título A","Título B"})
        self.assertEqual({b["authors"] for b in manifest["books"]},{"Autor A","Autor B"})
        self.assertEqual(set(manifest["manifest"]["missingOriginals"]),{sha(first.read_bytes()),sha(second.read_bytes())})
        self.assertEqual(manifest["manifest"]["pcCatalogOwner"], "a"*32)
        self.assertEqual(manifest["annotations"],[])
        self.assertEqual(manifest["readingPositions"],[])
        self.assertEqual(manifest["tags"][0]["name"],"Historia")
        self.assertEqual(len(manifest["bookSynopses"]),2)
        again = import_selection([first,second],self.root)
        self.assertEqual((again["copied"],again["queued"],again["pending"]),(0,0,2))
        self.assertEqual(len(list(self.tech.glob("bia-pc-import-*.zip"))),1)

    def test_android_original_appearing_between_scan_and_reservation_is_reused(self):
        source = epub(self.base / "Book.epub", "Title", "Author", "one")
        raw = source.read_bytes()
        peer = self.root / source.name
        def peer_arrives(*args):
            peer.write_bytes(raw)
            return None
        with patch("pc_importer.find_original", side_effect=peer_arrives):
            result, copied = ensure_original(self.root, source, sha(raw), len(raw), lambda: False)
        self.assertEqual(result, peer)
        self.assertFalse(copied)
        self.assertEqual(list(self.root.glob("*.epub")), [peer])

    def test_catalogue_owner_is_frozen_in_handoff(self):
        import os
        latest = write_state(self.root, owner="b"*32)
        os.utime(self.state, (100, 100))
        os.utime(latest, (200, 200))
        source = epub(self.base / "Book.epub", "Title", "Author", "one")
        result = import_selection([source], self.root)
        with zipfile.ZipFile(self.tech / result["packages"][0]) as z:
            snapshot = json.loads(z.read("biblioteca.json"))
        self.assertEqual(snapshot["manifest"]["pcCatalogOwner"], "b"*32)
        os.utime(self.state, (300, 300))
        again = import_selection([source], self.root)
        self.assertEqual(again["pending"], 1)
        self.assertEqual(len(list(self.tech.glob("bia-pc-import-*.zip"))), 1)

    def test_registered_original_and_deleted_book_are_not_republished(self):
        source=epub(self.base/"Book.epub","One","Author","one")
        other=epub(self.base/"Deleted.epub","Two","Author","two")
        raw=source.read_bytes()
        (self.root/"Otro nombre.epub").write_bytes(raw)
        digest=sha(raw)
        write_state(self.root,[{"content_hash":digest,"size_bytes":len(raw)}],
                    [{"hash":digest,"name":"Otro nombre.epub","bytes":len(raw)}],
                    [sha(other.read_bytes())],2)
        report=import_selection([source,other],self.root)
        self.assertEqual((report["copied"],report["queued"],report["duplicate"],report["deleted"]),(0,0,1,1))
        self.assertEqual(list(self.tech.glob("bia-pc-import-*.zip")),[])
        self.assertFalse((self.root/"Deleted.epub").exists())

    def test_orphan_original_reused_after_interruption(self):
        source=epub(self.base/"Book.epub","Title","Author","one")
        (self.root/"orphan.epub").write_bytes(source.read_bytes())
        report=import_selection([source],self.root)
        self.assertEqual((report["copied"],report["queued"]),(0,1))
        self.assertEqual(list(self.root.glob("*.epub")),[self.root/"orphan.epub"])

    def test_reject_invalid_destination_and_corrupt_state(self):
        unrelated=self.base/"unrelated"
        unrelated.mkdir()
        source=epub(self.base/"Book.epub","Title","Author","one")
        with self.assertRaises(ValueError):
            import_selection([source],unrelated)
        self.state.write_bytes(b"corrupted")
        with self.assertRaises(ValueError):
            import_selection([source],self.root)
        self.assertFalse((self.root/"Book.epub").exists())

    def test_never_overwrite_or_leave_partial(self):
        source=self.base/"source"
        source.write_bytes(b"new")
        existing=self.root/"same.epub"
        existing.write_bytes(b"old")
        with self.assertRaises(FileExistsError):
            publish_new(self.root,existing.name,source,sha(b"new"),3)
        self.assertEqual(existing.read_bytes(),b"old")
        with self.assertRaises(InterruptedError):
            publish_new(self.root,"cancelled.epub",source,sha(b"new"),3,lambda:True)
        self.assertFalse((self.root/"cancelled.epub").exists())
        self.assertEqual(list(self.root.glob("*.partial")),[])

    def test_bad_book_and_unsupported_pdf_do_not_write(self):
        corrupt=self.base/"bad.epub"
        corrupt.write_bytes(b"not epub")
        pdf=self.base/"test.pdf"
        pdf.write_bytes(b"%PDF")
        report=import_selection([corrupt,pdf],self.root)
        self.assertEqual(report["copied"],0)
        self.assertEqual(report["queued"],0)
        self.assertEqual(len(report["warnings"]),2)
        self.assertEqual(list(self.root.glob("*.epub")),[])

    def test_source_cannot_include_destination(self):
        with self.assertRaises(ValueError):
            import_selection([self.base],self.root)

    # --- #193: real library preflight, legacy capacity and efficient dedup ---

    def full_state(self, books):
        """State close to the 10.000 receipt limit, with `books` existing books."""
        rows = [{"content_hash": f"{i:064x}", "size_bytes": 10} for i in range(books)]
        receipts = [{"hash": f"{i:064x}", "name": f"Libro {i}.epub", "bytes": 10} for i in range(books)]
        self.state.unlink()
        self.state = write_state(self.root, rows, receipts, seq=2)

    def test_capacity_guard_stops_before_exceeding_legacy_android_catalogue(self):
        self.full_state(9998)
        sources = [epub(self.base / "src" / f"B{i}.epub", f"T{i}", "A", str(i)) for i in range(5)]
        result = import_selection([self.base / "src"], self.root)
        self.assertEqual(result["capacity"], 2)
        self.assertTrue(result["capacity_reached"])
        self.assertEqual((result["copied"], result["queued"], result["not_processed"]), (2, 2, 3))
        self.assertEqual(len(list(self.root.glob("*.epub"))), 2)
        # A second run counts the queued package and copies nothing else.
        again = import_selection([self.base / "src"], self.root)
        self.assertEqual((again["capacity"], again["copied"], again["pending"]), (0, 0, 2))
        self.assertTrue(again["capacity_reached"])
        self.assertEqual(len(list(self.root.glob("*.epub"))), 2)
        self.assertEqual(len(sources), 5)

    def test_published_original_is_trusted_without_reading_destination_bytes(self):
        import pc_importer
        source = epub(self.base / "Book.epub", "Title", "Author", "one")
        raw = source.read_bytes()
        (self.root / "Book.epub").write_bytes(raw)
        self.state.unlink()
        write_state(self.root, [{"content_hash": sha(raw), "size_bytes": len(raw)}],
                    [{"hash": sha(raw), "name": "Book.epub", "bytes": len(raw)}], seq=2)
        read = []
        original = pc_importer.digest_file
        def spy(path, *args, **kwargs):
            read.append(Path(path))
            return original(path, *args, **kwargs)
        with patch("pc_importer.digest_file", side_effect=spy):
            result = import_selection([source], self.root)
        self.assertEqual((result["duplicate"], result["copied"], result["queued"]), (1, 0, 0))
        self.assertNotIn(self.root / "Book.epub", read)
        # The explicit audit still verifies the destination bytes.
        with patch("pc_importer.digest_file", side_effect=spy):
            import_selection([source], self.root, verify_existing=True)
        self.assertIn((self.root / "Book.epub").resolve(), [p.resolve() for p in read])

    def test_metadata_is_extracted_only_for_books_that_are_sent(self):
        source = epub(self.base / "src" / "New.epub", "Nuevo", "Autor", "new")
        dup = self.base / "src" / "Copy.epub"
        dup.write_bytes(source.read_bytes())
        with patch("pc_importer.file_metadata", wraps=__import__("pc_importer").file_metadata) as meta:
            result = import_selection([self.base / "src"], self.root)
        self.assertEqual((result["queued"], result["duplicate"]), (1, 1))
        self.assertEqual(meta.call_count, 1)

    def test_inspect_library_is_read_only_and_reports_capacity(self):
        from pc_importer import inspect_library
        raw = epub(self.base / "x.epub", "T", "A", "x").read_bytes()
        (self.root / "Visible.epub").write_bytes(raw)
        (self.root / "Orphan.epub").write_bytes(raw + b"0")
        self.state.unlink()
        write_state(self.root, [{"content_hash": sha(raw), "size_bytes": len(raw)},
                                {"content_hash": "b" * 64, "size_bytes": 7}],
                    [{"hash": sha(raw), "name": "Visible.epub", "bytes": len(raw)},
                     {"hash": "b" * 64, "name": "Missing.epub", "bytes": 7}], deleted=["c" * 64], seq=3)
        before = sorted((p.name, p.stat().st_mtime_ns) for p in self.root.rglob("*"))
        info = inspect_library(self.root)
        self.assertEqual(sorted((p.name, p.stat().st_mtime_ns) for p in self.root.rglob("*")), before)
        self.assertEqual((info["books"], info["receipts"], info["receipts_visible"], info["receipts_not_visible"],
                          info["originals_without_receipt"], info["deleted"], info["generation"]),
                         (2, 2, 1, 1, 1, 1, 3))
        self.assertEqual(info["state_bytes_per_book"], 2048)
        expected = min((int(16 * 1024**2 * 0.9) - info["state_bytes"]) // 2048, 10000 - 2)
        self.assertEqual(info["legacy_capacity"], expected)

    def test_handoff_declares_exact_installed_file_name(self):
        first = epub(self.base / "A" / "Libro.epub", "Título A", "Autor A", "A")
        second = epub(self.base / "B" / "Libro.epub", "Título B", "Autor B", "B")
        result = import_selection([first, second], self.root)
        with zipfile.ZipFile(self.tech / result["packages"][0]) as z:
            books = json.loads(z.read("biblioteca.json"))["books"]
        declared = {b["content_hash"]: (b["file_name"], b["size_bytes"]) for b in books}
        for source, name in ((first, "Libro.epub"), (second, "Libro (2).epub")):
            raw = source.read_bytes()
            self.assertEqual(declared[sha(raw)], (name, len(raw)))
            self.assertEqual((self.root / name).read_bytes(), raw)

    def head(self, owner, sequence=1):
        manifest = "bia-catalog-manifest-v4-" + "e" * 64 + ".json"
        (self.tech / manifest).write_text("{}")
        raw = ('{"version":1,"owner":"%s","sequence":%d,"manifest":"%s"}' % (owner, sequence, manifest)).encode()
        (self.tech / f"bia-catalog-head-v1-{owner}-{sequence}-{sha(raw)}.json").write_bytes(raw)

    def test_paged_capacity_only_when_every_legacy_writer_is_updated(self):
        from pc_importer import inspect_library, PAGED_BOOK_LIMIT
        self.full_state(9998)
        info = inspect_library(self.root)
        self.assertEqual((info["catalogue_mode"], info["capacity"]), ("legacy", 2))
        self.head("a" * 32)
        info = inspect_library(self.root)
        self.assertEqual((info["catalogue_mode"], info["capacity"]), ("paged", PAGED_BOOK_LIMIT - 9998))
        self.assertEqual(info["devices_not_updated"], [])
        # A second Android still on the legacy contract restores the legacy cap.
        write_state(self.root, owner="b" * 32)
        info = inspect_library(self.root)
        self.assertEqual(info["catalogue_mode"], "legacy")
        self.assertEqual(info["devices_not_updated"], ["b" * 32])
        # A damaged head never counts as an updated device.
        self.head("b" * 32)
        damaged = next(self.tech.glob("bia-catalog-head-v1-" + "b" * 32 + "-*.json"))
        damaged.write_bytes(damaged.read_bytes().replace(b'"sequence":1', b'"sequence":2'))
        self.assertEqual(inspect_library(self.root)["catalogue_mode"], "legacy")
        damaged.unlink()
        self.head("b" * 32)
        sources = [epub(self.base / "src" / f"B{i}.epub", f"T{i}", "A", str(i)) for i in range(5)]
        result = import_selection([self.base / "src"], self.root)
        self.assertEqual((result["catalogue_mode"], result["copied"], result["capacity_reached"]), ("paged", 5, False))
        self.assertEqual(len(sources), 5)

    def write_index(self, rows, name="indice.csv"):
        import csv
        from source_index import FIELDS
        path = self.base / name
        with path.open("w", encoding="utf-8", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=FIELDS)
            writer.writeheader()
            for row in rows:
                writer.writerow({key: row.get(key, "") for key in FIELDS})
        return path

    def test_optional_index_supplies_metadata_by_verified_hash_and_size(self):
        from source_index import SourceIndex, detect_index
        source = self.base / "Biblioteca"
        indexed = epub(source / "Autor" / "Libro.epub", "Interno", "Autor interno", "1")
        wrong_size = epub(source / "Otro.epub", "Otro interno", "Autor 2", "2")
        absent = epub(source / "Ausente.epub", "Ausente interno", "Autor 3", "3")
        raw, raw2 = indexed.read_bytes(), wrong_size.read_bytes()
        csv_path = self.write_index([
            dict(libid="40022726", title="Título del índice", authors="Autora Índice",
                 description="Argumento del índice", labels="Novela & Histórica",
                 published="2018", pagecount="312", filename="Autor/Libro.epub",
                 sha256sum=sha(raw), size=str(len(raw)), serie="Saga", serieseq="2"),
            dict(title="Discrepante", authors="X", filename="Otro.epub",
                 sha256sum=sha(raw2), size=str(len(raw2) + 1)),
            dict(title="Fila inválida", filename="../fuera.epub", sha256sum="zz", size="1"),
        ])
        self.assertEqual(detect_index([source]), str(csv_path.resolve()))
        with SourceIndex(csv_path) as index:
            self.assertEqual((index.summary["rows"], index.summary["valid"], index.summary["invalid"]), (3, 2, 1))
            result = import_selection([source], self.root, source_index=index)
        self.assertEqual(result["index"], {"matched": 1, "not_indexed": 1, "size_mismatch": 1, "ambiguous": 0})
        self.assertEqual(result["queued"], 3)
        with zipfile.ZipFile(self.tech / result["packages"][0]) as z:
            snapshot = json.loads(z.read("biblioteca.json"))
        books = {b["content_hash"]: b for b in snapshot["books"]}
        book = books[sha(raw)]
        self.assertEqual((book["title"], book["authors"]), ("Título del índice", "Autora Índice"))
        self.assertEqual((books[sha(raw2)]["title"], books[sha(absent.read_bytes())]["title"]),
                         ("Otro interno", "Ausente interno"))
        synopsis = {s["book_id"]: s for s in snapshot["bookSynopses"]}[book["id"]]
        self.assertEqual((synopsis["text"], synopsis["provider"]), ("Argumento del índice", "calibre"))
        tags = {t["id"]: t["name"] for t in snapshot["tags"]}
        own = {tags[r["second"]] for r in snapshot["bookTags"] if r["first"] == book["id"]}
        self.assertEqual(own, {"Novela", "Histórica", "Historia"})
        extended = {d["content_hash"]: dict(d["fields"]) for d in snapshot["bookExtendedMetadata"]}[sha(raw)]
        self.assertEqual((extended["serie"], extended["número de serie"], extended["ID del índice"]), ("Saga", "2", "40022726"))
        # Only verified index matches skip automatic IA on Android.
        self.assertEqual(snapshot["manifest"]["pcIndexedHashes"], [sha(raw)])

    def test_without_index_handoff_is_unchanged(self):
        book = epub(self.base / "src" / "Libro.epub", "T", "A", "1")
        result = import_selection([book], self.root)
        self.assertIsNone(result["index"])
        with zipfile.ZipFile(self.tech / result["packages"][0]) as z:
            self.assertNotIn("pcIndexedHashes", json.loads(z.read("biblioteca.json"))["manifest"])

    def test_index_with_incompatible_header_is_rejected(self):
        from source_index import SourceIndex
        bad = self.base / "indice.csv"
        bad.write_text("title,authors" + chr(10) + "A,B" + chr(10), encoding="utf-8")
        with self.assertRaises(ValueError):
            SourceIndex(bad)
