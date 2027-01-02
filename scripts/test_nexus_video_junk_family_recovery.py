"""Production SQLite family invalidation and advisory-only dirty recovery."""
from pathlib import Path
import re
import sqlite3
import tempfile
import unittest

SOURCE=(Path(__file__).resolve().parents[1]/'app/src/main/java/com/asterion/nexus/NexusVideoFrameAutomation.kt').read_text()
def sql(prefix):
    return next(v for v in re.findall(r'"([^"\n]*?)"',SOURCE) if v.startswith(prefix))
class JunkCustodyRecovery(unittest.TestCase):
    def test_exact_basis_invalidates_once_and_preserves_old_evaluation(self):
        with sqlite3.connect(':memory:') as db:
            db.execute(sql('CREATE TABLE video_junk_profile_state('))
            db.execute('INSERT INTO video_junk_profile_state(account,profile,epoch,basis,evaluation,completed_epoch) VALUES(?,?,?,?,?,?)',
                       ('acct','silent',7,'basis-old','retained-advisory',7))
            update=sql('UPDATE video_junk_profile_state SET epoch=epoch+1 WHERE account=? AND profile=? AND basis=? AND completed_epoch=epoch')
            db.execute(update,('acct','silent','other'))
            self.assertEqual(db.execute('SELECT epoch FROM video_junk_profile_state').fetchone()[0],7)
            db.execute(update,('acct','silent','basis-old'))
            db.execute(update,('acct','silent','basis-old'))
            self.assertEqual(db.execute('SELECT epoch,completed_epoch,basis,evaluation FROM video_junk_profile_state').fetchone(),
                             (8,7,'basis-old','retained-advisory'))
    def test_deferred_candidate_is_idempotent_and_does_not_change_owner_decision(self):
        with tempfile.TemporaryDirectory() as root:
            file=Path(root)/'junk.sqlite'
            db=sqlite3.connect(file)
            db.execute(sql('CREATE TABLE video_junk_profile_dirty('))
            db.execute(sql('CREATE TABLE video_junk_suggestion('))
            db.execute('CREATE TABLE explicit_owner_judgment(id INTEGER PRIMARY KEY,decision TEXT)')
            db.execute('INSERT INTO explicit_owner_judgment VALUES(?,?)',(21,'not-junk'))
            db.execute('INSERT INTO video_junk_suggestion VALUES(?,?,?,?,?,?,?,?,?)',
                       ('acct','producer','source','member',21,'basis','sha','study','old-advisory'))
            dirty=sql('INSERT OR IGNORE INTO video_junk_profile_dirty(account,profile,producer,fs_id) VALUES(?,?,?,?)')
            db.execute(dirty,('acct','silent','producer',21));db.commit()
            db.execute(dirty,('acct','silent','producer',21))
            db.execute('DELETE FROM video_junk_suggestion WHERE '+sql('account=? AND producer=? AND fs_id=? AND basis=?'),
                       ('acct','producer',21,'basis'))
            # Simulated death cannot leave old advice deleted but retry lost.
            db.close();db=sqlite3.connect(file)
            self.assertEqual(db.execute('SELECT count(*) FROM video_junk_profile_dirty').fetchone()[0],1)
            self.assertEqual(db.execute('SELECT evidence FROM video_junk_suggestion').fetchone()[0],'old-advisory')
            self.assertEqual(db.execute('SELECT decision FROM explicit_owner_judgment').fetchone()[0],'not-junk')
            db.close()
if __name__=='__main__':unittest.main()
