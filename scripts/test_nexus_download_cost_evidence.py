#!/usr/bin/env python3
"""Exercise the actual production cost queries on versioned disposable SQLite rows."""
import re, sqlite3, unittest
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
SQL_SOURCE=(ROOT/'app/src/main/java/com/asterion/nexus/NexusDownloadCostEvidence.kt').read_text()
SQL=dict(re.findall(r'const val (\w+)="""(.*?)"""',SQL_SOURCE,re.S))
class CostEvidence(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        self.db.executescript('''
        CREATE TABLE works(id TEXT,source_id TEXT,module TEXT,inventory INT,removed INT,changed INT);
        CREATE TABLE sources(id TEXT,module TEXT,enabled INT);
        CREATE TABLE members(work_id TEXT,id TEXT,version TEXT,bytes INT,sha TEXT,active INT,removed INT,destination TEXT,ordinal INT);
        CREATE TABLE bindings(work_id TEXT,member_id TEXT,version TEXT,object_id INT,verified_at INT);
        CREATE TABLE objects(id INT,account TEXT,bytes INT,sha TEXT,verified_at INT,valid INT);
        CREATE TABLE observed_originals(work_id TEXT,member_id TEXT,version TEXT,sha TEXT,bytes INT);
        INSERT INTO sources VALUES('s','Books',1),('t','Torrents',1);
        INSERT INTO works VALUES('w','s','Books',1,0,10),('partial','s','Books',1,0,20),('torrent','t','Torrents',1,0,30);
        INSERT INTO members VALUES
          ('w','a','new',450,'source-a',1,0,NULL,1),('w','b','new',550,'source-b',1,0,NULL,2),
          ('w','z','old',99999,'old',0,0,NULL,3),('partial','a','new',500,'source-a',1,0,NULL,1),
          ('partial','b','new',500,'source-b',1,0,NULL,2),('torrent','one','new',81,'t1',1,0,'Books',1),
          ('torrent','two','new',99,'t2',1,0,'Audio',2);
        INSERT INTO objects VALUES(1,'owner',80,'assembled',100,1),(2,'owner',80,'assembled',110,1),
          (3,'other',80,'assembled',100,1),(4,'owner',500,'source-a',100,1),(5,'owner',81,'t1',100,1);
        INSERT INTO bindings VALUES('w','a','new',1,100),('w','a','new',2,110),('w','b','new',1,100),
          ('w','z','old',1,100),('partial','a','new',4,100),('partial','b','old',4,100),
          ('partial','b','new',3,100),('torrent','one','new',5,100);
        INSERT INTO observed_originals VALUES('w','a','new','source-a',450),('w','b','new','source-b',550),
          ('w','z','old','old',99999),('partial','a','new','source-a',500),('torrent','one','new','t1',81);
        ''')
    def scalar(self,work,account='owner'):
        return self.db.execute(SQL['VERIFIED_WORK_BYTES'],(account,account,work)).fetchone()[0]
    def test_complete_source_roster_not_assembled_size_or_duplicate_bindings(self):
        self.assertEqual(self.scalar('w'),1000)
        self.assertIsNone(self.scalar('w','other'))
        self.assertIsNone(self.scalar('partial'))
        self.assertEqual([r[0] for r in self.db.execute(SQL['VERIFIED_WORKS'],('Books','owner'))],['w','partial'])
    def test_stale_removed_and_unknown_source_bytes_withheld(self):
        self.db.execute("DELETE FROM observed_originals WHERE work_id='w' AND member_id='b'")
        self.assertIsNone(self.scalar('w')) # published transformed package does not prove source bytes
        self.db.execute("INSERT INTO objects VALUES(6,'owner',550,'source-b',200,1)")
        self.db.execute("INSERT INTO bindings VALUES('w','b','new',6,200)")
        self.assertEqual(self.scalar('w'),1000) # proven exact untransformed fallback
        self.db.execute("UPDATE members SET removed=1 WHERE work_id='w' AND id='b'")
        self.assertIsNone(self.scalar('w'))
    def test_member_cost_and_provisional_destination_are_independent(self):
        measured=[r[3] for r in self.db.execute(SQL['VERIFIED_MEMBER_BYTES'],('Books','owner'))]
        self.assertEqual(sorted(measured),[81,450,500,550])
        declared=[r[0] for r in self.db.execute(SQL['DECLARED_MEMBER_BYTES'],('Audio',))]
        self.assertEqual(declared,[99])
    def test_unknown_and_overflow_not_false_zero(self):
        self.db.execute("UPDATE observed_originals SET bytes=9223372036854775807 WHERE work_id='w' AND member_id='a'")
        with self.assertRaises(sqlite3.OperationalError):self.scalar('w') # actual Kotlin call rejects overflow
        self.db.execute("UPDATE observed_originals SET bytes=0 WHERE work_id='w' AND member_id='a'")
        self.assertIsNone(self.scalar('w'))
if __name__=='__main__':unittest.main()
