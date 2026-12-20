"""Exercise the actual remote import claim/write predicates offline."""
import pathlib
import re
import sqlite3
import unittest

root = pathlib.Path(__file__).resolve().parents[1]
src = (root / "app/src/main/java/com/azrael/pixivdumpsync/TeraBoxRemoteOriginals.kt").read_text()
schema = re.search(r'db.execSQL\("""(CREATE TABLE remote_originals\(.*?\))"""\)', src, re.S).group(1)
fence = re.search(r'writableDatabase.update\("remote_originals",values,\s*"([^"]+)"', src).group(1)
clock = re.search(r',updated_at=(MAX\(updated_at\+1,\?\)) WHERE ', src).group(1)


class RemoteImportRevisionTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute(schema)
        self.db.executemany(
            """INSERT INTO remote_originals
               (id,account_scope,url_cipher,category,filename,destination,state,created_at,updated_at,retry_after)
               VALUES ('same',?,'inert','ARTWORK','original.webp','/kept','QUEUED',1000,1000,55)""",
            [("selected",), ("other",)],
        )

    def row(self, account="selected"):
        return self.db.execute(
            "SELECT state,updated_at,destination,task_id,login_recovery,retry_after "
            "FROM remote_originals WHERE id='same' AND account_scope=?", (account,)).fetchone()

    def owner(self, sql):
        self.db.execute(f"UPDATE remote_originals SET {sql},updated_at={clock} WHERE account_scope='selected'", (1000,))

    def worker(self, sql, state, rev, next_rev):
        return self.db.execute(
            f"UPDATE remote_originals SET {sql},updated_at=? WHERE {fence}",
            (next_rev, "same", "selected", state, rev)).rowcount

    def test_pause_resume_and_cancel_reject_an_old_worker_even_at_same_clock(self):
        self.owner("state='PAUSED'")
        self.assertEqual(self.worker("state='ERROR'", "QUEUED", 1000, 1001), 0)
        self.assertEqual(self.row(), ("PAUSED", 1001, "/kept", None, 0, 55))
        self.owner("state='QUEUED'")
        self.assertEqual(self.worker("state='SUBMITTED'", "QUEUED", 1000, 1001), 0)
        self.owner("state='CANCELLED'")
        self.assertEqual(self.worker("state='QUEUED'", "QUEUED", 1002, 1003), 0)
        self.assertEqual(self.row(), ("CANCELLED", 1003, "/kept", None, 0, 55))
        self.assertEqual(self.row("other"), ("QUEUED", 1000, "/kept", None, 0, 55))

    def test_exact_fresh_destination_claim_and_accepted_task_are_retained(self):
        self.assertEqual(self.worker("destination='/wanted'", "QUEUED", 1000, 1001), 1)
        self.assertEqual(self.worker("state='SUBMITTED',retry_after=61000", "QUEUED", 1000, 1001), 0)
        self.assertEqual(self.worker("state='SUBMITTED',retry_after=61000", "QUEUED", 1001, 1002), 1)
        self.assertEqual(self.worker("task_id='typed-server-receipt'", "SUBMITTED", 1002, 1003), 1)
        self.assertEqual(self.row(), ("SUBMITTED", 1003, "/wanted", "typed-server-receipt", 0, 61000))

    def test_paused_login_requires_fresh_query_only_verification(self):
        self.assertEqual(self.worker("state='SUBMITTED',task_id='accepted'", "QUEUED", 1000, 1001), 1)
        self.owner("login_recovery=1")
        self.assertEqual(self.worker("state='VERIFIED'", "SUBMITTED", 1001, 1002), 0)
        self.owner("login_recovery=2")
        self.owner("login_recovery=0")
        self.assertEqual(self.worker("state='VERIFIED'", "SUBMITTED", 1001, 1002), 0)
        self.assertEqual(self.row(), ("SUBMITTED", 1004, "/kept", "accepted", 0, 55))
        self.assertEqual(self.worker("state='VERIFIED'", "SUBMITTED", 1004, 1005), 1)
        self.assertEqual(self.row(), ("VERIFIED", 1005, "/kept", "accepted", 0, 55))
        claim = src.index('job=job.copy(state="SUBMITTED"')
        self.assertLess(claim, src.index("client.submitRemoteOriginal("))
        self.assertEqual(src.count("client.submitRemoteOriginal("), 1)


if __name__ == "__main__":
    unittest.main()
