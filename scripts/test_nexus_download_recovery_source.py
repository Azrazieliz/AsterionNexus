"""Exercise the actual scoped recovery SQL in temporary SQLite; no providers."""
from pathlib import Path
import re
import sqlite3
import unittest

BASE = Path(__file__).resolve().parents[1] / "app/src/main/java"
VIDEO = BASE / "com/asterion/videoflow"
NEXUS = BASE / "com/asterion/nexus"

class NexusDownloadRecoverySource(unittest.TestCase):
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
            attempts, progress, lease, retry_after, updated, error)""")
        conn.executemany("INSERT INTO videos VALUES(?,?,?,?,?,?,?,?,?)",[
            (1,"running",10,0,45,20,0,10,None),
            (2,"running",10,0,30,40,0,10,None),
            (3,"running",105,0,10,60,0,105,None),
            (4,"done",10,0,100,80,0,10,None),
            (5,"running",10,1,25,90,0,10,None),
        ])
        self.assertEqual(conn.execute(sql+" AND id=?", (120,100,1)).rowcount,1)
        self.assertEqual(conn.execute(sql+" AND id=?", (120,100,3)).rowcount,0)
        self.assertEqual(conn.execute(sql+" AND id=?", (120,100,5)).rowcount,1)
        self.assertEqual(conn.execute("SELECT id,state,attempts,lease FROM videos ORDER BY id").fetchall(),[
            (1,"queued",1,21),(2,"running",0,40),(3,"running",0,60),
            (4,"done",0,80),(5,"error",2,91)])

    def test_video_row_retries_only_after_a_selected_transition(self):
        src = (VIDEO / "VideoDb.kt").read_text()
        body = src.split("fun retry(id:Long):Boolean", 1)[1]
        sql = re.search(r'compileStatement\(\s*"""(.*?)"""', body, re.S).group(1)
        conn = sqlite3.connect(":memory:")
        self.addCleanup(conn.close)
        conn.execute("""CREATE TABLE videos(id, state, progress, attempts,
            retry_after, request_origin, error, lease, updated)""")
        conn.executemany("INSERT INTO videos VALUES(?,?,45,2,900,'user','old',10,100)",
                         [(1, "error"), (2, "running"), (3, "done"), (4, "retry_wait")])
        self.assertEqual(conn.execute(sql, (101, 2)).rowcount, 0)
        self.assertEqual(conn.execute(sql, (101, 3)).rowcount, 0)
        self.assertEqual(conn.execute(sql, (101, 1)).rowcount, 1)
        self.assertEqual(conn.execute(sql, (102, 1)).rowcount, 0)
        self.assertEqual(conn.execute(
            "SELECT id, state, lease, error FROM videos ORDER BY id").fetchall(),
            [(1, "queued", 11, None), (2, "running", 10, "old"),
             (3, "done", 10, "old"), (4, "retry_wait", 10, "old")])
        row = (BASE / "com/azrael/pixivdumpsync/UnifiedDownloadsUi.kt").read_text()
        self.assertIn("when(VideoEngine.retrySelectedVideo(a,item.id))", row)
        worker = (VIDEO / "TransferService.kt").read_text()
        retry = worker.split("internal fun retrySelectedVideo(", 1)[1].split("const val CHANNEL", 1)[0]
        self.assertLess(retry.index("if(!changed)return RetryResult.UNCHANGED"),
                        retry.index("launch(context,false)"))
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
