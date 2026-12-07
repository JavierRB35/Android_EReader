"""Opt-in real EPUB stress test; strictly local generated data, never Google Drive."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import time
import resource

from bulk_importer import Journal
from pc_importer import digest_file
from migrator import MAX_BOOK
from test_bulk_importer import illustrated
from test_pc_importer import epub


def run(work, levels, transfer=False):
    work = Path(work).resolve()
    work.mkdir(parents=True, exist_ok=False)
    source = work / 'synthetic'
    source.mkdir()
    results = []
    last = 0
    for level in levels:
        start = time.monotonic()
        for index in range(last, level):
            path = source / f'{index // 1000:04}' / f'book-{index:06}.epub'
            if index % 5 == 0:
                epub(path, f'Historia {index}', f'Escritor {index % 97}', f'{index} ' * (1 + index % 100))
            else:
                illustrated(path, index, kind='JPEG' if index % 2 else 'PNG',
                            damaged=index % 101 == 0, version='2.0' if index % 3 == 0 else '3.0')
            if index and index % 10000 == 0:
                print(json.dumps({'generating': index, 'level': level}), flush=True)
        generated = time.monotonic() - start
        with Journal(work / 'journal.sqlite') as journal, journal.exclusive():
            journal.bind([source])
            start = time.monotonic()
            journal.discover()
            scan = time.monotonic() - start
            start = time.monotonic()
            journal.analyse(progress=lambda value: None)
            elapsed = time.monotonic() - start
            summary = journal.summary()
            distinct = journal.db.execute('SELECT COUNT(DISTINCT hash) FROM files').fetchone()[0]
            assert summary['total'] == level and distinct == level, summary
            assert summary['states']['analysed'] == level, summary
            assert sum(summary['states'].values()) == level
            result = dict(level=level, generated_seconds=generated, discovery_seconds=scan,
                          analysis_new_seconds=elapsed, new_files=level-last, distinct_hashes=distinct,
                          total_bytes=summary['bytes'], covers=summary['covers'],
                          max_rss_kib=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss,
                          journal_bytes=(work/'journal.sqlite').stat().st_size,
                          scope='Real small synthetic EPUB: validation, hash, metadata, thumbnails, persistent queue. No Drive/Android.')
            results.append(result)
            (work / 'results.json').write_text(json.dumps(results, indent=2), encoding='utf-8')
            print(json.dumps(result), flush=True)
        last = level
    if transfer:
        # Kill the actual worker after 100,000 independently verified originals, then restart it.
        script = '''import os,sys
from bulk_importer import Journal
count=0
def crash(stage,i):
 global count
 if stage=='verified':
  count+=1
  if count==100000: os._exit(73)
with Journal(sys.argv[1]) as j, j.exclusive():
 j.rehearse(sys.argv[2], batch_size=32, fault=crash if sys.argv[3]=='crash' else lambda s,i:None)
'''
        start = time.monotonic()
        command = [sys.executable, '-c', script, str(work/'journal.sqlite'), str(work/'rehearsal')]
        killed = subprocess.run(command + ['crash'], cwd=Path(__file__).parent)
        assert killed.returncode == (73 if last >= 100000 else 0), killed
        before_resume = time.monotonic() - start
        resumed = subprocess.run(command + ['resume'], cwd=Path(__file__).parent)
        assert resumed.returncode == 0, resumed
        with Journal(work/'journal.sqlite') as journal:
            summary = journal.summary()
            assert summary['states']['remote_pending'] == last, summary
            assert summary['remote_confirmed'] == 0
            # Compare every original to the journal hash: no sampling, no duplicate references.
            checked = 0
            for row in journal.db.execute('SELECT * FROM files'):
                expected = row['hash'], row['size']
                assert digest_file(Path(row['path']), MAX_BOOK) == expected
                assert digest_file(Path(row['target']), MAX_BOOK) == expected
                checked += 1
            assert len(list((work/'rehearsal').glob('*.epub'))) == last
            result = dict(local_transfer_files=checked, seconds=time.monotonic()-start,
                          killed_after_verified=100000 if last >= 100000 else None,
                          seconds_before_restart=before_resume,
                          remote_confirmed=0, scope='Local isolated copies only, all hashes compared; no Drive/Android.')
            results.append(result)
            (work/'results.json').write_text(json.dumps(results, indent=2), encoding='utf-8')
            print(json.dumps(result), flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--work', required=True)
    parser.add_argument('--levels', type=int, nargs='+', default=[100,1000,10000,50000,160000,200000])
    parser.add_argument('--transfer', action='store_true')
    args = parser.parse_args()
    if args.levels != sorted(set(args.levels)) or min(args.levels) < 1:
        parser.error('Levels must be positive, unique and ascending')
    run(args.work, args.levels, args.transfer)
