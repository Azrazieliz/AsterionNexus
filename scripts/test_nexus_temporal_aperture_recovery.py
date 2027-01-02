"""Actual SQLite raw-frame temporal anchor lifetime and atomic page recovery."""
import re
import sqlite3
import tempfile
import unittest
from pathlib import Path
SOURCE=(Path(__file__).resolve().parents[1]/'app/src/main/java/com/asterion/nexus/NexusVideoFrameAutomation.kt').read_text()
def block(prefix):
    return next(v for v in re.findall(r'"""(.*?)"""',SOURCE,re.S) if v.startswith(prefix))
def stmt(prefix):
    return next(v for v in re.findall(r'"([^"\n]*?)"',SOURCE) if v.startswith(prefix))
class TemporalAnchor(unittest.TestCase):
    def initialize(self,db):
        for table in ('raw_video_work','raw_video_sample','raw_video_temporal_anchor'):
            db.execute(block('CREATE TABLE IF NOT EXISTS '+table+'('))
        db.execute(block('INSERT INTO raw_video_work(account'),('acct','producer',21,'{}','revision-a'))
        db.commit()
    def test_partial_pages_and_process_death_cannot_advance_anchor(self):
        with tempfile.TemporaryDirectory() as root:
            path=Path(root)/'clock.db';db=sqlite3.connect(path);self.initialize(db)
            save=stmt('INSERT OR REPLACE INTO raw_video_temporal_anchor VALUES')
            sample=stmt('INSERT OR REPLACE INTO raw_video_sample VALUES')
            db.execute(sample,('acct','producer',21,'revision-a',0,'page1','first partial'))
            db.commit()
            self.assertEqual(db.execute('SELECT count(*) FROM raw_video_temporal_anchor').fetchone()[0],0)
            # Death before exact last-page transaction commit: no anchor or
            # second receipt should become visible.
            db.execute(sample,('acct','producer',21,'revision-a',0,'page2','first complete'))
            db.execute(save,('acct','producer',21,'revision-a',0,'projection-a','digest-a'))
            db.close();db=sqlite3.connect(path)
            self.assertEqual(db.execute('SELECT count(*) FROM raw_video_temporal_anchor').fetchone()[0],0)
            self.assertEqual(db.execute('SELECT count(*) FROM raw_video_sample').fetchone()[0],1)
            db.execute(sample,('acct','producer',21,'revision-a',0,'page2','first complete'))
            db.execute(save,('acct','producer',21,'revision-a',0,'projection-a','digest-a'));db.commit()
            db.execute(sample,('acct','producer',21,'revision-a',3,'page1','next partial'));db.commit()
            self.assertEqual(db.execute('SELECT ordinal,digest FROM raw_video_temporal_anchor').fetchone(),(0,'digest-a'))
            db.execute(sample,('acct','producer',21,'revision-a',3,'page2','next complete with edge'))
            db.execute(save,('acct','producer',21,'revision-a',3,'projection-b','digest-b'));db.commit()
            self.assertEqual(db.execute('SELECT ordinal,digest FROM raw_video_temporal_anchor').fetchone(),(3,'digest-b'))
            db.execute(sample,('acct','producer',21,'revision-a',9,'page1','tail complete with edge'))
            db.execute(stmt('DELETE FROM raw_video_temporal_anchor WHERE account=? AND producer=? AND fs_id=? AND source_key=?'),
                       ('acct','producer',21,'revision-a'));db.commit()
            self.assertEqual(db.execute('SELECT count(*) FROM raw_video_temporal_anchor').fetchone()[0],0)
            self.assertEqual(db.execute('SELECT count(*) FROM raw_video_sample').fetchone()[0],5)
            db.close()
    def test_completed_nonlearning_frame_clears_adjacency_without_erasing_receipts(self):
        self.assertIn('if(finished||anchor==null)db.execSQL',SOURCE)
        self.assertIn('if(!partial&&learningReady())',SOURCE)
        self.assertIn('NexusInitiativePower.intensiveReady(c)',SOURCE)
        with sqlite3.connect(':memory:') as db:
            self.initialize(db)
            save=stmt('INSERT OR REPLACE INTO raw_video_temporal_anchor VALUES')
            sample=stmt('INSERT OR REPLACE INTO raw_video_sample VALUES')
            db.execute(save,('acct','producer',21,'revision-a',0,'a','digest-a'))
            db.execute(sample,('acct','producer',21,'revision-a',3,'page1','ordinary partial'))
            self.assertEqual(db.execute('SELECT ordinal FROM raw_video_temporal_anchor').fetchone(),(0,))
            db.execute(sample,('acct','producer',21,'revision-a',3,'page2','ordinary complete'))
            db.execute(stmt('DELETE FROM raw_video_temporal_anchor WHERE account=? AND producer=? AND fs_id=? AND source_key=?'),
                       ('acct','producer',21,'revision-a'))
            db.execute(save,('acct','producer',21,'revision-a',6,'new initial learning anchor','digest-b'))
            self.assertEqual(db.execute('SELECT ordinal FROM raw_video_temporal_anchor').fetchone(),(6,))
            self.assertEqual(db.execute('SELECT count(*) FROM raw_video_sample').fetchone(),(2,))
    def test_source_revision_replacement_retires_only_old_anchor(self):
        with sqlite3.connect(':memory:') as db:
            self.initialize(db)
            save=stmt('INSERT OR REPLACE INTO raw_video_temporal_anchor VALUES')
            db.execute(save,('acct','producer',21,'revision-a',3,'a','digest-a'))
            db.execute(save,('acct','producer',22,'revision-z',3,'z','digest-z'))
            db.execute(stmt('DELETE FROM raw_video_temporal_anchor WHERE account=? AND producer=? AND fs_id=? AND source_key<>?'),
                       ('acct','producer',21,'revision-b'))
            self.assertEqual(db.execute('SELECT fs_id,digest FROM raw_video_temporal_anchor').fetchall(),[(22,'digest-z')])
if __name__=='__main__':unittest.main()
