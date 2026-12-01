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
