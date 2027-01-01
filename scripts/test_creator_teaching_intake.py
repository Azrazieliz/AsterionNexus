#!/usr/bin/env python3
"""Exercise the durable production teaching-intake SQL against SQLite."""
import pathlib,re,sqlite3,unittest
ROOT=pathlib.Path(__file__).resolve().parents[1]
SOURCES=ROOT/'app/src/main/java/com/asterion/nexus'
if not SOURCES.exists(): SOURCES=pathlib.Path(__file__).resolve().parent
SOURCE=(SOURCES/'NexusCreatorAutoStudy.kt').read_text()
INDEX=(SOURCES/'NexusResultIndex.kt').read_text()
SCHEMA=SOURCE.split('private fun createIntake',1)[1].split('override fun onUpgrade',1)[0]
STAGE=re.search(r'db.execSQL\("""(INSERT OR IGNORE INTO teaching_pending.*?)"""',SOURCE,re.S)[1]
EVENT=re.search(r'writableDatabase.execSQL\("""(INSERT OR IGNORE INTO teaching_pending.*?)"""',SOURCE,re.S)[1]
READY=re.search(r'writableDatabase.execSQL\("(UPDATE teaching_pending SET nextAt=0.*?)"',SOURCE)[1]
FRONTIER=re.search(r'db.execSQL\("(UPDATE teaching_frontier.*?)"',SOURCE)[1]
NEXT=re.search(r'rawQuery\("(SELECT ordinal,namespace,sha,profile FROM teaching_pending.*?)"',SOURCE)[1]
PAGE=re.search(r'rawQuery\("""(SELECT ordinal,owner,sha,profile FROM result_locators.*?)"""',INDEX,re.S)[1]
class CreatorTeachingIntake(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        self.db.executescript('''CREATE TABLE evidence(sha TEXT PRIMARY KEY); CREATE TABLE result_locators(ordinal INTEGER PRIMARY KEY,owner TEXT,sha TEXT,profile TEXT,locator TEXT);
        INSERT INTO result_locators VALUES(1,'old','a','K01','k:1'),(2,'audio','x','E05','m:2'),(3,'roster','y','K07','k:3'),(4,'new','b','K05','k:4');''')
        for sql in re.findall(r'db.execSQL\("(.*?)"\)',SCHEMA):self.db.execute(sql)
    def tearDown(self):self.db.close()
    def discover(self,limit=32,eligible=('a','b')):
        after=self.db.execute('SELECT ordinal FROM teaching_frontier').fetchone()[0]
        rows=self.db.execute(PAGE,(after,limit)).fetchall()
        for ordinal,owner,sha,profile in rows:
            if sha in eligible:self.db.execute(STAGE,(sha,owner,profile,ordinal,sha))
        if rows:self.db.execute(FRONTIER,(rows[-1][0],))
        return rows
    def test_existing_receipts_paged_without_other_profiles(self):
        self.assertEqual(self.discover(1),[(1,'old','a','K01')]); self.assertEqual(self.discover(1),[(4,'new','b','K05')]); self.assertEqual(self.discover(),[])
        self.assertEqual(self.db.execute(NEXT,(0,)).fetchone(),(1,'old','a','K01'))
    def test_missing_construction_not_admitted(self):
        self.discover(eligible=('b',));self.assertEqual(self.db.execute(NEXT,(0,)).fetchone(),(4,'new','b','K05'))
    def test_already_verified_event_not_requeued(self):
        self.db.execute("INSERT INTO evidence VALUES('a')");self.discover();self.assertEqual(self.db.execute(NEXT,(0,)).fetchone(),(4,'new','b','K05'))
    def test_deferred_candidate_does_not_pin_next(self):
        self.discover();self.db.execute("UPDATE teaching_pending SET nextAt=100 WHERE sha='a'");self.assertEqual(self.db.execute(NEXT,(0,)).fetchone(),(4,'new','b','K05'));self.assertEqual(self.db.execute(NEXT,(100,)).fetchone(),(1,'old','a','K01'))
    def test_new_publication_after_completed_frontier(self):
        self.discover();self.db.execute("INSERT INTO result_locators VALUES(5,'later','c','K06','k:5')");self.assertEqual(self.discover(eligible=('c',)),[(5,'later','c','K06')]); self.assertEqual(self.db.execute('SELECT sha FROM teaching_pending ORDER BY ordinal').fetchall(),[('a',),('b',),('c',)])
    def test_exact_construction_event_survives_frontier_race(self):
        # The publication index advanced before the construction proof was
        # committed, then the feedback worker died before enrollment.
        self.discover(eligible=())
        self.assertEqual(self.db.execute(NEXT,(0,)).fetchone(),None)
        self.db.execute(EVENT,('a','old','K01','a'))
        self.db.execute(EVENT,('a','old','K01','a'))
        self.assertEqual(self.db.execute(NEXT,(0,)).fetchone(),(0,'old','a','K01'))
        self.assertEqual(self.db.execute('SELECT count(*) FROM teaching_pending').fetchone()[0],1)
        self.db.execute("UPDATE teaching_pending SET nextAt=100 WHERE sha='a'")
        self.assertEqual(self.db.execute(NEXT,(0,)).fetchone(),None)
        self.db.execute(READY,('a',))
        self.assertEqual(self.db.execute(NEXT,(0,)).fetchone(),(0,'old','a','K01'))
        self.assertEqual(self.db.execute('SELECT ordinal FROM teaching_frontier').fetchone()[0],4)
    def test_event_cannot_reoffer_consumed_source(self):
        self.db.execute("INSERT INTO evidence VALUES('a')")
        self.db.execute(EVENT,('a','old','K01','a'))
        self.assertIsNone(self.db.execute(NEXT,(0,)).fetchone())
if __name__=='__main__':unittest.main()
