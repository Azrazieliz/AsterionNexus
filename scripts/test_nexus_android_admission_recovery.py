"""Offline regression for a DownloadManager ID accepted before its sealed offer can be read."""
import pathlib
import re
import sqlite3
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = (ROOT / "app/src/main/java/com/azrael/pixivdumpsync/AndroidTransferAdmission.kt").read_text(
    encoding="utf-8"
)
SCHEMA = re.search(r'db.execSQL\("""(CREATE TABLE android_admission\(.*?\))"""\)', SRC, re.S)[1]
PROJECT = re.search(r'"(SELECT key,token,created,previous,sealed,manager_id FROM android_admission)"', SRC)[1]
PENDING = re.search(r'"(SELECT 1 FROM android_admission LIMIT 1)"', SRC)[1]
BIND = re.search(r'"(token=\? AND manager_id IS NULL)"', SRC)[1]


class AndroidAdmissionUnavailableOfferTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute(SCHEMA)
        self.db.execute("""
            INSERT INTO android_admission(key,token,created,previous,sealed,manager_id)
            VALUES('source-key','exact-staging-token',1000,NULL,'sealed-exact-request',NULL)
        """)

    def test_unprojectable_offer_remains_pending_until_exact_id_is_adopted(self):
        # A local Keystore outage means decode() returned null, so the
        # projection has no usable rows. The durable ledger still has one.
        self.assertIn("DirectRetryVault.decode(0L,rows.getString(4))?:continue", SRC)
        cached_secrets = {}  # local Keystore not available in this pass
        visible = [row for row in self.db.execute(PROJECT) if row[4] in cached_secrets]
        self.assertEqual(visible, [])
        self.assertIsNotNone(self.db.execute(PENDING).fetchone())
        # A process restart leaves exactly the same offer. Once the device
        # can read it, its observed provider ID is bound to the exact token.
        self.db.commit()
        reopened = sqlite3.connect(":memory:")
        self.addCleanup(reopened.close)
        self.db.backup(reopened)
        self.assertEqual(reopened.execute(
            "UPDATE android_admission SET manager_id=? WHERE " + BIND, (71, "another-token")
        ).rowcount, 0)
        self.assertEqual(reopened.execute(
            "UPDATE android_admission SET manager_id=? WHERE " + BIND, (71, "exact-staging-token")
        ).rowcount, 1)
        self.assertEqual(reopened.execute(PROJECT).fetchone(),
                         ("source-key", "exact-staging-token", 1000, None, "sealed-exact-request", 71))
        self.assertEqual(reopened.execute(
            "UPDATE android_admission SET manager_id=? WHERE " + BIND, (72, "exact-staging-token")
        ).rowcount, 0)

    def test_projection_or_reselection_cannot_report_success_or_submit_again(self):
        bind = SRC.split("private fun bind(", 1)[1].split("private fun publish(", 1)[0]
        publish = SRC.split("private fun publish(", 1)[1].split("private fun findAndroid(", 1)[0]
        submit = SRC.split("@Synchronized fun submit(", 1)[1]
        recover = SRC.split("@Synchronized fun recover(", 1)[1].split("@Synchronized fun pending(", 1)[0]
        self.assertIn(".singleOrNull()?:throw AwaitingConfirmation()", bind)
        self.assertIn(".singleOrNull()?:throw AwaitingConfirmation()", publish)
        reserve = SRC.split("private fun reserve(", 1)[1].split("private fun bind(", 1)[0]
        self.assertLess(reserve.index("if(offered(db,offer.key))"), reserve.index("DirectRetryVault.seal(request)"))
        self.assertNotIn("manager.enqueue", recover)
        self.assertLess(submit.index("catch(waiting:AwaitingConfirmation)"),
                        submit.index("DirectDownloadRetry.wakeRetained(app)"))
        self.assertLess(submit.index("DirectDownloadRetry.wakeRetained(app)"),
                        submit.index("manager.enqueue(transfer)"))
        self.assertEqual(SRC.count("manager.enqueue("), 1)


if __name__ == "__main__":
    unittest.main()
