import asyncio, json, sqlite3, tempfile, zipfile
from pathlib import Path
from types import SimpleNamespace
from upgrade import MODULE, patch
import types, sys

def test(source):
    with zipfile.ZipFile(source) as archive:
        files=patch({n:archive.read(n) for n in archive.namelist()})
    for n,b in files.items():
        if n.endswith('.py'):
            compile(b,n,'exec')
    mod=types.ModuleType('bia_agent.dedupe')
    sys.modules[mod.__name__]=mod
    exec(MODULE,mod.__dict__)
    cli=files['bia_agent/cli.py'].decode()
    env=dict(__package__='bia_agent',json=json)
    exec(cli[cli.index('async def import_queue'):cli.index('def main():')],env)
    with tempfile.TemporaryDirectory() as tmp:
        db=sqlite3.connect(':memory:')
        db.execute('create table meta(k text primary key,v text)')
        state=SimpleNamespace(db=db,set=lambda k,v:db.execute('replace into meta values (?,?)',(k,v)),
            get=lambda k:dict(db.execute('select * from meta')).get(k),entries=lambda:[],confirm=lambda *a:None)
        downloads=[]
        saved=[]
        async def download(ref):
            tg.doc_key='one' if ref in ['a','b'] else ref
            hit=tg.lookup_document(tg.doc_key)
            if hit:
                raise mod.SeenDocument(hit)
            downloads.append(ref)
            path=Path(tmp)/ref
            with zipfile.ZipFile(path,'w') as z:
                z.writestr('story.xhtml','<p>Text </p>'*200)
            return path,ref
        tg=SimpleNamespace(download=download)
        env['epub_entry']=lambda path,name,maxsize:({'h':'a' if name=='c' else name,'t':'?rbol' if name=='a' else 'arbol','a':'Luz','isbn':'9781234567890'},b'')
        pub=SimpleNamespace(stage_original=lambda e,*args:saved.append(e['h']))
        known=set()
        report=dict(added=0,duplicates=0)
        def run(refs):
            asyncio.run(env['import_queue'](tg,pub,state,refs,known,dict(max_epub_bytes=50000),report,lambda:None))
        run(list('abcd'))
        assert downloads==list('acd') and saved==['a','d']
        assert report['avoided']==1 and report['duplicates']==2
        assert {r[0] for r in json.loads(state.get('review_pairs'))}=={'isbn','title','text'}
        assert mod.lookup(state,'one',set()) is None
        run(['b'])
        assert len(downloads)==3
        db.close()
        print('OK',source)
for source in sys.argv[1:]:
    test(source)

