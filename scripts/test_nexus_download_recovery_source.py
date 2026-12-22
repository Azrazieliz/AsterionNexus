"""Exercise the actual scoped recovery SQL in temporary SQLite; no providers."""
from pathlib import Path
import re
import sqlite3
import unittest

BASE = Path(__file__).resolve().parents[1] / "app/src/main/java"
VIDEO = BASE / "com/asterion/videoflow"
NEXUS = BASE / "com/asterion/nexus"

class NexusDownloadRecoverySource(unittest.TestCase):
    def test_both_confirmed_ui_resume_actions_rearm_the_selected_gallery_ledger(self):
        downloads = (NEXUS / "NexusUnifiedWorkspace.kt").read_text()
        dialog = downloads.split("pendingPower?.let{enable->", 1)[1].split("if(showCounts)", 1)[0]
        self.assertIn("AppPower.set(ctx.applicationContext,enable)", dialog)
        add = (NEXUS / "NexusPremiumHomeActivity.kt").read_text()
        dialog = add.split("if(resumePower)AlertDialog(", 1)[1].split("var module by remember", 1)[0]
        self.assertIn("AppPower.set(app,true)", dialog)
        self.assertIn("This link won’t be submitted automatically", dialog)
        legacy = BASE / "com/azrael/pixivdumpsync"
        power = (legacy / "AppPower.kt").read_text()
        self.assertIn("if(resume?.wasPaused==true)step{", power)
        self.assertIn("GalleryRequestLedger.recoverAfterExplicitResume(app,permit)", power)
        self.assertNotIn("recoverAfterExplicitResume", (legacy / "AcquisitionBootstrap.kt").read_text())

    def test_late_failure_cannot_resurrect_a_pause_or_steal_a_new_attempt(self):
        src = (VIDEO / "VideoDb.kt").read_text()
        body = src.split("internal fun failClaim(",1)[1].split("/** Durable due-time",1)[0]
        sql = re.search(r'compileStatement\(\s*"""(.*?)"""', body, re.S).group(1)
        schema = re.search(r'db.execSQL\("(CREATE TABLE videos.*?)"\)',src).group(1)
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.execute(schema)
        original = "https://neutral.invalid/asset-a"
        db.execute("INSERT INTO videos(id,url,title,state,lease,progress,updated) VALUES(7,?,'Neutral','running',1,27,42)",(original,))
        worker = (VIDEO / "TransferService.kt").read_text()
        self.assertIn("val outcome=db.failClaim(next,reason)?:continue",worker)
        self.assertIn('if(waiting)"retry_wait" else "failed"',worker)
        self.assertNotIn("db.update(next.id",worker)
        def finish():
            return db.execute(sql,("retry_wait",1,20100,"timeout",100,7,original,1,0)).rowcount
        # The old worker had passed ownsClaim before each of these changes.
        for state,url,lease,attempts in [
                ("paused",original,2,0), ("dismissed",original,2,0),
                ("publication_pending",original,1,0), ("done",original,1,0),
                ("queued",original,3,0), ("running",original,4,0),
                ("running","https://neutral.invalid/new",1,0), ("running",original,1,2)]:
            db.execute("UPDATE videos SET state=?,url=?,lease=?,attempts=?",(state,url,lease,attempts))
            before=db.execute("SELECT * FROM videos").fetchone()
            self.assertEqual(finish(),0)
            self.assertEqual(db.execute("SELECT * FROM videos").fetchone(),before)
        db.execute("UPDATE videos SET attempts=0")
        self.assertEqual(finish(),1)
        self.assertEqual(finish(),0)
        self.assertEqual(db.execute("SELECT state,progress,attempts,retry_after,error,updated,url FROM videos").fetchone(),
                         ("retry_wait",0,1,20100,"timeout",100,original))

    def test_displayed_attempt_and_original_gate_user_actions(self):
        src = (VIDEO / "VideoDb.kt").read_text()
        body = src.split("internal fun changeDisplayed(",1)[1].split("fun pause(",1)[0]
        exact = re.search(r'db.rawQuery\("(SELECT 1 FROM videos WHERE id=.*?)"',body).group(1)
        self.assertLess(body.index("beginTransactionNonExclusive"),body.index("!action()"))
        self.assertLess(body.index("!action()"),body.index("setTransactionSuccessful"))
        self.assertIn("watch_id,updated,lease",src)
        schema = re.search(r'db.execSQL\("(CREATE TABLE videos.*?)"\)',src).group(1)
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.execute(schema)
        original = "https://neutral.invalid/asset-a"
        db.execute("INSERT INTO videos(id,url,title,state,lease) VALUES(7,?,'Neutral','running',1)",(original,))
        def same():
            return db.execute(exact,(7,original,1,"running","")).fetchone() is not None
        self.assertTrue(same())
        for state,url,lease in [("paused",original,2),("done",original,1),
                ("running",original,3),("running","https://neutral.invalid/asset-b",1)]:
            db.execute("UPDATE videos SET state=?,url=?,lease=?",(state,url,lease))
            self.assertFalse(same())
        # A receipt is compared again after checking its original, outside
        # of any SQL write lock.
        receipt = next(line.split('"')[1] for line in src.splitlines()
                       if "AND state='done' AND COALESCE(saved_uri," in line and 'AND lease=?' in line)
        db.execute("UPDATE videos SET state='done',url=?,lease=3,saved_uri='content://neutral/new'",(original,))
        for uri,count in [("content://neutral/old",0),("content://neutral/new",1)]:
            self.assertEqual(len(db.execute(exact,(7,original,3,"done",uri)).fetchall()),count)
            self.assertEqual(db.execute("SELECT COUNT(*) FROM videos WHERE "+receipt,
                             (7,original,3,uri)).fetchone()[0],count)
        worker=(VIDEO / "TransferService.kt").read_text()
        self.assertIn(".putExtra(EXTRA_VIDEO_LEASE,key.lease)",worker)
        self.assertIn(".putExtra(EXTRA_VIDEO_IDENTITY,key.identity)",worker)
        self.assertNotIn("stopRequests",worker)
        self.assertNotIn("db.pause(next.id)",worker)
        self.assertIn("claimSignals.release(key,attempt)",worker)

    def test_selected_retry_preserves_other_and_live_claims(self):
        src = (VIDEO / "VideoDb.kt").read_text()
        body = src.split("private fun recoverStale(", 1)[1]
        sql = re.search(r'compileStatement\(\s*"""(.*?)"""', body, re.S).group(1)
        self.assertIn('" AND id=?"', body)
        self.assertIn("it.bindLong(3,selectedId)", body)
        worker = (VIDEO / "TransferService.kt").read_text()
        self.assertIn("db.recoverExpired(id)", worker)
        self.assertIn("db.stateAndUpdated(id)?.first", worker)

        conn = sqlite3.connect(":memory:")
        self.addCleanup(conn.close)
        conn.execute("""CREATE TABLE videos(id, state, heartbeat_at,
            attempts, progress, lease, retry_after, updated, error, worker_interruptions DEFAULT 0)""")
        conn.executemany("INSERT INTO videos VALUES(?,?,?,?,?,?,?,?,?,?)",[
            (1,"running",10,2,45,20,0,10,None,0),
            (2,"running",10,0,30,40,0,10,None,0),
            (3,"running",105,0,10,60,0,105,None,0),
            (4,"done",10,0,100,80,0,10,None,0),
            (5,"running",10,1,25,90,0,10,None,2),
        ])
        self.assertEqual(conn.execute(sql+" AND id=?", (120,100,1)).rowcount,1)
        self.assertEqual(conn.execute(sql+" AND id=?", (120,100,3)).rowcount,0)
        self.assertEqual(conn.execute(sql+" AND id=?", (120,100,5)).rowcount,1)
        self.assertEqual(conn.execute("SELECT id,state,attempts,lease,progress,worker_interruptions FROM videos ORDER BY id").fetchall(),[
            (1,"queued",2,21,45,1),(2,"running",0,40,30,0),(3,"running",0,60,10,0),
            (4,"done",0,80,100,0),(5,"error",1,91,25,3)])

    def test_android_preemption_has_its_own_migrated_retry_budget(self):
        src = (VIDEO / "VideoDb.kt").read_text()
        body = src.split("fun workerInterrupted(", 1)[1]
        sql = re.search(r'compileStatement\(\s*"""(.*?)"""', body, re.S).group(1)
        migration = re.search(r'if\(oldVersion<13\)db.execSQL\("(.*?)"\)', src).group(1)
        conn = sqlite3.connect(":memory:")
        self.addCleanup(conn.close)
        conn.execute("""CREATE TABLE videos(id, state, attempts, progress, lease,
            retry_after, updated, error, saved_uri, publication_request)""")
        conn.execute("INSERT INTO videos VALUES(1,'running',2,45,20,0,10,NULL,'old','target')")
        conn.execute(migration)
        self.assertEqual(conn.execute(sql, (160,100,1,19)).rowcount,0)
        self.assertEqual(conn.execute(sql, (160,100,1,20)).rowcount,1)
        columns = """SELECT state,attempts,progress,lease,retry_after,worker_interruptions,
                     saved_uri,publication_request FROM videos"""
        self.assertEqual(conn.execute(columns).fetchone(),('retry_wait',2,45,21,160,1,'old','target'))
        self.assertEqual(conn.execute(sql, (161,101,1,20)).rowcount,0)
        for lease in (22,24):
            conn.execute("UPDATE videos SET state='running',lease=?", (lease,))
            self.assertEqual(conn.execute(sql, (170,110,1,lease)).rowcount,1)
        self.assertEqual(conn.execute(columns).fetchone(),('error',2,45,25,0,3,'old','target'))

    def test_video_row_retries_only_after_a_selected_transition(self):
        src = (VIDEO / "VideoDb.kt").read_text()
        body = src.split("fun retry(id:Long):Boolean", 1)[1]
        sql = re.search(r'compileStatement\(\s*"""(.*?)"""', body, re.S).group(1)
        conn = sqlite3.connect(":memory:")
        self.addCleanup(conn.close)
        conn.execute("""CREATE TABLE videos(id, state, progress, attempts,
            retry_after, request_origin, watch_id, error, lease, updated,worker_interruptions)""")
        conn.executemany("INSERT INTO videos VALUES(?,?,45,2,900,'watch',51,'old',10,100,3)",
                         [(1, "error"), (2, "running"), (3, "done"), (4, "retry_wait")])
        self.assertEqual(conn.execute(sql, (101, 2)).rowcount, 0)
        self.assertEqual(conn.execute(sql, (101, 3)).rowcount, 0)
        self.assertEqual(conn.execute(sql, (101, 1)).rowcount, 1)
        self.assertEqual(conn.execute(sql, (102, 1)).rowcount, 0)
        self.assertEqual(conn.execute(
            """SELECT id, state, lease, error, progress, attempts, retry_after,
               request_origin, watch_id, updated, worker_interruptions FROM videos ORDER BY id""").fetchall(),
            [(1, "queued", 11, None, 0, 0, 0, "user", 0, 101, 0),
             (2, "running", 10, "old", 45, 2, 900, "watch", 51, 100, 3),
             (3, "done", 10, "old", 45, 2, 900, "watch", 51, 100, 3),
             (4, "retry_wait", 10, "old", 45, 2, 900, "watch", 51, 100, 3)])
        row = (BASE / "com/azrael/pixivdumpsync/UnifiedDownloadsUi.kt").read_text()
        self.assertIn("when(VideoEngine.retrySelectedVideo(a,item))", row)
        worker = (VIDEO / "TransferService.kt").read_text()
        retry = worker.split("internal fun retrySelectedVideo(", 1)[1].split("const val CHANNEL", 1)[0]
        self.assertLess(retry.index("if(!changed)return RetryResult.UNCHANGED"),
                        retry.index("launch(context,false)"))
        self.assertIn("db.changeDisplayed(item)", retry)
        self.assertIn("db.recoverExpired(id)", retry)

    def test_row_network_settings_do_not_trigger_a_probe_or_restart(self):
        workspace = (NEXUS / "NexusUnifiedWorkspace.kt").read_text()
        self.assertIn("NexusNetworkRouteDialog.show(ctx,current.routeSite)", workspace)
        dialog = (NEXUS / "NexusNetworkRouteDialog.kt").read_text()
        before, click = dialog.split("checkExit.setOnClickListener", 1)
        check, opening = click.split("dialog.setOnShowListener", 1)
        self.assertNotIn("verifyVpnExit", before + opening)
        self.assertIn("NetworkRoute.verifyVpnExit(app,address,requested)", check)
        self.assertIn("host.addTextChangedListener(proxyWatcher)", before)
        self.assertIn("port.addTextChangedListener(proxyWatcher)", before)
        self.assertIn("mode.onItemSelectedListener", before)
        self.assertIn("runCatching{draft()}.getOrNull()==requested", check)
        self.assertIn("if(checkedRevision==revision)", check)
        self.assertIn("load.performClick()", opening)
        self.assertNotIn("checkExit.performClick()", dialog)
        self.assertNotIn("retrySelectedVideo(", dialog)

    def test_board_distinguishes_waiting_from_active(self):
        source = (NEXUS / "NexusUnifiedWorkspace.kt").read_text()
        self.assertIn("No originals receiving bytes.", source)
        projection = (NEXUS / "NexusDownloadBoardPolicy.kt").read_text()
        self.assertIn("downloading&&!storageStage", projection)

if __name__ == "__main__":
    unittest.main()
