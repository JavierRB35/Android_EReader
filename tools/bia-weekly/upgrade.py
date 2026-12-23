"""Build a new agent ZIP from bia5 or bia6, leaving the input untouched."""
import sys, zipfile

MODULE = r'''
import hashlib, json, re, unicodedata, zipfile

from html.parser import HTMLParser
from datetime import datetime, timezone

class SeenDocument(Exception):
    pass

def norm(s):
    return ' '.join(re.findall(r'\w+', ''.join(c for c in unicodedata.normalize('NFKD', str(s or '').casefold()) if not unicodedata.combining(c)).replace('_',' ')))

class Text(HTMLParser):
    def __init__(self):
        super().__init__()
        self.parts = []
    def handle_data(self, data):
        self.parts.append(data)

def fingerprint(path):
    try:
        with zipfile.ZipFile(path) as z:
            files = sorted((i for i in z.infolist() if i.filename.lower().endswith(('.html','.htm','.xhtml'))), key=lambda i:i.filename)
            if len(files)>1000 or sum(i.file_size for i in files)>12000000:
                return None
            h = hashlib.sha256()
            count = 0
            for i in files:
                parser = Text()
                parser.feed(z.read(i).decode('utf-8-sig'))
                parser.close()
                text = ' '.join(' '.join(parser.parts).split())
                count += len(text)
                h.update(text.encode()+b'\0')
            return h.hexdigest() if count>=500 else None
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile, AssertionError):
        return None

class Index:
    def __init__(self):
        self.keys = {}
        self.review = set()

    def add(self, book):
        digest = book['h']
        title, author = norm(book.get('t')), norm(book.get('a'))
        keys = ['title:'+title+'|'+author] if title and author else []
        isbn = re.sub(r'[\s-]', '', str(book.get('isbn') or '')).upper()
        if re.fullmatch(r'\d{9}[\dX]|97[89]\d{10}',isbn):
            keys.append('isbn:'+isbn)
        for key in keys:
            other = self.keys.setdefault(key,digest)
            if other != digest:
                self.review.add((key.split(':')[0],other,digest))
        return digest

def lookup(state, key, known):
    digest = state.get('doc:'+key)
    return digest if digest in known else None

def record(state, ref, doc, book, reason, text, index):
    digest = book['h']
    index.add(book)
    if book.get('isbn'):
        state.set('isbn:'+digest,book['isbn'])
    if doc:
        state.set('doc:'+doc,digest)
    if text:
        other = state.get('text:'+text)
        if other and other != digest:
            index.review.add(('text',other,digest))
        else:
            state.set('text:'+text,digest)
    state.set('history:'+ref,json.dumps(dict(date=datetime.now(timezone.utc).isoformat(),
        title=book.get('t'),author=book.get('a'),digest=digest,reason=reason)))
'''

def patch(files):
    def edit(file, old, new):
        key='bia_agent/'+file+'.py'
        s=files[key].decode()
        if s.count(old)!=1:
            raise ValueError((key,old))
        files[key]=s.replace(old,new).encode()
    files['bia_agent/dedupe.py']=MODULE.encode()
    edit('publisher','        known = set()', '''        from .dedupe import Index
        self.index = Index()
        known = set()''')
    for arg in ("by_name[pack['name']], m[1]",'file, digest'):
        old="known.update(b['h'] for b in self._read_pack("+arg+")['books'])"
        edit('publisher',old,old.replace("b['h']", "self.index.add(b)"))
    edit('telegram',"        directory = self.directory / 'downloads'", """        doc_id = getattr(message.document, 'id', None)
        self.doc_key = f'{doc_id}:{file.size}' if doc_id else None
        if self.doc_key and getattr(self,'lookup_document',None):
            digest = self.lookup_document(self.doc_key)
            if digest:
                from .dedupe import SeenDocument
                raise SeenDocument(digest)
        directory = self.directory / 'downloads'""")
    edit('cli','    retry = []',"""    from .dedupe import Index, SeenDocument, lookup, record, fingerprint
    index = getattr(publisher,'index',None) or Index()
    for digest,isbn in state.db.execute("SELECT substr(k,6),v FROM meta WHERE k LIKE 'isbn:%'"):
        if digest in known:
            index.add({'h':digest,'isbn':isbn})
    telegram.lookup_document = lambda key: lookup(state,key,known)
    index.review.update(map(tuple,json.loads(state.get('review_pairs') or '[]')))
    retry = []""")
    edit('cli','                path, name = await telegram.download(ref)',"""                path, name = await telegram.download(ref)
            except SeenDocument as seen:
                digest = seen.args[0]
                confirmed.append((ref,digest))
                report['duplicates'] += 1
                report['avoided'] = report.get('avoided',0)+1
                record(state,ref,telegram.doc_key,{'h':digest},'telegram',None,index)
                continue""")
    edit('cli',"                if entry['h'] in known:", """                reason = 'sha256' if entry['h'] in known else 'added'
                if entry['h'] in known:""")
    edit('cli',"                confirmed.append((ref, entry['h']))","""                record(state,ref,getattr(telegram,'doc_key',None),entry,reason,fingerprint(path),index)
                confirmed.append((ref, entry['h']))""")
    edit('cli','    for start in range(0, len(pending), 10):',"""    def audit():
        state.set('review_pairs',json.dumps(sorted(index.review)))
        report['review_pairs'] = len(index.review)
    audit()
    for start in range(0, len(pending), 10):""")
    edit('cli',"        report['pending'] = len(remaining)","        audit()\n        report['pending'] = len(remaining)")
    edit('protocol','    return entry, data',"""    for identifier in values('identifier'):
        candidate = re.sub(r'[\\s-]', '', identifier.lower().removeprefix('urn:isbn:'))
        if re.fullmatch(r'\\d{9}[\\dx]|97[89]\\d{10}', candidate):
            entry['isbn'] = candidate.upper()
            break
    return entry, data""")
    edit('cli',"                reason = 'sha256'", "                isbn = entry.pop('isbn',None)\n                reason = 'sha256'")
    edit('cli',",entry,reason,fingerprint(path)",",dict(entry,isbn=isbn),reason,fingerprint(path)")
    if b"async def pilot(" in files["bia_agent/cli.py"]:
        edit("cli","            state.set('pilot_started', ref)", "            entry.pop('isbn',None)\n            state.set('pilot_started', ref)")
    return files

if __name__=='__main__':
    with zipfile.ZipFile(sys.argv[1]) as z:
        files=patch({n:z.read(n) for n in z.namelist()})
    for n,b in files.items():
        if n.endswith('.py'):
            compile(b,n,'exec')
    with zipfile.ZipFile(sys.argv[2],'x',zipfile.ZIP_DEFLATED) as z:
        for n,b in files.items():
            z.writestr(n,b)

