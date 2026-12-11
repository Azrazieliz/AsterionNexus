"""Guard the causal UI -> exact selected lease recovery path; never fetch media."""
from pathlib import Path
import unittest

BASE = Path(__file__).resolve().parents[1] / "app/src/main/java"
VIDEO = BASE / "com/asterion/videoflow"
NEXUS = BASE / "com/asterion/nexus"

class NexusDownloadRecoverySource(unittest.TestCase):
    def test_selected_retry_preserves_other_and_live_claims(self):
        db = (VIDEO / "VideoDb.kt").read_text()
        worker = (VIDEO / "TransferService.kt").read_text()
        self.assertIn("state='running' AND heartbeat_at<?", db)
        self.assertIn('" AND id=?"', db)
        self.assertIn("statement.bindLong(3,selectedId)", db)
        self.assertIn("db.recoverExpired(id)", worker)
        self.assertIn("db.stateAndUpdated(id)?.first", worker)

    def test_board_distinguishes_waiting_from_active(self):
        source = (NEXUS / "NexusUnifiedWorkspace.kt").read_text()
        self.assertIn("No originals receiving bytes.", source)
        projection = (NEXUS / "NexusDownloadBoardPolicy.kt").read_text()
        self.assertIn("downloading&&!storageStage", projection)

if __name__ == "__main__":
    unittest.main()
