import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
FUSION = ROOT / "fusion/src/main/java/com/ailm/android"
RUNTIME = (FUSION / "runtime/StandaloneRuntime.kt").read_text()
POLICY = (FUSION / "runtime/CoreArtworkFallbackPolicy.kt").read_text()
START_POLICY = (FUSION / "runtime/AutomationStartPolicy.kt").read_text()
PANE = (FUSION / "ui/screens/NexusCorePane.kt").read_text()


class CoreE08BoundaryTest(unittest.TestCase):
    def test_existing_wd_approvals_do_not_dispatch_or_resume_core_work(self):
        self.assertIn("const val RETIRED_FROM_CORE = true", POLICY)
        pin = RUNTIME.split("private fun coreFallbackPin(", 1)[1].split("internal fun <T> withCoreArtworkAuthority", 1)[0]
        self.assertLess(pin.index("RETIRED_FROM_CORE"), pin.index("bundledCoreFallbackRecord()"))
        dispatch = RUNTIME.split("internal fun <T> withCoreArtworkAuthority", 1)[1].split(
            "internal fun coreArtworkAuthorityCurrent", 1)[0]
        self.assertLess(dispatch.index("RETIRED_FROM_CORE"), dispatch.index("CoreArtworkFallbackPolicy.permits("))
        choice = RUNTIME.split("internal fun setCoreWdFallback", 1)[1].split(
            "private fun ownerArtworkAnalysisSelection", 1)[0]
        self.assertLess(choice.index("enable && CoreArtworkFallbackPolicy.RETIRED_FROM_CORE"),
                        choice.index("requestBundledArtworkTaggerInstallation"))
        self.assertIn("remove(CORE_WD_APPROVED)", choice)
        self.assertNotIn('"Allow WD ViT fallback"', PANE)

    def test_core_holds_for_qualified_e08_without_silent_owner_replacement(self):
        runtime_dispatch = RUNTIME.split("private fun runAutonomousImageWorkflowLocked(", 1)[1]
        self.assertLess(runtime_dispatch.index("return runOwnerArtworkAnalysis("),
                        runtime_dispatch.index("val authority = coreModelPrefs()"))
        hold = RUNTIME.split("private fun holdForCoreAnalysis(", 1)[1].split(
            "private val automationReadinessSnapshot", 1)[0]
        self.assertIn('"e08_core_qualified_route"', hold)
        self.assertIn("cannot replace a qualified recognition route", hold)
        self.assertIn('it == "e08_core_qualified_route"', START_POLICY)
        self.assertNotIn("You can explicitly allow the bundled WD ViT fallback", hold)


    def test_selected_core_identify_runs_only_exact_signed_e08_and_reopens_result(self):
        app = ROOT / "app/src/main/java/com/asterion/nexus"
        pane = (app / "NexusArtworkMetadataActivity.kt").read_text()
        action = pane.split("fun identify()", 1)[1].split("val cloud=uri.authority", 1)[0]
        self.assertIn("NexusCoreSignedIdentification.observe", action)
        self.assertNotIn("NexusNativeAsterionActivity", action)
        self.assertIn('NexusResultReference.reopen(applicationContext,"E08",token)', pane)
        original = (app / "NexusCoreSignedIdentification.kt").read_text()
        self.assertLess(original.index("verifyCoreProducer("), original.index("openForAnalysis("))
        self.assertIn("NexusCloudIdentity.openForAnalysis(c, selected.id, source)", original)
        self.assertIn("selected.pin.matchesRevision", original)
        self.assertIn("NexusIdentificationEvidence.observeExact(", original)
        self.assertNotIn("getThumbnail", original)
        self.assertNotIn("NexusIdentificationEvidence.observe(", original)


if __name__ == "__main__":
    unittest.main()
