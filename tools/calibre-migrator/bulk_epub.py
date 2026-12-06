"""Bounded EPUB validation; never extracts ZIP paths or changes source files."""
import hashlib
import io
from pathlib import Path, PurePosixPath
import posixpath
import stat
from urllib.parse import unquote, urlsplit
import warnings
import zipfile

from PIL import Image
from migrator import (CHUNK, MAX_BOOK, MAX_XML, MAX_COVER_BYTES, THUMB_MAX_DIM,
                      MAX_THUMB_BYTES, SYNOPSIS_LIMIT, _parse_xml, _local,
                      _opf_fields, _extended, external_metadata, _external_applies,
                      load_cover)

MAX_ENTRIES = 10000
MAX_EXPANDED = 512 * 1024**2
MAX_PIXELS = 24_000_000


def check(cancelled):
    if cancelled():
        raise InterruptedError("Operación pausada; diario conservado.")


def stamp(path):
    info = path.stat()
    return (info.st_size, info.st_mtime_ns, info.st_ctime_ns, info.st_dev, info.st_ino)


def local_entry(base, href):
    parsed = urlsplit(href)
    if parsed.scheme or parsed.netloc or parsed.query:
        raise ValueError("Recurso EPUB no local")
    value = unquote(parsed.path)
    if not value or value.startswith('/') or '\\' in value or '\x00' in value:
        raise ValueError("Ruta EPUB no válida")
    value = posixpath.normpath(posixpath.join(posixpath.dirname(base), value))
    if value == '..' or value.startswith('../'):
        raise ValueError("Ruta EPUB fuera del ZIP")
    return value


def bounded_read(archive, name, limit):
    info = archive.getinfo(name)
    if info.file_size > limit:
        raise ValueError("Recurso EPUB superior al límite: " + name)
    with archive.open(info) as stream:
        raw = stream.read(limit + 1)
    if len(raw) > limit or len(raw) != info.file_size:
        raise ValueError("Recurso EPUB incompleto")
    return raw


def thumbnail(raw):
    with warnings.catch_warnings():
        warnings.simplefilter('error', Image.DecompressionBombWarning)
        with Image.open(io.BytesIO(raw)) as image:
            if image.width * image.height > MAX_PIXELS:
                raise ValueError("Carátula con demasiados píxeles")
            image.verify()
        with Image.open(io.BytesIO(raw)) as image:
            image.thumbnail(THUMB_MAX_DIM)
            if image.mode != 'RGB':
                image = image.convert('RGB')
            out = io.BytesIO()
            image.save(out, 'JPEG', quality=82, optimize=True)
    raw = out.getvalue()
    if len(raw) > MAX_THUMB_BYTES:
        raise ValueError("Miniatura superior al límite")
    return raw


def inspect_epub(path, cancelled=lambda: False):
    """Returns JSON metadata and at most one bounded thumbnail, not book contents."""
    path = Path(path)
    before = stamp(path)
    if not 0 < before[0] <= MAX_BOOK:
        raise ValueError("Original vacío o superior a 512 MiB")
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        while data := stream.read(CHUNK):
            check(cancelled)
            digest.update(data)
    with zipfile.ZipFile(path) as archive:
        entries = archive.infolist()
        if len(entries) > MAX_ENTRIES:
            raise ValueError("Demasiadas entradas ZIP")
        names = set()
        total = 0
        for item in entries:
            check(cancelled)
            name = item.filename
            if (name in names or name.startswith('/') or '\\' in name or ':' in name or
                    '\x00' in name or '..' in PurePosixPath(name).parts or
                    stat.S_ISLNK(item.external_attr >> 16) or item.flag_bits & 1):
                raise ValueError("ZIP con ruta, duplicado, enlace o cifrado no admitido")
            names.add(name)
            total += item.file_size
            if total > MAX_EXPANDED or item.file_size > max(1024**2, item.compress_size * 1000):
                raise ValueError("ZIP supera límites de descompresión")
        if bounded_read(archive, 'mimetype', 64).strip() != b'application/epub+zip':
            raise ValueError("mimetype EPUB no válido")
        container = _parse_xml(bounded_read(archive, 'META-INF/container.xml', MAX_XML))
        opf_name = next((e.get('full-path') for e in container.iter()
                         if _local(e.tag) == 'rootfile' and e.get('full-path')), None)
        if not opf_name:
            raise ValueError("EPUB sin documento OPF")
        opf_name = local_entry('', opf_name)
        tree = _parse_xml(bounded_read(archive, opf_name, MAX_XML))
        if _local(tree.tag) != 'package' or tree.get('version', '') not in ('2.0', '3.0'):
            raise ValueError("Documento OPF EPUB 2/3 no válido")
        fields = _opf_fields(tree)
        manifest = {}
        for item in tree.iter():
            if _local(item.tag) == 'item':
                key = item.get('id')
                if not key or key in manifest:
                    raise ValueError("Identidad de recurso OPF duplicada o ausente")
                manifest[key] = (local_entry(opf_name, item.get('href', '')), item.get('media-type', ''))
        spine = [e.get('idref') for e in tree.iter() if _local(e.tag) == 'itemref']
        if not spine or any(key not in manifest or manifest[key][0] not in names for key in spine):
            raise ValueError("EPUB sin contenido de lectura válido")
        for item in entries:
            with archive.open(item) as stream:
                count = 0
                while chunk := stream.read(CHUNK):
                    check(cancelled)
                    count += len(chunk)
                    if count > item.file_size:
                        raise ValueError("Tamaño ZIP inconsistente")
        authors = ' & '.join(fields['creators'])
        metadata = dict(title=fields['title'] or path.stem, authors=authors,
                        tags=list(dict.fromkeys(fields['subjects'])),
                        synopsis=(fields['description'] or '')[:SYNOPSIS_LIMIT],
                        extended=list(_extended(fields)), source='interno',
                        incomplete=not fields['title'] or not authors)
        cover_status, cover_error, cover = 'absent', '', None
        declared = fields.get('cover_item')
        candidates = [manifest[declared][0]] if declared in manifest else []
        if not candidates:
            candidates = [entry for entry, media in manifest.values()
                          if media.startswith('image/') and
                          PurePosixPath(entry).stem.lower() in ('cover', 'portada', 'frontcover')]
        if declared and declared not in manifest:
            cover_status, cover_error = 'extraction_error', 'Carátula declarada no localizada'
        if candidates:
            try:
                cover = thumbnail(bounded_read(archive, candidates[0], MAX_COVER_BYTES))
                cover_status = 'extracted'
            except Exception as exc:
                cover_status, cover_error = 'damaged', str(exc)
    opf = path.parent / 'metadata.opf'
    if opf.is_file() and not opf.is_symlink():
        siblings = 0
        for item in path.parent.iterdir():
            if item.suffix.lower() == '.epub':
                siblings += 1
                if siblings > 1:
                    break
        if siblings == 1:
            try:
                external = external_metadata(path.parent)
                internal = (fields['title'], authors, (), '', (), None)
                if external and _external_applies(external, internal):
                    title, author, tags, synopsis, extended, ref = external
                    metadata.update(title=title or metadata['title'], authors=author or authors,
                                    tags=list(dict.fromkeys((*tags, *metadata['tags']))),
                                    synopsis=synopsis or metadata['synopsis'],
                                    extended=list(extended or metadata['extended']), source='opf')
                    metadata['incomplete'] = not title or not metadata['authors']
                    if cover is None and ref and not ref.source.is_symlink():
                        raw, _ = load_cover(ref)
                        if raw:
                            cover = thumbnail(raw)
                            cover_status, cover_error = 'extracted', ''
            except Exception as exc:
                metadata['external_warning'] = str(exc)
    if stamp(path) != before:
        raise ValueError("El original cambió durante el análisis")
    check(cancelled)
    return dict(hash=digest.hexdigest(), size=before[0], stamp=list(before), metadata=metadata,
                cover_status=cover_status, cover_error=cover_error,
                cover_hash=hashlib.sha256(cover).hexdigest() if cover else None), cover
