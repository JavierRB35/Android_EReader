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
                      file_metadata, identify, safe_filename, prepare_cover,
                      build_snapshot)

TECH = "_Sincronizacion"
STATE = re.compile(r"bia-state-([a-f0-9]{32})-([0-9]{1,19})-([a-f0-9]{64})-[a-f0-9-]{36}\.json")
PENDING = re.compile(r"bia-pc-import-v1-([a-f0-9]{64})\.zip")
BATCH = 8
MAX_HANDOFF = 32 * 1024**2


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
    for owner, (_, sha, path) in owners.items():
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
        for row in state["originals"]:
            h, name, size = row["hash"], row["name"], row["bytes"]
            if books.get(h) == size:
                receipts.setdefault(h, set()).add((name, size))
        deleted.update(row["hash"] for row in snapshot.get("deletedBooks", []))
    if not named:
        raise ValueError("La carpeta no tiene el catálogo de originales legibles.")
    # Freeze the recipient in the immutable manifest. A changing Drive view
    # must not cause two Android devices to claim the same IA request.
    return root, tech, receipts, deleted, max(named_owners)[1]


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


def scan_selection(paths):
    """Select individual books or whole directories; never follow directory links."""
    seen, records, warnings = set(), [], []
    def add(path):
        if is_link(path) or not path.is_file():
            return
        path = path.resolve(strict=True)
        if path in seen:
            return
        seen.add(path)
        if path.suffix.lower().lstrip(".") not in FORMATS:
            warnings.append((str(path), "Formato no compatible"))
            return
        title, authors, tags, synopsis, extended, cover = file_metadata(path)
        meta = BookMeta(title or path.stem, authors or "", tuple(tags), synopsis,
                        cover, "", "interno" if title else "nombre", tuple(extended))
        records.append(Record(path.parent, ((path, meta),)))
    for selected in paths:
        path = Path(selected)
        if is_link(path):
            warnings.append((str(path), "Enlace no admitido"))
        elif path.is_dir():
            for folder, dirs, names in os.walk(path, followlinks=False):
                dirs[:] = sorted(d for d in dirs if not is_link(Path(folder) / d))
                for name in sorted(names):
                    candidate = Path(folder) / name
                    if candidate.suffix.lower() in (".epub", ".mobi", ".pdf"):
                        add(candidate)
        elif path.is_file():
            add(path)
        else:
            warnings.append((str(path), "Archivo no disponible"))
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


def ensure_original(root, source, digest, size, cancelled):
    existing = find_original(root, source, digest, size, cancelled)
    if existing is not None:
        return existing, False
    desired = Path(safe_filename(source, digest))
    for index in range(1, 10001):
        name = desired.name if index == 1 else desired.stem + " (" + str(index) + ")" + desired.suffix
        # Recheck the exact bytes when a peer appeared between the first
        # scan and choosing a name. Do not suffix a newly visible duplicate.
        collisions = [p for p in root.iterdir() if p.name.casefold() == name.casefold()]
        if collisions:
            for candidate in collisions:
                if (not is_link(candidate) and candidate.is_file()
                        and candidate.stat().st_size == size
                        and digest_file(candidate, size, cancelled) == (digest, size)):
                    return candidate, False
            continue
        try:
            return publish_new(root, name, source, digest, size, cancelled), True
        except FileExistsError:
            existing = find_original(root, source, digest, size, cancelled)
            if existing is not None:
                return existing, False
    raise ValueError("No se encuentra un nombre libre para el original.")


def write_handoff(tech, entries, cancelled, catalog_owner):
    """Use BackupCodec v2, but all originals are external and must be
    independently verified by Android. Includes only book metadata and covers.
    """
    with tempfile.TemporaryDirectory(prefix="bia-pc-") as directory:
        work = Path(directory)
        covers, extended = {}, {}
        for record, path, digest, _ in entries:
            check_cancel(cancelled)
            meta = record.meta_for(path)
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


def import_selection(paths, root, progress=lambda msg: None, cancelled=lambda: False):
    root, tech, receipts, deleted, catalog_owner = read_catalogue(root)
    for selected in paths:
        source = Path(selected).resolve()
        if source == root or source.is_relative_to(root) or (source.is_dir() and root.is_relative_to(source)):
            raise ValueError("El origen no puede contener la biblioteca de destino.")
    records, warnings = scan_selection(paths)
    pending = pending_hashes(tech, cancelled)
    seen, batch = set(), []
    report = {"copied": 0, "queued": 0, "duplicate": 0, "pending": 0, "deleted": 0,
              "warnings": warnings, "packages": []}
    def flush():
        if batch:
            target = write_handoff(tech, batch, cancelled, catalog_owner)
            report["packages"].append(target.name)
            report["queued"] += len(batch)
            batch.clear()
    for record in records:
        check_cancel(cancelled)
        path = record.files[0]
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
            if (not isinstance(name, str) or not name or Path(name).name != name or
                    "/" in name or "\\" in name or name.startswith(".") or known_size != size):
                continue
            candidate = root / name
            if (not is_link(candidate) and candidate.is_file() and candidate.stat().st_size == size and
                    digest_file(candidate, size, cancelled) == (digest, size)):
                registered = True
                break
        if registered:
            report["duplicate"] += 1
            continue
        existing = find_original(root, path, digest, size, cancelled)
        if existing is not None and digest in pending:
            report["pending"] += 1
            continue
        if existing is None:
            _, copied = ensure_original(root, path, digest, size, cancelled)
            report["copied"] += int(copied)
        batch.append((record, path, digest, size))
        if len(batch) >= BATCH:
            flush()
    flush()
    return report
