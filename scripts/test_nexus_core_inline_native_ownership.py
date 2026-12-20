"""Host regression for the actual SQLite ownership and dispatch predicates."""
import json
import pathlib
import re
import sqlite3
import unittest

AI = pathlib.Path(__file__).resolve().parents[1] / "fusion/src/main/java/com/ailm/android/runtime/ai"
REPO = (AI / "LocalAiRepository.kt").read_text()
SCHEMA = (AI / "LocalAiSchema.kt").read_text()
MODEL = (AI / "LocalAiContracts.kt").read_text()
SCHEDULER = (AI / "LocalAiRuntimePipeline.kt").read_text()
MANAGER = (AI / "LocalAiManager.kt").read_text()
TABLE = "ai_task_queue"
OWNER = {name: int(code) for name, code in re.findall(
    r"const val (LEGACY|BACKGROUND|INLINE_ARTWORK) = (\d+)", MODEL)}


def extract(text, pattern):
    return re.search(pattern, text, re.S).group(1)


def resolve(sql):
    sql = sql.replace("${LocalAiSchema.TABLE_TASK_QUEUE}", TABLE)
    for name, value in OWNER.items():
        sql = sql.replace("${AiTaskDispatchOwner." + name + "}", str(value))
    return (sql.replace("$legacy", str(OWNER["LEGACY"]))
            .replace("$inlineOwner", str(OWNER["INLINE_ARTWORK"]))
            .replace("$backgroundOwners", f'{OWNER["LEGACY"]},{OWNER["BACKGROUND"]}'))


class InlineOwnershipTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute(extract(SCHEMA, r'(CREATE TABLE \$\{ifNotExistsSql\}\$TABLE_TASK_QUEUE \(.*?\n\s*\))')
                        .replace("${ifNotExistsSql}$TABLE_TASK_QUEUE", TABLE))

    def insert(self, key, status, owner, payload=None, paused=False):
        self.db.execute(f"""INSERT INTO {TABLE}(task_id,task_type,status,dispatch_owner,
                    payload_json,pause_requested,priority,created_at_ms,updated_at_ms) VALUES(?,?,?,?,?,?,1000,1,1)""",
                        (key, "ocr", status, owner, json.dumps(payload or {}), paused))

    def runnable_rows(self, limit=100, after=None):
        frame = REPO.split("internal fun listRunnablePendingTasks(", 1)[1].split("fun getTask(", 1)[0]
        sql = extract(frame, r'val sql = """(.*?)"""')
        page = extract(frame, r'val continuation = if .*?else """(.*?)"""') if after else ""
        args = [1000]
        if after:
            priority, next_run, created, task_id = after
            args.extend((priority, priority, next_run, next_run, created, created, task_id))
        return self.db.execute(resolve(sql).replace("$continuation", page), (*args, limit)).fetchall()

    def pending(self):
        return [r[0] for r in self.runnable_rows()]

    def test_exact_keyset_reaches_the_ready_suffix_without_reopening_inline_tasks(self):
        owner = OWNER["BACKGROUND"]
        for n in range(13):
            self.insert(f"page-{n:02}", "pending", owner)
        self.insert("never-inline", "pending", OWNER["INLINE_ARTWORK"])
        self.insert("later", "pending", owner)
        self.db.execute(f"UPDATE {TABLE} SET next_run_at_ms=2000 WHERE task_id='later'")
        self.db.execute(f"UPDATE {TABLE} SET priority=900 WHERE task_id > 'page-07'")
        self.db.execute(f"UPDATE {TABLE} SET next_run_at_ms=100, created_at_ms=2 WHERE task_id='page-06'")
        expected = [r[0] for r in self.runnable_rows()]
        self.assertEqual(len(expected), 13)
        frontier, seen = None, []
        while rows := self.runnable_rows(4, frontier):
            self.assertLessEqual(len(rows), 4)
            seen.extend(r[0] for r in rows)
            cols = {item[1]: item[0] for item in self.db.execute(f"PRAGMA table_info({TABLE})")}
            last = rows[-1]
            frontier = tuple(last[cols[k]] for k in ("priority", "next_run_at_ms", "created_at_ms", "task_id"))
            self.assertLessEqual(len(seen), 13)
        self.assertEqual(seen, expected)

    def recover(self):
        migration = REPO.split("private fun retainLegacyInlineOwners(", 1)[1]
        migration_sql = resolve(extract(migration, r'"""(SELECT task_id,payload_json.*?)"""'))
        ownership_test = extract(MODEL, r'fun legacyInline.*?payload\["([^"]+)"\] == true')
        cursor = ""
        while page := self.db.execute(migration_sql, (cursor, ownership_test)).fetchall():
            for task, payload in page:
                if json.loads(payload).get(ownership_test) is True:
                    self.db.execute(f"UPDATE {TABLE} SET dispatch_owner=? WHERE task_id=? AND dispatch_owner=?",
                                    (OWNER["INLINE_ARTWORK"], task, OWNER["LEGACY"]))
            cursor = page[-1][0]

        repair = REPO.split("fun recoverInterruptedTasks(", 1)[1].split(
            "private fun retainLegacyInlineOwners(", 1)[0]
        for values, status in (("pausingValues", "paused"), ("retired", "cancelled"), ("runningValues", "pending")):
            predicate = resolve(extract(repair, rf'db.update\(LocalAiSchema.TABLE_TASK_QUEUE, {values},\s*"([^"]+)"'))
            self.db.execute(f"UPDATE {TABLE} SET status=? WHERE " + predicate, (status,))

    def test_cold_restart_retires_only_old_inline_execution(self):
        l, b, i = (OWNER[k] for k in ("LEGACY", "BACKGROUND", "INLINE_ARTWORK"))
        for key, status, owner, payload, paused in [
            ("legacy-core-pending", "pending", l, {"direct_automation_dispatch": True}, False),
            ("legacy-core-running", "running", l, {"direct_automation_dispatch": True}, False),
            ("current-inline-pending", "pending", i, {}, False),
            ("current-inline-running", "running", i, {}, False),
            ("current-inline-success", "succeeded", i, {}, False),
            ("legacy-core-owner-paused", "paused", l, {"direct_automation_dispatch": True}, False),
            ("inline-owner-paused", "running", i, {}, True),
            ("legacy-ordinary", "running", l, {"other": {"direct_automation_dispatch": True}}, False),
            ("legacy-not-inline", "pending", l, {"direct_automation_dispatch": "true"}, False),
            ("ordinary-running", "running", b, {}, False),
            ("ordinary-owner-paused", "running", b, {}, True),
            ("ordinary-neighbor", "pending", b, {"direct_automation_dispatch": True}, False),
            ("unknown", "running", 99, {}, False),
        ]:
            self.insert(key, status, owner, payload, paused)
        self.recover()
        states = dict(self.db.execute(f"SELECT task_id,status FROM {TABLE}"))
        for key in ("legacy-core-pending", "legacy-core-running", "current-inline-pending", "current-inline-running"):
            self.assertEqual(states[key], "cancelled", key)
        for key in ("inline-owner-paused", "legacy-core-owner-paused", "ordinary-owner-paused"):
            self.assertEqual(states[key], "paused", key)
        self.assertEqual(states["current-inline-success"], "succeeded")
        self.assertEqual(states["unknown"], "running")
        self.assertCountEqual(self.pending(), ["legacy-ordinary", "legacy-not-inline",
                                              "ordinary-running", "ordinary-neighbor"])
        self.recover()
        self.assertEqual(states, dict(self.db.execute(f"SELECT task_id,status FROM {TABLE}")))

    def test_inline_stage_cannot_be_pulled_by_background_before_its_owner_runs(self):
        self.insert("stage", "pending", OWNER["INLINE_ARTWORK"])
        self.insert("normal", "pending", OWNER["BACKGROUND"])
        self.insert("unknown", "pending", 99)
        self.assertEqual(self.pending(), ["normal"])
        claim = extract(REPO.split("fun markTaskRunning(", 1)[1], r'"(task_id = \? AND status = .*?dispatch_owner = \?)"')
        update = f"UPDATE {TABLE} SET status='running' WHERE " + claim
        self.assertEqual(self.db.execute(update, ("stage", OWNER["BACKGROUND"])).rowcount, 0)
        self.assertEqual(self.db.execute(update, ("stage", OWNER["INLINE_ARTWORK"])).rowcount, 1)
        self.assertEqual(self.db.execute(update, ("stage", OWNER["INLINE_ARTWORK"])).rowcount, 0)

    def test_startup_and_owner_dispatch_wiring(self):
        self.assertIn('addColumnIfMissing(db, TABLE_TASK_QUEUE, "dispatch_owner", "INTEGER NOT NULL DEFAULT 0")', SCHEMA)
        start = SCHEDULER.split("class LocalAiExecutionScheduler(", 1)[1].split("fun pause()", 1)[0]
        self.assertLess(start.index("ownerPaused = initialOwnerPause"), start.index("wake()"))
        self.assertLess(start.index("queue.recoverInterruptedTasks()"), start.index("wake()"))
        loop = SCHEDULER.split("private fun launchSchedulerLoop()", 1)[1]
        self.assertNotIn("recoverInterruptedTasks()", loop)
        self.assertIn("taskDispatcher.dispatch(task, inlineArtwork = true)", MANAGER)
        self.assertIn("inlineArtwork = true", MANAGER.split("val task = if (inlineAutomation)", 1)[1].split("} else", 1)[0])
        self.assertIn("if (!AiTaskDispatchOwner.isBackground(task)) return false",
                      REPO.split("fun resumePausedTask(", 1)[1].split("fun retryTask(", 1)[0])


    def test_exact_native_result_cannot_overwrite_a_different_attempt_or_owner(self):
        frame = REPO.split("internal fun settleSuccessfulDispatch(", 1)[1].split(
            "internal fun attachSuccessfulDispatchCache(", 1)[0]
        predicate = extract(frame, r'"(task_id = \? AND status = .running. AND session_id = \?.*?)"')
        update = f"UPDATE {TABLE} SET status='succeeded' WHERE " + predicate
        b, i = (OWNER[key] for key in ("BACKGROUND", "INLINE_ARTWORK"))
        for key, status, owner, session, attempt, changes in (
            ("exact", "running", b, "audit", 2, 1),
            ("other-session", "running", b, "new", 2, 0),
            ("other-attempt", "running", b, "audit", 3, 0),
            ("other-owner", "running", i, "audit", 2, 0),
            ("replacement-pending", "pending", b, "audit", 2, 0),
            ("owner-hold", "paused", b, "audit", 2, 0),
        ):
            self.insert(key, status, owner)
            self.db.execute(f"UPDATE {TABLE} SET session_id=?,retry_count=? WHERE task_id=?", (session, attempt, key))
            self.assertEqual(self.db.execute(update, (key, "audit", 2, b)).rowcount, changes, key)
        self.assertIn("db.beginTransactionNonExclusive()", frame)
        self.assertLess(frame.index('current.cancellationRequested -> "cancelled"'),
                        frame.index('current.pauseRequested -> "paused"'))
        self.assertIn('if (status == "succeeded") result + ("session_id" to sessionId)', frame)

    def test_explicit_native_retry_cannot_erase_a_new_running_or_controlled_record(self):
        retry = REPO.split("fun scheduleTaskRetry(", 1)[1].split("fun upsertCacheEntry(", 1)[0]
        sql = extract(retry, r'"(task_id = \? AND status = \?.*?)" \+\s*"([^"]+)"') + extract(
            retry, r'"(AND updated_at_ms = \? AND pause_requested = \? AND cancellation_requested = \?)"')
        update = f"UPDATE {TABLE} SET status='pending', session_id='' WHERE " + sql
        owner = OWNER["BACKGROUND"]
        for key, state, attempt, updated, paused, cancelled, changes in (
            ("exact", "failed", 0, 1, 0, 0, 1),
            ("claimed", "running", 0, 1, 0, 0, 0),
            ("newer-attempt", "failed", 1, 1, 0, 0, 0),
            ("newer-record", "failed", 0, 2, 0, 0, 0),
            ("paused-in-same-ms", "failed", 0, 1, 1, 0, 0),
            ("cancelled-in-same-ms", "failed", 0, 1, 0, 1, 0),
        ):
            self.insert(key, state, owner, paused=paused)
            self.db.execute(f"UPDATE {TABLE} SET session_id='original',retry_count=?,updated_at_ms=?,"
                            "cancellation_requested=? WHERE task_id=?", (attempt, updated, cancelled, key))
            self.assertEqual(self.db.execute(update, (key, "failed", 0, owner, 1, 0, 0)).rowcount, changes, key)
            saved = self.db.execute(f"SELECT session_id FROM {TABLE} WHERE task_id=?", (key,)).fetchone()[0]
            self.assertEqual(saved, "" if changes else "original", key)

    def test_queue_control_no_longer_reports_a_saved_result_as_paused_or_cancelled(self):
        for method in ("requestTaskPause", "requestTaskCancellation"):
            frame = REPO.split(f"fun {method}(", 1)[1].split("    fun ", 1)[0]
            predicate = extract(frame, r'"(task_id = \? AND status = .running.)"')
            self.insert(method, "succeeded", OWNER["BACKGROUND"])
            self.assertEqual(self.db.execute(f"UPDATE {TABLE} SET pause_requested=1 WHERE " + predicate,
                                             (method,)).rowcount, 0)
        frame = REPO.split("fun cancelPendingTask(", 1)[1].split("fun pausePendingTask(", 1)[0]
        predicate = extract(frame, r'"(task_id = \? AND status IN .*?)"')
        self.insert("closed-owner-hold", "paused", OWNER["BACKGROUND"])
        self.assertEqual(self.db.execute(f"UPDATE {TABLE} SET status='cancelled' WHERE " + predicate,
                                         ("closed-owner-hold",)).rowcount, 1)

    def test_native_result_is_durable_before_optional_artifact_cache(self):
        dispatcher = SCHEDULER.split("class LocalAiTaskDispatcher(", 1)[1].split(
            "class LocalAiExecutionScheduler(", 1)[0]
        self.assertEqual(dispatcher.count("publishSuccessfulResult(runningTask, sessionId,"), 3)
        self.assertNotIn("queue.markTaskCompleted(", dispatcher)
        self.assertLess(dispatcher.index("publishSuccessfulResult(runningTask, sessionId, runtimeResult)"),
                        dispatcher.index("executionCache.store(context, runtimeResult)"))
        self.assertIn("repository.attachSuccessfulDispatchCache(runningTask, sessionId, cache)", dispatcher)
        self.assertIn("repository.settleSuccessfulDispatch(task, sessionId,", dispatcher)
        attachment = REPO.split("internal fun attachSuccessfulDispatchCache(", 1)[1].split(
            "internal data class FailedDispatch", 1)[0]
        self.assertIn('it.result["session_id"] == sessionId', attachment)
        self.assertIn('it.finishedAtMs > 0L', attachment)

    def test_owner_pause_survives_startup_and_automation_queue_wakes(self):
        manager_start = MANAGER.split("fun initialize()", 1)[1].split("fun ", 1)[0]
        self.assertIn("queueOwnerPreferences().all[QUEUE_OWNER_PAUSE]", manager_start)
        self.assertIn("savedQueuePause != null && savedQueuePause != false", manager_start)
        owner_pause = MANAGER.split("fun pauseQueue()", 1)[1].split("fun listInstallRuns", 1)[0]
        self.assertIn("retainQueueOwnerPause(true)", owner_pause)
        self.assertIn("queueOwnerPreferences().edit().putBoolean(QUEUE_OWNER_PAUSE, paused).commit()", owner_pause)
        self.assertNotIn("repository.setSetting", owner_pause)
        owner_resume = MANAGER.split("fun resumeQueue()", 1)[1].split("internal fun wakeQueue", 1)[0]
        self.assertIn("retainQueueOwnerPause(false)", owner_resume)
        release = SCHEDULER.split("fun resumeAfterAutomation()", 1)[1].split("fun resume()", 1)[0]
        self.assertIn("wake()", release)
        self.assertNotIn("ownerPaused", release)
        self.assertNotIn("resume()", release)
        wake = SCHEDULER.split("fun wake()", 1)[1].split("fun enqueue(", 1)[0]
        self.assertIn("if (admitted) launchSchedulerLoop()", wake)
        self.assertGreaterEqual(wake.count("ownerPaused || automationExclusive || schedulerStarted"), 2)
        worker = (AI.parent.parent / "workers/SetupWorkers.kt").read_text()
        startup = worker.split("class InitialSetupWorker(", 1)[1].split("class ModelDownloadWorker", 1)[0]
        self.assertIn("StandaloneRuntime.wakeAiQueue()", startup)
        self.assertNotIn("StandaloneRuntime.resumeAiQueue()", startup)


if __name__ == "__main__":
    unittest.main()
