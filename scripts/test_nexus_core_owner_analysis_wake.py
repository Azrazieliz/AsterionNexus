"""Source seam check for the owner-native model dependency wake."""
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
FUSION = ROOT / "fusion/src/main/java/com/ailm/android"


class OwnerAnalysisWakeWiring(unittest.TestCase):
    def test_exact_native_proof_required_before_same_hold_enqueue(self):
        code = (FUSION / "workers/SetupWorkers.kt").read_text()
        wake = code.split("fun requestModelDependencyWake(", 1)[1].split(
            "suspend fun resumeVerifiedModelDependency(", 1)[0]
        self.assertIn("proveOwnerAnalysisDependencyWake(hold.generation)", wake)
        self.assertLess(wake.index("proveOwnerAnalysisDependencyWake"), wake.index("!= hold"))
        self.assertLess(wake.index("!= hold"), wake.index("enqueueUniqueWork("))
        status = (FUSION / "runtime/StandaloneRuntime.kt").read_text()
        proof = status.split("fun proveOwnerAnalysisDependencyWake(", 1)[1].split(
            "fun automationReadiness(", 1)[0]
        self.assertIn("automationRunIsCurrent(expectedGeneration)", proof)
        self.assertIn("port.verify(", proof)
        self.assertNotIn("port.analyze(", proof)
        self.assertNotIn("finishAutomationControl(", proof)

    def test_compact_core_reports_owner_hold_before_readiness(self):
        code = (FUSION / "ui/screens/NexusCorePane.kt").read_text()
        self.assertIn('info["automation_model_wait"]==true || !ready', code)
        self.assertLess(code.index('if(ownerAnalysisHeld)Text('), code.index('else if(ready) when(recognitionMode)'))
        self.assertNotIn("Using your approved Asterion Analysis file", code)


if __name__ == "__main__":
    unittest.main()
