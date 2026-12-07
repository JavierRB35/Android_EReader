import gzip
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

import pc_catalogue
from pc_catalogue import CATALOGUE, Catalogue, import_books, inspect, pointers, publish
from pc_importer import import_selection
from test_pc_importer import epub, write_state


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


class PcCatalogueTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.base = Path(self.temp.name)
        self.root = self.base / "Drive"
        self.root.mkdir()
        self.db = self.base / "state.sqlite"

    def tearDown(self):
        self.temp.cleanup()

    def latest(self):
        found = pointers(self.root / CATALOGUE)
        self.assertTrue(found)
        data = json.loads(found[-1][1].read_bytes())
        books = {}
        for pack in data["packs"]:
            raw = (self.root / CATALOGUE / pack["name"]).read_bytes()
            self.assertEqual(sha(raw), pack["sha256"])
            for book in json.loads(gzip.decompress(raw))["books"]:
                books[book["h"]] = book
        return data, books

    def test_seed_migrates_old_catalogue_and_handoffs_without_reading_originals(self):
        old = epub(self.root / "Viejo.epub", "Viejo", "Autor viejo", "v")
        raw = old.read_bytes()
        book = {"id": "b1", "content_hash": sha(raw), "title": "Título editado", "authors": "Autora",
                "format": "EPUB", "file_name": "Viejo.epub", "size_bytes": len(raw), "publication_year": 1970}
        receipt = {"hash": sha(raw), "name": "Viejo.epub", "bytes": len(raw)}
        snap = {"manifest": {"app": "biblioteca-ia", "formatVersion": 2}, "books": [book],
                "deletedBooks": [{"hash": "d" * 64, "deletedAt": 1}],
                "bookSynopses": [{"book_id": "b1", "text": "Argumento"}],
                "tags": [{"id": "t", "name": "Clásico"}], "bookTags": [{"first": "b1", "second": "t"}],
                "categories": [{"id": "c", "name": "Novela"}], "bookCategories": [{"first": "b1", "second": "c"}]}
        payload = json.dumps({"version": 2, "snapshot": json.dumps(snap), "originals": [receipt]}).encode()
        tech = self.root / "_Sincronizacion"
        tech.mkdir()
        (tech / f"bia-state-{'a' * 32}-1-{sha(payload)}-00000000-0000-0000-0000-000000000000.json").write_bytes(payload)
        # A pending Windows handoff from the previous design.
        source = epub(self.base / "src" / "Nuevo.epub", "Nuevo", "Autor nuevo", "n")
        self.assertEqual(import_selection([source], self.root)["queued"], 1)
        reads = []
        original = pc_catalogue.identify
        pc_catalogue.identify = lambda path, cancelled=None: reads.append(path) or original(path, cancelled)
        try:
            report = import_books([], self.root, db=self.db)
        finally:
            pc_catalogue.identify = original
        self.assertEqual(reads, [])  # both originals are known: nothing re-read
        self.assertEqual(report["books"], 2)
        data, books = self.latest()
        legacy = books[sha(raw)]
        self.assertEqual((legacy["t"], legacy["a"], legacy["n"], legacy["d"], legacy["g"], legacy["c"]),
                         ("Título editado", "Autora", "Viejo.epub", "Argumento", ["Clásico"], ["Novela"]))
        new = books[sha(source.read_bytes())]
        self.assertEqual((new["t"], new["n"], new["s"]), ("Nuevo", "Nuevo.epub", len(source.read_bytes())))
        self.assertEqual(data["books"], 2)

    def test_import_publishes_few_files_and_only_changes_the_last_pack(self):
        write_state(self.root)
        sources = [epub(self.base / "src" / f"L{i}.epub", f"Libro {i}", "Autor", str(i)) for i in range(7)]
        old_pack, pc_catalogue.PACK_BOOKS = pc_catalogue.PACK_BOOKS, 3
        try:
            first = import_books([self.base / "src"], self.root, db=self.db, publish_every=100)
            data, books = self.latest()
            self.assertEqual((first["copied"], first["added"], len(books)), (7, 7, 7))
            self.assertEqual([p["books"] for p in data["packs"]], [3, 3, 1])
            # Originals in small subfolders (Drive lists only 200 children to Android).
            for book in books.values():
                location = self.root / book["p"] / book["n"]
                self.assertTrue(location.is_file())
                self.assertEqual(sha(location.read_bytes()), book["h"])
                self.assertEqual(book["p"], pc_catalogue.shard_dir(book["h"]))
            self.assertFalse([p for p in self.root.iterdir() if p.suffix == ".epub"])
            # No handoffs, no Android state: the catalogue is Windows-owned.
            self.assertFalse(list((self.root / "_Sincronizacion").glob("bia-pc-import-*")))
            epub(self.base / "more" / "L7.epub", "Libro 7", "Autor", "7")
            again = import_books([self.base / "src", self.base / "more"], self.root, db=self.db)
            self.assertEqual((again["copied"], again["added"], again["duplicate"]), (1, 1, 7))
            second, _ = self.latest()
            self.assertEqual(second["seq"], data["seq"] + 1)
            self.assertEqual([p["name"] for p in second["packs"][:2]], [p["name"] for p in data["packs"][:2]])
            self.assertNotEqual(second["packs"][2]["name"], data["packs"][2]["name"])
        finally:
            pc_catalogue.PACK_BOOKS = old_pack

    def test_index_metadata_and_covers(self):
        from source_index import SourceIndex
        import csv
        from source_index import FIELDS
        write_state(self.root)
        book = epub(self.base / "src" / "Libro.epub", "Interno", "A", "1")
        raw = book.read_bytes()
        index = self.base / "indice.csv"
        with index.open("w", encoding="utf-8", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=FIELDS)
            writer.writeheader()
            writer.writerow({k: "" for k in FIELDS} | dict(title="Del índice", authors="Autora", description="Arg",
                            labels="Novela & Histórica", filename="Libro.epub", sha256sum=sha(raw), size=str(len(raw)),
                            serie="Saga", serieseq="1"))
        with SourceIndex(index) as source_index:
            report = import_books([book], self.root, db=self.db, source_index=source_index)
        self.assertEqual(report["index"]["matched"], 1)
        _, books = self.latest()
        entry = books[sha(raw)]
        self.assertEqual((entry["t"], entry["a"], entry["d"]), ("Del índice", "Autora", "Arg"))
        self.assertIn("Novela", entry["g"])
        self.assertIn(["serie", "Saga"], entry["x"])

    def test_cover_shards_and_pruning(self):
        with Catalogue(self.root, self.db) as cat:
            if pc_catalogue._Image is None:
                self.skipTest("Pillow no disponible")
            import io
            buffer = io.BytesIO()
            pc_catalogue._Image.new("RGB", (900, 1200), (200, 30, 30)).save(buffer, "JPEG")
            jpeg = buffer.getvalue()
            for i in range(5):
                cat.add(f"{i:064x}", 10 + i, f"B{i}.epub", pc_catalogue.book_meta(f"T{i}", "A", "epub"),
                        jpeg if i % 2 == 0 else None)
            for _ in range(5):
                publish(cat)
        folder = self.root / CATALOGUE
        self.assertEqual(len(pointers(folder)), pc_catalogue.KEEP_POINTERS)
        data = json.loads(pointers(folder)[-1][1].read_bytes())
        self.assertEqual([c["count"] for c in data["covers"]], [3])
        with zipfile.ZipFile(folder / data["covers"][0]["name"]) as archive:
            self.assertEqual(len(archive.namelist()), 3)
        referenced = {p["name"] for p in data["packs"]} | {c["name"] for c in data["covers"]}
        files = {p.name for p in folder.iterdir()} - {p.name for _, p in pointers(folder)}
        self.assertEqual(files, referenced)
        self.assertEqual(inspect(self.root, self.db)["books"], 5)

    def test_relocates_flat_library_by_moving_without_copying(self):
        write_state(self.root)
        flat = [epub(self.root / f"Plano{i}.epub", f"Plano {i}", "A", str(i)) for i in range(3)]
        raws = {f.name: f.read_bytes() for f in flat}
        identity = {f.name: f.stat().st_ino for f in flat}  # a rename keeps the file identity
        # Same name already taken in the destination folder: never overwritten.
        target = self.root / pc_catalogue.shard_dir(sha(raws["Plano0.epub"]))
        target.mkdir(parents=True)
        (target / "Plano0.epub").write_bytes(b"otro")
        copies = []
        original = pc_catalogue.publish_new
        pc_catalogue.publish_new = lambda *a, **k: (copies.append(a[1]) if str(a[1]).endswith(".epub") else None) or original(*a, **k)
        try:
            report = import_books([], self.root, db=self.db)
        finally:
            pc_catalogue.publish_new = original
        self.assertEqual((report["moved"], report["missing"], copies), (3, 0, []))
        self.assertEqual((target / "Plano0.epub").read_bytes(), b"otro")
        _, books = self.latest()
        for name, raw in raws.items():
            book = books[sha(raw)]
            self.assertEqual((self.root / book["p"] / book["n"]).read_bytes(), raw)
            self.assertEqual((self.root / book["p"] / book["n"]).stat().st_ino, identity[name])
            self.assertFalse((self.root / name).exists())
        self.assertEqual(books[sha(raws["Plano0.epub"])]["n"], "Plano0 (2).epub")
        # Resuming is a no-op.
        self.assertEqual(import_books([], self.root, db=self.db)["moved"], 0)

    def test_rejects_invalid_names_and_source_inside_library(self):
        with Catalogue(self.root, self.db) as cat:
            with self.assertRaises(ValueError):
                cat.add("a" * 64, 1, "../x.epub", {})
        with self.assertRaises(ValueError):
            import_books([self.root], self.root, db=self.db)


if __name__ == "__main__":
    unittest.main()
