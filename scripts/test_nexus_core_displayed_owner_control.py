"""Offline contract for the two real Core control entry points."""
import pathlib
import unittest

UI = pathlib.Path(__file__).resolve().parents[1] / "fusion/src/main/java/com/ailm/android/ui"
PANE = (UI / "screens/NexusCorePane.kt").read_text()
LEGACY = (UI / "screens/Screens.kt").read_text()
VM = (UI / "viewmodel/AppViewModel.kt").read_text()


class DisplayedOwnerControlTest(unittest.TestCase):
    def test_compact_confirmation_uses_the_original_shown_generation(self):
        pane = PANE.split("private fun NexusAutomationActivity(", 1)[1].split(
            "private fun AutomationMetric(", 1)[0]
        self.assertIn('val generation=info["automation_generation"] as? Long', pane)
        self.assertIn("stopConfirmGeneration=generation", pane)
        dialog = pane.split("stopConfirmGeneration?.let{expected->", 1)[1]
        self.assertIn("vm.stopLibraryAutomation(context,expected)", dialog)
        self.assertNotIn("vm.stopLibraryAutomation(context,generation", dialog)
        self.assertIn("generation?.let{vm.pauseLibraryAutomation(context,it)}", pane)

    def test_legacy_controls_pass_the_generation_they_rendered(self):
        screen = LEGACY.split("private fun AiAutomationScreen(", 1)[1]
        self.assertIn('val generation = state.aiOverview["automation_generation"] as? Long', screen)
        self.assertIn("onPauseAutomation(generation)", screen)
        self.assertIn("onStopAutomation(generation)", screen)
        self.assertIn("appViewModel.pauseLibraryAutomation(context, expected)", LEGACY)
        self.assertIn("appViewModel.stopLibraryAutomation(context, expected)", LEGACY)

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
