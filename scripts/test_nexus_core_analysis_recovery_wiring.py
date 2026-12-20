"""Release-wiring regressions for owner Analysis recovery. No synthetic owner enrollment."""
import pathlib
import unittest

HOME = pathlib.Path(__file__).resolve().parents[1]
APP = HOME / "app/src/main/java/com/asterion/nexus"
FUSION = HOME / "fusion/src/main/java/com/ailm/android"
class AnalysisRecoveryWiring(unittest.TestCase):
    def test_recovery_reuses_only_current_private_approval(self):
        source = (APP / "NexusCoreAnalysisSelection.kt").read_text()
        body = source.split("fun restoreApprovedPackage(",1)[1].split("fun withdraw(",1)[0]
        self.assertIn("verifiedConfig(c,ticket.raw,ticket.ref.authority)",body)
        cache = (APP / "NexusApprovedAnalysisCache.kt").read_text()
        self.assertIn("NexusApprovedAnalysisCache.restore(dest,grant.pin.packageSha,grant.pin.packageBytes",body)
        self.assertIn("measured.first==sha && measured.second==bytes",cache)
        self.assertLess(cache.index("verify(pending)"),cache.index("Files.move("))
        self.assertIn("StandaloneRuntime.finishAutomationControl(ticket.generation)",body)
        self.assertIn("StandardCopyOption.ATOMIC_MOVE",cache)
        self.assertNotIn(".edit()",body)
        self.assertNotIn("takePersistableUriPermission",body)
    def test_no_owner_authority_adopted_from_picker(self):
        screen = (APP / "NexusAnalysisRecoveryAction.kt").read_text()
        self.assertIn("NexusCoreAnalysisSelection.restoreApprovedPackage",screen)
        self.assertNotIn("NexusCoreAnalysisSelection.select(",screen)
        self.assertNotIn("NexusCoreAnalysisContract.Approval(",screen)
        self.assertIn("NexusAnalysisRecoveryAction()", (APP / "NexusUnifiedWorkspace.kt").read_text())
    def test_ready_owner_is_never_labelled_fallback(self):
        source = (FUSION / "ui/screens/NexusCorePane.kt").read_text()
        self.assertNotIn("if(fallbackAllowed&&ready)",source)
        self.assertIn('info["automation_readiness_recognition_mode"]',source)
        self.assertIn('"owner_core_analysis"',source)
        self.assertIn('"wd_vit_fallback"',source)
if __name__ == "__main__":
    unittest.main()
