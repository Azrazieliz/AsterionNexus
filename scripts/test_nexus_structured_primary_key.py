#!/usr/bin/env python3
"""Exercise actual SQLite WITHOUT ROWID ordering, typed keys and exact large-cell slices.
Android's typed Cursor adapter is qualified separately by integrated source compilation.
"""
import hashlib,pathlib,sqlite3,tempfile,unittest
SRC=(pathlib.Path(__file__).resolve().parents[1]/'app/src/main/java/com/asterion/nexus/NexusStructuredDatabase.java').read_text()
def quote(n): return '"'+n.replace('"','""')+'"'
def key_roster(db,t):
    pks={r[5]:r[1] for r in db.execute('PRAGMA table_xinfo('+quote(t)+')') if r[5]>0}
    index=next(r[1] for r in db.execute('PRAGMA index_list('+quote(t)+')') if r[3]=='pk')
    expressions={};directions={}
    for pos,cid,name,desc,coll,key in db.execute('PRAGMA index_xinfo('+quote(index)+')'):
        if key:
            assert pks[pos+1]==name
            exp=quote(name)+' COLLATE '+quote(coll);expressions[pos+1]=exp;directions[pos+1]=exp+(' DESC' if desc else ' ASC')
    return ','.join(directions[k] for k in sorted(directions)), ' AND '.join(expressions[k]+'=?' for k in sorted(expressions))
class PrimaryKey(unittest.TestCase):
    def test_exact_typed_composite_key_and_large_value_preservation(self):
        with tempfile.TemporaryDirectory() as d:
            path=pathlib.Path(d)/'data.sqlite';db=sqlite3.connect(path)
            db.execute('CREATE TABLE "study"(label TEXT COLLATE NOCASE,slot BLOB,body BLOB,PRIMARY KEY(label COLLATE BINARY DESC,slot ASC)) WITHOUT ROWID')
            a=b'abc\0'*650001;b=b'xyz\0'*700000
            db.executemany('INSERT INTO study VALUES(?,?,?)',[('a',b'\0\xff',a),('A',b'\0\xff',b),('a',b'\0\x01',b)])
            db.commit();db.close();db=sqlite3.connect(path.as_uri()+'?mode=ro',uri=True)
            order,where=key_roster(db,'study');self.assertEqual(order,'"label" COLLATE "BINARY" DESC,"slot" COLLATE "BINARY" ASC')
            rows=db.execute('SELECT label,slot,length(body) FROM study ORDER BY '+order).fetchall();self.assertEqual(rows,[('a',b'\0\x01',len(b)),('a',b'\0\xff',len(a)),('A',b'\0\xff',len(b))])
            for i,(label,slot,n) in enumerate(rows):
                digest=hashlib.sha256();ordinal=hashlib.sha256()
                for start in range(0,n,32768):
                    amount=min(32768,n-start)
                    x=db.execute('SELECT substr(CAST(body AS BLOB),?,?) FROM study WHERE '+where,(start+1,amount,label,slot)).fetchall()
                    self.assertEqual(len(x),1);digest.update(x[0][0]);ordinal.update(db.execute('SELECT substr(CAST(body AS BLOB),?,?) FROM study ORDER BY '+order+' LIMIT 1 OFFSET ?',(start+1,amount,i)).fetchone()[0])
                expected=a if i==1 else b;self.assertEqual(digest.digest(),hashlib.sha256(expected).digest());self.assertEqual(ordinal.digest(),digest.digest())
            db.close()
    def test_result_column_envelope_is_not_a_wide_table_ceiling(self):
        db=sqlite3.connect(':memory:');names=['c'+str(i) for i in range(900)];columns=','.join(quote(n)+' BLOB' for n in names)
        db.execute('CREATE TABLE wide(k BLOB PRIMARY KEY,'+columns+') WITHOUT ROWID');raw=b'large\x00'*1000000
        db.execute('INSERT INTO wide(k,c0,c512,c899) VALUES(?,?,?,?)',(b'\x00\xff',1,raw,b''));db.commit()
        for start in range(0,len(names),256):
            group=names[start:start+256];expressions=[]
            for n in group:
                c=quote(n);expressions += ['typeof('+c+')','length(CAST('+c+' AS BLOB))','CASE WHEN typeof('+c+") IN ('integer','real','null') THEN "+c+' WHEN length(CAST('+c+' AS BLOB))<=2048 THEN CAST('+c+' AS BLOB) ELSE NULL END']
            cells=db.execute('SELECT '+','.join(expressions)+' FROM wide WHERE k=?',(b'\x00\xff',)).fetchone();self.assertEqual(len(cells),len(group)*3)
            if start==512:self.assertEqual(cells[:3],('blob',len(raw),None))
            if start==768:self.assertEqual(cells[-3:],('blob',0,b''))
        self.assertEqual(hashlib.sha256(b''.join(db.execute('SELECT substr(c512,?,?) FROM wide WHERE k=?',(i+1,32768,b'\x00\xff')).fetchone()[0] for i in range(0,len(raw),32768))).digest(),hashlib.sha256(raw).digest())
        db.close()
    def test_schema_only_virtual_generated_values_not_executed(self):
        db=sqlite3.connect(':memory:');db.execute('CREATE TABLE generated(raw INT, virtual INT AS (raw*2) VIRTUAL, stored INT AS (raw*3) STORED)');db.execute('INSERT INTO generated(raw) VALUES(7)')
        cols=db.execute('PRAGMA table_xinfo(generated)').fetchall();stored=[r[1] for r in cols if r[6] in (0,3)];virtual=[r[1] for r in cols if r[6] not in (0,3)]
        self.assertEqual(stored,['raw','stored']);self.assertEqual(virtual,['virtual']);self.assertEqual(db.execute('SELECT '+','.join(quote(n) for n in stored)+' FROM generated').fetchone(),(7,21))
        schema=db.execute("SELECT sql FROM sqlite_master WHERE name='generated'").fetchone()[0];self.assertIn('raw*2',schema);self.assertIn('if(type==0||type==3)stored.add(column);else virtual.add(column)',SRC);db.close()
    def test_source_has_read_only_typed_binds_and_ordinal_fallback(self):
        for field in ('query.bindBlob(index,bytes)','query.bindLong(index,n)','query.bindDouble(index,n)','query.bindString(index,literal)','PRAGMA index_xinfo',' LIMIT 1 OFFSET ?','inspectWithoutRowid(db,table,root,encoding,out,stop,columns)'):
            self.assertIn(field,SRC)
        self.assertIn('SQLiteDatabase.OPEN_READONLY',SRC)
if __name__=='__main__':unittest.main()
