#!/usr/bin/env python3
"""Disposable SQLite proof of the actual Laboratory dirty snapshot fence."""
import pathlib, re, sqlite3, tempfile, unittest
SOURCE=(pathlib.Path(__file__).resolve().parents[1]/'app/src/main/java/com/asterion/nexus/NexusPreferenceTiers.kt').read_text()
REL=SOURCE.split('fun relationship(context:Context,terms:List<Term>)',1)[1]
DIRTY=re.search(r'rawQuery\("(SELECT 1 FROM tier_dirty LIMIT 1)"',REL).group(1)
INTERSECT=re.search(r'rawQuery\("""(SELECT COALESCE\(sum\(score\),0\),count\(\*\),count\(\*\).*?HAVING count\(\*\)=CAST\(\? AS INTEGER\)\))"""',SOURCE,re.S).group(1)
class Snapshot(unittest.TestCase):
    def test_exact_fence_and_intersection_after_feedback_commits(self):
        with tempfile.TemporaryDirectory() as d:
            path=pathlib.Path(d)/'study.sqlite'
            db=sqlite3.connect(path);writer=sqlite3.connect(path);db.execute('PRAGMA journal_mode=WAL')
            db.executescript('''CREATE TABLE tier_dirty(source TEXT PRIMARY KEY);CREATE TABLE tier_votes(evidence TEXT,category TEXT,term TEXT,score INT,kind TEXT,PRIMARY KEY(category,term,evidence));CREATE TEMP TABLE tier_selection(category TEXT,term TEXT,PRIMARY KEY(category,term));INSERT INTO tier_selection VALUES('tags','a'),('tags','b');INSERT INTO tier_votes VALUES('x','tags','a',100,'file'),('x','tags','b',100,'file'),('y','tags','a',-50,'file'),('z','tags','a',0,'file'),('z','tags','b',0,'file'),('w','tags','a',-100,'direct');''')
            db.commit();self.assertEqual(db.execute(INTERSECT,(2,)).fetchone(),(100,2,2))
            # A correction races between refresh and final coherent read.
            writer.execute("INSERT INTO tier_dirty VALUES('work:x')");writer.commit()
            db.execute('BEGIN IMMEDIATE');self.assertIsNotNone(db.execute(DIRTY).fetchone());db.commit()
            # Dirty processing occurs outside the final query transaction,
            # so another writer can commit instead of being starved.
            writer.execute("UPDATE tier_votes SET score=-50 WHERE evidence='x'");writer.execute("DELETE FROM tier_dirty WHERE source='work:x'");writer.commit()
            db.execute('BEGIN IMMEDIATE');self.assertIsNone(db.execute(DIRTY).fetchone());self.assertEqual(db.execute(INTERSECT,(2,)).fetchone(),(-50,2,2));db.commit()
            writer.close();db.close()
    def test_final_query_does_not_drain_global_work_queue_under_lock(self):
        self.assertIn('refresh(context)',REL)
        self.assertIn('if(pending)null else',REL)
        self.assertNotIn('while(refreshBatch(db))',REL)
if __name__=='__main__':unittest.main()
