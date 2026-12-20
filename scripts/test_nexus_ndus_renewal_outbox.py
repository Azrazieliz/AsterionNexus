"""Offline SQLite regression for a late NDUS rejection after exact renewal."""
from pathlib import Path
import re
import sqlite3
import unittest

PACKAGE = Path(__file__).resolve().parents[1] / "app/src/main/java/com/azrael/pixivdumpsync"
QUEUE = (PACKAGE / "NduCloudQueue.kt").read_text(encoding="utf-8")
SETTINGS = (PACKAGE / "NduSettings.kt").read_text(encoding="utf-8")
ENGINE = (PACKAGE / "NduUploadEngine.kt").read_text(encoding="utf-8")
AUTH = "Renew TeraBox access for this destination"
URI = "content://offline.library/original/exact"
OBLIGATION = "exact-destination"

def area(text, start, end):
    return text.split(start, 1)[1].split(end, 1)[0]

BASE = area(QUEUE, "private fun createBase", "override fun onUpgrade")
HISTORY = area(QUEUE, "private fun installHistory", "private fun upgradeToEight")
EDITION = area(QUEUE, "private fun installEditionBinding", "private fun installTransferObservations")
DDL = [
    statement[0] or statement[1]
    for statement in re.findall(r'db\.execSQL\((?:"""(.*?)"""|"([^"]+)")\)', BASE+HISTORY+EDITION, re.S)
]
RUNNABLE = re.search(r'private val runnable="([^"]+)"\+ELIGIBLE_PUBLICATION', QUEUE)[1]
ELIGIBLE = re.search(r'private const val ELIGIBLE_PUBLICATION="([^"]+)"', QUEUE)[1]
for hold in ("EDITION_HOLD", "PHONE_NAME_HOLD"):
    ELIGIBLE = ELIGIBLE.replace("$"+hold, re.search(fr'const val {hold}="([^"]+)"', QUEUE)[1])
RENEW = area(QUEUE, "internal fun sessionRestored", "internal fun deferSource")
RENEW_WHERE = "".join(re.findall(r'"([^"]+)"', RENEW.split("},", 1)[1].split(",arrayOf(scope)", 1)[0]))
# Read the exact state and attempt fence from the production ContentValues update.
SCOPED = area(QUEUE, "internal fun failedScopedLogin", "internal fun sessionRestored")
EXACT = re.search(r'runnable\+"([^"]+)",worker\(job\)\+arrayOf', SCOPED)[1]
FAIL = "UPDATE jobs SET attempts=?,retry_after=?,last_error=? WHERE "+RUNNABLE+ELIGIBLE+EXACT
RESTORE = "UPDATE jobs SET retry_after=0,last_error=NULL WHERE "+RENEW_WHERE

class RenewedLeaseTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect("file:fixture?mode=memory&cache=shared", uri=True, isolation_level=None)
        self.other = sqlite3.connect("file:fixture?mode=memory&cache=shared", uri=True, isolation_level=None)
        self.addCleanup(self.db.close)
        self.addCleanup(self.other.close)
        for sql in DDL:
            self.db.execute(sql)
        for scope, state in (("chosen","VERIFY_PENDING"), ("unrelated","PENDING"), ("paused","PAUSED"), ("cancelled","CANCELLED")):
            self.db.execute(
                """INSERT INTO jobs(category,name,content_uri,account_scope,state,attempts,retry_after,last_error,
                  provider_hold,remote_fs_id,destination_folder,destination_folder_id,obligation_key)
                  VALUES('x','Original.png',?,?,?,?,?,?,9000,71,'/Exact',72,?)""",
                (URI, scope if state not in ("PAUSED","CANCELLED") else "chosen", state, 4, 6000, AUTH,
                 OBLIGATION if state not in ("PAUSED","CANCELLED") else scope),
            )
        self.current = "prior"
        self.worker = ("x", URI, "chosen", OBLIGATION, "1", "4", "VERIFY_PENDING")

    def snapshot(self):
        return self.db.execute(
            "SELECT state,attempts,retry_after,last_error,provider_hold,remote_fs_id,destination_folder,destination_folder_id "
            "FROM jobs WHERE account_scope='chosen' AND obligation_key=?", (OBLIGATION,),
        ).fetchone()

    def acknowledge(self):
        return self.other.execute(RESTORE, ("chosen",)).rowcount

    def write_failure(self):
        return self.db.execute(FAIL, (5, 12000, AUTH, *self.worker)).rowcount

    def test_overtaken_failure_cannot_restore_an_expired_session(self):
        self.assertIn("if(reconnect&&throttle==null){", ENGINE)
        self.assertIn("if(!queue.failedScopedLogin(job,account,reason,oneOff))continue", ENGINE)
        self.assertIn("}else queue.failed(job,reason,throttle?:0L)", ENGINE)
        self.assertIn("uploadBindingCurrent(app,account)||!isRunnable(job,oneOff)", SCOPED)
        order = ["db.beginTransactionNonExclusive()", "uploadBindingCurrent(app,account)", 'db.update("jobs"', "db.setTransactionSuccessful()"]
        self.assertEqual(sorted(order, key=SCOPED.index), order)
        acknowledgement = area(SETTINGS, "internal fun acknowledgeVerifiedSession", "internal fun browserForReceipt")
        self.assertLess(acknowledgement.index("sessionRestored(account.scope)"), acknowledgement.index("remove(marker)"))
        prior = self.current   # Worker already passed the old outside stop check.
        self.current = "renewed"
        self.assertEqual(self.acknowledge(), 1)
        self.db.execute("BEGIN IMMEDIATE")
        changed = self.write_failure() if self.current == prior else 0
        self.db.execute("COMMIT")
        self.assertEqual(changed, 0)
        self.assertEqual(self.snapshot(), ("VERIFY_PENDING",4,0,None,9000,71,"/Exact",72))
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM jobs WHERE last_error=?",(AUTH,)).fetchone()[0], 3)
        # Without the new lease guard, the original writer can still reach
        # this exact row after the witness is gone and impose its old error.
        self.assertEqual(self.write_failure(), 1)
        self.assertEqual(self.snapshot()[1:5], (5,12000,AUTH,9000))

    def test_failure_written_first_is_seen_by_renewal(self):
        self.db.execute("BEGIN IMMEDIATE")
        self.assertEqual(self.current, "prior")
        self.current = "renewed"
        with self.assertRaisesRegex(sqlite3.OperationalError, "locked"):
            self.acknowledge() # Writer has not committed; acknowledgement must wait/retry.
        self.assertEqual(self.write_failure(), 1)
        self.db.execute("COMMIT")
        self.assertEqual(self.acknowledge(), 1)
        self.assertEqual(self.snapshot(), ("VERIFY_PENDING",5,0,None,9000,71,"/Exact",72))
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM jobs WHERE account_scope='chosen' AND provider_hold<=?", (8999,)).fetchone()[0],0)
        self.assertEqual(self.write_failure(), 0) # Exact prior attempt is no longer current.

if __name__ == "__main__":
    unittest.main()
