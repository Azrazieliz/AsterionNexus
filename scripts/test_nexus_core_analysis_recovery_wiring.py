"""Release-wiring regressions for owner Analysis recovery. No synthetic owner enrollment."""
import pathlib
import unittest

HOME = pathlib.Path(__file__).resolve().parents[1]
APP = HOME / "app/src/main/java/com/asterion/nexus"
FUSION = HOME / "fusion/src/main/java/com/ailm/android"
class AnalysisRecoveryWiring(unittest.TestCase):
    def test_old_approval_recovery_is_retired_without_erasing_history(self):
        source = (APP / "NexusCoreAnalysisSelection.kt").read_text()
        body=source.split("fun restoreTicket(",1)[1].split("fun analyse(",1)[0]
        self.assertIn("RestoreTicket?=null",body)
        self.assertIn("Legacy Analysis recovery is retired",body)
        self.assertNotIn("prefs(c).edit()",body)
    def test_no_old_picker(self):
        workspace=(APP/"NexusUnifiedWorkspace.kt").read_text()
        self.assertNotIn("NexusAnalysisRecoveryAction()",workspace)
        self.assertNotIn("NexusAnalysisChoiceAction()",workspace)
    def test_retired_models_cannot_supply_core_recognition(self):
        source = (FUSION / "runtime/StandaloneRuntime.kt").read_text()
        dispatch = source.split("private fun runAutonomousImageWorkflowLocked(",1)[1].split("internal fun recoverHistoricalPersonalRatings",1)[0]
        self.assertIn("runOwnerArtworkAnalysis",dispatch)
        self.assertNotIn("coreFallbackPin",dispatch)
        selection = (APP / "NexusCoreAnalysisSelection.kt").read_text().split("fun install(context:",1)[1].split("private fun liveSelection",1)[0]
        self.assertIn("nativeRecognition.selection()",selection)
        self.assertNotIn("state(c)",selection)
        self.assertNotIn('Text("Enable WD ViT")',(FUSION / "ui/screens/NexusCorePane.kt").read_text())
if __name__ == "__main__":
    unittest.main()
