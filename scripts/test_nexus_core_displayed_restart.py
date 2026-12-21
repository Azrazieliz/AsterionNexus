"""Source seam checks for the exact owner-confirmed full Core restart."""
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
FUSION = ROOT / "fusion/src/main/java/com/ailm/android"


class DisplayedCoreRestart(unittest.TestCase):
    def test_ui_keeps_both_values_until_confirmation(self):
        source = (FUSION / "ui/screens/Screens.kt").read_text()
        self.assertIn("confirmRestartGeneration = it", source)
        self.assertIn("confirmRestartStatus = status", source)
        self.assertIn("enabled = stillShown", source)
        self.assertIn("onReprocessAll(observedRestartGeneration, observedRestartStatus)", source)
        self.assertNotIn("confirmFullRestart", source)

    def test_exact_status_rechecked_at_all_irreversible_boundaries(self):
        source = (FUSION / "workers/AutomationAdmission.kt").read_text()
        admission = source.split("suspend fun admit(", 1)[1].split("suspend fun recoverContinuation(", 1)[0]
        self.assertIn("displayedResumeStatus ?: displayedRestartStatus", admission)
        self.assertIn('observed["automation_generation"] != expected || observed["automation_status"] != displayedStatus', admission)
        self.assertIn('displayedStatus != null && state != displayedStatus', admission)
        self.assertIn('StandaloneRuntime.automationProgress()["automation_status"] == displayedStatus', admission)
        self.assertIn("ensureCurrentWatchdog(app, expected, displayedStatus)", admission)
        self.assertIn("expectedGeneration = expected, expectedStatus = displayedStatus", admission)

    def test_entry_does_not_reload_current_generation_after_owner_confirmed(self):
        source = (FUSION / "ui/viewmodel/AppViewModel.kt").read_text()
        action = source.split("fun restartDisplayedLibraryAutomation(", 1)[1].split(
            "private fun submitDisplayedLibraryAutomation(", 1)[0]
        self.assertIn("AutomationAdmission.restartDisplayed(app, expectedGeneration, expectedStatus)", action)
        self.assertNotIn("automationGeneration()", action)


if __name__ == "__main__":
    unittest.main()
