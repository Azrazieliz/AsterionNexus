"""Offline test for Core's active cloud catalogue wake."""
import pathlib
import re
import sqlite3
import unittest

root = pathlib.Path(__file__).resolve().parents[1]
host = (root / "rounder/src/main/java/com/openlocal/office/core/FgTeraboxSearchIndex.java").read_text()
store = (root / "fusion/src/main/java/com/ailm/android/runtime/NexusArtworkCatalogStore.kt").read_text()
bridge = (root / "app/src/main/java/com/asterion/nexus/NexusArtworkCatalogBridge.kt").read_text()
method = host.split("public java.util.List<ArtworkMetadata> artworkMetadataChangesPage", 1)[1]
page = "".join(re.findall(r'"([^"]+)"', method.split("getReadableDatabase().rawQuery(", 1)[1].split("new String[]{", 1)[0]))
saved = re.search(r'db.rawQuery\("(SELECT generation,cursor_path,complete,policy,authorized.*?)"', store).group(1)
connected = re.search(r'"(SELECT account FROM nexus_artwork_catalog_accounts WHERE authorized=1)"', store).group(1)
watermark = re.search(r'"(SELECT 1 FROM nexus_artwork_catalog_accounts.*?)"',
                      store.split("fun stableDeltaAlreadyComplete(", 1)[1]).group(1)
a = "00000000-0000-0000-0000-000000000001"
b = "00000000-0000-0000-0000-000000000002"


class CatalogueAdvance(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        for sql in re.findall(r'db.execSQL\("(CREATE .*?)"\)', host):
            if re.match(r"CREATE TABLE (objects|removed_objects)\s*\(|CREATE INDEX (objects_artwork_delta |removed_artwork_delta )", sql):
                self.db.execute(sql)
        self.db.execute(re.search(r'db.execSQL\("""(CREATE TABLE IF NOT EXISTS nexus_artwork_catalog_accounts .*?)"""\)',
                                  store, re.S).group(1))
        self.commit("8:/finished.png")
        self.add(a, 4, "/finished.png", 8)
        self.add(a, 3, "/old_active_only.png", 9)
        self.add(b, 4, "/other_account.png", 9)

    def commit(self, cursor, complete=False, authorized=True):
        self.db.execute("INSERT OR REPLACE INTO nexus_artwork_catalog_accounts"
                        "(account,generation,cursor_path,complete,policy,authorized) VALUES(?,4,?,?,?,?)",
                        (a, cursor, complete, "stable-delta\n", authorized))

    def add(self, account, generation, path, revision, kind="image"):
        self.db.execute("INSERT INTO objects(scope,generation,path,name,needle,kind,folder,size,parent,intake_revision)"
                        " VALUES(?,?,?,?,?,?,0,100,'/',?)",
                        (account, generation, path, path[1:], path[1:], kind, revision))

    def suffix(self, plan=False):
        gen, cursor, _, policy, authorized = self.db.execute(saved, (a,)).fetchone()
        self.assertEqual((gen, policy), (4, "stable-delta\n"))
        if not authorized:
            return []
        r, path = cursor.split(":", 1)
        return self.db.execute(("EXPLAIN QUERY PLAN " if plan else "") + page,
                               (a, "4", r, r, r, path) * 2 + ("1",)).fetchall()

    def test_consumed_incomplete_frontier_is_not_more_artwork(self):
        # The old shortcut treated !stableDeltaAlreadyComplete as more work.
        for _ in range(4):
            self.assertFalse(self.db.execute(watermark, (a, 4, "stable-delta\n", "8:\uffff")).fetchone())
            self.assertEqual(self.suffix(), [])
        self.add(a, 4, "/other.mp4", 12, kind="video")
        self.assertEqual(self.suffix(), [])

    def test_one_row_per_wake_including_same_revision_tie_and_removal(self):
        self.add(a, 4, "/later.png", 8)
        self.db.execute("INSERT INTO removed_objects(scope,generation,path,name,parent,kind,size,fs_id,source_revision,removal_revision)"
                        " VALUES(?,4,'/removed.png','removed.png','/','image',100,33,7,9)", (a,))
        self.assertEqual([(r[0], r[7], r[8]) for r in self.suffix()], [("/later.png", 8, 0)])
        self.commit("8:/later.png")
        self.assertEqual([(r[0], r[7], r[8]) for r in self.suffix()], [("/removed.png", 9, 1)])
        self.commit("9:/removed.png")
        self.assertEqual(self.suffix(), [])

    def test_checked_directory_change_does_not_depend_on_an_artwork_delta(self):
        def applied_accounts():
            return {row[0] for row in self.db.execute(connected)}
        self.commit("8:\uffff", complete=True)
        self.db.execute("INSERT INTO nexus_artwork_catalog_accounts(account,authorized) VALUES(?,0)", (b,))
        self.assertEqual(self.suffix(), [])
        self.assertEqual(applied_accounts(), {a})
        self.assertNotEqual(applied_accounts(), set())  # Definite disconnection.
        self.assertNotEqual(applied_accounts(), {b})    # Exact different slot.
        self.assertEqual(self.db.execute("SELECT cursor_path FROM nexus_artwork_catalog_accounts WHERE account=?",
                                         (a,)).fetchone()[0], "8:\uffff")
        probe = bridge.split("private fun needsReconciliation(", 1)[1].split("internal fun reconcileAccountDirectory(", 1)[0]
        self.assertIn("FgTeraboxClient.checkedAccounts(context) } ?: return current()", probe)
        self.assertLess(probe.index("matchesConnectedAccounts"), probe.index("if (!checkFrontier)"))
        self.assertLess(probe.index("if (!checkFrontier)"), probe.index("artworkIntakeFrontier"))
        self.assertNotIn("connectedAccounts(", probe)  # Only the existing preparer may apply its fresh check.

    def test_complete_watermark_then_bounded_revocation_fenced_probe(self):
        self.commit("8:\uffff", complete=True)
        self.assertTrue(self.db.execute(watermark, (a, 4, "stable-delta\n", "8:\uffff")).fetchone())
        plan = " ".join(row[-1] for row in self.suffix(plan=True))
        self.assertRegex(plan, r"objects_artwork_delta .*intake_revision>=?\?")
        self.assertRegex(plan, r"removed_artwork_delta .*removal_revision>=?\?")
        self.assertIn("saved.cursor.revision, saved.cursor.path, 1", bridge)
        self.assertIn("if (frontier.complete) saved.finalizationPending else", bridge)
        self.assertIn("val after = index.artworkIntakeFrontier()\n                    client.requireScope(account.scope)", bridge)
        self.assertIn("readStableDeltaState(db,account,generation,policy)", store)
        self.assertIn("s.building>0?s.building:s.active", host.split("private static PreviewFrontier artworkIntakeFrontier", 1)[1])
        self.add(a, 4, "/next.png", 9)
        self.commit("8:\uffff", complete=True, authorized=False)
        self.assertEqual(self.suffix(), [])


if __name__ == "__main__":
    unittest.main()
