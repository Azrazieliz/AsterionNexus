"""Offline contract for the two real Core control entry points."""
import pathlib
import unittest

UI = pathlib.Path(__file__).resolve().parents[1] / "fusion/src/main/java/com/ailm/android/ui"
PANE = (UI / "screens/NexusCorePane.kt").read_text()
LEGACY = (UI / "screens/Screens.kt").read_text()
VM = (UI / "viewmodel/AppViewModel.kt").read_text()
ADMISSION = (UI.parent / "workers/AutomationAdmission.kt").read_text()
RUNTIME = (UI.parent / "runtime/StandaloneRuntime.kt").read_text()
RUN = (UI.parent / "runtime/AutomationRunController.kt").read_text()


class DisplayedOwnerControlTest(unittest.TestCase):
    def test_compact_confirmation_uses_the_original_shown_generation(self):
        pane = PANE.split("private fun NexusAutomationActivity(", 1)[1].split(
            "private fun AutomationMetric(", 1)[0]
        self.assertIn('val generation=info["automation_generation"] as? Long', pane)
        self.assertIn("stopConfirmGeneration=generation", pane)
        dialog = pane.split("stopConfirmGeneration?.let{expected->", 1)[1]
        self.assertIn("vm.stopLibraryAutomation(context,expected)", dialog)
        self.assertNotIn("vm.stopLibraryAutomation(context,generation", dialog)
        self.assertIn("vm.pauseLibraryAutomation(context,generation)", pane)
        self.assertLess(pane.index("if(generation!=null && (AutomationStartPolicy.allowsDisplayedPause(status)"),
                        pane.index("vm.pauseLibraryAutomation(context,generation)"))

    def test_legacy_controls_pass_the_generation_they_rendered(self):
        screen = LEGACY.split("private fun AiAutomationScreen(", 1)[1]
        self.assertIn('val generation = state.aiOverview["automation_generation"] as? Long', screen)
        self.assertIn("onPauseAutomation(generation)", screen)
        self.assertIn("onStopAutomation(generation)", screen)
        self.assertIn("appViewModel.pauseLibraryAutomation(context, expected)", LEGACY)
        self.assertIn("appViewModel.stopLibraryAutomation(context, expected)", LEGACY)

    def test_compact_resume_passes_the_confirmed_generation_and_held_status(self):
        pane = PANE.split("private fun NexusAutomationActivity(", 1)[1].split(
            "private fun AutomationMetric(", 1)[0]
        self.assertIn("resumeConfirm=generation to status", pane)
        confirm = pane.split("resumeConfirm?.let{(expected,heldStatus)->", 1)[1]
        self.assertIn("vm.resumeDisplayedLibraryAutomation(context,expected,heldStatus)", confirm)
        self.assertNotIn("vm.resumeLibraryAutomation(context)", pane)
        vm = VM.split("internal fun resumeDisplayedLibraryAutomation(", 1)[1].split(
            "fun stopLibraryAutomation(", 1)[0]
        self.assertIn("resumeDisplayed(app, expectedGeneration, expectedStatus)", vm)
        self.assertNotIn("automationGeneration()", vm)

    def test_displayed_resume_never_falls_back_to_new_scope_or_same_generation_phase(self):
        self.assertIn('resumeDisplayed(context, expected, "paused")', ADMISSION)
        self.assertIn("if (displayedResumeStatus != null && !resumeDiscovery) check(exact)", ADMISSION)
        self.assertIn("if (displayedResumeStatus != null && !resumeDiscovery) check(!policy.resetCheckpoint)", ADMISSION)
        self.assertIn('observed["automation_status"] != displayedStatus', ADMISSION)
        self.assertIn("state != displayedStatus", ADMISSION)
        self.assertIn("expectedStatus = displayedStatus", ADMISSION)
        self.assertIn("val displayedStatus = displayedResumeStatus ?: displayedRestartStatus", ADMISSION)
        self.assertIn('previous["automation_held_between_passes"] == true', ADMISSION)
        self.assertIn("!automatic && !forceAll && !failedOnly && !restart", ADMISSION)
        self.assertIn("automationRuns.begin(expectedGeneration, expectedStatus)", RUNTIME)
        self.assertIn("expectedStatus != null && old.status != expectedStatus", RUN)

    def test_view_model_never_adopts_or_cancels_another_generation(self):
        controls = VM.split("fun pauseLibraryAutomation(", 1)[1].split("fun pauseAiQueue(", 1)[0]
        self.assertNotIn("requestAutomationPause()", controls)
        self.assertNotIn("stopAutomationRun()", controls)
        control = controls.split("private fun interruptLibraryAutomation(", 1)[1]
        self.assertLess(control.index("interruptDisplayedAutomation(expectedGeneration, paused)"),
                        control.index("generation != null && StandaloneRuntime.finishAutomationControl(generation)"))
        self.assertLess(control.index("finishAutomationControl(generation)"),
                        control.index("manager.cancelUniqueWork("))
        self.assertIn("publishAutomationProgress()", control)


if __name__ == "__main__":
    unittest.main()
