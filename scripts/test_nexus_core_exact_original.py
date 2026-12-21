"""Offline regression for the real Core page SQL and worker revision fence."""
import pathlib
import re
import sqlite3
import unittest

RUNTIME = pathlib.Path(__file__).resolve().parents[1] / "fusion/src/main/java/com/ailm/android"
RESOLUTION = (RUNTIME / "runtime/FusionResolutionStore.kt").read_text()
SOURCE = (RUNTIME / "runtime/StandaloneRuntime.kt").read_text()
STORE = (RUNTIME / "runtime/NexusArtworkCatalogStore.kt").read_text()
ORDER = (RUNTIME / "runtime/FusionArtworkOrder.kt").read_text()
POLICY = (RUNTIME / "runtime/AutomationSourcePolicy.kt").read_text()
COMPLETION = (RUNTIME / "runtime/CoreAutomationCompletionStore.kt").read_text()
VISUAL = (RUNTIME / "runtime/VisualStageCheckpoint.kt").read_text()
WORKER = (RUNTIME / "workers/SetupWorkers.kt").read_text()
ADMISSION = (RUNTIME / "workers/AutomationAdmission.kt").read_text()


def capture(pattern, text):
    return re.search(pattern, text, re.S).group(1)


SCOPE = capture(r'val ELIGIBLE_SCOPE = """(.*?)"""', STORE)
CURRENT = capture(r'val currentFingerprint="""(.*?)"""', ORDER).replace(
    "$observed", capture(r'val observed="([^"]+)"', ORDER))
JOIN = capture(r'val joins = if \(forceAll && !failedOnly\) "" else """(.*?)"""', RESOLUTION)
JOIN = JOIN.replace("${FusionDatabaseSchema.TABLE_IMAGE_FINGERPRINTS}", "fusion_image_fingerprints")
AFTER = capture(r'return "(\(i.imported_order>=\? AND.*?)"', POLICY)
PREFIXES = re.findall(r'"([^"]+)"', capture(r'val CLOUD_PREFIXES = listOf\((.*?)\n    \)', POLICY))
PREFIX_SQL = capture(r'"(SUBSTR\(COALESCE\(i.uri,.*?)"', POLICY)
CLOUD = "(" + " OR ".join(PREFIX_SQL.replace("${prefix.length}", str(len(prefix))).replace("$prefix", prefix)
                           for prefix in PREFIXES) + ")"
PAGE = capture(r'val sql = """(.*?)"""', RESOLUTION.split("fun automationImageBatch(", 1)[1])
PIN = capture(r'"""(SELECT i\.uri,.*?)"""', SOURCE.split("fun nexusRatingSource(", 1)[1])
PIN = PIN.replace("${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}", SCOPE).replace(
    "${FusionArtworkOrder.currentFingerprint}", CURRENT)
COUNT = capture(r'"(SELECT COUNT\(\*\) FROM images i \$joins.*?)"', RESOLUTION)
PREDICATES = {
    "pending": capture(r'else -> """(.*?)"""', RESOLUTION.split("fun eligibleAutomationRows(", 1)[1]),
    "all": capture(r'forceAll -> "([^"]+)"', RESOLUTION),
    "failed": capture(r'failedOnly -> "([^"]+)"', RESOLUTION),
}


class CoreExactOriginalTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            CREATE TABLE images(image_id INTEGER PRIMARY KEY,imported_order INTEGER,uri TEXT,size_bytes INTEGER,
                modified_at_ms INTEGER,last_modified_ms INTEGER,scanned_at_ms INTEGER,active INTEGER,folder_uri TEXT);
            CREATE TABLE fusion_image_fingerprints(image_id INTEGER PRIMARY KEY,sha256 TEXT,source_size_bytes INTEGER,
                source_modified_ms INTEGER,updated_at_ms INTEGER);
            CREATE TABLE fusion_automation_state(image_id INTEGER PRIMARY KEY,state TEXT,updated_at_ms INTEGER,
                source_modified_at_ms INTEGER);
            CREATE TABLE library_folders(folder_uri TEXT PRIMARY KEY,enabled INTEGER);
        """)
        for schema in re.findall(r'db.execSQL\("""(CREATE TABLE .*?)"""\)', STORE, re.S):
            self.db.execute(schema)
        self.db.execute("INSERT INTO nexus_artwork_catalog_accounts(account,authorized) VALUES('a',1)")
        self.db.executemany("INSERT INTO images VALUES (?,15,?,4096,25,25,27,1,?)", [
            (8, "content://com.asterion.nexus.terabox.documents/document/saved", "cloud"),
            (9, "file:///already-checked.jpg", "local"),
            (10, "content://com.asterion.nexus.terabox.documents/document/complete", "cloud"),
            (11, "file:///pending.jpg", "local"),
            (12, "content://com.openlocal.office.terabox.documents/document/donor", "cloud"),
            (14, "file:///disabled.jpg", "disabled"),
        ])
        self.db.executemany(
            "INSERT INTO nexus_artwork_catalog_bindings(image_id,account,path,remote_id,checksum) VALUES(?,'a',?,?,?)",
            [(8, "/saved", 900, "ab" * 16), (10, "/complete", 901, "cd" * 16)])
        self.db.executemany("INSERT INTO fusion_automation_state VALUES (?,?,27,25)",
                            [(8, "retry_required"), (9, "retry_required"), (10, "complete")])
        self.db.execute("INSERT INTO fusion_image_fingerprints VALUES(10,?,4096,25,27)", ("e1" * 32,))
        self.db.execute("INSERT INTO library_folders VALUES('disabled',0)")
        self.db.commit()

    def exact(self, image_id):
        return self.db.execute(PIN, (image_id,)).fetchone()

    def deliverable(self, mode, independent=None, outage=False):
        if outage:
            where, args = AFTER + " AND NOT " + CLOUD, (15, 15, 15, independent)
        else:
            where, args = AFTER, (15, 15, 15, 7)
            if independent is not None:
                where, args = where + " AND (" + CLOUD + " OR " + AFTER + ")", args + (15, 15, 15, independent)
        predicate = "(" + PREDICATES[mode] + ") AND (" + SCOPE + ")"
        sql = PAGE.replace("$extra", "").replace("$joins", "" if mode == "all" else JOIN).replace("$predicate", predicate)
        sql = sql.replace("${selection.where}", where).replace("${FusionArtworkOrder.currentFingerprint}", CURRENT)
        rows = self.db.execute(sql, args + (64,)).fetchall()
        if not outage:
            count = COUNT.replace("$joins", "" if mode == "all" else JOIN)
            count = count.replace("$predicate", predicate).replace("$cursor", " AND " + where)
            self.assertEqual(self.db.execute(count, args).fetchone()[0], len(rows))
        return rows

    def test_partial_account_page_retains_only_checked_cloud_and_independent_rows(self):
        scope = "8776bc15-aa64-4cb7-b7bc-51ff0d451df8"
        self.db.execute("INSERT INTO nexus_artwork_catalog_accounts(account,authorized) VALUES(?,1)", (scope,))
        self.db.execute("UPDATE nexus_artwork_catalog_bindings SET account=? WHERE image_id=8", (scope,))
        account = POLICY.split("fun checkedAccountSelection(", 1)[1].split("fun isCloud(", 1)[0]
        clause = capture(r'return Selection\("(.*?)", arrayOf\(members\)', account)
        clause = re.sub(r'"\s*\+\s*"', '', clause).replace("$cloudClause", "NOT " + CLOUD + " OR")
        sql = PAGE.replace("$joins", JOIN).replace("$predicate", "(" + PREDICATES["pending"] + ") AND (" + SCOPE + ")")
        sql = sql.replace("${selection.where}", AFTER).replace("${FusionArtworkOrder.currentFingerprint}", CURRENT)
        sql = sql.replace("$extra", " AND " + clause)
        def page(member):
            return [r[0] for r in self.db.execute(sql, (15, 15, 15, 7, "|" + member + "|", 64))]
        self.assertEqual(page(scope), [8, 9, 11])
        self.assertEqual(page(scope[:-1] + "0"), [9, 11])
        self.db.execute("UPDATE nexus_artwork_catalog_accounts SET authorized=0 WHERE account=?", (scope,))
        self.assertEqual(page(scope), [9, 11])

    def test_exact_page_detects_same_uri_replacement_before_native_admission(self):
        before = self.deliverable("failed")[0]
        self.assertEqual(before[2:], self.exact(8))
        # Commit a new binding between the completed page read and worker pin.
        self.db.execute("UPDATE nexus_artwork_catalog_bindings SET checksum=? WHERE image_id=8", ("ef" * 16,))
        self.db.commit()
        current = self.exact(8)
        self.assertEqual(before[2:5], current[:3])  # old URI/size/time comparison would still accept
        self.assertNotEqual(before[2:], current)
        after = self.deliverable("failed")[0]       # the same retained cursor finds the new row
        self.assertEqual(before[:3], after[:3])
        self.assertEqual(after[2:], current)

    def test_raced_revocation_leaves_independent_suffix_and_respects_saved_modes(self):
        expectations = {"pending": [8, 11, 12], "all": [8, 10, 11, 12], "failed": [8]}
        for mode, expected in expectations.items():
            with self.subTest(mode=mode):
                rows = self.deliverable(mode, independent=9)
                self.assertEqual([row[0] for row in rows], expected)
                self.assertEqual([row[0] for row in self.deliverable(mode, 9, outage=True)],
                                 [] if mode == "failed" else [11])
        self.db.execute("UPDATE nexus_artwork_catalog_accounts SET authorized=0 WHERE account='a'")
        self.db.commit()
        self.assertIsNone(self.exact(8))
        for mode in expectations:
            self.assertEqual([row[0] for row in self.deliverable(mode, independent=9)],
                             [] if mode == "failed" else [11, 12])

    def test_known_staged_digest_conflict_uses_exact_durable_integrity_hold(self):
        frame = SOURCE.split("val digestMismatch =", 1)[1].split("val sourceReadyAt", 1)[0]
        self.assertLess(frame.index("cleanupPreparedRemoteImage"), frame.index("commitOwnedResult"))
        self.assertLess(frame.index("if (!sourceStillCurrent) return interruptedAutomationResult()"),
                        frame.index("if (sourceStage != null && (stagedRemote == null || digestMismatch))"))
        self.assertIn("if (digestMismatch) AutomationSourcePolicy.INTEGRITY", frame)
        exact_receipt = frame.split("commitOwnedResult", 1)[1]
        self.assertLess(exact_receipt.index("nexusRatingSource(imageId) != admission"),
                        exact_receipt.index("resolutionStore.markAutomationState("))
        self.assertIn('"automation_state" to "retry_required", "automation_skipped" to 1', exact_receipt)
        self.assertNotIn('"status" to "source_identity_conflict"', frame)

    def test_native_handoff_cannot_reopen_or_consume_displaced_stage(self):
        workflow = SOURCE.split("val preparedBase = prepareAiPipelinePayload(", 1)[1]
        entry = workflow.split("val classifierResponse = runVisualStage", 1)[0]
        self.assertIn("VerifiedAutomationInput(input.uri, stagedRemote, input.bytes)", entry)
        self.assertIn('"status" to "verified_stage_unavailable"', entry)
        self.assertIn("CoreArtworkFallbackPolicy.TASK_AUTHORITY to ticket.encode()", entry)
        missing_model = entry.split("val nativeTagger = resolvedNativeTaggerModel(fallback) ?: run {", 1)[1]
        self.assertLess(missing_model.index("cleanupPreparedRemoteImage(preparedBase)"),
                        missing_model.index("return holdForCoreAnalysis("))
        self.assertIn("if (!runCurrent()) return interruptedAutomationResult()", entry)
        prepare = SOURCE.split("private data class VerifiedAutomationInput", 1)[1].split(
            "private fun applyPipelineSideEffects", 1)[0]
        self.assertIn('image?.get("uri")?.toString() != exactInput.uri) return null', prepare)
        verified, generic = prepare.split("} else if (requiresAiStaging(originalUri))", 1)
        self.assertNotIn("materializeRemoteImageForAi(", verified)
        self.assertIn("materializeRemoteImageForAi(", generic)

    def test_preflight_holds_exact_staged_pin_through_sqlite_publication(self):
        frame = SOURCE.split("private fun automationImagePreflight(", 1)[1].split(
            "private fun automationFingerprintSourceChanged(", 1)[0]
        self.assertLess(frame.index("expected.matchesRevision(it)"), frame.index("ImageFingerprinting.inspectLocal("))
        self.assertLess(frame.index("transaction(exclusive = false)"), frame.index("val current = nexusRatingSource(imageId)"))
        self.assertLess(frame.index("!sameBytes"), frame.index("applyAutomationImageInspection("))
        self.assertIn("VisualStageCheckpoint.open(database, imageId, input.sha256", SOURCE)

        uri = "file:nexus-preflight-race?mode=memory&cache=shared"
        core = sqlite3.connect(uri, uri=True, timeout=0)
        catalogue = sqlite3.connect(uri, uri=True, timeout=0)
        self.addCleanup(core.close)
        self.addCleanup(catalogue.close)
        self.db.backup(core)
        prior = core.execute(PIN, (8,)).fetchone()
        core.execute("BEGIN IMMEDIATE")
        self.assertEqual(core.execute(PIN, (8,)).fetchone(), prior)
        changed = "UPDATE nexus_artwork_catalog_bindings SET checksum=? WHERE image_id=8"
        with self.assertRaisesRegex(sqlite3.OperationalError, "locked"):
            catalogue.execute(changed, ("bc" * 16,))
        catalogue.rollback()
        core.execute("INSERT INTO fusion_image_fingerprints VALUES(8,?,4096,25,27)", ("a1" * 32,))
        core.commit()
        self.assertEqual(core.execute(PIN, (8,)).fetchone()[3], "a1" * 32)
        with catalogue:
            catalogue.execute(changed, ("bc" * 16,))
            # Simulate the catalogue retiring the earlier fingerprint.
            catalogue.execute("UPDATE fusion_image_fingerprints SET source_modified_ms=-1 WHERE image_id=8")
        replacement = core.execute(PIN, (8,)).fetchone()
        self.assertEqual(replacement[7], "bc" * 16)
        self.assertIsNone(replacement[3])

    def test_storage_errors_reach_the_worker_before_image_accounting(self):
        manager = (RUNTIME / "runtime/ai/LocalAiManager.kt").read_text()
        pipeline = (RUNTIME / "runtime/ai/LocalAiRuntimePipeline.kt").read_text()
        enrichment = (RUNTIME / "runtime/AutomationInferenceBudget.kt").read_text()
        direct = manager.split("val directError = runCatching", 1)[1]
        self.assertLess(direct.index("if (directError is SQLiteException) throw directError"),
                        direct.index("executionScheduler.cancelTask"))
        self.assertIn("if (error is SQLiteException) throw error",
                      pipeline.split("class DefaultLocalAiRuntimeGateway(", 1)[1].split(
                          "class LocalAiExecutionQueue(", 1)[0])
        self.assertIn("if (inlineArtwork && e is SQLiteException) throw e", pipeline)
        self.assertIn("if (inlineArtwork && error is SQLiteException) throw error", pipeline)
        self.assertLess(enrichment.index("catch (storage: SQLiteException) { throw storage }"),
                        enrichment.index("catch (failure: Exception)"))
        subjects = SOURCE.split("private fun classifyDetectedSubjects(", 1)[1].split(
            "fun runMetadataExtractionPipeline(", 1)[0]
        self.assertEqual(subjects.count("catch (storage: SQLiteException)"), 2)
        self.assertEqual(subjects.count("error is SQLiteException"), 2)
        attempt = WORKER.split("for (candidate in batch)", 1)[1].split("processed++", 1)[0]
        self.assertLess(attempt.index("throw database"), attempt.index("recordAutomationException("))
        self.assertIn('if (stored == -1L) throw SQLiteException("Could not persist artwork processing outcome.")',
                      RESOLUTION)

    def test_source_wait_uses_the_exact_delayed_child_without_blocking_owner_control(self):
        wait = WORKER.split("suspend fun waitForSource(", 1)[1].split("fun requestNextDiscovery()", 1)[0]
        self.assertLess(wait.index('status("queued"'), wait.index("runInterruptible(Dispatchers.IO)"))
        self.assertLess(wait.index("retryAtMs = sourceRetryAt"), wait.index("appendCurrentPass("))
        self.assertIn("appendCurrentPass(applicationContext, generation, forceAll, delayMillis", wait)
        self.assertIn("val nextStreak = if (cloudHold) streak + 1 else 0", wait)
        self.assertLess(wait.index("wakeDelayMs = delayMillis, wakeStreak = nextStreak"),
                        wait.index("appendCurrentPass("))
        self.assertIn("sourceWaitStreak = nextStreak", wait)
        restore = ADMISSION.split("internal fun restoreLostWorker(", 1)[1].split(
            "internal fun retryHeldSource(", 1)[0]
        self.assertIn("AutomationStartPolicy.canRestoreWorker", restore)
        self.assertIn("AutomationSourcePolicy.recoverSourceWork(status, System.currentTimeMillis())", restore)
        self.assertIn("saved[\"force_all\"] == true, wake.delayMs", restore)
        self.assertIn("sourceWaitStreak = wake.nextStreak", restore)
        progress = SOURCE.split("fun updateAutomationStatus(", 1)[1].split("fun runKnowledgePackExecution(", 1)[0]
        self.assertIn("require(state.status == \"queued\" && !modelWait", progress)
        self.assertLess(progress.index("putLong(AUTOMATION_SOURCE_WAKE_AT_KEY, Math.addExact(now, sourceWakeDelayMs))"),
                        progress.index(".commit()"))
        control = SOURCE.split("private fun automationControlEditor(", 1)[1].split("fun prepareAutomationRun(", 1)[0]
        self.assertIn(".remove(AUTOMATION_SOURCE_WAKE_AT_KEY)", control)
        self.assertIn(".remove(AUTOMATION_SOURCE_WAKE_STREAK_KEY)", control)
        after_dispatch = wait.split("appendCurrentPass(", 1)[1]
        self.assertNotIn("Result.retry()", after_dispatch)
        self.assertIn("requestContinuationRecovery(generation, successor)", after_dispatch)
        self.assertNotIn("registerAutomationWork", wait)
        self.assertNotIn("enqueueUniqueWork", wait)
        exact = ADMISSION.split("private fun enqueueConfirmed(", 1)[1]
        self.assertIn("setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)", exact)
        self.assertIn("input.putInt(LibraryAutomationWorker.SOURCE_WAIT_STREAK, sourceWaitStreak)", exact)
        self.assertLess(exact.index("}) return Outcome.SUPERSEDED"),
                        exact.index("checkNotNull(operation).result.get("))
        self.assertIn("getWorkInfoById(request.id)", exact)
        self.assertIn("persisted.id != request.id", exact)
        notice = SOURCE.split("internal fun updateAutomationSourceWaitNotice(", 1)[1].split("    /**", 1)[0]
        self.assertIn("automationRuns.mutate(expected)", notice)
        self.assertIn("waitingReason(automationProgress()) != reason", notice)
        self.assertEqual(notice.count(".put"), 1)
        self.assertIn(".putString(AUTOMATION_MESSAGE_KEY, message)", notice)

    def test_visual_checkpoint_writes_share_the_force_all_owner_fence(self):
        opening = SOURCE.split("val checkpoint = VisualStageCheckpoint.open(", 1)[1].split(
            "val classifierResponse = runVisualStage(", 1)[0]
        self.assertIn("sourceCurrent = ::runCurrent", opening)
        self.assertIn("commitOwnedResult { operation() }", opening)
        owned = SOURCE.split("fun <T> commitOwnedResult(", 1)[1].split("fun fallbackCurrent", 1)[0]
        self.assertIn("withCoreArtworkAuthority(ticket)", owned)
        self.assertIn("if (Thread.currentThread().isInterrupted) null else action()", owned)
        fence = SOURCE.split("internal fun <T> withCoreArtworkAuthority(", 1)[1].split(
            "internal fun coreArtworkAuthorityCurrent(", 1)[0]
        self.assertIn("automationRuns.inspect", fence)
        self.assertLess(fence.index("state.isCurrent(ticket.generation)"), fence.index("action()"))
        self.assertLess(fence.index("CoreArtworkFallbackPolicy.permits(ticket"), fence.index("action()"))
        force_all = SOURCE.split("fun prepareAutomationRun(", 1)[1].split("fun requestAutomationPause(", 1)[0]
        self.assertLess(force_all.index("automationRuns.begin(expectedGeneration, expectedStatus)"),
                        force_all.index('delete("fusion_visual_checkpoints"'))
        save = VISUAL.split("fun save(", 1)[1].split("fun finish(", 1)[0]
        self.assertLess(save.index("payload.toString()"), save.index("mutateOwned {"))
        self.assertLess(save.index("mutateOwned {"), save.index("transaction(exclusive = false)"))
        self.assertLess(save.index("if (!sourceCurrent()) return@transaction"), save.index("insertWithOnConflict("))
        finish = VISUAL.split("fun finish(", 1)[1]
        self.assertLess(finish.index("mutateOwned {"), finish.index("db.writableDatabase.delete("))
        # Reading the exact earlier evidence remains possible after Resume.
        read = VISUAL.split("fun read(", 1)[1].split("fun save(", 1)[0]
        self.assertNotIn("generation", read)
        self.assertIn("WHERE image_id=? AND stage=? AND revision=?", read)

    def test_known_local_staging_pressure_does_not_consume_the_original(self):
        staging = SOURCE.split("private fun stageAiImageSource(", 1)[1].split(
            "private fun materializeRemoteImageForAi(", 1)[0]
        self.assertEqual(staging.count("failed(AutomationSourcePolicy.STAGING_STORAGE)"), 2)
        self.assertLess(staging.index("if (available > 0"), staging.index("val sourceStream ="))
        hold = SOURCE.split("if (sourceStage != null &&", 1)[1].split("val sourceReadyAt", 1)[0]
        self.assertLess(hold.index("if (errorCode == AutomationSourcePolicy.STAGING_STORAGE) return"),
                        hold.index("commitOwnedResult"))
        no_attempt = hold.split("if (errorCode == AutomationSourcePolicy.STAGING_STORAGE) return", 1)[1].split(
            "// A confirmed network outage", 1)[0]
        self.assertNotIn("automation_skipped", no_attempt)
        self.assertNotIn("markAutomationState", no_attempt)
        worker = WORKER.split("if (outcome == AutomationStartPolicy.ImageOutcome.INTERRUPTED)", 1)[1].split(
            "processed++", 1)[0]
        self.assertIn("storageWait && outage.isNotEmpty()) return waitForSource(outage)", worker)
        self.assertLess(worker.index("return Result.retry()"), worker.index("skipped++"))
        self.assertNotIn("saveCursor = true", worker)

    def test_fast_check_stops_on_exact_successor_without_assuming_missing_work(self):
        recovery = ADMISSION.split("suspend fun recoverContinuation(", 1)[1].split(
            "enum class Continuation", 1)[0]
        self.assertIn("it.id == successor }) return@withAutomationAdmission Outcome.QUEUED", recovery)
        self.assertIn("live.none { it.id == predecessor }", recovery)
        self.assertLess(recovery.index("if (live.isNotEmpty())"), recovery.index("restoreLostWorker("))
        self.assertIn("val current = pending() ?: return@withAutomationAdmission Outcome.SUPERSEDED", recovery)
        self.assertIn("onRequest(request.id)", ADMISSION)
        proof = WORKER.split("private fun requestContinuationRecovery(", 1)[1].split("private fun nativeResourcePressure", 1)[0]
        self.assertIn(".putString(CONTINUATION_PREDECESSOR, id.toString())", proof)
        self.assertIn("proof.putString(CONTINUATION_SUCCESSOR, successor.toString())", proof)

    def test_native_queue_drain_stays_in_the_worker_cancellation_scope(self):
        manager = (RUNTIME / "runtime/ai/LocalAiManager.kt").read_text()
        drain = manager.split("suspend fun awaitAutomationQueueIdle", 1)[1].split("fun resumeQueue", 1)[0]
        self.assertIn("executionScheduler.awaitAutomationIdle(timeoutMs, keepWaiting)", drain)
        self.assertNotIn("runBlocking", drain)
        preflight = WORKER.split("val backgroundIdle = withContext(Dispatchers.IO)", 1)[1].split(
            "val startedAt", 1)[0]
        self.assertIn("!isStopped && StandaloneRuntime.automationRunIsCurrent(generation)", preflight)
        self.assertLess(preflight.index("return Result.success()"), preflight.index("if (!backgroundIdle)"))

    def test_watchdog_receipt_does_not_hold_owner_control(self):
        watchdog = WORKER.split("private suspend fun scheduleDeferredRecovery(", 1)[1].split(
            "private suspend fun safeForeground", 1)[0]
        self.assertIn("watchdog = enqueueRecovery(applicationContext)", watchdog)
        self.assertLess(watchdog.index("}) return false"), watchdog.index("runInterruptible(Dispatchers.IO)"))
        self.assertLess(watchdog.index("accepted.result.get("),
                        watchdog.index("return StandaloneRuntime.automationRunIsCurrent(generation)"))
        self.assertNotIn("ensureRecoveryScheduled(applicationContext)", watchdog)
        self.assertEqual(WORKER.count("if (!scheduleDeferredRecovery(generation)) return Result.success()"), 1)

    def test_completed_native_row_has_one_receipt_after_crash_before_saved_cursor(self):
        # Original 11 completed in Fusion while SharedPreferences still names
        # the previous image. Ordinary SQL omits it; force-all sees it again.
        for column in ("pipeline_complete", "organization_complete", "needs_review"):
            self.db.execute(f"ALTER TABLE fusion_automation_state ADD COLUMN {column} INTEGER DEFAULT 0")
        self.db.execute("INSERT INTO fusion_automation_state VALUES (11,'complete',27,25,1,1,0)")
        self.db.execute("INSERT INTO fusion_image_fingerprints VALUES(11,?,4096,25,27)", ("a4" * 32,))
        self.assertNotIn(11, [r[0] for r in self.deliverable("pending")])
        self.assertIn(11, [r[0] for r in self.deliverable("all")])
        schema = capture(r'"""(\s*CREATE TABLE IF NOT EXISTS fusion_core_completion_receipt.*?)"""', COMPLETION)
        self.db.execute(schema)
        sql = capture(r'"""(\s*SELECT r.image_id, r.revision,.*?)"""', COMPLETION)
        def pending(pass_owner, before):
            return self.db.execute(sql, (pass_owner, *before)).fetchone()
        before = (15, 8, 15, 9)
        after = (15, 8, 15, 11)
        revision = "f1" * 32
        self.db.execute("INSERT INTO fusion_core_completion_receipt VALUES (1,18,11,?,?,?,?,?,?,?,?,?)",
                        (revision, *before, *after))
        self.assertEqual(pending(18, before), (11, revision, *after, "complete"))
        self.assertIsNone(pending(18, after))  # committing the saved cursor consumes, no delete race
        self.assertIsNone(pending(18, (15, 8, 15, 8)))  # the other cursor is part of ownership
        self.assertIsNone(pending(19, before))  # a different pass cannot claim the exact old receipt
        # A non-reset Resume at generation 20 uses the saved pass owner 18.
        # Only the independent suffix moved while the cloud cursor held.
        retained = pending(18, before)
        self.assertIsNotNone(retained)
        main_order, main_id, independent_order, independent_id = retained[2:6]
        self.assertEqual((main_order, main_id), before[:2])
        self.assertEqual((independent_order, independent_id), after[2:])
        self.assertIsNone(pending(18, (main_order, main_id, independent_order, independent_id)))
        self.db.execute("UPDATE images SET imported_order=16 WHERE image_id=11")
        self.assertIsNone(pending(18, before))
        self.db.execute("UPDATE images SET imported_order=15 WHERE image_id=11")
        self.db.execute("UPDATE fusion_automation_state SET needs_review=1 WHERE image_id=11")
        self.assertIsNone(pending(18, before))
        handoff = SOURCE.split("internal fun recoverAutomationCompletion(", 1)[1].split(
            "fun updateAutomationStatus(", 1)[0]
        self.assertIn("return automationRuns.mutate(generation)", handoff)
        self.assertIn("completionPassOwner(generation) ?: return@mutate", handoff)
        self.assertIn("CoreAutomationCompletionStore.pending(this, completionOwner, before)", handoff)
        start = SOURCE.split("fun prepareAutomationRun(", 1)[1].split("fun requestAutomationPause(", 1)[0]
        self.assertIn("if (resetCheckpoint) editor\n                .putLong(AUTOMATION_COMPLETION_PASS_KEY, state.generation)", start)
        owner = SOURCE.split("private fun completionPassOwner(", 1)[1].split("internal fun recoverAutomationCompletion(", 1)[0]
        self.assertIn("it in 0L..generation", owner)
        self.assertIn("if (!remember) return null", owner)
        self.assertIn("check(prefs.edit().putLong(AUTOMATION_COMPLETION_PASS_KEY, generation).commit())", owner)
        self.assertLess(handoff.index("AutomationSourcePolicy.waitingReason(old)"), handoff.index("updateAutomationStatus("))
        publication = SOURCE.split('val sourceCleanupPending = organization["source_cleanup_pending"] == true', 1)[1]
        publication = publication.split("val finalCanonicalIds =", 1)[0]
        self.assertLess(publication.index("database.writableDatabase.transaction(exclusive = false)"),
                        publication.index("resolutionStore.markAutomationState("))
        self.assertLess(publication.index("completionPassOwner(generation, remember = true)"),
                        publication.index("database.writableDatabase.transaction(exclusive = false)"))
        self.assertLess(publication.index("resolutionStore.resolveAutomationReviews(imageId)"),
                        publication.index("CoreAutomationCompletionStore.save("))
        self.assertIn("published.account == input.account && published.remoteId == input.remoteId", publication)
        self.assertIn("CoreAutomationCompletionStore.bindRevision(revision, ticket, reviewed = referred)", publication)
        self.assertLess(handoff.index("if (!coreArtworkAuthorityCurrent(ticket))"), handoff.index("updateAutomationStatus("))
        self.assertLess(handoff.index("receipt.revision != CoreAutomationCompletionStore.bindRevision(revision, ticket, reviewed = receipt.reviewed)"),
                        handoff.index("updateAutomationStatus("))

    def test_worker_guards_actual_dispatch_and_retry_before_accounting(self):
        body = WORKER.split("for (candidate in batch)", 1)[1].split("processed++", 1)[0]
        self.assertLess(body.index("!candidate.original.matchesRevision(selected)"),
                        body.index("runAutomationOriginal("))
        self.assertIn('outcome["status"] == "source_identity_conflict"', body)
        self.assertIn("!selected.matchesRevision(StandaloneRuntime.nexusRatingSource(imageId))", body)
        admission = SOURCE.split("internal fun runAutomationOriginal(", 1)[1].split("fun runSelectedArtworkWorkflow(", 1)[0]
        self.assertIn('val stageMissing = result["status"] == "verified_stage_unavailable"', admission)
        self.assertLess(admission.index('return@transaction mapOf<String, Any>("ok" to false, "status" to "catalogue_row_displaced")'),
                        admission.index('resolutionStore.recordProcessing('))
        self.assertIn('markAutomationState(imageId, "retry_required", false, false, true, message)', admission)
        retry = body.split('if (result["status"] == "catalogue_row_displaced")',
                           1)[1].split("val cloud", 1)[0]
        self.assertIn("return waitForSource(outage)", retry)
        self.assertIn("return Result.retry()", retry)
        self.assertNotIn("saveCursor", retry)
        self.assertNotIn("pass.advance", retry)


if __name__ == "__main__":
    unittest.main()
