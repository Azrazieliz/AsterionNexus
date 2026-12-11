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

    def test_board_distinguishes_waiting_from_active(self):
        source = (NEXUS / "NexusUnifiedWorkspace.kt").read_text()
        self.assertIn("No originals receiving bytes.", source)
        projection = (NEXUS / "NexusDownloadBoardPolicy.kt").read_text()
        self.assertIn("downloading&&!storageStage", projection)

if __name__ == "__main__":
    unittest.main()
