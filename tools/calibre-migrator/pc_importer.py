"""Windows PC importer: native originals + bounded metadata-only handoff.

The Android shared catalogue remains authoritative. Never write bia-state files,
overwrite originals, or copy reading state. A locally verified upload is NOT
proof of Drive cloud propagation or of Android acceptance.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile
import uuid
import zipfile

from migrator import (BookMeta, Record, FORMATS, CHUNK, MAX_BOOK, MAX_JSON,
                      SYNOPSIS_LIMIT, file_metadata, identify, safe_filename,
                      prepare_cover, build_snapshot)

TECH = "_Sincronizacion"
STATE = re.compile(r"bia-state-([a-f0-9]{32})-([0-9]{1,19})-([a-f0-9]{64})-[a-f0-9-]{36}\.json")
PENDING = re.compile(r"bia-pc-import-v1-([a-f0-9]{64})\.zip")
BATCH = 8
MAX_HANDOFF = 32 * 1024**2
# Android still publishes one monolithic state per installation (SharedLibrary:
# MAX_STATE 16 MiB, at most 10.000 receipts). Until the paged catalogue (#206-#208)
# is active in production, Windows must never queue more books than that state
# can hold: Android would fail to publish and the library would stop syncing.
LEGACY_RECEIPTS = 10000
LEGACY_STATE_MARGIN = 0.9
MIN_STATE_BYTES_PER_BOOK = 2048
LIBRARY_FORMATS = (".epub", ".mobi", ".pdf")
# Paged catalogue (#193): each updated Android publishes an immutable head. The
# Android stress gate covers 160.000-200.000 books; never promise more.
PAGED_BOOK_LIMIT = 200000
HEAD = re.compile(r"bia-catalog-head-v1-([a-f0-9]{32})-([1-9][0-9]{0,18})-([a-f0-9]{64})\.json")
HEAD_PAYLOAD = re.compile(r'\{"version":1,"owner":"([a-f0-9]{32})","sequence":([1-9][0-9]{0,18}),'
                          r'"manifest":"(bia-catalog-manifest-v[34]-[a-f0-9]{64}\.json)"\}')


def check_cancel(cancelled):
    if cancelled():
        raise InterruptedError("Importación cancelada; conserva los originales y reintenta.")


def digest_file(path, limit, cancelled=lambda: False):
    digest = hashlib.sha256()
    size = 0
    with path.open("rb") as stream:
        while True:
            check_cancel(cancelled)
            chunk = stream.read(CHUNK)
            if not chunk:
                break
            size += len(chunk)
            if size > limit:
                raise ValueError("Archivo superior al límite permitido: " + path.name)
            digest.update(chunk)
    return digest.hexdigest(), size


def read_catalogue(root):
    """Read only the latest valid state for each owner; fail closed on ambiguity.

    The desktop view can lag behind Drive. This is not a distributed lock.
    """
    details = read_catalogue_details(root)
    return details["root"], details["tech"], details["receipts"], details["deleted"], details["owner"]


def read_catalogue_details(root):
    """read_catalogue plus the measurements needed by the legacy capacity guard."""
    root = Path(root).resolve(strict=True)
    tech = root / TECH
    if not root.is_dir() or not tech.is_dir() or tech.is_symlink():
        raise ValueError("Selecciona la carpeta de la biblioteca ya vinculada en Android.")
    owners = {}
    for folder in (root, tech):
        for path in folder.iterdir():
            match = STATE.fullmatch(path.name)
            if not match:
                continue
            owner, generation, sha = match.groups()
            generation = int(generation)
            if not 0 < generation <= 2**63 - 1:
                raise ValueError("Generación de catálogo no válida.")
            previous = owners.get(owner)
            if previous is None or generation > previous[0]:
                owners[owner] = (generation, sha, path)
            elif generation == previous[0] and sha != previous[1]:
                raise ValueError("Catálogo ambiguo; sincroniza Android antes de importar.")
    if not owners:
        raise ValueError("No hay catálogo de BibliotecaAI en la carpeta seleccionada.")
    receipts, deleted, named = {}, set(), False
    named_owners = []
    state_bytes, state_books, state_receipts, generation = 0, 0, 0, 0
    for owner, (owner_generation, sha, path) in owners.items():
        if path.is_symlink() or not path.is_file():
            raise ValueError("Estado de biblioteca no accesible.")
        with path.open("rb") as stream:
            raw = stream.read(MAX_JSON + 1)
        if len(raw) > MAX_JSON or hashlib.sha256(raw).hexdigest() != sha:
            raise ValueError("Catálogo incompleto; espera a que Drive termine de sincronizar.")
        state = json.loads(raw)
        snapshot = json.loads(state["snapshot"])
        if state["version"] not in (1, 2) or snapshot["manifest"]["app"] != "biblioteca-ia" or snapshot["manifest"]["formatVersion"] != 2:
            raise ValueError("Catálogo de biblioteca no compatible.")
        named = named or state["version"] == 2
        if state["version"] == 2:
            named_owners.append((path.stat().st_mtime_ns, owner))
        books = {b["content_hash"]: b["size_bytes"] for b in snapshot["books"]}
        # Every owner republishes the whole logical library: the largest state
        # is the one that reaches the Android limit first.
        state_bytes = max(state_bytes, len(raw))
        state_books = max(state_books, len(snapshot["books"]))
        state_receipts = max(state_receipts, len(state["originals"]))
        generation = max(generation, owner_generation)
        for row in state["originals"]:
            h, name, size = row["hash"], row["name"], row["bytes"]
            if books.get(h) == size:
                receipts.setdefault(h, set()).add((name, size))
        deleted.update(row["hash"] for row in snapshot.get("deletedBooks", []))
    if not named:
        raise ValueError("La carpeta no tiene el catálogo de originales legibles.")
    # Freeze the recipient in the immutable manifest. A changing Drive view
    # must not cause two Android devices to claim the same IA request.
    return dict(root=root, tech=tech, receipts=receipts, deleted=deleted,
                owner=max(named_owners)[1], owners=len(owners), legacy_owners=set(owners),
                paged_owners=paged_owners(root, tech), generation=generation,
                state_bytes=state_bytes, books=state_books, state_receipts=state_receipts)


def paged_owners(root, tech):
    """Owners with an intact paged head whose manifest is visible. Small files only."""
    result = set()
    for folder in (root, tech):
        names = {p.name for p in folder.iterdir()}
        for name in names:
            match = HEAD.fullmatch(name)
            if not match:
                continue
            path = folder / name
            if is_link(path) or not path.is_file() or path.stat().st_size > 4096:
                continue
            raw = path.read_bytes()
            payload = HEAD_PAYLOAD.fullmatch(raw.decode("utf-8", "replace"))
            if (hashlib.sha256(raw).hexdigest() != match.group(3) or not payload or
                    payload.group(1) != match.group(1) or payload.group(2) != match.group(2)):
                continue
            if any((f / payload.group(3)).is_file() for f in (root, tech)):
                result.add(match.group(1))
    return result


def import_capacity(details, pending=0):
    """(capacity, bytes_per_book, mode). Paged only when every legacy writer is updated.

    An Android that only knows the legacy state would keep a stale view and could
    not publish a larger library, so one non-updated device keeps the legacy cap.
    """
    legacy, per_book = legacy_capacity(details, pending)
    if details.get("paged_owners") and details["legacy_owners"] <= details["paged_owners"]:
        return max(0, PAGED_BOOK_LIMIT - details["books"] - pending), per_book, "paged"
    return legacy, per_book, "legacy"


def legacy_capacity(details, pending=0):
    """Books that can still be queued without exceeding the monolithic Android state.

    Uses the measured bytes per book of the real state (notes, history and
    metadata included), never less than a conservative floor, and keeps a 10%
    margin below 16 MiB. Books already queued in unprocessed packages count.
    """
    per_book = max(MIN_STATE_BYTES_PER_BOOK, -(-details["state_bytes"] // max(details["books"], 1)))
    by_bytes = (int(MAX_JSON * LEGACY_STATE_MARGIN) - details["state_bytes"]) // per_book
    by_count = LEGACY_RECEIPTS - max(details["state_receipts"], details["books"])
    return max(0, min(by_bytes, by_count) - pending), per_book


class DestinationIndex:
    """Single enumeration of the library root; hashes only on demand.

    Replaces one full directory listing + sort + rehash per source book. Over
    Drive for desktop every hash of a destination original downloads it, so
    hashes are computed only for same-size candidates and cached.
    """
    def __init__(self, root, cancelled=lambda: False):
        self.root = Path(root)
        self.cancelled = cancelled
        self.refresh()

    def refresh(self):
        self.by_name, self.by_size, self.digests = {}, {}, {}
        with os.scandir(self.root) as entries:
            for entry in entries:
                check_cancel(self.cancelled)
                path = Path(entry.path)
                if is_link(path) or not entry.is_file(follow_symlinks=False):
                    continue
                self.by_name[entry.name.casefold()] = entry.name
                if path.suffix.lower() in LIBRARY_FORMATS:
                    self.by_size.setdefault(entry.stat(follow_symlinks=False).st_size, []).append(entry.name)

    def add(self, path, digest, size):
        self.by_name[path.name.casefold()] = path.name
        self.by_size.setdefault(size, []).append(path.name)
        self.digests[path.name] = (digest, size)

    def visible(self, name, size):
        """Name and size visible in the root, without reading the file."""
        actual = self.by_name.get(name.casefold())
        return actual == name and name in self.by_size.get(size, ())

    def matches(self, name, digest, size):
        if name not in self.digests:
            candidate = self.root / name
            if is_link(candidate) or not candidate.is_file() or candidate.stat().st_size != size:
                return False
            self.digests[name] = digest_file(candidate, size, self.cancelled)
        return self.digests[name] == (digest, size)

    def find(self, suffix, digest, size):
        for name in sorted(self.by_size.get(size, ()), key=str.casefold):
            check_cancel(self.cancelled)
            if Path(name).suffix.lower() == suffix.lower() and self.matches(name, digest, size):
                return self.root / name
        return None


def is_link(path):
    return path.is_symlink() or getattr(path, "is_junction", lambda: False)()


def pending_hashes(tech, cancelled):
    result = set()
    for path in tech.iterdir():
        check_cancel(cancelled)
        match = PENDING.fullmatch(path.name)
        if not match or is_link(path) or not path.is_file():
            continue
        try:
            if digest_file(path, MAX_HANDOFF, cancelled)[0] != match.group(1):
                continue
            with zipfile.ZipFile(path) as archive:
                if archive.getinfo("biblioteca.json").file_size > MAX_JSON:
                    continue
                snapshot = json.loads(archive.read("biblioteca.json"))
                if snapshot["manifest"]["appVersion"] != "WindowsImporter-1":
                    continue
                hashes = {b["content_hash"] for b in snapshot["books"]}
                if hashes == set(snapshot["manifest"]["missingOriginals"]):
                    result.update(hashes)
        except (OSError, ValueError, KeyError, zipfile.BadZipFile):
            # Incomplete/stale handoffs are not considered successfully queued.
            continue
    return result


def record_for(path, target=None, indexed=None):
    """Metadata for one book. Only called for books that will really be sent.

    Metadata comes from the source; the record is keyed by the installed
    original so the handoff declares its exact library file name (#193:
    Android accepts that exact document by name and size without downloading).
    `indexed` is a verified indice.csv row (same SHA-256 and size): its
    non-empty fields take precedence; the EPUB still supplies the cover and
    any field the index leaves empty.
    """
    title, authors, tags, synopsis, extended, cover = file_metadata(path)
    source = "interno" if title else "nombre"
    if indexed:
        title = indexed["title"] or title
        authors = indexed["authors"] or authors
        synopsis = indexed["synopsis"] or synopsis
        tags = tuple(dict.fromkeys((*indexed["tags"], *tags)))
        merged = dict(extended)
        merged.update((k, v) for k, v in indexed["extended"])
        extended = tuple(merged.items())
        source = "indice"
    meta = BookMeta(title or path.stem, authors or "", tuple(tags), synopsis[:SYNOPSIS_LIMIT],
                    cover, "", source, tuple(extended))
    target = target or path
    return Record(target.parent, ((target, meta),))


def iter_selection(paths, warnings):
    """Yield selected book paths lazily; never follow directory links.

    Nothing is parsed here, so a 150.000-book folder costs one directory walk,
    not a metadata extraction per book before the first useful operation.
    """
    seen = set()
    def accept(path):
        if is_link(path) or not path.is_file():
            return None
        path = path.resolve(strict=True)
        if path in seen:
            return None
        seen.add(path)
        if path.suffix.lower().lstrip(".") not in FORMATS:
            warnings.append((str(path), "Formato no compatible"))
            return None
        return path
    for selected in paths:
        path = Path(selected)
        if is_link(path):
            warnings.append((str(path), "Enlace no admitido"))
        elif path.is_dir():
            for folder, dirs, names in os.walk(path, followlinks=False):
                dirs[:] = sorted(d for d in dirs if not is_link(Path(folder) / d))
                for name in sorted(names):
                    candidate = Path(folder) / name
                    if candidate.suffix.lower() in LIBRARY_FORMATS and (book := accept(candidate)):
                        yield book
        elif path.is_file():
            if book := accept(path):
                yield book
        else:
            warnings.append((str(path), "Archivo no disponible"))


def scan_selection(paths):
    """Select individual books or whole directories; never follow directory links."""
    warnings = []
    records = [record_for(path) for path in iter_selection(paths, warnings)]
    return records, warnings


def publish_new(folder, name, source, digest, size, cancelled=lambda: False):
    """Write a private partial, verify, then install without overwriting.
    Local atomic rename is not a guarantee of distributed cloud atomicity.
    """
    target = folder / name
    partial = folder / ("bia-pc-stage-" + uuid.uuid4().hex + ".partial")
    try:
        actual = hashlib.sha256()
        total = 0
        with partial.open("xb") as out, source.open("rb") as inp:
            while True:
                check_cancel(cancelled)
                chunk = inp.read(CHUNK)
                if not chunk:
                    break
                total += len(chunk)
                if total > size:
                    raise ValueError("El original cambió durante la copia.")
                actual.update(chunk)
                out.write(chunk)
            out.flush()
            os.fsync(out.fileno())
        if (actual.hexdigest(), total) != (digest, size):
            raise ValueError("El original cambió durante la copia.")
        if digest_file(partial, size, cancelled) != (digest, size):
            raise ValueError("No se pudo verificar el archivo temporal.")
        check_cancel(cancelled)
        if os.name == "nt":
            # Windows rename refuses an existing destination.
            os.rename(partial, target)
        else:
            # POSIX test environment: hard link has exclusive-create semantics.
            os.link(partial, target)
        if digest_file(target, size, cancelled) != (digest, size):
            raise ValueError("No se pudo verificar el archivo incorporado.")
        return target
    finally:
        partial.unlink(missing_ok=True)


def find_original(root, source, digest, size, cancelled):
    for path in sorted(root.iterdir(), key=lambda p: p.name.casefold()):
        check_cancel(cancelled)
        if path.is_symlink() or not path.is_file() or path.suffix.lower() != source.suffix.lower():
            continue
        if path.stat().st_size == size and digest_file(path, size, cancelled) == (digest, size):
            return path
    return None


def ensure_original(root, source, digest, size, cancelled, index=None):
    if index is None:
        existing = find_original(root, source, digest, size, cancelled)
        if existing is not None:
            return existing, False
        index = DestinationIndex(root, cancelled)
    else:
        existing = index.find(source.suffix, digest, size)
        if existing is not None:
            return existing, False
    desired = Path(safe_filename(source, digest))
    for attempt in range(1, 10001):
        name = desired.name if attempt == 1 else desired.stem + " (" + str(attempt) + ")" + desired.suffix
        # Recheck the exact bytes when a peer appeared between the first
        # scan and choosing a name. Do not suffix a newly visible duplicate.
        taken = index.by_name.get(name.casefold())
        if taken is not None:
            if index.matches(taken, digest, size):
                return root / taken, False
            continue
        try:
            target = publish_new(root, name, source, digest, size, cancelled)
        except FileExistsError:
            # Another writer (Android or a second PC) created it meanwhile.
            index.refresh()
            existing = index.find(source.suffix, digest, size)
            if existing is not None:
                return existing, False
            continue
        index.add(target, digest, size)
        return target, True
    raise ValueError("No se encuentra un nombre libre para el original.")


def write_handoff(tech, entries, cancelled, catalog_owner):
    """Use BackupCodec v2, but all originals are external and must be
    independently verified by Android. Includes only book metadata and covers.
    """
    with tempfile.TemporaryDirectory(prefix="bia-pc-") as directory:
        work = Path(directory)
        covers, extended, indexed = {}, {}, []
        for record, path, digest, _ in entries:
            check_cancel(cancelled)
            meta = record.meta_for(path)
            if meta.source == "indice":
                indexed.append(digest)
            if meta.extended:
                extended[digest] = list(meta.extended)
            if meta.cover:
                image = prepare_cover(meta.cover, work / (digest + ".jpg"), digest)
                if image:
                    covers[digest] = image
        snapshot = build_snapshot(entries, extended, covers)
        snapshot["manifest"]["appVersion"] = "WindowsImporter-1"
        snapshot["manifest"]["pcCatalogOwner"] = catalog_owner
        snapshot["manifest"]["missingOriginals"] = sorted(b["content_hash"] for b in snapshot["books"])
        if indexed:
            # Android (>= v0.1.298) does not queue these books for automatic
            # IA classification: indice.csv already supplied their metadata.
            snapshot["manifest"]["pcIndexedHashes"] = sorted(indexed)
        raw = json.dumps(snapshot, ensure_ascii=False, separators=(",", ":")).encode()
        if len(raw) > MAX_JSON:
            raise ValueError("Manifiesto demasiado grande.")
        package = work / "metadata.zip"
        with zipfile.ZipFile(package, "x", compression=zipfile.ZIP_STORED) as archive:
            archive.writestr("biblioteca.json", raw)
            for digest in sorted(covers):
                image = work / (digest + ".jpg")
                if digest_file(image, 512 * 1024, cancelled)[0] != covers[digest]:
                    raise ValueError("Portada alterada.")
                archive.write(image, "covers/" + digest + ".jpg")
        sha, size = digest_file(package, MAX_HANDOFF, cancelled)
        name = "bia-pc-import-v1-" + sha + ".zip"
        target = tech / name
        if target.is_file() and digest_file(target, size, cancelled) == (sha, size):
            return target
        return publish_new(tech, name, package, sha, size, cancelled)


def _valid_receipt_name(name):
    return (isinstance(name, str) and name and Path(name).name == name and
            "/" not in name and "\\" not in name and not name.startswith("."))


def inspect_library(root, cancelled=lambda: False):
    """Read-only preflight of the real library: no hashing, downloads or writes.

    Compares catalogue receipts with the visible originals by name and size and
    reports how many books the current Android catalogue can still accept.
    """
    details = read_catalogue_details(root)
    index = DestinationIndex(details["root"], cancelled)
    pending = pending_hashes(details["tech"], cancelled) - set(details["receipts"])
    capacity, per_book, mode = import_capacity(details, len(pending))
    receipt_names = {name for rows in details["receipts"].values() for name, _ in rows}
    visible = sum(len(v) for v in index.by_size.values())
    matched = sum(1 for rows in details["receipts"].values() for name, size in rows
                  if _valid_receipt_name(name) and index.visible(name, size))
    unregistered = sum(1 for names in index.by_size.values() for name in names if name not in receipt_names)
    return dict(owners=details["owners"], generation=details["generation"],
                state_bytes=details["state_bytes"], books=details["books"],
                receipts=sum(len(v) for v in details["receipts"].values()),
                deleted=len(details["deleted"]), visible_originals=visible,
                receipts_visible=matched,
                receipts_not_visible=sum(len(v) for v in details["receipts"].values()) - matched,
                originals_without_receipt=unregistered, pending_books=len(pending),
                state_bytes_per_book=per_book, legacy_capacity=legacy_capacity(details, len(pending))[0],
                capacity=capacity, catalogue_mode=mode,
                devices_not_updated=sorted(details["legacy_owners"] - details["paged_owners"]),
                legacy_limit_bytes=int(MAX_JSON * LEGACY_STATE_MARGIN), legacy_limit_receipts=LEGACY_RECEIPTS)


def import_selection(paths, root, progress=lambda msg: None, cancelled=lambda: False,
                     verify_existing=False, source_index=None):
    """Copy new originals and queue bounded metadata packages for Android.

    Books already published (receipt + same visible name and size) are skipped
    without reading their bytes, as Android does (#138); verify_existing=True
    restores the byte audit. Stops cleanly, before copying anything else, when
    the monolithic Android catalogue would exceed its limit; rerunning resumes.
    `source_index` is an optional source_index.SourceIndex (indice.csv).
    """
    details = read_catalogue_details(root)
    root, tech = details["root"], details["tech"]
    receipts, deleted, catalog_owner = details["receipts"], details["deleted"], details["owner"]
    for selected in paths:
        source = Path(selected).resolve()
        if source == root or source.is_relative_to(root) or (source.is_dir() and root.is_relative_to(source)):
            raise ValueError("El origen no puede contener la biblioteca de destino.")
    warnings = []
    pending = pending_hashes(tech, cancelled)
    capacity, _, mode = import_capacity(details, len(pending - set(receipts)))
    index = DestinationIndex(root, cancelled)
    seen, batch = set(), []
    report = {"copied": 0, "queued": 0, "duplicate": 0, "pending": 0, "deleted": 0,
              "warnings": warnings, "packages": [], "capacity": capacity, "catalogue_mode": mode,
              "capacity_reached": False, "not_processed": 0,
              "index": {"matched": 0, "not_indexed": 0, "size_mismatch": 0, "ambiguous": 0} if source_index else None}
    def indexed(digest, size):
        if source_index is None:
            return None
        status, meta = source_index.lookup(digest, size)
        report["index"][status] += 1
        return meta
    def flush():
        if batch:
            target = write_handoff(tech, [(record_for(p, t, indexed(d, s)), t, d, s) for p, t, d, s in batch],
                                   cancelled, catalog_owner)
            report["packages"].append(target.name)
            report["queued"] += len(batch)
            batch.clear()
    books = iter_selection(paths, warnings)
    for path in books:
        check_cancel(cancelled)
        progress("Verificando " + path.name)
        try:
            digest, size = identify(path, cancelled)
        except (OSError, ValueError, KeyError, zipfile.BadZipFile) as exc:
            report["warnings"].append((str(path), str(exc)))
            continue
        if digest in seen:
            report["duplicate"] += 1
            continue
        seen.add(digest)
        if digest in deleted:
            report["deleted"] += 1
            continue
        registered = False
        for name, known_size in receipts.get(digest, ()):
            if not _valid_receipt_name(name) or known_size != size:
                continue
            if index.visible(name, size) and (not verify_existing or index.matches(name, digest, size)):
                registered = True
                break
        if registered:
            report["duplicate"] += 1
            continue
        existing = index.find(path.suffix, digest, size)
        if existing is not None and digest in pending:
            report["pending"] += 1
            continue
        if report["queued"] + len(batch) >= capacity:
            report["capacity_reached"] = True
            report["not_processed"] = 1 + sum(1 for _ in books)
            break
        if existing is None:
            existing, copied = ensure_original(root, path, digest, size, cancelled, index)
            report["copied"] += int(copied)
        batch.append((path, existing, digest, size))
        if len(batch) >= BATCH:
            flush()
    flush()
    return report


if __name__ == "__main__":
    import sys
    if len(sys.argv) == 3 and sys.argv[1] == "--inspect":
        print(json.dumps(inspect_library(sys.argv[2]), ensure_ascii=False, indent=2))
    else:
        print("Uso: pc_importer.py --inspect <carpeta BibliotecaAI>", file=sys.stderr)
        sys.exit(2)
