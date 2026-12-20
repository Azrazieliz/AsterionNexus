"""Exact source and SQLite proof for the Core owner Analysis result handoff."""
import pathlib
import re
import sqlite3
import unittest

HOME = pathlib.Path(__file__).resolve().parents[1]
FUSION = HOME / "fusion/src/main/java/com/ailm/android/runtime"
STORE = (FUSION / "CoreOwnerArtworkEvidence.kt").read_text()
RUNTIME = (FUSION / "StandaloneRuntime.kt").read_text()
APP = HOME / "app/src/main/java/com/asterion/nexus"
NATIVE = (APP / "NexusCoreAnalysisNative.kt").read_text()
CONTRACT = (APP / "NexusCoreAnalysisContract.kt").read_text()
SCHEMA = re.findall(r'"""(\s*CREATE TABLE IF NOT EXISTS fusion_owner_analysis_.*?)"""', STORE, re.S)
PENDING = re.search(r'"""(\s*SELECT r.image_id,r.source_revision.*?)"""', STORE, re.S).group(1)
READ = re.search(r'"""(\s*SELECT score,suggestions,proof,abstained.*?)"""', STORE, re.S).group(1)


class CoreOwnerAnalysisSqlTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute("PRAGMA foreign_keys=ON")
        self.db.execute("CREATE TABLE images(image_id INT PRIMARY KEY,active INT,imported_order INT)")
        self.db.execute("INSERT INTO images VALUES (111,1,25)")
        for ddl in SCHEMA:
            self.db.execute(ddl)
        self.pin, self.rev, self.proof = "a" * 64, "b" * 64, "c" * 64
        self.before = (15, 99, 20, 107)
        self.after = (15, 99, 25, 111)
        self.db.execute("INSERT INTO fusion_owner_analysis_evidence VALUES (111, ?, ?, 8, ?, 78, '[]', 0)",
                        (self.rev, self.pin, self.proof))
        sql = "INSERT INTO fusion_owner_analysis_review_receipt VALUES (1,19,111,?,?,8,?,?,?,?,?,?,?,?)"
        self.db.execute(sql, (self.rev, self.pin, *self.before, *self.after))
        self.db.commit()

    def pending(self, owner=19, pin=None, authority=8, before=None):
        return self.db.execute(PENDING, (owner, pin or self.pin, authority, *(before or self.before))).fetchone()

    def test_exact_receipt_extends_only_the_completed_independent_suffix(self):
        self.assertEqual(self.pending(), (111, self.rev, *self.after))
        self.assertIsNone(self.pending(before=self.after))
        self.assertIsNone(self.pending(before=(15, 98, 20, 107)))
        self.assertIsNone(self.pending(before=(15, 99, 20, 106)))
        # Fresh explicit pass and reapproved original program are different owners.
        self.assertIsNone(self.pending(owner=20))
        self.assertIsNone(self.pending(pin="d" * 64))
        self.assertIsNone(self.pending(authority=9))
        self.db.execute("UPDATE images SET imported_order=24 WHERE image_id=111")
        self.assertIsNone(self.pending())

    def test_readback_never_adopts_a_sibling_or_reapproved_program(self):
        exact = (111, self.rev, self.pin, 8)
        self.assertEqual(self.db.execute(READ, exact).fetchone(), (78, "[]", self.proof, 0))
        for changed in ((111, "f" * 64, self.pin, 8), (111, self.rev, self.pin, 9), (111,self.rev,"d"*64,8)):
            self.assertIsNone(self.db.execute(READ, changed).fetchone())
        self.db.execute("DELETE FROM images WHERE image_id=111")
        self.assertIsNone(self.pending())
        self.assertIsNone(self.db.execute(READ,exact).fetchone())

    def test_production_worker_proves_authority_and_original_before_publishing(self):
        route = RUNTIME.split("private fun runOwnerArtworkAnalysis(",1)[1].split("private fun ownerArtworkReview(",1)[0]
        self.assertLess(route.index("port.verify(ref,signal,::current)"), route.index("stageAiImageSource("))
        self.assertLess(route.index("automationImagePreflight("), route.index("port.analyze("))
        self.assertLess(route.index("if (input != live"), route.index("CoreOwnerArtworkEvidence.save("))
        self.assertGreater(route.index("CoreOwnerArtworkEvidence.save("), route.index("withOwnerArtworkAnalysis(ref,generation) {"))
        self.assertIn("cleanupPreparedRemoteImage", route)
        self.assertNotIn("storageProvider.delete", route)
        self.assertNotIn("organizeAutonomousImage", route)
        recover = RUNTIME.split("internal fun recoverAutomationCompletion(",1)[1].split("fun updateAutomationStatus(",1)[0]
        self.assertLess(recover.index("verifyOwnerArtworkReceipt(generation)"),recover.index("automationRuns.mutate(generation)"))
        self.assertLess(recover.index("!= receipt.sourceRevision"),recover.index("publishRecoveredCoreStep("))
        self.assertIn('if (reviewed) 1 else 0',recover)

    def test_file_can_only_observe_the_selected_clip_not_the_library(self):
        self.assertIn("NativePackage(packageFile, options.toString())", NATIVE)
        self.assertNotIn("openEmbedded(", NATIVE)
        self.assertIn('dependency.get("operation") == "conditionImage"', CONTRACT)
        self.assertIn('response.get("validatedPure") == true', CONTRACT)


if __name__ == "__main__":
    unittest.main()
