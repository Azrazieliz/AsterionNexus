#!/usr/bin/env python3
"""Exercise real source-review provenance SQL and exact owner batch on temporary SQLite."""
import re,sqlite3,unittest
from pathlib import Path
root=Path(__file__).resolve().parents[1]
src=(root/'app/src/main/java/com/asterion/nexus/NexusDownloadReviewRows.kt').read_text()
personal=(root/'app/src/main/java/com/asterion/nexus/NexusPersonalUnderstanding.kt').read_text()
def literal(name):return re.search(r'const val '+name+r'="""(.*?)"""',src,re.S).group(1)
class ReviewRows(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        self.db.executescript('''CREATE TABLE objects(id INTEGER PRIMARY KEY,account TEXT,sha TEXT,verified_at INT,valid INT);
        CREATE TABLE bindings(object_id INT,work_id TEXT,verified_at INT);
        CREATE INDEX bindings_object ON bindings(object_id,work_id);
        CREATE TABLE events(work TEXT,id TEXT,kind TEXT,active INT,score INT,stamp INT);
        CREATE INDEX active_owner_ratings ON events(work,score,stamp) WHERE kind='rating' AND active=1 AND score IS NOT NULL;''')
        self.db.execute(literal('INDEX'))
    def test_exact_good_historical_and_active_rosters_without_duplicates(self):
        self.db.executemany("INSERT INTO objects VALUES(?,?,?,?,?)",[(1,"owner","a",1,0),(2,"owner","b",1,1),(3,"owner","b",1,0),(4,"owner","c",1,1),(5,"owner","d",0,1),(6,"other","e",1,1)])
        self.db.executemany("INSERT INTO bindings VALUES(?,?,?)",[(1,"a",1),(2,"b",1),(2,"b2",1),(3,"b3",1),(4,"c",0),(5,"d",1),(6,"e",1)])
        self.assertEqual(self.db.execute(literal('PAGE'),("owner","",10)).fetchall(),[("a",0),("b",1)])
        self.assertEqual(self.db.execute(literal('PAGE'),("owner","a",1)).fetchall(),[("b",1)])
        self.assertEqual(self.db.execute(literal('PAGE'),("other","",10)).fetchall(),[("e",1)])
        plan=self.db.execute("EXPLAIN QUERY PLAN "+literal('PAGE'),("owner","",10)).fetchall()
        self.assertTrue(any("objects_source_review" in p[3] for p in plan),plan)
    def test_owner_batch_excludes_inactive_predictions_and_unbound_ratings(self):
        raw=re.search(r'"""(SELECT work,id,score,stamp FROM events WHERE kind=\'rating\' AND active=1\s+AND score IS NOT NULL AND work IN \(\$placeholders\).*?)"""',personal,re.S).group(1)
        query=raw.replace('$placeholders','?,?')
        a='sha:'+'a'*64;b='sha:'+'b'*64;c='sha:'+'c'*64
        self.db.executemany("INSERT INTO events VALUES(?,?,?,?,?,?)",[(a,"withdrawn","rating",0,100,1),(a,"current","rating",1,-50,2),(b,"suggested","prediction",1,100,3),(c,"elsewhere","rating",1,0,4)])
        self.assertEqual(self.db.execute(query,(a,b)).fetchall(),[(a,"current",-50,2)])
if __name__=='__main__':unittest.main()
