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

    def test_new_abstention_stays_distinct_from_an_older_number(self):
        new = (111, self.rev, self.pin, 9)
        self.db.execute("INSERT INTO fusion_owner_analysis_evidence VALUES (111, ?, ?, 9, ?, NULL, '[]', 1)",
                        (self.rev, self.pin, "d" * 64))
        self.assertEqual(self.db.execute(READ, new).fetchone(), (None, "[]", "d" * 64, 1))
        self.assertEqual(self.db.execute(READ, (111, self.rev, self.pin, 8)).fetchone()[0], 78)
        self.assertIsNone(self.db.execute(READ, (111, "f" * 64, self.pin, 9)).fetchone())

    def test_mounted_rating_routes_do_not_fall_through_for_a_selected_edition(self):
        quick = RUNTIME.split("fun nexusRetainedRatingSuggestion(", 1)[1].split("fun artworkRating(", 1)[0]
        self.assertLess(quick.index("owner.project().caption()?.let{return checked(it)}"),
                        quick.index("fun retained()"))
        full = RUNTIME.split("fun artworkRating(", 1)[1].split("fun lowRatingDeletionSuggestions(", 1)[0]
        for branch in ("if(ownerRating.permitsLegacy", "takeIf{ownerRating.permitsLegacy"):
            self.assertIn(branch, full)
        self.assertIn('retainedOwnerArtworkRating(database.readableDatabase,imageId,pinned.uri)==ownerEvidence', full)
        self.assertIn('"manual_score" to (manual ?: -1)', full)
        review = (FUSION / "FusionPreferenceReview.kt").read_text()
        self.assertIn('val legacyAutomatic=edition==CoreOwnerArtworkAnalysis.Selection.Unselected', review)
        self.assertIn('if(!legacyAutomatic||samples<ArtworkDeletionSuggestionPolicy.MIN_TRAINING_EXAMPLES)continue', review)
        self.assertIn('check(kept||selectedEdition()==edition)', review)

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
        observation = recover.split("val receipt = CoreOwnerArtworkEvidence.pending(",1)[1]
        self.assertLess(observation.index("== receipt.sourceRevision"),observation.index("publishRecoveredCoreStep("))
        self.assertIn('if (reviewed) 1 else 0',recover)

    def test_unsupported_native_original_retains_exact_referral_before_worker_checkpoint(self):
        route = RUNTIME.split('if (mime !in setOf("image/png","image/jpeg","image/webp")) {',1)[1]
        branch = route.split('port.analyze(',1)[0]
        self.assertLess(branch.index("if (retryReview != null)"), branch.index("completionPassOwner(generation,remember=true)"))
        self.assertLess(branch.index("database.writableDatabase.transaction"),branch.index("CoreAutomationCompletionStore.save"))
        self.assertLess(branch.index("recordProcessing("),branch.index("CoreAutomationCompletionStore.save"))
        self.assertLess(branch.index("markAutomationState("),branch.index("CoreAutomationCompletionStore.save"))
        self.assertIn("CoreAutomationCompletionStore.bindUnsupportedOwnerOriginal(revision,ref)",branch)
        recovery = RUNTIME.split("private fun pendingUnsupportedOwnerReferral(",1)[1].split(
            "private fun publishRecoveredCoreStep(",1)[0]
        for guard in ("CoreAutomationCompletionStore.pending(db,owner,before)",
                      "takeIf { it.reviewed }", "it.sha256 != null", "hasSourceConflict(image)",
                      "bindUnsupportedOwnerOriginal(revision,ref)", "pendingUnsupportedOwnerReferral(db,owner,before,selected.ref)",
                      "port.verify(selected.ref"):
            self.assertIn(guard,recovery)
        ledger = (FUSION / "CoreAutomationCompletionStore.kt").read_text()
        ddl = re.search(r'"""(\s*CREATE TABLE IF NOT EXISTS fusion_core_completion_receipt.*?)"""', ledger, re.S).group(1)
        query = re.search(r'"""(\s*SELECT r.image_id, r.revision.*?)"""', ledger, re.S).group(1)
        self.db.execute(ddl)
        self.db.executescript("""
            CREATE TABLE fusion_automation_state(image_id INT,state TEXT,pipeline_complete INT,organization_complete INT,needs_review INT);
            INSERT INTO fusion_automation_state VALUES (111,'review_pending',0,0,1);
        """)
        proof = "owner-unsupported-original-v1:" + self.rev + ":" + self.pin + ":8"
        self.db.execute("INSERT INTO fusion_core_completion_receipt VALUES (1,19,111,?,?,?,?,?,?,?,?,?)",
                        (proof, *self.before, *self.after))
        reopened = self.db.execute(query, (19, *self.before)).fetchone()
        self.assertEqual(reopened, (111, proof, *self.after, "review_pending"))
        self.assertIsNone(self.db.execute(query, (19, *self.after)).fetchone())
        self.assertIsNone(self.db.execute(query, (20, *self.before)).fetchone())
        self.db.execute("UPDATE fusion_automation_state SET state='pending' WHERE image_id=111")
        self.assertIsNone(self.db.execute(query, (19, *self.before)).fetchone())

    def test_duplicate_preflight_receipt_uses_worker_target_and_exact_pending_pair(self):
        preflight = RUNTIME.split("private fun automationImagePreflight(",1)[1].split(
            "internal fun queueExactComparison(",1)[0]
        self.assertIn("CoreAutomationCompletionStore.DuplicateLink(imageId,peerId,notice.id)",preflight)
        self.assertIn("check(pass.step.imageId == imageId)",preflight)
        self.assertIn("bindDuplicateReferral(link,notice.pairRevision,pass.producer)",preflight)
        duplicate = preflight.split("val notice=queueExactComparison",1)[1]
        self.assertLess(duplicate.index("if(!notice.pending)"),duplicate.index("saveDuplicateReferral(duplicate.imageId,notice)"))
        self.assertLess(duplicate.index("resolutionStore.markAutomationState("),
                        duplicate.index("saveDuplicateReferral(duplicate.imageId,notice)"))
        recovery = RUNTIME.split("private fun pendingDuplicateReferral(",1)[1].split(
            "private fun pendingUnsupportedOwnerReferral(",1)[0]
        for guard in ("!receipt.reviewed", "link.processedId != receipt.step.imageId",
                      "maxOf(link.processedId, link.peerId)", "readNexusRatingSource(db,firstId)",
                      "readNexusRatingSource(db,secondId)", "first.sha256 != second.sha256",
                      "hasSourceConflict(secondId)", "bindDuplicateReferral(link,revision,producer)",
                      'payload.opt("duplicate_of_image_id") == secondId'):
            self.assertIn(guard,recovery)
        method = RUNTIME.split("internal fun recoverAutomationCompletion(",1)[1].split(
            "private fun pendingDuplicateReferral(",1)[0]
        self.assertLess(method.index("primary.ref == verifiedPrimary"),method.index("duplicateProducer(primary.ref)"))
        self.assertLess(method.index("coreArtworkAuthorityCurrent(ticket)"),method.index("duplicateProducer(ticket)"))
        self.assertEqual(method.count("publishRecoveredCoreStep(generation,comparison,reviewed = true)"),2)
        query = re.search(r'"""(\s*SELECT image_uri,comparison_key,payload_json.*?)"""', recovery, re.S).group(1)
        self.db.execute("CREATE TABLE review_items(review_id INT,image_id INT,status TEXT,review_type TEXT,image_uri TEXT,comparison_key TEXT,payload_json TEXT)")
        self.db.executemany("INSERT INTO review_items VALUES(?,?,?,?,?,?,?)", (
            (24,120,"pending","duplicate_candidate","checked",self.rev,"{}"),
            (25,120,"approved","duplicate_candidate","checked",self.rev,"{}"),
            (26,120,"pending","visual_variant","checked",self.rev,"{}"),
        ))
        self.assertEqual(self.db.execute(query,(24,120)).fetchone(),("checked",self.rev,"{}"))
        # The worker attempted 111. Reading or replacing its own row must
        # not impersonate the notice canonically owned by member 120.
        for args in ((24,111),(25,120),(26,120),(27,120)):
            self.assertIsNone(self.db.execute(query,args).fetchone())

    def test_subjectless_review_survives_restart_but_legacy_orphan_retries(self):
        store = (FUSION / "FusionResolutionStore.kt").read_text()
        block = store.split("fun requeueLegacyReviewPendingWithoutSubjects()", 1)[1]
        where = block.split('"""', 2)[1]
        self.db.executescript("""
            CREATE TABLE fusion_automation_state(image_id INTEGER, state TEXT);
            CREATE TABLE fusion_image_subjects(image_id INTEGER);
            CREATE TABLE review_items(image_id INTEGER, status TEXT, review_type TEXT);
            INSERT INTO fusion_automation_state VALUES (1,'review_pending'),(2,'review_pending'),
                (3,'review_pending'),(4,'complete'),(5,'review_pending'),(6,'review_pending');
            INSERT INTO fusion_image_subjects VALUES (3);
            INSERT INTO review_items VALUES (1,'pending','owner_analysis_review'),
                (2,'approved','owner_analysis_review'),(5,'pending','unreadable_image'),
                (6,'pending','duplicate_candidate');
        """)
        self.assertEqual(self.db.execute("SELECT image_id FROM fusion_automation_state WHERE " +
                                         where + " ORDER BY image_id").fetchall(), [(2,), (6,)])

    def test_analysis_correction_requires_matching_visible_receipt_and_committed_filing(self):
        action = RUNTIME.split("fun updateReview(", 1)[1].split("fun knowledgeSummary(", 1)[0]
        self.assertIn('normalizedAction != "correct" || !currentOwnerReview(selected, payload)', action)
        correction = RUNTIME.split("private fun applyExactOwnerIdentity(", 1)[1].split("fun updateReview(", 1)[0]
        self.assertLess(correction.index("currentOwnerReviewSource(this, ticket)"), correction.index("applyReviewCorrection"))
        self.assertIn("database.writableDatabase.transaction", correction)
        self.assertLess(action.index("FusionOrganizationReceipt.committed"), action.index("completeReview"))
        self.assertIn('key == data["analysis_key"] && key == actionKey', RUNTIME)
        self.assertIn('resolutionStore.queueReview(imageId, "owner_analysis_review"', RUNTIME)
        self.assertIn("reviewed = !hasCompletedFiling(this,image,source)", RUNTIME)

    def test_file_can_only_observe_the_selected_clip_not_the_library(self):
        self.assertIn("NativePackage(packageFile, options.toString())", NATIVE)
        self.assertNotIn("openEmbedded(", NATIVE)
        self.assertIn('dependency.get("operation") == "conditionImage"', CONTRACT)
        self.assertIn('response.get("validatedPure") == true', CONTRACT)


if __name__ == "__main__":
    unittest.main()
