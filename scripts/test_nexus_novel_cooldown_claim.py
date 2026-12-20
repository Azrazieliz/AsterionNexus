"""Offline fixture for the retained publisher cooldown on an exact EPUB claim."""
import pathlib
import re
import sqlite3
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
PACKAGE = ROOT / "app/src/main/java/com/azrael/pixivdumpsync"
QUEUE = (PACKAGE / "NovelEpubQueue.kt").read_text(encoding="utf-8")
PACING = (PACKAGE / "NovelHttpPacing.kt").read_text(encoding="utf-8")
SERVICE = (PACKAGE / "NovelEpubService.kt").read_text(encoding="utf-8")
SCHEMA = re.search(r'db.execSQL\("""(CREATE TABLE novels\(.*?\))"""\)', QUEUE, re.S)[1]
OWNED = re.search(r'private val ownership="([^"]+)"', QUEUE)[1]
STATEMENT = re.search(
    r'(UPDATE novels SET state=\'RETRY\',retry_after=MAX\(retry_after,\?\),claim=NULL,last_error=\?,last_update=\? )"\s*\+',
    QUEUE,
)[1] + "WHERE " + OWNED + " AND attempts=?"
DUE = re.search(r"WHERE state IN \('PENDING','RETRY'\) AND retry_after<=\?", QUEUE)[0]
URL = "https://freewebnovel.com/novel/offline-original"


class SavedNovelCooldownTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute(SCHEMA)
        self.db.execute("""
            INSERT INTO novels (url,title,state,attempts,retry_after,last_update,
                                saved_uri,sync_enabled,fingerprint,claim,automatic)
            VALUES (?,'Exact book','WORKING',5,0,1000,'saved-epub',1,'exact-chapters','old-claim',1)
        """, (URL,))

    def wait(self, claim, deadline, now):
        return self.db.execute(
            STATEMENT, (max(now, deadline), "publisher cooldown", now, URL, claim, 5)
        ).rowcount

    def due(self, at):
        return self.db.execute("SELECT COUNT(*) FROM novels " + DUE, (at,)).fetchone()[0]

    def test_cached_deferral_keeps_budget_and_exact_book_across_restart(self):
        self.assertIn('if(t.requestMade)db.failure(task', SERVICE)
        self.assertIn('else db.waitForPublisherCooldown(task,t.retryAtEpochMs)', SERVICE)
        self.assertIn('throw NovelRateLimited(deadline,requestMade=false)', PACING)
        self.assertIn('attempt in 1..5', QUEUE)
        self.assertEqual(self.wait("old-claim", 3000, 1000), 1)
        successor = sqlite3.connect(":memory:")
        self.addCleanup(successor.close)
        self.db.commit()
        self.db.backup(successor)
        self.db = successor
        self.assertEqual(self.due(2999), 0)
        self.assertEqual(self.due(3000), 1)
        self.db.execute("UPDATE novels SET state='WORKING',claim='new-claim' " + DUE, (3000,))
        self.assertEqual(self.wait("old-claim", 8000, 3000), 0)
        self.assertEqual(self.wait("new-claim", 5000, 3000), 1)
        self.assertEqual(self.due(4999), 0)
        self.assertEqual(self.due(5000), 1)
        self.assertEqual(self.db.execute(
            "SELECT state,attempts,retry_after,claim,saved_uri,fingerprint,sync_enabled,automatic FROM novels"
        ).fetchone(), ("RETRY", 5, 5000, None, "saved-epub", "exact-chapters", 1, 1))

    def test_deferral_cannot_wake_a_paused_or_removed_book(self):
        for state in ("PAUSED", "DISMISSED"):
            self.db.execute("UPDATE novels SET state=?,claim=NULL", (state,))
            self.assertEqual(self.wait("old-claim", 8000, 1000), 0)
            self.assertEqual(self.due(9000), 0)


if __name__ == "__main__":
    unittest.main()
