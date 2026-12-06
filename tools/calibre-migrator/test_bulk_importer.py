import csv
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
