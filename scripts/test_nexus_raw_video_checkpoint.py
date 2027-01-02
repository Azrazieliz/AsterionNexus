"""Actual production SQLite raster checkpoint SQL and file-backed crash recovery."""
import re
import sqlite3
import tempfile
import unittest
from pathlib import Path

SOURCE=(Path(__file__).resolve().parents[1]/'app/src/main/java/com/asterion/nexus/NexusVideoFrameAutomation.kt').read_text()
def block(prefix):
    return next(v for v in re.findall(r'"""(.*?)"""', SOURCE,re.S) if v.startswith(prefix))
def statement(prefix):
    return next(v for v in re.findall(r'"([^"\n]*?)"',SOURCE) if v.startswith(prefix))
class PendingFrame(unittest.TestCase):
    def test_partial_page_and_crash_keep_exact_derivative(self):
        with tempfile.TemporaryDirectory() as root:
            path=Path(root)/'raw.db'
            db=sqlite3.connect(path)
            for table in ('raw_video_work','raw_video_sample','raw_video_pending_raster'):
                db.execute(block('CREATE TABLE IF NOT EXISTS '+table+'('))
            db.execute(block('INSERT INTO raw_video_work(account'),('acct','producer',21,'{}','revision-a'))
            args=('acct','producer',21,'revision-a',0,'meta','digest',bytes(range(256))*48)
            db.execute(statement('INSERT OR REPLACE INTO raw_video_pending_raster'),args)
            db.commit()
            select=block('SELECT metadata,digest,rgb FROM raw_video_pending_raster')
            def pending():
                return db.execute(select,('acct','producer',21,'revision-a',0)).fetchone()
            self.assertEqual(pending(),args[5:8])
            # Commit a partial semantic page, keep the same frame.
            page=statement('INSERT OR REPLACE INTO raw_video_sample VALUES')
            update=block('UPDATE raw_video_work SET next_ordinal=')
            remove=statement('DELETE FROM raw_video_pending_raster WHERE account=? AND producer=? AND fs_id=? AND source_key=? AND ordinal=?')
            db.execute(page,('acct','producer',21,'revision-a',0,'page1','receipt'))
            db.execute(update,(0,100,0,'sha','clock',0,10,'resume','acct','producer',21,'revision-a'))
            db.commit()
            # Simulate crash midway through final page acknowledgement.
            db.execute(page,('acct','producer',21,'revision-a',0,'page2','receipt'))
            db.execute(update,(9,0,0,'sha','clock',0,10,None,'acct','producer',21,'revision-a'))
            db.execute(remove,('acct','producer',21,'revision-a',0))
            db.close()
            db=sqlite3.connect(path)
            self.assertEqual(pending(),args[5:8])
            self.assertEqual(db.execute('SELECT next_ordinal,resume FROM raw_video_work').fetchone(),(0,'resume'))
            self.assertEqual(db.execute('SELECT page_key FROM raw_video_sample').fetchall(),[('page1',)])
            db.execute(page,('acct','producer',21,'revision-a',0,'page2','receipt'))
            db.execute(update,(9,0,0,'sha','clock',0,10,None,'acct','producer',21,'revision-a'))
            db.execute(remove,('acct','producer',21,'revision-a',0))
            db.commit()
            self.assertIsNone(pending())
            self.assertEqual(db.execute('SELECT count(*) FROM raw_video_sample').fetchone()[0],2)
            db.close()
    def test_changed_source_cannot_reuse_old_pending_derivative(self):
        with sqlite3.connect(':memory:') as db:
            db.execute(block('CREATE TABLE IF NOT EXISTS raw_video_work('))
            db.execute(block('CREATE TABLE IF NOT EXISTS raw_video_pending_raster('))
            insert=block('INSERT INTO raw_video_work(account')
            db.execute(insert,('acct','producer',21,'{}','revision-a'))
            db.execute(statement('INSERT OR REPLACE INTO raw_video_pending_raster'),('acct','producer',21,'revision-a',0,'meta','digest',b'pixels'))
            db.execute(insert,('acct','producer',21,'{}','revision-b'))
            db.execute(statement('DELETE FROM raw_video_pending_raster WHERE account=? AND producer=? AND fs_id=? AND source_key<>?'),('acct','producer',21,'revision-b'))
            self.assertEqual(db.execute('SELECT source_key,next_ordinal,resume FROM raw_video_work').fetchone(),('revision-b',0,None))
            self.assertEqual(db.execute('SELECT count(*) FROM raw_video_pending_raster').fetchone()[0],0)
if __name__=='__main__':unittest.main()
