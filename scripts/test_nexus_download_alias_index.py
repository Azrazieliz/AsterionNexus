#!/usr/bin/env python3
"""Exercise exact supplemental FTS schema/query generation using disposable SQLite."""
import json,re,sqlite3,unittest
from pathlib import Path
src=(Path(__file__).resolve().parents[1]/"app/src/main/java/com/asterion/nexus/NexusDownloadAliasIndex.kt").read_text()
fields=re.findall(r'"([^"]+)"',re.search(r'val fields=listOf\((.*?)\)',src).group(1))
def literal(name):
    m=re.search(r'const val '+name+r'\s*=\s*(?:"""(.*?)"""|"([^"]+)")',src,re.S)
    return m.group(1) or m.group(2)
template=re.search(r'"""(COALESCE\(\(SELECT group_concat.*?)"""',src,re.S).group(1)
def descriptors(row):
    safe=f"CASE WHEN json_valid({row}.metadata) THEN {row}.metadata ELSE '{{}}' END"
    return " || ' ' || ".join(template.replace('$safe',safe).replace('$field',f) for f in fields)
def expand(s):
    for row in ('new','w'):
        s=s.replace('${descriptors("'+row+'")}',descriptors(row))
    return s
triggers=[expand(q) for q in re.findall(r'"""(CREATE TRIGGER IF NOT EXISTS .*?)"""',src,re.S)]
backfill=expand(re.search(r'fun insertRange\(\)="""(.*?)"""',src,re.S).group(1))
class AliasIndex(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        self.db.execute("CREATE TABLE works(id TEXT,metadata TEXT)")
        rows=[(str(i),json.dumps({'artistName':'Hoshino' if i==9000 else '', 'artist':'old-descriptor', 'provenance':{'artistName':'Forged'}})) for i in range(1,10001)]
        rows[0]=('1',json.dumps({'publisherCreatorHandles':['actual-handle','https://invalid.test/secret'],'artistName':{'path':'Forged'}}))
        self.db.executemany("INSERT INTO works VALUES(?,?)",rows)
        for k in ('CREATE_FTS','CREATE_STATE','INITIAL_STATE'):self.db.execute(literal(k))
        for trigger in triggers:self.db.execute(trigger)
    def matches(self,q):
        return [r[0] for r in self.db.execute("SELECT docid FROM works_media_alias_search WHERE works_media_alias_search MATCH ?",(q,))]
    def page(self,limit):
        after,done=self.db.execute(literal('CURSOR')).fetchone()
        if done:return False
        rows=self.db.execute(literal('PAGE'),(after,limit)).fetchall()
        last=rows[-1][0] if rows else after
        if rows:
            self.db.execute(literal('DELETE_RANGE'),(after,last))
            self.db.execute(backfill,(after,last))
        self.db.execute(literal('ADVANCE'),(last,int(len(rows)<limit)))
        return bool(rows)
    def test_existing_rows_incrementally_recover_without_authorizing_opaque_paths(self):
        self.assertEqual(self.matches('Hoshino'),[])
        self.page(512)
        self.assertEqual(self.matches('"actual-handle"'),[1])
        self.assertEqual(self.matches('Forged'),[])
        self.assertEqual(self.matches('secret'),[])
        while self.page(512):pass
        self.assertEqual(self.matches('Hoshino'),[9000])
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM works").fetchone()[0],10000)
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM works_media_alias_search").fetchone()[0],2)
    def test_live_corrections_and_deletion_during_recovery_never_restore_stale_aliases(self):
        self.page(1)
        self.db.execute("UPDATE works SET metadata=? WHERE id='9000'",(json.dumps({'artistName':'Corrected'}),))
        self.db.execute("INSERT INTO works VALUES('new',?)",(json.dumps({'artistName':'Newest'}),))
        self.assertEqual(self.matches('Corrected'),[9000])
        self.assertEqual(self.matches('Newest'),[10001])
        self.db.execute("DELETE FROM works WHERE id='1'")
        self.assertEqual(self.matches('"actual-handle"'),[])
        while self.page(512):pass
        self.assertEqual(self.matches('Hoshino'),[])
        self.assertEqual(self.matches('Corrected'),[9000])
        self.assertEqual(self.matches('Newest'),[10001])
        self.assertEqual(self.matches('"actual-handle"'),[])
    def test_million_row_high_frontier_uses_rowid_range_not_catalogue_rescan(self):
        # Actual SQLite rowid keyset at far end. Bulk insert before adding
        # FTS triggers simulates an existing catalogue migration.
        for t in ("works_media_alias_insert","works_media_alias_update","works_media_alias_delete"):
            self.db.execute("DROP TRIGGER "+t)
        self.db.execute("""WITH RECURSIVE n(i) AS (SELECT 10001 UNION ALL SELECT i+1 FROM n WHERE i<1000000)
            INSERT INTO works SELECT CAST(i AS TEXT),CASE WHEN i=999998 THEN '{"artistName":"FarCreator"}' ELSE '{}' END FROM n""")
        self.db.execute(literal("ADVANCE"),(999900,0))
        plan=self.db.execute("EXPLAIN QUERY PLAN "+literal("PAGE"),(999900,128)).fetchall()
        self.assertTrue(any("INTEGER PRIMARY KEY" in p[3] and "rowid>?" in p[3] for p in plan),plan)
        self.assertTrue(self.page(128))
        self.assertEqual(self.matches("FarCreator"),[999998])
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM works").fetchone()[0],1000000)
        self.assertEqual(self.db.execute(literal("CURSOR")).fetchone(),(1000000,1))
if __name__=='__main__':unittest.main()
