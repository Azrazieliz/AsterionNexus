"""Source seam checks for exact Core completion and next-pass recovery."""
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
WORKER = ROOT / "fusion/src/main/java/com/ailm/android/workers/SetupWorkers.kt"


class CoreSuccessContinuation(unittest.TestCase):
    def setUp(self):
        self.body = WORKER.read_text().split("class LibraryAutomationWorker(", 1)[1]
        self.finish = self.body.split("suspend fun finishRun()", 1)[1].split(
            "val readiness = StandaloneRuntime.automationReadiness()", 1)[0]

    def test_watchdog_is_acknowledged_before_processing_not_again_at_finish(self):
        before_finish = self.body.split("suspend fun finishRun()", 1)[0]
        self.assertIn("if (!scheduleDeferredRecovery(generation)) return Result.success()", before_finish)
        self.assertNotIn("scheduleDeferredRecovery", self.finish)
        self.assertIn("StandaloneRuntime.countAutomationPass(", self.finish)
        self.assertIn("isStopped || !StandaloneRuntime.automationRunIsCurrent(generation)", self.finish)

    def test_only_exact_fenced_fast_wake_follows_durable_terminal_publication(self):
        self.assertLess(self.finish.index("status(label, message)"), self.finish.index('if (label == "more_pending") requestNextDiscovery()'))
        wake = self.body.split("fun requestNextDiscovery()", 1)[1].split("suspend fun finishRun()", 1)[0]
        self.assertLess(wake.index("registerAutomationWork(generation)"), wake.index("requestLibraryDiscovery("))
        self.assertIn("catch (cancelled: CancellationException)", wake)
        self.assertIn("catch (failure: Exception)", wake)
        self.assertIn("saved status retained", wake)

    def test_final_telemetry_cannot_veto_saved_progress(self):
        branch = self.body.split("if (!finished && nextBatch(1).isEmpty())", 1)[1].split("} else {", 1)[0]
        self.assertIn("finishRun()", branch)
        self.assertNotIn("setProgress(", branch)


if __name__ == "__main__":
    unittest.main()
