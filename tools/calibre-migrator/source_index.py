"""Optional external metadata index (indice.csv) for the Windows importers (#193).

The CSV is untrusted: its paths are labels, never paths opened by this module.
Metadata is only applied to a book whose verified SHA-256 AND byte size match a
unique row. The index lives in a disposable SQLite file, not in Python memory:
150.000 descriptions must not be held as a dictionary. No Pillow dependency.
"""
import csv
import gzip
import json
from pathlib import Path, PureWindowsPath
import re
import sqlite3
import tempfile

from migrator import MAX_BOOK, SYNOPSIS_LIMIT

FIELDS = ('libid', 'title', 'authors', 'description', 'labels', 'published',
          'pagecount', 'filename', 'sha256sum', 'size', 'serie', 'serieseq')
MAX_INDEX_BYTES = 512 * 1024**2
MAX_EXPANDED_CHARS = 2 * 1024**3
MAX_FIELD = 1024 * 1024
MAX_ROWS = 1_000_000
HASH = re.compile(r'[0-9a-f]{64}')
NAMES = ('indice.csv', 'indice.csv.gz')


def _check(cancelled):
    if cancelled():
        raise InterruptedError("Operación cancelada.")


def _stamp(path):
    info = path.stat()
    return (info.st_size, info.st_mtime_ns, info.st_ctime_ns, info.st_dev, info.st_ino)


def _is_link(path):
    path = Path(path)
    return path.is_symlink() or (hasattr(path, "is_junction") and path.is_junction())


def _digest(path, limit, cancelled):
    import hashlib
    h, size = hashlib.sha256(), 0
    with Path(path).open('rb') as stream:
        while chunk := stream.read(1024 * 1024):
            _check(cancelled)
            size += len(chunk)
            if size > limit:
                raise ValueError('Índice superior a los límites de lectura')
            h.update(chunk)
    return h.hexdigest(), size


def detect_index(sources):
    """indice.csv next to, or one level above, a selected folder. Never guesses
    between several candidates."""
    candidates = set()
    for source in map(Path, sources):
        if not source.is_dir():
            continue
        for directory in (source, source.parent):
            for name in NAMES:
                candidate = directory / name
                if candidate.is_file() and not _is_link(candidate):
                    candidates.add(str(candidate.resolve()))
    if len(candidates) > 1:
        raise ValueError('Hay varios índices posibles. Selecciona el CSV que quieras utilizar.')
    return next(iter(candidates), '')


def relative_name(value):
    name = value.replace('\\', '/')
    if (not name or len(name) > 4096 or name.startswith('/') or ':' in name or
            PureWindowsPath(name).drive or any(ord(c) < 32 for c in name) or
            any(part in ('', '.', '..') for part in name.split('/')) or
            not name.lower().endswith('.epub')):
        raise ValueError('Ruta relativa de EPUB no válida')
    return name


def bounded_lines(stream, cancelled):
    total = 0
    while True:
        _check(cancelled)
        line = stream.readline(MAX_FIELD + 1)
        if not line:
            return
        total += len(line)
        if len(line) > MAX_FIELD or total > MAX_EXPANDED_CHARS:
            raise ValueError('Índice superior a los límites de lectura')
        yield line


def check_header(header):
    if len(header) != len(set(header)) or not set(FIELDS).issubset(header) or len(header) > 64:
        raise ValueError('Cabecera del índice incompatible')


def parse_row(header, values):
    """(hash, size, relative name, metadata) or ValueError for one CSV row."""
    if len(values) != len(header):
        raise ValueError('Número de columnas incorrecto')
    row = dict(zip(header, values))
    h = row['sha256sum'].strip().lower()
    raw_size = row['size'].strip()
    if not HASH.fullmatch(h) or not re.fullmatch(r'[0-9]{1,12}', raw_size):
        raise ValueError('SHA o tamaño incorrecto')
    n = int(raw_size)
    name = relative_name(row['filename'])
    if not 0 < n <= MAX_BOOK or len(row['description']) > SYNOPSIS_LIMIT:
        raise ValueError('Tamaño o argumento fuera de límites')
    if any(len(row[key]) > 4096 for key in FIELDS if key not in ('description', 'labels')):
        raise ValueError('Campo bibliográfico demasiado largo')
    if len(row['labels']) > 32768:
        raise ValueError('Etiquetas demasiado largas')
    tags = list(dict.fromkeys(t.strip() for t in row['labels'].split(' & ') if t.strip()))
    if len(tags) > 256 or any(len(t) > 512 for t in tags):
        raise ValueError('Etiquetas fuera de límites')
    meta = dict(title=row['title'].strip(), authors=row['authors'].strip(),
                synopsis=row['description'].strip(), tags=tags)
    meta['extended'] = [[label, row[key].strip()] for key, label in (
        ('published', 'fecha de publicación'), ('pagecount', 'número de páginas'),
        ('serie', 'serie'), ('serieseq', 'número de serie'), ('libid', 'ID del índice'))
        if row[key].strip()]
    return h, n, name, meta


class SourceIndex:
    """Read-only lookup by verified SHA-256 + size. Use as a context manager."""

    def __init__(self, path, cancelled=lambda: False, progress=lambda value: None):
        path = Path(path)
        if _is_link(path) or not path.is_file() or not path.name.lower().endswith(('.csv', '.csv.gz')):
            raise ValueError('Selecciona un archivo CSV o CSV.GZ normal')
        self._dir = tempfile.TemporaryDirectory(prefix='bia-index-')
        self.db = sqlite3.connect(str(Path(self._dir.name) / 'index.sqlite'), check_same_thread=False)
        try:
            self.summary = self._load(path, cancelled, progress)
        except BaseException:
            self.close()
            raise

    def _load(self, path, cancelled, progress):
        before = _stamp(path)
        digest, size = _digest(path, MAX_INDEX_BYTES, cancelled)
        self.db.execute('PRAGMA journal_mode=OFF')
        self.db.execute('PRAGMA synchronous=OFF')
        self.db.execute('CREATE TABLE source_index(hash TEXT NOT NULL, size INTEGER NOT NULL, metadata TEXT NOT NULL)')
        opener = gzip.open if path.name.lower().endswith('.gz') else open
        old_limit = csv.field_size_limit(MAX_FIELD)
        count = invalid = valid = 0
        try:
            with self.db, opener(path, 'rt', encoding='utf-8-sig', newline='') as stream:
                reader = csv.reader(bounded_lines(stream, cancelled), strict=True)
                header = next(reader, [])
                check_header(header)
                for values in reader:
                    if not values:
                        continue
                    count += 1
                    if count > MAX_ROWS:
                        raise ValueError('Demasiados registros en el índice')
                    try:
                        h, n, _, meta = parse_row(header, values)
                    except ValueError:
                        invalid += 1
                        continue
                    self.db.execute('INSERT INTO source_index VALUES(?,?,?)',
                                    (h, n, json.dumps(meta, ensure_ascii=False)))
                    valid += 1
                    if count % 4096 == 0:
                        progress('Leyendo índice de metadatos: ' + str(count))
            self.db.execute('CREATE INDEX source_index_hash ON source_index(hash)')
            if (_digest(path, MAX_INDEX_BYTES, cancelled) != (digest, size) or
                    _stamp(path) != before):
                raise ValueError('El índice cambió durante la lectura')
        finally:
            csv.field_size_limit(old_limit)
        return dict(path=str(path.resolve()), sha256=digest, bytes=size, rows=count,
                    valid=valid, invalid=invalid)

    def lookup(self, digest, size):
        """(status, metadata or None). Only 'matched' carries metadata."""
        rows = self.db.execute('SELECT size, metadata FROM source_index WHERE hash=? LIMIT 2',
                               (digest,)).fetchall()
        if not rows:
            return 'not_indexed', None
        if len(rows) > 1:
            return 'ambiguous', None
        if rows[0][0] != size:
            return 'size_mismatch', None
        return 'matched', json.loads(rows[0][1])

    def close(self):
        try:
            self.db.close()
        finally:
            self._dir.cleanup()

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()
