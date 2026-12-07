"""Exact byte count of a minimal valid v2 state, without allocating its full JSON.

Uses the actual producer's book shape and distinct hashes from a real work journal.
Omitted optional metadata makes this a lower bound for the full shared catalogue.
"""
import argparse
import json
from pathlib import Path
import sqlite3
from bulk_importer import encoded
from migrator import BookMeta, Record, build_snapshot


def measure(journal, levels):
    db = sqlite3.connect(f'file:{Path(journal).resolve()}?mode=ro', uri=True)
    db.row_factory = sqlite3.Row
    snapshot_prefix = '{"manifest":{"app":"biblioteca-ia","formatVersion":2},"books":['
    # snapshot is a JSON string nested inside the outer state object.
    escaped = lambda text: len(encoded(text).encode()) - 2
    book_bytes, receipt_bytes, count = 0, 0, 0
    results = []
    try:
        for row in db.execute('SELECT path,hash,size,metadata FROM files WHERE hash IS NOT NULL AND duplicate_of IS NULL ORDER BY id'):
            path = Path(row['path'])
            value = json.loads(row['metadata'])
            meta = BookMeta(value['title'], value['authors'], ())
            book = build_snapshot([(Record(path.parent, ((path, meta),)), path, row['hash'], row['size'])], {}, {})['books'][0]
            # Time zero is shorter than a real epoch, deliberately conservative.
            book['added_at'] = 0
            book_bytes += escaped(encoded(book)) + (1 if count else 0)
            receipt_bytes += len(encoded(dict(hash=row['hash'], name=path.name, bytes=row['size'])).encode()) + (1 if count else 0)
            count += 1
            if count in levels:
                outer = len(b'{"version":2,"snapshot":"') + escaped(snapshot_prefix) + book_bytes + escaped(']}')
                outer += len(b'","originals":[') + receipt_bytes + len(b']}')
                results.append(dict(books=count, minimum_state_bytes=outer,
                                    byte_limit=16*1024**2, receipt_limit=10000,
                                    exceeds_bytes=outer > 16*1024**2, exceeds_receipts=count > 10000))
            if count >= max(levels):
                break
    finally:
        db.close()
    return results


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('journal')
    parser.add_argument('--output', required=True)
    args = parser.parse_args()
    result = measure(args.journal, [100,1000,10000,50000,160000,200000])
    Path(args.output).write_text(json.dumps(result, indent=2), encoding='utf-8')
    print(json.dumps(result))
