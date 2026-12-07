"""Read-only library catalogue published by Windows (ADR-010, 07/12/2026).

Devices are independent: Android never writes to the library folder. Windows
owns `_Catalogo/` and publishes a few large immutable files:

  bia-pack-v1-<sha>.json.gz      up to PACK_BOOKS books (metadata only)
  bia-covers-v1-<sha>.zip        JPEG thumbnails of up to SHARD_COVERS books
  bia-catalogo-v1-<seq>-<sha>.json pointer: packs + cover shards, highest valid seq wins

Books are assigned to a pack/shard once, in insertion order, so adding books
only changes the last pack and shard. State lives in a local SQLite file.

Originals live in small folders `_Libros/NN/MM/` (64×64, by SHA-256): Google
Drive's document provider gives Android only the first 200 children of a
folder, so a flat library of thousands of books cannot be read on the phone.
"""
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sqlite3
import tempfile
import time
import zipfile

from migrator import FORMATS, identify, load_cover, _is_image
from pc_importer import (TECH, STATE, PENDING, DestinationIndex, check_cancel,
                         digest_file, ensure_original, iter_selection, is_link,
                         publish_new, record_for, _valid_receipt_name)

CATALOGUE = "_Catalogo"
LIBROS = "_Libros"
SEGMENT = re.compile(r"[A-Za-z0-9_]{1,32}")
PACK_BOOKS = 4000
SHARD_COVERS = 1000
BOOK_LIMIT = 250000
KEEP_POINTERS = 3
THUMB = (180, 270)
MAX_THUMB = 64 * 1024
PACK = re.compile(r"bia-pack-v1-([a-f0-9]{64})\.json\.gz")
SHARD = re.compile(r"bia-covers-v1-([a-f0-9]{64})\.zip")
POINTER = re.compile(r"bia-catalogo-v1-([1-9][0-9]{0,18})-([a-f0-9]{64})\.json")
COVER_FILE = re.compile(r"bia-cover-v1-([a-f0-9]{64})-([a-f0-9]{64})\.jpg")

try:
    from PIL import Image as _Image
except ImportError:  # covers are optional; metadata never depends on Pillow
    _Image = None


def shard_dir(digest):
    """Folder of an original: 64 × 64 folders, ≤ ~60 books each at 250.000."""
    return f"{LIBROS}/{int(digest[0:2], 16) >> 2:02d}/{int(digest[2:4], 16) >> 2:02d}"


def valid_location(file):
    """`Name.epub` (legacy root) or `_Libros/NN/MM/Name.epub`."""
    if not isinstance(file, str) or "\\" in file:
        return False
    parts = file.split("/")
    return (len(parts) <= 4 and all(SEGMENT.fullmatch(p) for p in parts[:-1])
            and _valid_receipt_name(parts[-1]))


def db_path(root):
    base = Path(os.environ.get("LOCALAPPDATA") or Path.home()) / "BibliotecaAI"
    base.mkdir(parents=True, exist_ok=True)
    key = hashlib.sha256(str(Path(root).resolve()).casefold().encode()).hexdigest()[:16]
    return base / f"catalogo-{key}.sqlite"


def thumbnail(raw):
    """Small JPEG for the list (≈10 KB). None when not representable."""
    if not raw or not _is_image(raw):
        return None
    if _Image is not None:
        try:
            with _Image.open(io.BytesIO(raw)) as image:
                image.thumbnail(THUMB)
                if image.mode not in ("RGB", "L"):
                    image = image.convert("RGB")
                out = io.BytesIO()
                image.save(out, "JPEG", quality=65, optimize=True)
                data = out.getvalue()
                return data if len(data) <= MAX_THUMB else None
        except Exception:
            return None
    return raw if raw[:2] == b"\xff\xd8" and len(raw) <= MAX_THUMB else None


class Catalogue:
    """Local Windows state of the published catalogue. Safe to re-open."""

    def __init__(self, root, path=None):
        self.root = Path(root).resolve()
        self.db = sqlite3.connect(str(path or db_path(self.root)))
        self.db.executescript("""
            PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS books(hash TEXT PRIMARY KEY, size INTEGER NOT NULL,
                file TEXT NOT NULL, meta TEXT NOT NULL, pack INTEGER NOT NULL,
                shard INTEGER, cover BLOB, seq INTEGER NOT NULL);
            CREATE INDEX IF NOT EXISTS books_pack ON books(pack, seq);
            CREATE INDEX IF NOT EXISTS books_shard ON books(shard, seq);
            CREATE INDEX IF NOT EXISTS books_file ON books(file);
            CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT NOT NULL);
        """)

    def close(self):
        self.db.close()

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()

    def setting(self, key, value=None):
        if value is None:
            row = self.db.execute("SELECT value FROM settings WHERE key=?", (key,)).fetchone()
            return row[0] if row else None
        with self.db:
            self.db.execute("INSERT OR REPLACE INTO settings VALUES(?,?)", (key, str(value)))

    def count(self):
        return self.db.execute("SELECT COUNT(*) FROM books").fetchone()[0]

    def has(self, digest):
        return self.db.execute("SELECT 1 FROM books WHERE hash=?", (digest,)).fetchone() is not None

    def files(self):
        return {row[0]: (row[1], row[2]) for row in self.db.execute("SELECT file, size, hash FROM books")}

    def _slot(self, column, limit):
        row = self.db.execute(f"SELECT {column}, COUNT(*) FROM books WHERE {column} IS NOT NULL "
                              f"GROUP BY {column} ORDER BY {column} DESC LIMIT 1").fetchone()
        if row is None:
            return 0
        return row[0] if row[1] < limit else row[0] + 1

    def add(self, digest, size, file, meta, cover=None):
        """Insert once; an existing hash keeps its metadata and slot."""
        if self.has(digest):
            return False
        if self.count() >= BOOK_LIMIT:
            raise ValueError("El catálogo ha alcanzado su límite de libros.")
        if not valid_location(file) or Path(file).suffix.lower().lstrip(".") not in FORMATS:
            raise ValueError("Nombre de original no válido: " + str(file))
        cover = thumbnail(cover) if cover else None
        seq = self.db.execute("SELECT COALESCE(MAX(seq),0)+1 FROM books").fetchone()[0]
        with self.db:
            self.db.execute("INSERT INTO books VALUES(?,?,?,?,?,?,?,?)",
                            (digest, size, file, json.dumps(meta, ensure_ascii=False, sort_keys=True),
                             self._slot("pack", PACK_BOOKS),
                             self._slot("shard", SHARD_COVERS) if cover else None, cover, seq))
        return True


def book_meta(title, authors, fmt, synopsis="", tags=(), categories=(), extended=()):
    meta = {"t": title or "", "a": authors or "", "f": fmt.upper()}
    if synopsis:
        meta["d"] = synopsis
    if tags:
        meta["g"] = list(dict.fromkeys(tags))
    if categories:
        meta["c"] = list(dict.fromkeys(categories))
    if extended:
        meta["x"] = [[k, v] for k, v in extended]
    return meta


def meta_from_record(record, target):
    m = record.meta_for(target)
    return book_meta(m.title, m.authors, target.suffix.lstrip("."), m.synopsis, m.tags, (), m.extended)


# ---------------------------------------------------------------- migration

def _latest_states(tech):
    best = {}
    for item in tech.iterdir():
        match = STATE.fullmatch(item.name)
        if match and item.is_file():
            owner, seq = match.group(1), int(match.group(2))
            if owner not in best or seq > best[owner][0]:
                best[owner] = (seq, item)
    return [item for _, item in best.values()]


def seed_from_legacy(cat, progress=lambda msg: None, cancelled=lambda: False):
    """One-time import of the old shared catalogue: no original is re-read.

    Latest bia-state per owner (books, synopses, tags, categories, receipts),
    their bia-cover-v1 covers, then every pending Windows handoff.
    """
    tech = cat.root / TECH
    if not tech.is_dir():
        return 0
    added, deleted = 0, set()
    covers = {}
    for item in tech.iterdir():
        match = COVER_FILE.fullmatch(item.name)
        if match:
            covers[match.group(1)] = item
    for state in _latest_states(tech):
        check_cancel(cancelled)
        raw = json.loads(state.read_bytes())
        snap = json.loads(raw["snapshot"])
        deleted |= {d["hash"] for d in snap.get("deletedBooks", [])}
        names = {}
        for receipt in raw.get("originals", []):
            names.setdefault(receipt["hash"], (receipt["name"], int(receipt["bytes"])))
        synopses = {s["book_id"]: s["text"] for s in snap.get("bookSynopses", [])}
        tags = {t["id"]: t["name"] for t in snap.get("tags", [])}
        cats = {c["id"]: c["name"] for c in snap.get("categories", [])}
        book_tags, book_cats = {}, {}
        for ref in snap.get("bookTags", []):
            book_tags.setdefault(ref["first"], []).append(tags.get(ref["second"]))
        for ref in snap.get("bookCategories", []):
            book_cats.setdefault(ref["first"], []).append(cats.get(ref["second"]))
        for book in snap["books"]:
            digest = book["content_hash"]
            if digest in deleted or digest not in names:
                continue
            name, size = names[digest]
            meta = book_meta(book["title"], book.get("authors"), book["format"],
                             synopses.get(book["id"], ""),
                             [t for t in book_tags.get(book["id"], []) if t],
                             [c for c in book_cats.get(book["id"], []) if c],
                             [["año de publicación", str(book["publication_year"])]]
                             if book.get("publication_year") else ())
            cover = covers[digest].read_bytes() if digest in covers else None
            added += cat.add(digest, size, name, meta, cover)
        progress(f"Catálogo anterior incorporado: {added} libros")
    handoffs = sorted(p for p in tech.iterdir() if PENDING.fullmatch(p.name))
    for n, item in enumerate(handoffs, 1):
        check_cancel(cancelled)
        with zipfile.ZipFile(item) as archive:
            snap = json.loads(archive.read("biblioteca.json"))
            members = set(archive.namelist())
            synopses = {s["book_id"]: s["text"] for s in snap.get("bookSynopses", [])}
            tags = {t["id"]: t["name"] for t in snap.get("tags", [])}
            book_tags = {}
            for ref in snap.get("bookTags", []):
                book_tags.setdefault(ref["first"], []).append(tags.get(ref["second"]))
            extended = {d["content_hash"]: d["fields"] for d in snap.get("bookExtendedMetadata", [])}
            for book in snap["books"]:
                digest = book["content_hash"]
                if digest in deleted:
                    continue
                cover_name = "covers/" + digest + ".jpg"
                cover = archive.read(cover_name) if cover_name in members else None
                meta = book_meta(book["title"], book.get("authors"), book["format"],
                                 synopses.get(book["id"], ""),
                                 [t for t in book_tags.get(book["id"], []) if t], (),
                                 extended.get(digest, ()))
                added += cat.add(digest, int(book["size_bytes"]), book["file_name"], meta, cover)
        if n % 50 == 0:
            progress(f"Envíos de Windows incorporados: {n}/{len(handoffs)}")
    return added


def scan_unregistered(cat, progress=lambda msg: None, cancelled=lambda: False, source_index=None):
    """Identify originals in the library root that the catalogue doesn't know."""
    known = cat.files()
    added = 0
    for entry in os.scandir(cat.root):
        check_cancel(cancelled)
        path = Path(entry.path)
        if not entry.is_file() or is_link(path) or path.suffix.lower().lstrip(".") not in FORMATS:
            continue
        if path.name in known and known[path.name][0] == entry.stat().st_size:
            continue
        digest, size = identify(path, cancelled)
        indexed = source_index.lookup(digest, size)[1] if source_index else None
        record = record_for(path, path, indexed)
        meta = meta_from_record(record, path)
        cover = record.meta_for(path).cover
        added += cat.add(digest, size, path.name, meta, _cover_bytes(cover))
        if added % 100 == 0:
            progress(f"Originales sin catalogar identificados: {added}")
    return added


def _free_name(folder, name):
    """Never overwrite: `Name (2).epub` when the name is taken in that folder."""
    stem, suffix = Path(name).stem, Path(name).suffix
    for attempt in range(1, 10001):
        candidate = folder / (name if attempt == 1 else f"{stem} ({attempt}){suffix}")
        if not os.path.lexists(candidate):
            return candidate
    raise ValueError("No hay un nombre libre para " + name)


def relocate(cat, progress=lambda msg: None, cancelled=lambda: False):
    """Move catalogued originals from the root into `_Libros/NN/MM/`.

    A move inside the same drive is a rename: nothing is copied, re-uploaded or
    deleted. Only a file with the catalogued name and size is moved, and the
    catalogue is updated right after each move (safe to interrupt and resume).
    """
    rows = cat.db.execute("SELECT hash, size, file FROM books WHERE file NOT LIKE '%/%' ORDER BY seq").fetchall()
    moved = missing = 0
    for digest, size, name in rows:
        check_cancel(cancelled)
        source = cat.root / name
        if is_link(source) or not source.is_file() or source.stat().st_size != size:
            missing += 1
            continue
        folder = cat.root / shard_dir(digest)
        folder.mkdir(parents=True, exist_ok=True)
        target = _free_name(folder, name)
        os.rename(source, target)  # fails instead of replacing an existing file
        with cat.db:
            cat.db.execute("UPDATE books SET file=? WHERE hash=?",
                           (target.relative_to(cat.root).as_posix(), digest))
        moved += 1
        if moved % 500 == 0:
            progress(f"Organizando la biblioteca en subcarpetas: {moved}/{len(rows)}")
    return moved, missing


def _cover_bytes(ref):
    if ref is None:
        return None
    try:
        raw, _ = load_cover(ref)
        return raw
    except Exception:
        return None


# ---------------------------------------------------------------- publication

def _gzip(raw):
    out = io.BytesIO()
    with gzip.GzipFile(fileobj=out, mode="wb", mtime=0, compresslevel=9) as stream:
        stream.write(raw)
    return out.getvalue()


def _pack_bytes(cat, pack):
    books = []
    for digest, size, file, meta, shard in cat.db.execute(
            "SELECT hash, size, file, meta, shard FROM books WHERE pack=? ORDER BY seq", (pack,)):
        folder, _, name = file.rpartition("/")
        entry = {"h": digest, "s": size, "n": name, **json.loads(meta)}
        if folder:
            entry["p"] = folder
        if shard is not None:
            entry["cv"] = shard
        books.append(entry)
    raw = json.dumps({"version": 1, "books": books}, ensure_ascii=False,
                     separators=(",", ":"), sort_keys=True).encode()
    return _gzip(raw), len(books)


def _shard_bytes(cat, shard):
    out = io.BytesIO()
    count = 0
    with zipfile.ZipFile(out, "w", compression=zipfile.ZIP_STORED) as archive:
        for digest, cover in cat.db.execute(
                "SELECT hash, cover FROM books WHERE shard=? ORDER BY seq", (shard,)):
            info = zipfile.ZipInfo(digest + ".jpg", date_time=(1980, 1, 1, 0, 0, 0))
            archive.writestr(info, cover)
            count += 1
    return out.getvalue(), count


def _install(folder, name, data, cancelled):
    """Content-addressed: an existing verified file of the same name is reused."""
    target = folder / name
    sha = hashlib.sha256(data).hexdigest()
    if target.is_file() and target.stat().st_size == len(data):
        return sha
    with tempfile.TemporaryDirectory(prefix="bia-catalogo-") as directory:
        temp = Path(directory) / name
        temp.write_bytes(data)
        if publish_new(folder, name, temp, sha, len(data), cancelled).name != name:
            raise ValueError("Conflicto de nombre en el catálogo: " + name)
    return sha


def pointers(folder):
    found = []
    if folder.is_dir():
        for item in folder.iterdir():
            match = POINTER.fullmatch(item.name)
            if match and item.is_file():
                found.append((int(match.group(1)), item))
    return sorted(found)


def publish(cat, progress=lambda msg: None, cancelled=lambda: False):
    """Write changed packs/shards, then a new pointer. Returns the pointer name."""
    folder = cat.root / CATALOGUE
    folder.mkdir(exist_ok=True)
    packs, shards = [], []
    for (pack,) in cat.db.execute("SELECT DISTINCT pack FROM books ORDER BY pack").fetchall():
        check_cancel(cancelled)
        data, count = _pack_bytes(cat, pack)
        sha = hashlib.sha256(data).hexdigest()
        name = f"bia-pack-v1-{sha}.json.gz"
        _install(folder, name, data, cancelled)
        packs.append({"name": name, "sha256": sha, "bytes": len(data), "books": count})
    for (shard,) in cat.db.execute(
            "SELECT DISTINCT shard FROM books WHERE shard IS NOT NULL ORDER BY shard").fetchall():
        check_cancel(cancelled)
        data, count = _shard_bytes(cat, shard)
        sha = hashlib.sha256(data).hexdigest()
        name = f"bia-covers-v1-{sha}.zip"
        _install(folder, name, data, cancelled)
        shards.append({"n": shard, "name": name, "sha256": sha, "bytes": len(data), "count": count})
    existing = pointers(folder)
    seq = (existing[-1][0] if existing else 0) + 1
    pointer = json.dumps({"version": 1, "seq": seq, "created": int(time.time() * 1000),
                          "books": cat.count(), "packs": packs, "covers": shards},
                         ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode()
    sha = hashlib.sha256(pointer).hexdigest()
    name = f"bia-catalogo-v1-{seq}-{sha}.json"
    _install(folder, name, pointer, cancelled)
    cat.setting("published", name)
    prune(folder)
    progress(f"Catálogo publicado: {cat.count()} libros, {len(packs)} paquetes, {len(shards)} fragmentos de carátulas.")
    return name


def prune(folder):
    """Keep the last KEEP_POINTERS pointers and every file they reference."""
    found = pointers(folder)
    keep = {item.name for _, item in found[-KEEP_POINTERS:]}
    referenced = set()
    for name in keep:
        data = json.loads((folder / name).read_bytes())
        referenced |= {p["name"] for p in data["packs"]} | {c["name"] for c in data["covers"]}
    for item in folder.iterdir():
        if not item.is_file():
            continue
        if POINTER.fullmatch(item.name) and item.name not in keep:
            item.unlink()
        elif (PACK.fullmatch(item.name) or SHARD.fullmatch(item.name)) and item.name not in referenced:
            item.unlink()


# ---------------------------------------------------------------- import

def prepare(root, progress=lambda msg: None, cancelled=lambda: False, source_index=None, db=None):
    """Open the catalogue; first run migrates the old shared catalogue (no re-reads)."""
    cat = Catalogue(root, db)
    if cat.setting("seeded") is None:
        progress("Preparando el catálogo a partir de la biblioteca actual…")
        seed_from_legacy(cat, progress, cancelled)
        cat.setting("seeded", int(time.time()))
    return cat


def import_books(paths, root, progress=lambda msg: None, cancelled=lambda: False,
                 source_index=None, publish_every=2000, db=None):
    """Copy new originals to the library and publish the catalogue (ADR-010).

    No handoffs and no Android capacity: the catalogue is published by Windows.
    Publishes every `publish_every` new books so Android sees progress; rerunning
    resumes (already catalogued books are skipped without being re-read).
    """
    root = Path(root).resolve()
    if not root.is_dir():
        raise ValueError("Selecciona la carpeta de la biblioteca.")
    for selected in paths:
        source = Path(selected).resolve()
        if source == root or source.is_relative_to(root) or (source.is_dir() and root.is_relative_to(source)):
            raise ValueError("El origen no puede contener la biblioteca de destino.")
    report = {"copied": 0, "added": 0, "duplicate": 0, "warnings": [],
              "index": {"matched": 0, "not_indexed": 0, "size_mismatch": 0, "ambiguous": 0} if source_index else None}
    with prepare(root, progress, cancelled, source_index, db) as cat:
        progress("Comprobando originales sin catalogar en la biblioteca…")
        scan_unregistered(cat, progress, cancelled, source_index)
        moved, missing = relocate(cat, progress, cancelled)
        report["moved"], report["missing"] = moved, missing
        if moved:
            publish(cat, progress, cancelled)
        indexes = {}
        pending = 0
        for path in iter_selection(paths, report["warnings"]):
            check_cancel(cancelled)
            try:
                digest, size = identify(path, cancelled)
            except (OSError, ValueError, KeyError, zipfile.BadZipFile) as exc:
                report["warnings"].append((str(path), str(exc)))
                continue
            if cat.has(digest):
                report["duplicate"] += 1
                continue
            folder = root / shard_dir(digest)
            if folder not in indexes:
                folder.mkdir(parents=True, exist_ok=True)
                indexes[folder] = DestinationIndex(folder, cancelled)
            index = indexes[folder]
            existing = index.find(path.suffix, digest, size)
            if existing is None:
                existing, copied = ensure_original(folder, path, digest, size, cancelled, index)
                report["copied"] += int(copied)
            indexed = None
            if source_index:
                status, indexed = source_index.lookup(digest, size)
                report["index"][status] += 1
            record = record_for(path, existing, indexed)
            meta = meta_from_record(record, existing)
            cat.add(digest, size, existing.relative_to(root).as_posix(), meta,
                    _cover_bytes(record.meta_for(existing).cover))
            report["added"] += 1
            pending += 1
            if report["added"] % 100 == 0:
                progress(f"Libros añadidos: {report['added']} (último: {path.name})")
            if pending >= publish_every:
                publish(cat, progress, cancelled)
                pending = 0
        report["pointer"] = publish(cat, progress, cancelled)
        report["books"] = cat.count()
    return report


def inspect(root, db=None):
    """Read-only summary for the GUI."""
    root = Path(root).resolve()
    found = pointers(root / CATALOGUE)
    info = {"published": found[-1][1].name if found else None, "books": 0, "packs": 0, "covers": 0}
    if found:
        data = json.loads(found[-1][1].read_bytes())
        info.update(books=data["books"], packs=len(data["packs"]), covers=len(data["covers"]))
    path = db or db_path(root)
    info["local_state"] = str(path) if Path(path).exists() else None
    return info
