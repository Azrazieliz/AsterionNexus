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
    def test_source_has_read_only_typed_binds_and_ordinal_fallback(self):
        for field in ('query.bindBlob(index,bytes)','query.bindLong(index,n)','query.bindDouble(index,n)','query.bindString(index,literal)','PRAGMA index_xinfo',' LIMIT 1 OFFSET ?','inspectWithoutRowid(db,table,root,encoding,out,stop)'):
            self.assertIn(field,SRC)
        self.assertIn('SQLiteDatabase.OPEN_READONLY',SRC)
if __name__=='__main__':unittest.main()
