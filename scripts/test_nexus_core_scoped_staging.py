import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
RUNTIME = (ROOT / "fusion/src/main/java/com/ailm/android/runtime/StandaloneRuntime.kt").read_text()


class CoreScopedStaging(unittest.TestCase):
    def test_owner_and_fallback_staging_keep_the_exact_cloud_binding(self):
        self.assertEqual(2, RUNTIME.count("requireExactCloud = admission.account != null"))
        staging = RUNTIME.split("private fun stageAiImageSource(", 1)[1].split(
            "private fun materializeRemoteImageForAi(", 1)[0]
        self.assertIn("AutomationSourcePolicy.openStagingStream(scopedOriginal", staging)
        self.assertIn('if (scopedOriginal) "exact_cloud_original_unavailable"', staging)
        self.assertNotIn("?: storageProvider.openInputStream(sourceUri)", staging)

    def test_missing_original_is_saved_before_next_cursor_without_model_run(self):
        analysis = RUNTIME.split("private fun runOwnerArtworkAnalysis(", 1)[1].split(
            "val input = when", 1)[0]
        self.assertIn("staged?.sha256 != admission.sha256", analysis)
        self.assertIn("AutomationSourcePolicy.INTEGRITY", analysis)
        self.assertIn("withOwnerArtworkAnalysis(ref,generation)", analysis)
        self.assertIn("recordAutomationSourceUnavailable(imageId,admission,provider,errorCode)", analysis)
        self.assertLess(analysis.index("AutomationSourcePolicy.unavailable(errorCode)"),
                        analysis.index("recordAutomationSourceUnavailable"))
        record = RUNTIME.split("private fun recordAutomationSourceUnavailable(", 1)[1].split(
            "private fun applyAutomationImageInspection(", 1)[0]
        self.assertIn("if (nexusRatingSource(imageId) != expected", record)
        self.assertIn("hasSourceConflict(imageId)", record)
        self.assertIn('ReviewProcessing.Attempt("source_unavailable"', record)
        self.assertIn('"automation_skipped" to 1', record)


if __name__ == "__main__":
    unittest.main()
