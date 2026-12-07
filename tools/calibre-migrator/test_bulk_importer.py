import csv
import gzip
from contextlib import closing
import io
import json
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile
from PIL import Image
from bulk_epub import inspect_epub, MAX_XML
from bulk_importer import Journal
from bulk_index import FIELDS, detect_index
from test_pc_importer import epub, write_state, sha


def illustrated(path, index=0, kind='PNG', damaged=False, version='3.0'):
    epub(path, 'Historia ' + str(index), 'Escritor ' + str(index % 17), str(index) * (index % 37 + 1))
    with zipfile.ZipFile(path) as old:
        contents = {i.filename: old.read(i) for i in old.infolist()}
    image = io.BytesIO()
    Image.new('RGB', (32 + index % 20, 48 + index % 40), (index % 256, 50, 100)).save(image, kind)
    opf = contents['content.opf'].decode().replace('version="3.0"', 'version="' + version + '"')
    if version == '2.0':
        opf = opf.replace('</metadata>', '<meta name="cover" content="front"/></metadata>')
    opf = opf.replace('</manifest>', '<item id="front" href="cover.png" media-type="image/png" properties="cover-image"/></manifest>')
    contents['content.opf'] = opf.encode()
    contents['cover.png'] = b'broken' if damaged else image.getvalue()
    with zipfile.ZipFile(path, 'w') as archive:
        for name, value in contents.items():
            archive.writestr(name, value)
    return path


class BulkTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.base = Path(self.temp.name)
        self.source = self.base / 'source'
        self.source.mkdir()
        self.journal = self.base / 'work' / 'journal.sqlite'

    def tearDown(self):
        self.temp.cleanup()

    def open(self, destination=None):
        journal = Journal(self.journal)
        journal.bind([self.source], destination)
        return journal

    def analysed(self):
        journal = self.open()
        journal.discover()
        journal.analyse()
        return journal

    def index_row(self, path, **changes):
        row = dict(libid='1', title='Título del índice', authors='Autor del índice',
                   description='Argumento, con comillas "y" Unicode ñ.\nSegunda línea.',
                   labels='Novela & Historia', published='1923', pagecount='237',
                   filename=path.relative_to(self.source).as_posix(), sha256sum=sha(path.read_bytes()),
                   size=str(path.stat().st_size), serie='Serie de prueba', serieseq='2.0')
        row.update(changes)
        return row

    def write_index(self, path, rows):
        opener = gzip.open if path.name.endswith('.gz') else open
        with opener(path, 'wt', encoding='utf-8-sig', newline='') as stream:
            writer = csv.DictWriter(stream, fieldnames=FIELDS)
            writer.writeheader()
            writer.writerows(rows)

    def test_index_explicit_csv_gzip_verified_path_and_renamed_epub_handoff(self):
        original = illustrated(self.source / 'Autor_uno' / 'Libro.epub', 1)
        renamed = illustrated(self.source / '_Otros' / 'Renombrado.epub', 2)
        index = self.base / 'other' / 'indice.csv.gz'
        index.parent.mkdir()
        one = self.index_row(original)
        two = self.index_row(renamed, filename='Anterior/Nombre.epub', title='Segundo índice',
                             description='', labels='')
        self.write_index(index, [one, two])
        before = index.read_bytes()
        with self.open() as journal:
            journal.prepare_index(index)
            journal.discover()
            journal.analyse()
            stats = journal.summary()['index']
            self.assertEqual(stats['matched_books'], 2)
            self.assertEqual(stats['matched_descriptions'], 1)
            self.assertEqual(stats['states'], {'matched_hash':1, 'matched_path':1})
            self.assertEqual(stats['unmatched_rows'], 0)
            metadata = {r['hash']:json.loads(r['metadata']) for r in journal.db.execute('SELECT * FROM files')}
            a = metadata[one['sha256sum']]
            self.assertEqual(a['title'], one['title'])
            self.assertEqual(a['authors'], one['authors'])
            self.assertEqual(a['synopsis'], one['description'])
            self.assertTrue({'Novela','Historia'}.issubset(a['tags']))
            self.assertEqual(dict(a['extended'])['fecha de publicación'], '1923')
            self.assertEqual(dict(a['extended'])['número de páginas'], '237')
            self.assertEqual(dict(a['extended'])['serie'], 'Serie de prueba')
            self.assertFalse(metadata[two['sha256sum']]['index_has_description'])
            self.assertEqual(metadata[two['sha256sum']]['title'], 'Segundo índice')
            journal.rehearse(self.base / 'rehearsal')
            row = journal.db.execute('SELECT * FROM files WHERE hash=?', (one['sha256sum'],)).fetchone()
            with zipfile.ZipFile(self.base / 'rehearsal' / '_Sincronizacion' / row['package']) as archive:
                snap = json.loads(archive.read('biblioteca.json'))
                book = next(b for b in snap['books'] if b['content_hash'] == one['sha256sum'])
                self.assertEqual(book['title'], one['title'])
                self.assertEqual(next(s['text'] for s in snap['bookSynopses'] if s['book_id']==book['id']), one['description'])
                extended = next(e['fields'] for e in snap['bookExtendedMetadata'] if e['id']==book['id'])
                self.assertEqual(dict(extended)['fecha de publicación'], '1923')
            with self.assertRaises(ValueError):
                journal.export_csv(index)
        self.assertEqual(index.read_bytes(), before)

    def test_index_invalid_and_ambiguous_never_override_epub_metadata(self):
        books = [illustrated(self.source / f'{i}.epub', i) for i in range(5)]
        index = self.base / 'indice.csv'
        rows = [self.index_row(books[0], sha256sum='a'*64),
                self.index_row(books[1], size=str(books[1].stat().st_size+1)),
                self.index_row(books[2]), self.index_row(books[2], filename='Another.epub'),
                self.index_row(books[3], filename='../escape.epub')]
        self.write_index(index, rows)
        self.assertEqual(detect_index([self.source]), str(index.resolve()))
        with self.open() as journal:
            journal.prepare_index(index)
            journal.discover()
            journal.analyse()
            stats = journal.summary()['index']
            self.assertEqual(stats['rows'], 5)
            self.assertEqual(stats['invalid'], 1)
            self.assertEqual(stats['matched_books'], 0)
            self.assertEqual(stats['states'], {'ambiguous':1,'hash_mismatch':1,'not_indexed':2,'size_mismatch':1})
            for row in journal.db.execute('SELECT metadata FROM files'):
                self.assertTrue(json.loads(row[0])['title'].startswith('Historia '))
        self.assertFalse((self.base / 'escape.epub').exists())

    def test_index_resume_same_bytes_and_reject_changed_index(self):
        books = [illustrated(self.source / f'{i}.epub', i) for i in range(3)]
        index = self.base / 'indice.csv'
        rows = [self.index_row(p, libid=str(i)) for i,p in enumerate(books)]
        self.write_index(index, rows)
        with self.open() as journal:
            journal.prepare_index(index)
            journal.discover()
            with self.assertRaises(InterruptedError):
                journal.analyse(lambda: journal.summary()['index']['matched_books'] == 1)
        with self.open() as journal:
            journal.analyse()
            self.assertEqual(journal.summary()['index']['matched_books'], 3)
            self.assertEqual(journal.setting('analysis_measurement')['files'], 2)
        rows[0]['description'] = 'Otro texto'
        self.write_index(index, rows)
        with self.open() as journal:
            with self.assertRaisesRegex(ValueError, 'índice cambió'):
                journal.prepare_index(index)
            self.assertEqual(journal.summary()['index']['matched_books'], 3)

    def test_index_auto_detection_ambiguity_and_bad_header(self):
        index = self.base / 'indice.csv'
        index.write_text('title,description\nLibro,Texto\n', encoding='utf-8')
        with self.open() as journal:
            with self.assertRaisesRegex(ValueError, 'Cabecera'):
                journal.prepare_index(index)
            self.assertIsNone(journal.setting('source_index'))
        other = self.source / 'indice.csv.gz'
        self.write_index(other, [])
        with self.assertRaisesRegex(ValueError, 'varios índices'):
            detect_index([self.source])
        with self.open() as journal:
            journal.prepare_index(other)
            self.assertEqual(journal.summary()['index']['rows'], 0)

    def test_hash_metadata_cover_epub2_and_3_without_source_changes(self):
        for version in ('2.0', '3.0'):
            path = illustrated(self.source / (version + '.epub'), version=version)
            before = path.read_bytes()
            result, cover = inspect_epub(path)
            self.assertEqual(result['hash'], sha(before))
            self.assertEqual(result['cover_status'], 'extracted')
            self.assertEqual(result['metadata']['title'], 'Historia 0')
            with Image.open(io.BytesIO(cover)) as img:
                img.verify()
            self.assertEqual(path.read_bytes(), before)

    def test_cover_states(self):
        result, cover = inspect_epub(illustrated(self.source / 'damaged.epub', damaged=True))
        self.assertEqual(result['cover_status'], 'damaged')
        self.assertIsNone(cover)
        result, cover = inspect_epub(epub(self.source / 'absent.epub', 'T', 'A', 'body'))
        self.assertEqual(result['cover_status'], 'absent')
        self.assertIsNone(cover)

    def test_zip_hostility_and_xml_limits(self):
        for name, raw in (('../escape', b'data'), ('huge.xml', b'0' * (2 * 1024**2)),
                          ('META-INF/container.xml', b'0' * (MAX_XML + 1))):
            path = epub(self.source / 'hostile.epub', 'T', 'A', 'body')
            with zipfile.ZipFile(path, 'a', compression=zipfile.ZIP_DEFLATED) as archive:
                archive.writestr(name, raw)
            with self.assertRaises((ValueError, zipfile.BadZipFile)):
                inspect_epub(path)
        self.assertFalse((self.base / 'escape').exists())

    def test_bad_opf_does_not_fall_back_to_filename(self):
        with zipfile.ZipFile(self.source / 'bad.epub', 'w') as archive:
            archive.writestr('mimetype', 'application/epub+zip')
        with self.analysed() as journal:
            self.assertEqual(journal.summary()['states']['rejected'], 1)

    def test_exclusive_balance_dedup_and_changed_source(self):
        first = illustrated(self.source / 'a.epub')
        shutil.copyfile(first, self.source / 'duplicate.epub')
        illustrated(self.source / 'edition.epub', 1)
        (self.source / 'bad.epub').write_bytes(b'bad')
        with self.analysed() as journal:
            summary = journal.summary()
            self.assertEqual(summary['total'], 4)
            self.assertEqual(summary['states']['analysed'], 2)
            self.assertEqual(summary['states']['duplicate'], 1)
            self.assertEqual(summary['states']['rejected'], 1)
        first.write_bytes(b'changed')
        with self.open() as journal:
            journal.discover()
            self.assertEqual(journal.summary()['states']['intervention'], 1)
            self.assertEqual(sum(journal.summary()['states'].values()), 4)

    def test_resume_analysis_skips_verified_records(self):
        for i in range(10):
            illustrated(self.source / f'{i}.epub', i)
        with self.open() as journal:
            journal.discover()
            def stopped():
                return journal.db.execute("SELECT COUNT(*) FROM files WHERE state='analysed'").fetchone()[0] == 3
            with self.assertRaises(InterruptedError):
                journal.analyse(stopped)
        with self.open() as journal:
            journal.analyse()
            self.assertEqual(journal.summary()['states']['analysed'], 10)
            self.assertEqual(journal.setting('analysis_measurement')['files'], 7)

    def test_recursive_drive_style_source_preserves_metadata_and_non_epub_files(self):
        self.source = self.base / 'Mi unidad' / 'Biblioteca Ebooks Español 2026 (epub)'
        first = illustrated(self.source / 'biblioteca' / 'Autor_uno' / 'Título con espacios.EPUB', 1)
        second = illustrated(self.source / 'biblioteca' / '_Otros' / 'Otro título.epub', 2)
        duplicate = self.source / 'biblioteca' / '_Otros' / 'Duplicado.epub'
        shutil.copyfile(first, duplicate)
        for name in ('README.txt', 'indice.csv.gz', 'indice.json.gz', 'indice-web.zip'):
            (self.source / name).write_bytes(b'auxiliary fixture, never an EPUB')
        before = {str(p): p.read_bytes() for p in self.source.rglob('*') if p.is_file()}
        with self.analysed() as journal:
            self.assertEqual(journal.summary()['total'], 3)
            self.assertEqual(journal.summary()['states']['analysed'], 2)
            self.assertEqual(journal.summary()['states']['duplicate'], 1)
            titles = {json.loads(r[0])['title'] for r in journal.db.execute('SELECT metadata FROM files')}
            self.assertEqual(titles, {'Historia 1', 'Historia 2'})
            self.assertNotIn('Autor_uno', titles)
        self.assertEqual(before, {str(p): p.read_bytes() for p in self.source.rglob('*') if p.is_file()})

    def test_unavailable_streamed_source_can_retry_without_false_mutation(self):
        path = illustrated(self.source / 'streamed.epub')
        with self.open() as journal:
            with patch('bulk_importer.stamp', side_effect=OSError('source temporarily offline')):
                journal.discover()
            self.assertEqual(journal.summary()['states']['retryable_error'], 1)
            self.assertEqual(journal.summary()['states']['rejected'], 0)
            journal.retry_errors()
            journal.discover()
            journal.analyse()
            before = tuple(journal.db.execute('SELECT stamp,hash,state FROM files').fetchone())
            with patch('bulk_importer.stamp', side_effect=OSError('source temporarily offline')):
                with self.assertRaises(OSError):
                    journal.discover()
            self.assertFalse(journal.setting('discovery_complete'))
            self.assertEqual(before, tuple(journal.db.execute('SELECT stamp,hash,state FROM files').fetchone()))
            journal.discover()
            self.assertTrue(journal.setting('discovery_complete'))
            self.assertEqual(before[1], sha(path.read_bytes()))

    def test_readonly_destination_audit_and_no_deletion(self):
        source = illustrated(self.source / 'book.epub')
        destination = self.base / 'Drive'
        destination.mkdir()
        content = source.read_bytes()
        (destination / 'original.epub').write_bytes(content)
        (destination / 'duplicate.epub').write_bytes(content)
        illustrated(destination / 'orphan.epub', 9)
        write_state(destination, [{'content_hash': sha(content), 'size_bytes': len(content)},
                                  {'content_hash': 'f'*64, 'size_bytes': 3}],
                    [{'hash': sha(content), 'name': 'original.epub', 'bytes': len(content)},
                     {'hash': 'f'*64, 'name': 'missing.epub', 'bytes': 3}])
        before = {str(p): p.read_bytes() for p in destination.rglob('*') if p.is_file()}
        with self.open(destination) as journal:
            journal.discover()
            journal.analyse()
            report = journal.refresh_destination(full_hash=True)
            self.assertEqual(report['physical_duplicate'], 1)
            self.assertEqual(report['original_without_record'], 1)
            self.assertEqual(report['record_without_visible_original'], 1)
            self.assertEqual(journal.summary()['states']['existing'], 1)
            with self.assertRaises(RuntimeError):
                journal.transfer()
        self.assertEqual(before, {str(p): p.read_bytes() for p in destination.rglob('*') if p.is_file()})

    def test_routine_inventory_trusts_published_receipts_without_reading_bytes(self):
        import bulk_importer
        source = illustrated(self.source / 'book.epub')
        destination = self.base / 'Drive'
        destination.mkdir()
        content = source.read_bytes()
        (destination / 'original.epub').write_bytes(content)
        (destination / 'duplicate.epub').write_bytes(content)
        illustrated(destination / 'orphan.epub', 9)
        write_state(destination, [{'content_hash': sha(content), 'size_bytes': len(content)}],
                    [{'hash': sha(content), 'name': 'original.epub', 'bytes': len(content)}])
        read = []
        real = bulk_importer.digest_file
        def spy(path, *args, **kwargs):
            read.append(Path(path).name)
            return real(path, *args, **kwargs)
        with self.open(destination) as journal:
            journal.discover()
            journal.analyse()
            with patch('bulk_importer.digest_file', side_effect=spy):
                report = journal.refresh_destination()
            self.assertNotIn('original.epub', read)
            self.assertEqual(sorted(read), ['duplicate.epub', 'orphan.epub'])
            self.assertEqual(report['physical_duplicate'], 1)
            self.assertEqual(report['original_without_record'], 1)
            self.assertEqual(journal.summary()['states']['existing'], 1)

    def test_partial_listing_never_becomes_missing_record_proof(self):
        destination = self.base / 'Drive'
        destination.mkdir()
        write_state(destination)
        with self.open(destination) as journal:
            with patch('bulk_importer.os.scandir', side_effect=PermissionError('offline')):
                with self.assertRaises(PermissionError):
                    journal.refresh_destination()
            self.assertFalse(journal.setting('inventory_complete'))
            with self.assertRaises(ValueError):
                journal.audit()

    def test_real_originals_and_handoff_without_ia(self):
        original = illustrated(self.source / 'book.epub')
        with self.analysed() as journal:
            result = journal.rehearse(self.base / 'rehearsal')
            self.assertEqual(result['states']['remote_pending'], 1)
            self.assertEqual(result['remote_confirmed'], 0)
            row = journal.db.execute('SELECT * FROM files').fetchone()
            self.assertEqual(Path(row['target']).read_bytes(), original.read_bytes())
            package = self.base / 'rehearsal' / '_Sincronizacion' / row['package']
            self.assertIn(sha(package.read_bytes()), package.name)
            with zipfile.ZipFile(package) as archive:
                snap = json.loads(archive.read('biblioteca.json'))
                self.assertNotIn('pcCatalogOwner', snap['manifest'])
                self.assertEqual(snap['annotations'], [])
                self.assertEqual(snap['readingPositions'], [])
                self.assertEqual(snap['books'][0]['content_hash'], sha(original.read_bytes()))
                self.assertEqual(sha(archive.read('covers/' + row['hash'] + '.jpg')), row['cover_hash'])
            with patch('bulk_importer.publish_new', side_effect=AssertionError('retransferred')):
                journal.rehearse(self.base / 'rehearsal')
            self.assertEqual(len(list((self.base / 'rehearsal').glob('*.epub'))), 1)

    def test_refuse_rehearsal_in_existing_library(self):
        illustrated(self.source / 'a.epub')
        root = self.base / 'Drive'
        root.mkdir()
        write_state(root)
        with self.analysed() as journal:
            with self.assertRaises(ValueError):
                journal.rehearse(root)
        self.assertEqual(len(list(root.glob('*.epub'))), 0)

    def test_killed_process_resumes_each_boundary_without_duplicate(self):
        for phase in ('reserved', 'copied', 'verified', 'handoff_reserved', 'handoff_published'):
            with self.subTest(phase=phase), tempfile.TemporaryDirectory() as temp:
                base = Path(temp)
                source = illustrated(base / 'source' / 'book.epub')
                db, dest = base / 'work.sqlite', base / 'target'
                with Journal(db) as journal:
                    journal.bind([source])
                    journal.discover()
                    journal.analyse()
                script = '''import os,sys
from bulk_importer import Journal
with Journal(sys.argv[1]) as j:
 with j.exclusive():
  j.rehearse(sys.argv[2],fault=lambda stage,i: os._exit(73) if stage==sys.argv[3] else None)
'''
                command = ([sys.executable, '--crash-worker'] if getattr(sys, 'frozen', False)
                           else [sys.executable, '-c', script])
                result = subprocess.run(command + [str(db), str(dest), phase], cwd=Path(__file__).parent)
                self.assertEqual(result.returncode, 73)
                with Journal(db) as journal:
                    journal.rehearse(dest)
                    self.assertEqual(journal.summary()['states']['remote_pending'], 1)
                self.assertEqual(len(list(dest.glob('*.epub'))), 1)
                self.assertEqual(len(list((dest / '_Sincronizacion').glob('*.zip'))), 1)
                self.assertEqual(next(dest.glob('*.epub')).read_bytes(), source.read_bytes())

    def test_disk_full_and_collision_preserve_bytes(self):
        source = illustrated(self.source / 'book.epub')
        with self.analysed() as journal:
            with patch('bulk_importer.shutil.disk_usage', return_value=shutil._ntuple_diskusage(1,1,0)):
                result = journal.rehearse(self.base / 'target')
            self.assertEqual(result['states']['retryable_error'], 1)
            row = journal.db.execute('SELECT * FROM files').fetchone()
            Path(row['target']).write_bytes(b'other writer')
            journal.rehearse(self.base / 'target')
            self.assertEqual(journal.summary()['states']['intervention'], 1)
            self.assertEqual(Path(row['target']).read_bytes(), b'other writer')
            self.assertEqual(source.read_bytes()[:2], b'PK')

    def test_csv_formula_injection(self):
        epub(self.source / 'book.epub', '=HYPERLINK("bad")', 'Author', 'body')
        with self.analysed() as journal:
            path = self.base / 'report.csv'
            journal.export_csv(path)
            with path.open(encoding='utf-8-sig', newline='') as stream:
                rows = list(csv.DictReader(stream, delimiter=';'))
            self.assertEqual(len(rows), 1)
            self.assertTrue(rows[0]['titulo'].startswith("'="))

    def test_exclusive_process_lock(self):
        with self.open() as first, self.open() as second:
            with first.exclusive():
                with self.assertRaises(RuntimeError):
                    with second.exclusive():
                        pass
            with second.exclusive():
                pass
        with Journal(self.journal) as journal:
            with self.assertRaises(ValueError):
                journal.bind([self.base])

    def test_foreign_database_is_rejected_without_writing(self):
        foreign = self.base / 'other.sqlite'
        with closing(sqlite3.connect(foreign)) as db:
            with db:
                db.execute('CREATE TABLE private_data(value TEXT)')
                db.execute("INSERT INTO private_data VALUES('preserve')")
        before = foreign.read_bytes()
        with self.assertRaises(ValueError):
            Journal(foreign)
        self.assertEqual(foreign.read_bytes(), before)

    def test_report_cannot_overwrite_source_or_journal(self):
        path = illustrated(self.source / 'book.epub')
        before = path.read_bytes()
        with self.analysed() as journal:
            for output in (path, self.journal, self.source / 'report.csv'):
                with self.assertRaises(ValueError):
                    journal.export_csv(output)
        self.assertEqual(path.read_bytes(), before)


if __name__ == '__main__':
    unittest.main()
