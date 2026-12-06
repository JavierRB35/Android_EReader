"""Read-only external metadata index for the Windows bulk importer (#193).

The CSV is untrusted: its paths are labels, never paths opened by this module.
A unique declared SHA-256 AND byte size must match a verified EPUB before
metadata is used. The disposable SQLite index is local to the work journal.
"""
import csv
import gzip
import json
from pathlib import Path, PureWindowsPath
import re

from bulk_epub import check, stamp
from migrator import MAX_BOOK, SYNOPSIS_LIMIT
from pc_importer import digest_file, is_link

FIELDS = ('libid', 'title', 'authors', 'description', 'labels', 'published',
          'pagecount', 'filename', 'sha256sum', 'size', 'serie', 'serieseq')
MAX_INDEX_BYTES = 512 * 1024**2
MAX_EXPANDED_CHARS = 2 * 1024**3
MAX_FIELD = 1024 * 1024
MAX_ROWS = 1_000_000
HASH = re.compile(r'[0-9a-f]{64}')


def detect_index(sources):
    candidates = set()
    for source in map(Path, sources):
        if not source.is_dir():
            continue
        for directory in (source, source.parent):
            for name in ('indice.csv', 'indice.csv.gz'):
                candidate = directory / name
                if candidate.is_file() and not is_link(candidate):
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


def candidate_names(path, sources):
    names = set()
    for source in map(Path, sources):
        root = source if source.is_dir() else source.parent
        try:
            name = Path(path).relative_to(root).as_posix()
        except ValueError:
            continue
        names.add(name.casefold())
        if name.casefold().startswith('biblioteca/'):
            names.add(name.split('/', 1)[1].casefold())
    return names


def bounded_lines(stream, cancelled):
    total = 0
    while True:
        check(cancelled)
        line = stream.readline(MAX_FIELD + 1)
        if not line:
            return
        total += len(line)
        if len(line) > MAX_FIELD or total > MAX_EXPANDED_CHARS:
            raise ValueError('Índice superior a los límites de lectura')
        yield line


class Index:
    def __init__(self, db, sources):
        self.db = db
        self.sources = sources

    def load(self, path, cancelled, progress):
        """Load into SQLite, not a Python dictionary of 150k descriptions."""
        path = Path(path)
        if is_link(path) or not path.is_file() or not path.name.lower().endswith(('.csv', '.csv.gz')):
            raise ValueError('Selecciona un archivo CSV o CSV.GZ normal')
        before = stamp(path)
        digest, size = digest_file(path, MAX_INDEX_BYTES, cancelled)
        if stamp(path) != before:
            raise ValueError('El índice cambió durante la comprobación')
        self.db.execute('PRAGMA temp_store=FILE')
        self.db.execute('DROP TABLE IF EXISTS temp.source_index')
        self.db.execute("""CREATE TEMP TABLE source_index(
            hash TEXT NOT NULL, size INTEGER NOT NULL, name TEXT NOT NULL,
            name_key TEXT NOT NULL, metadata TEXT NOT NULL)""")
        self.db.execute('CREATE INDEX temp.source_index_hash ON source_index(hash)')
        self.db.execute('CREATE INDEX temp.source_index_name ON source_index(name_key)')
        opener = gzip.open if path.name.lower().endswith('.gz') else open
        old_limit = csv.field_size_limit(MAX_FIELD)
        count = invalid = valid = 0
        try:
            with self.db, opener(path, 'rt', encoding='utf-8-sig', newline='') as stream:
                reader = csv.reader(bounded_lines(stream, cancelled), strict=True)
                header = next(reader, [])
                if len(header) != len(set(header)) or not set(FIELDS).issubset(header) or len(header) > 64:
                    raise ValueError('Cabecera del índice incompatible')
                for values in reader:
                    check(cancelled)
                    if not values:
                        continue
                    count += 1
                    if count > MAX_ROWS:
                        raise ValueError('Demasiados registros en el índice')
                    try:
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
                        self.db.execute('INSERT INTO source_index VALUES(?,?,?,?,?)',
                                        (h, n, name, name.casefold(), json.dumps(meta, ensure_ascii=False)))
                        valid += 1
                    except ValueError:
                        invalid += 1
                    if count % 1024 == 0:
                        progress('Indexando metadatos: ' + str(count))
                if stamp(path) != before:
                    raise ValueError('El índice cambió durante la lectura')
            # Verify the actual compressed/plain file again, not just its timestamp.
            verified, verified_size = digest_file(path, MAX_INDEX_BYTES, cancelled)
            if (verified, verified_size) != (digest, size) or stamp(path) != before:
                raise ValueError('El índice cambió durante la lectura')
        except BaseException:
            self.db.execute('DROP TABLE IF EXISTS temp.source_index')
            raise
        finally:
            csv.field_size_limit(old_limit)
        return dict(path=str(path.resolve()), sha256=digest, bytes=size, rows=count,
                    valid=valid, invalid=invalid)

    def enrich(self, path, result):
        meta = result['metadata']
        rows = self.db.execute('SELECT size,name,metadata FROM source_index WHERE hash=? LIMIT 2',
                               (result['hash'],)).fetchall()
        candidates = candidate_names(path, self.sources)
        if len(rows) > 1:
            meta['index_status'] = 'ambiguous'
            return
        if not rows:
            conflicting = any(self.db.execute('SELECT 1 FROM source_index WHERE name_key=? LIMIT 1',
                                              (name,)).fetchone() for name in candidates)
            meta['index_status'] = 'hash_mismatch' if conflicting else 'not_indexed'
            return
        row = rows[0]
        if row['size'] != result['size']:
            meta['index_status'] = 'size_mismatch'
            return
        value = json.loads(row['metadata'])
        meta['index_status'] = 'matched_path' if row['name'].casefold() in candidates else 'matched_hash'
        meta['index_has_description'] = bool(value['synopsis'])
        # Use verified index fields when present; retain EPUB/OPF fallbacks.
        for key in ('title', 'authors', 'synopsis'):
            if value[key]:
                meta[key] = value[key]
        meta['tags'] = list(dict.fromkeys((*value['tags'], *meta['tags'])))
        extended = dict(meta['extended'])
        extended.update(value['extended'])
        meta['extended'] = list(extended.items())
        meta['source'] = 'indice'
        meta['incomplete'] = not meta['title'] or not meta['authors']
