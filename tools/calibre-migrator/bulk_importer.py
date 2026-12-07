"""Persistent work journal for #193. Android's shared catalogue remains authoritative.

This candidate deliberately refuses production transfer while the legacy catalogue
and distributed-writer gates remain unresolved. The isolated rehearsal exercises
identical copy/hash/handoff primitives, never a user's connected library.
"""
from contextlib import contextmanager
import csv
import hashlib
import json
import os
from pathlib import Path
import shutil
import sqlite3
import time
import uuid
import zipfile

from bulk_epub import inspect_epub, check, stamp
from bulk_index import Index
from migrator import MAX_BOOK, MAX_JSON, BookMeta, CoverRef, Record, build_snapshot, safe_filename
from pc_importer import TECH, STATE, read_catalogue, digest_file, publish_new, is_link

SCHEMA = 1
APPLICATION_ID = 0x42494131
STATES = ('pending', 'analysed', 'duplicate', 'existing', 'deleted', 'transferring',
          'original_verified', 'catalogue_pending', 'remote_pending', 'completed',
          'retryable_error', 'intervention', 'rejected')
TERMINAL = ('duplicate', 'existing', 'deleted', 'completed', 'rejected', 'intervention')
LEGACY_RECEIPT_LIMIT = 10000


def encoded(value):
    return json.dumps(value, ensure_ascii=False, separators=(',', ':'))


def csv_safe(value):
    value = '' if value is None else str(value)
    return "'" + value if value.lstrip().startswith(('=', '+', '-', '@')) else value


class Journal:
    def __init__(self, path):
        self.path = Path(path).resolve()
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(self.path, timeout=1)
        self.source_index = None
        self.db.row_factory = sqlite3.Row
        version = self.db.execute('PRAGMA user_version').fetchone()[0]
        application = self.db.execute('PRAGMA application_id').fetchone()[0]
        tables = {r[0] for r in self.db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        expected = {'settings', 'files', 'events', 'inventory', 'receipts', 'deleted', 'issues', 'directories'}
        if (version not in (0, SCHEMA) or application not in (0, APPLICATION_ID) or
                (tables and not (version == SCHEMA and tables == expected))):
            self.db.close()
            raise ValueError('No es un diario compatible de BibliotecaAI; no se modificará')
        self.db.executescript('''
            PRAGMA journal_mode=WAL;
            PRAGMA synchronous=FULL;
            PRAGMA foreign_keys=ON;
            PRAGMA cache_size=-8192;
            CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS files(
                id INTEGER PRIMARY KEY, path TEXT UNIQUE NOT NULL, stamp TEXT,
                hash TEXT, size INTEGER NOT NULL DEFAULT 0,
                state TEXT NOT NULL DEFAULT 'pending', metadata TEXT,
                cover_status TEXT, cover_error TEXT, cover_hash TEXT, cover BLOB,
                duplicate_of INTEGER REFERENCES files(id), target TEXT, package TEXT,
                error TEXT NOT NULL DEFAULT '', attempts INTEGER NOT NULL DEFAULT 0);
            CREATE INDEX IF NOT EXISTS files_hash ON files(hash);
            CREATE INDEX IF NOT EXISTS files_state_id ON files(state,id);
            CREATE TABLE IF NOT EXISTS events(
                seq INTEGER PRIMARY KEY, file_id INTEGER REFERENCES files(id),
                at REAL NOT NULL, state TEXT NOT NULL, detail TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS inventory(
                path TEXT PRIMARY KEY, stamp TEXT NOT NULL, hash TEXT, size INTEGER NOT NULL,
                error TEXT NOT NULL DEFAULT '', generation TEXT NOT NULL);
            CREATE INDEX IF NOT EXISTS inventory_hash ON inventory(hash);
            CREATE TABLE IF NOT EXISTS receipts(hash TEXT NOT NULL, name TEXT NOT NULL,
                size INTEGER NOT NULL, PRIMARY KEY(hash,name));
            CREATE TABLE IF NOT EXISTS deleted(hash TEXT PRIMARY KEY);
            CREATE TABLE IF NOT EXISTS issues(kind TEXT NOT NULL,path TEXT NOT NULL,detail TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS directories(path TEXT PRIMARY KEY, scanned INTEGER NOT NULL DEFAULT 0);
            PRAGMA user_version=1;
            PRAGMA application_id=1112097073;
        ''')

    def close(self):
        self.db.close()

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()

    def setting(self, key, value=None):
        if value is not None:
            with self.db:
                self.db.execute('INSERT OR REPLACE INTO settings VALUES(?,?)', (key, encoded(value)))
            return value
        row = self.db.execute('SELECT value FROM settings WHERE key=?', (key,)).fetchone()
        return json.loads(row[0]) if row else None

    @contextmanager
    def exclusive(self):
        """OS advisory lock released on process death, never a Drive-wide lock."""
        lock = self.path.with_suffix(self.path.suffix + '.lock').open('a+b')
        try:
            lock.seek(0)
            if os.name == 'nt':
                import msvcrt
                if lock.read(1) == b'':
                    lock.write(b'0')
                    lock.flush()
                lock.seek(0)
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            lock.close()
            raise RuntimeError('Este diario está abierto en otro proceso') from None
        try:
            yield
        finally:
            lock.close()

    def transition(self, file_id, state, detail='', **fields):
        if state not in STATES or not set(fields) <= {
                'stamp', 'hash', 'size', 'metadata', 'cover_status', 'cover_error',
                'cover_hash', 'cover', 'duplicate_of', 'target', 'package', 'attempts'}:
            raise ValueError('Transición de diario no válida')
        columns = ','.join(key + '=?' for key in fields)
        with self.db:
            self.db.execute('UPDATE files SET state=?,error=?' + (',' + columns if columns else '') + ' WHERE id=?',
                            (state, detail, *fields.values(), file_id))
            self.db.execute('INSERT INTO events(file_id,at,state,detail) VALUES(?,?,?,?)',
                            (file_id, time.time(), state, detail))

    def bind(self, sources, destination=None):
        sources = [str(Path(p).resolve(strict=True)) for p in sources]
        previous = self.setting('sources')
        if previous is not None and set(previous) != set(sources):
            raise ValueError('Usa otro diario para cambiar los orígenes')
        if destination:
            root = Path(destination).resolve(strict=True)
            for source in map(Path, sources):
                if source == root or source.is_relative_to(root) or (source.is_dir() and root.is_relative_to(source)):
                    raise ValueError('Origen y destino no pueden solaparse')
            if self.path.is_relative_to(root):
                raise ValueError('El diario debe estar fuera de la biblioteca compartida')
            previous_root = self.setting('destination')
            if previous_root and previous_root != str(root):
                raise ValueError('El diario pertenece a otro destino')
            self.setting('destination', str(root))
        for source in map(Path, sources):
            if source.is_dir() and self.path.is_relative_to(source):
                raise ValueError('El diario debe estar fuera del origen')
        self.setting('sources', sources)

    def prepare_index(self, path=None, cancelled=lambda: False, progress=lambda value: None):
        """An index selection is fixed once this journal has analysed files.
        Resume with the exact same bytes or start a new journal; never mix
        metadata generations or rewrite completed packages behind the scenes.
        """
        self.source_index = None
        previous = self.setting('source_index')
        selected = str(Path(path).resolve(strict=True)) if path else ''
        analysed = self.db.execute('SELECT 1 FROM files WHERE metadata IS NOT NULL LIMIT 1').fetchone()
        if analysed and previous is not None and previous['path'] != selected:
            raise ValueError('Usa otro diario para cambiar el índice de origen')
        if previous is None and selected and analysed:
            raise ValueError('Usa un diario nuevo para asociar un índice a EPUB ya analizados')
        if not selected:
            self.source_index = None
            self.setting('source_index', dict(path='', rows=0, valid=0, invalid=0))
            return
        if Path(selected) == self.path:
            raise ValueError('El índice no puede ser el diario')
        if self.setting('destination') and Path(selected).is_relative_to(Path(self.setting('destination'))):
            raise ValueError('El índice de origen debe estar fuera de la biblioteca de destino')
        index = Index(self.db, self.setting('sources') or [])
        config = index.load(selected, cancelled, progress)
        if analysed and previous is not None and previous.get('sha256') != config['sha256']:
            raise ValueError('El índice cambió desde el análisis; conserva el diario y crea otro')
        self.setting('source_index', config)
        self.source_index = index

    def index_summary(self):
        config = self.setting('source_index') or {}
        if not config.get('path'):
            return dict(selected=False, rows=0, valid=0, invalid=0, states={}, matched_books=0,
                        matched_descriptions=0, unmatched_rows=0)
        states = dict(self.db.execute("""SELECT json_extract(metadata,'$.index_status'), COUNT(*)
            FROM files WHERE metadata IS NOT NULL AND json_extract(metadata,'$.index_status') IS NOT NULL
            GROUP BY json_extract(metadata,'$.index_status')"""))
        matched = self.db.execute("""SELECT COUNT(DISTINCT hash) FROM files
            WHERE state NOT IN ('rejected','intervention') AND
            json_extract(metadata,'$.index_status') IN ('matched_path','matched_hash')""").fetchone()[0]
        descriptions = self.db.execute("""SELECT COUNT(DISTINCT hash) FROM files
            WHERE state NOT IN ('rejected','intervention') AND
            json_extract(metadata,'$.index_has_description')=1 AND
            json_extract(metadata,'$.index_status') IN ('matched_path','matched_hash')""").fetchone()[0]
        return dict(selected=True, rows=config['rows'], valid=config['valid'], invalid=config['invalid'],
                    states=states, matched_books=matched, matched_descriptions=descriptions,
                    unmatched_rows=config['valid'] - matched)

    def discover(self, cancelled=lambda: False, progress=lambda value: None):
        """Persist a directory queue; scandir never allocates a complete directory list."""
        sources = self.setting('sources')
        if sources is None:
            raise ValueError('Faltan orígenes')
        self.setting('discovery_complete', False)
        self.db.execute('DELETE FROM directories')
        for value in sources:
            path = Path(value)
            if is_link(path):
                self._discover_file(path, 'Enlace no admitido')
            elif path.is_dir():
                self.db.execute('INSERT OR IGNORE INTO directories(path) VALUES(?)', (str(path),))
            else:
                self._discover_file(path)
        self.db.commit()
        while row := self.db.execute('SELECT path FROM directories WHERE scanned=0 LIMIT 1').fetchone():
            folder = row[0]
            check(cancelled)
            try:
                with os.scandir(folder) as entries:
                    count = 0
                    for entry in entries:
                        check(cancelled)
                        path = Path(entry.path)
                        if is_link(path):
                            self._discover_file(path, 'Enlace o junction no admitido')
                        elif entry.is_dir(follow_symlinks=False):
                            self.db.execute('INSERT OR IGNORE INTO directories(path) VALUES(?)', (str(path),))
                        elif path.suffix.lower() == '.epub':
                            self._discover_file(path)
                        count += 1
                        if count % 128 == 0:
                            self.db.commit()
                            progress('Explorando ' + folder)
                self.db.execute('UPDATE directories SET scanned=1 WHERE path=?', (folder,))
                self.db.commit()
            except OSError as exc:
                self.db.rollback()
                self.setting('discovery_error', str(exc))
                raise
        self.setting('discovery_complete', True)
        self.setting('discovery_error', '')

    def _discover_file(self, path, error=''):
        previous = self.db.execute('SELECT id,stamp,state FROM files WHERE path=?', (str(path),)).fetchone()
        state = 'rejected' if error else 'pending'
        try:
            current = encoded(list(stamp(path))) if not error else None
        except OSError as exc:
            if previous:
                # Preserve the last verified state and stop this incomplete
                # scan; a provider outage does not prove a source mutation.
                raise
            current, error = None, str(exc)
            # A streamed Drive source may be temporarily inaccessible. Keep it
            # retryable; inability to stat it is not proof of an invalid EPUB.
            state = 'retryable_error'
        if previous:
            # Never silently reinterpret a changed source as the old identity.
            if previous['stamp'] is not None and current != previous['stamp']:
                self.transition(previous['id'], 'intervention', 'Origen modificado desde el análisis')
            return
        self.db.execute('INSERT INTO files(path,stamp,state,error) VALUES(?,?,?,?)',
                        (str(path), current, state, error))

    def analyse(self, cancelled=lambda: False, progress=lambda value: None):
        if (self.setting('source_index') or {}).get('path') and self.source_index is None:
            self.prepare_index(self.setting('source_index')['path'], cancelled, progress)
        start = time.monotonic()
        processed, size = 0, 0
        while row := self.db.execute("SELECT id,path FROM files WHERE state='pending' ORDER BY id LIMIT 1").fetchone():
            check(cancelled)
            try:
                result, cover = inspect_epub(Path(row['path']), cancelled)
                if self.source_index is not None:
                    self.source_index.enrich(row['path'], result)
                other = self.db.execute("SELECT id FROM files WHERE hash=? AND state NOT IN ('rejected','intervention') ORDER BY id LIMIT 1",
                                        (result['hash'],)).fetchone()
                self.transition(row['id'], 'duplicate' if other else 'analysed',
                                stamp=encoded(result['stamp']), hash=result['hash'], size=result['size'],
                                metadata=encoded(result['metadata']), cover_status=result['cover_status'],
                                cover_error=result['cover_error'], cover_hash=result['cover_hash'],
                                cover=None if other else cover, duplicate_of=other[0] if other else None)
                processed += 1
                size += result['size']
            except InterruptedError:
                raise
            except OSError as exc:
                self.transition(row['id'], 'retryable_error', str(exc))
            except (ValueError, KeyError, zipfile.BadZipFile, RuntimeError) as exc:
                self.transition(row['id'], 'rejected', str(exc))
            except Exception as exc:
                self.transition(row['id'], 'intervention', type(exc).__name__ + ': ' + str(exc))
            if processed % 32 == 0:
                progress('Analizados en esta sesión: ' + str(processed))
        elapsed = time.monotonic() - start
        self.setting('analysis_measurement', dict(files=processed, bytes=size, seconds=elapsed))
        return self.summary()

    def retry_errors(self):
        for row in self.db.execute("SELECT id,hash FROM files WHERE state='retryable_error'"):
            self.transition(row['id'], 'analysed' if row['hash'] else 'pending')

    def refresh_destination(self, cancelled=lambda: False, full_hash=False, progress=lambda value: None):
        root = Path(self.setting('destination') or '')
        root, tech, receipts, deleted, _ = read_catalogue(root)
        generation = uuid.uuid4().hex
        # A failed enumeration leaves inventory_complete false. Never infer deletions.
        self.setting('inventory_complete', False)
        self.db.execute('DELETE FROM receipts')
        self.db.execute('DELETE FROM deleted')
        self.db.execute('DELETE FROM issues')
        self.db.executemany('INSERT INTO deleted VALUES(?)', ((h,) for h in deleted))
        self.db.executemany('INSERT INTO receipts VALUES(?,?,?)',
                            ((h, name, size) for h, rows in receipts.items() for name, size in rows))
        self.db.commit()
        # A published original (receipt with this exact name and size) is not
        # re-read: over Drive for desktop that would download the whole library
        # on every refresh (#138). full_hash=True keeps the byte audit.
        published = {}
        for h, rows in receipts.items():
            for name, size in rows:
                published.setdefault(name, set()).add((h, size))
        count = 0
        with os.scandir(root) as entries:
            for entry in entries:
                check(cancelled)
                path = Path(entry.path)
                if path.suffix.lower() not in ('.epub', '.mobi', '.pdf'):
                    continue
                if is_link(path) or not path.is_file():
                    self.db.execute('INSERT INTO issues VALUES(?,?,?)', ('unavailable', str(path), 'Enlace o archivo no accesible'))
                    continue
                current = encoded(list(stamp(path)))
                cached = self.db.execute('SELECT * FROM inventory WHERE path=?', (str(path),)).fetchone()
                error = ''
                trusted = [h for h, s in published.get(path.name, ()) if s == entry.stat().st_size]
                try:
                    if cached and cached['stamp'] == current and not full_hash and not cached['error']:
                        h, size = cached['hash'], cached['size']
                    elif len(trusted) == 1 and not full_hash:
                        h, size = trusted[0], entry.stat().st_size
                    else:
                        h, size = digest_file(path, MAX_BOOK, cancelled)
                        if encoded(list(stamp(path))) != current:
                            raise ValueError('Original de destino modificado durante verificación')
                except InterruptedError:
                    raise
                except (OSError, ValueError) as exc:
                    h, size, error = None, path.stat().st_size, str(exc)
                self.db.execute('INSERT OR REPLACE INTO inventory VALUES(?,?,?,?,?,?)',
                                (str(path), current, h, size, error, generation))
                count += 1
                if count % 128 == 0:
                    self.db.commit()
                    progress('Originales inventariados: ' + str(count))
        self.db.commit()
        self.setting('inventory_generation', generation)
        self.setting('inventory_complete', True)
        self.setting('inventory_full_hash', full_hash)
        self.setting('catalogue_fingerprint', self.catalogue_fingerprint(root))
        # Classification changes only untransferred rows; never turns a local receipt into remote completion.
        with self.db:
            self.db.execute("UPDATE files SET state='analysed' WHERE state IN ('existing','deleted')")
            self.db.execute("UPDATE files SET state='deleted' WHERE state='analysed' AND hash IN (SELECT hash FROM deleted)")
            self.db.execute("""UPDATE files SET state='existing' WHERE state='analysed' AND EXISTS(
                SELECT 1 FROM receipts r JOIN inventory i ON r.hash=i.hash AND r.size=i.size
                WHERE r.hash=files.hash AND i.generation=? AND i.error='')""", (generation,))
        return self.audit()

    @staticmethod
    def catalogue_fingerprint(root):
        rows = []
        for folder in (root, root / TECH):
            for item in folder.iterdir():
                if STATE.fullmatch(item.name):
                    rows.append((item.name, list(stamp(item))))
        return hashlib.sha256(encoded(sorted(rows)).encode()).hexdigest()

    def audit(self):
        if not self.setting('inventory_complete'):
            raise ValueError('Inventario incompleto: no se pueden inferir ausencias')
        generation = self.setting('inventory_generation')
        with self.db:
            self.db.execute("DELETE FROM issues WHERE kind != 'unavailable'")
            self.db.execute("""INSERT INTO issues SELECT 'original_without_record', i.path,
                'Proponer envío de metadatos; no copiar de nuevo' FROM inventory i
                WHERE generation=? AND hash IS NOT NULL AND error='' AND
                NOT EXISTS(SELECT 1 FROM receipts r WHERE r.hash=i.hash) AND
                NOT EXISTS(SELECT 1 FROM deleted d WHERE d.hash=i.hash)""", (generation,))
            self.db.execute("""INSERT INTO issues SELECT 'record_without_visible_original',r.name,
                'Ausencia local no acredita pérdida remota; volver a verificar' FROM receipts r
                WHERE NOT EXISTS(SELECT 1 FROM inventory i WHERE i.hash=r.hash AND i.size=r.size
                AND i.generation=? AND i.error='')""", (generation,))
            self.db.execute("""INSERT INTO issues SELECT 'physical_duplicate', hash,
                CAST(COUNT(*) AS TEXT) FROM inventory WHERE generation=? AND hash IS NOT NULL
                GROUP BY hash HAVING COUNT(*)>1""", (generation,))
            self.db.execute("""INSERT INTO issues SELECT 'integrity_error',path,error
                FROM inventory WHERE generation=? AND error!=''""", (generation,))
        return {r[0]: r[1] for r in self.db.execute('SELECT kind,COUNT(*) FROM issues GROUP BY kind')}

    def summary(self):
        counts = {state: 0 for state in STATES}
        counts.update({r[0]: r[1] for r in self.db.execute('SELECT state,COUNT(*) FROM files GROUP BY state')})
        total_bytes = self.db.execute('SELECT COALESCE(SUM(size),0) FROM files').fetchone()[0]
        additional = self.db.execute("SELECT COALESCE(SUM(size),0) FROM files WHERE state='analysed'").fetchone()[0]
        covers = {r[0]: r[1] for r in self.db.execute('SELECT cover_status,COUNT(*) FROM files WHERE cover_status IS NOT NULL GROUP BY cover_status')}
        incomplete = self.db.execute("SELECT COUNT(*) FROM files WHERE json_extract(metadata,'$.incomplete')=1").fetchone()[0]
        return dict(total=sum(counts.values()), states=counts, bytes=total_bytes,
                    additional_bytes_upper_bound=additional, covers=covers, incomplete_metadata=incomplete,
                    discovery_complete=bool(self.setting('discovery_complete')),
                    inventory_complete=bool(self.setting('inventory_complete')),
                    local_free_bytes=shutil.disk_usage(self.path.parent).free,
                    remote_free_bytes=None, remote_confirmed=counts['completed'],
                    analysis_measurement=self.setting('analysis_measurement'), index=self.index_summary(),
                    production_blockers=self.production_blockers())

    def production_blockers(self):
        result = ['Contrato Android actual: máximo 10.000 recibos y 16 MiB por estado.',
                  'Exclusión de escrituras concurrentes PC/Android aún no acreditada.',
                  'Disponibilidad remota y visualización en dos Android pendientes de prueba física.']
        if not self.setting('discovery_complete'):
            result.append('Exploración del origen incompleta.')
        if not self.setting('inventory_complete'):
            result.append('Inventario del destino incompleto.')
        return result

    def export_csv(self, output):
        self._check_output(output)
        with Path(output).open('w', encoding='utf-8-sig', newline='') as stream:
            writer = csv.writer(stream, delimiter=';')
            writer.writerow(('archivo', 'estado', 'sha256', 'bytes', 'titulo', 'autor', 'caratula', 'incidencia', 'destino', 'paquete', 'indice', 'argumento_indice'))
            for row in self.db.execute('SELECT * FROM files ORDER BY id'):
                meta = json.loads(row['metadata'] or '{}')
                writer.writerow(map(csv_safe, (row['path'], row['state'], row['hash'], row['size'],
                                              meta.get('title'), meta.get('authors'), row['cover_status'],
                                              row['error'] or row['cover_error'], row['target'], row['package'],
                                              meta.get('index_status'), meta.get('index_has_description'))))

    def export_issues(self, output):
        self._check_output(output)
        with Path(output).open('w', encoding='utf-8-sig', newline='') as stream:
            writer = csv.writer(stream, delimiter=';')
            writer.writerow(('tipo', 'ruta_o_hash', 'detalle'))
            for row in self.db.execute('SELECT * FROM issues'):
                writer.writerow(map(csv_safe, row))

    def _check_output(self, output):
        path = Path(output).resolve()
        protected = [Path(p) for p in (self.setting('sources') or [])]
        if self.setting('destination'):
            protected.append(Path(self.setting('destination')))
        selected = (self.setting('source_index') or {}).get('path')
        if selected:
            protected.append(Path(selected))
        if path == self.path or any(path == p or (p.is_dir() and path.is_relative_to(p)) for p in protected):
            raise ValueError('El informe debe guardarse fuera del origen, destino y diario')

    def transfer(self):
        raise RuntimeError('Publicación de producción bloqueada: ' + ' '.join(self.production_blockers()))

    def rehearse(self, destination, batch_size=8, cancelled=lambda: False,
                 progress=lambda value: None, fault=lambda stage, file_id: None):
        """Isolated local acceptance run. Refuses any existing shared library.

        Only a new empty directory or this journal's own rehearsal can be used.
        No state files are created and no Android/Drive acceptance is fabricated.
        """
        if not 1 <= batch_size <= 32:
            raise ValueError('Lote entre 1 y 32 libros')
        if not self.setting('discovery_complete'):
            raise ValueError('Termina el análisis antes del ensayo')
        root = Path(destination).resolve()
        for source in map(Path, self.setting('sources') or []):
            if root == source or root.is_relative_to(source) or source.is_relative_to(root):
                raise ValueError('El ensayo no puede solaparse con el origen')
        if self.path.is_relative_to(root):
            raise ValueError('El diario debe estar fuera del destino')
        real_destination = self.setting('destination')
        if real_destination and (root == Path(real_destination) or root.is_relative_to(Path(real_destination))):
            raise ValueError('No se puede ensayar sobre la biblioteca conectada')
        root.mkdir(parents=True, exist_ok=True)
        marker = root / '.bia-isolated-rehearsal.json'
        identity = self.setting('rehearsal_identity') or self.setting('rehearsal_identity', uuid.uuid4().hex)
        if not marker.exists():
            if any(root.iterdir()):
                raise ValueError('El ensayo requiere una carpeta nueva y vacía')
            with marker.open('x', encoding='utf-8') as stream:
                json.dump({'journal': identity, 'purpose': 'isolated-local-test'}, stream)
        if is_link(marker) or json.loads(marker.read_text()) != {'journal': identity, 'purpose': 'isolated-local-test'}:
            raise ValueError('El destino no pertenece a este ensayo')
        if self.setting('rehearsal_root') not in (None, str(root)):
            raise ValueError('Reanuda en el mismo destino de ensayo')
        self.setting('rehearsal_root', str(root))
        tech = root / TECH
        tech.mkdir(exist_ok=True)
        if is_link(tech) or any(STATE.fullmatch(p.name) for p in tech.iterdir()):
            raise ValueError('Destino con catálogo compartido: ensayo rechazado')
        # Index a rehearsal once; exact target bytes are always verified when reused.
        with os.scandir(root) as items:
            for item in items:
                path = Path(item.path)
                if path.suffix.lower() == '.epub' and not is_link(path):
                    h, size = digest_file(path, MAX_BOOK, cancelled)
                    self.db.execute('INSERT OR REPLACE INTO inventory VALUES(?,?,?,?,?,?)',
                                    (str(path), encoded(list(stamp(path))), h, size, '', 'rehearsal'))
        self.db.commit()
        # Recover orphaned handoffs by their content digest before considering re-publication.
        for row in self.db.execute("SELECT id,package,state FROM files WHERE package IS NOT NULL AND state='catalogue_pending'"):
            target = tech / row['package']
            expected = row['package'].removeprefix('bia-pc-import-v1-').removesuffix('.zip')
            if target.is_file() and digest_file(target, 32 * 1024**2, cancelled)[0] == expected:
                self.transition(row['id'], 'remote_pending', 'Ensayo local; no confirmación remota')
        batch = []
        after = 0
        while row := self.db.execute("""SELECT * FROM files WHERE id>? AND state IN
                ('analysed','transferring','original_verified','catalogue_pending','retryable_error')
                ORDER BY id LIMIT 1""", (after,)).fetchone():
            after = row['id']
            check(cancelled)
            if row['hash'] is None:
                continue
            try:
                target = Path(row['target']) if row['target'] else None
                if target and target.parent != root:
                    raise ValueError('Ruta de destino fuera del ensayo')
                if target is None:
                    existing = self.db.execute("SELECT path FROM inventory WHERE hash=? AND generation='rehearsal' LIMIT 1", (row['hash'],)).fetchone()
                    if existing:
                        target = Path(existing[0])
                    else:
                        desired = Path(safe_filename(Path(row['path']), row['hash']))
                        target = root / desired
                        suffix = 2
                        while target.exists():
                            target = root / (desired.stem + f' ({suffix})' + desired.suffix)
                            suffix += 1
                    self.transition(row['id'], 'transferring', target=str(target), attempts=row['attempts'] + 1)
                    fault('reserved', row['id'])
                if target.exists():
                    if is_link(target) or digest_file(target, row['size'], cancelled) != (row['hash'], row['size']):
                        raise ValueError('Destino reservado ocupado por contenido distinto; no sobrescribir')
                else:
                    source = Path(row['path'])
                    if is_link(source) or encoded(list(stamp(source))) != row['stamp']:
                        raise ValueError('El original cambió desde el análisis')
                    if shutil.disk_usage(root).free < row['size'] + 1024**2:
                        raise OSError('Espacio insuficiente para el original y el diario')
                    publish_new(root, target.name, source, row['hash'], row['size'], cancelled)
                    fault('copied', row['id'])
                self.transition(row['id'], 'original_verified', target=str(target))
                self.db.execute('INSERT OR REPLACE INTO inventory VALUES(?,?,?,?,?,?)',
                                (str(target), encoded(list(stamp(target))), row['hash'], row['size'], '', 'rehearsal'))
                self.db.commit()
                fault('verified', row['id'])
                batch.append(self.db.execute('SELECT * FROM files WHERE id=?', (row['id'],)).fetchone())
                if len(batch) == batch_size:
                    self._handoff(tech, batch, cancelled, fault)
                    batch.clear()
                progress('Original verificado: ' + target.name)
            except InterruptedError:
                raise
            except OSError as exc:
                self.transition(row['id'], 'retryable_error', str(exc))
            except (ValueError, KeyError) as exc:
                self.transition(row['id'], 'intervention', str(exc))
        if batch:
            self._handoff(tech, batch, cancelled, fault)
        return self.summary()

    def _handoff(self, tech, rows, cancelled, fault):
        import tempfile
        with tempfile.TemporaryDirectory(prefix='bia-handoff-', dir=self.path.parent) as temp:
            entries, covers, extended = [], {}, {}
            for row in rows:
                value = json.loads(row['metadata'])
                path = Path(row['target'])
                meta = BookMeta(value['title'], value['authors'], tuple(value['tags']),
                                value['synopsis'], extended=tuple(map(tuple, value['extended'])))
                record = Record(path.parent, ((path, meta),))
                entries.append((record, path, row['hash'], row['size']))
                extended[row['hash']] = value['extended']
                if row['cover'] is not None:
                    if hashlib.sha256(row['cover']).hexdigest() != row['cover_hash']:
                        raise ValueError('Miniatura del diario corrupta')
                    covers[row['hash']] = row['cover_hash']
            snapshot = build_snapshot(entries, extended, covers)
            snapshot['manifest']['appVersion'] = 'WindowsImporter-1'
            snapshot['manifest']['missingOriginals'] = sorted(r['hash'] for r in rows)
            # No pcCatalogOwner: existing Android contract imports without triggering IA.
            raw = encoded(snapshot).encode()
            if len(raw) > MAX_JSON:
                raise ValueError('Metadatos del lote superiores al límite')
            package = Path(temp) / 'metadata.zip'
            with zipfile.ZipFile(package, 'x', compression=zipfile.ZIP_STORED) as archive:
                archive.writestr('biblioteca.json', raw)
                for row in rows:
                    if row['cover'] is not None:
                        archive.writestr('covers/' + row['hash'] + '.jpg', row['cover'])
            h, size = digest_file(package, 32 * 1024**2, cancelled)
            name = 'bia-pc-import-v1-' + h + '.zip'
            # Durable package identity precedes publication; recovery checks this exact name.
            with self.db:
                for row in rows:
                    self.db.execute("UPDATE files SET state='catalogue_pending',package=?,error='' WHERE id=?",
                                    (name, row['id']))
                    self.db.execute('INSERT INTO events(file_id,at,state,detail) VALUES(?,?,?,?)',
                                    (row['id'], time.time(), 'catalogue_pending', name))
            fault('handoff_reserved', rows[0]['id'])
            publish_new(tech, name, package, h, size, cancelled)
            fault('handoff_published', rows[0]['id'])
            for row in rows:
                self.transition(row['id'], 'remote_pending', 'Ensayo local; no confirmación remota')
