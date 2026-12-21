"""Source seam checks in addition to the Core approval host JVM tests."""
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/com/asterion/nexus"


class CoreApprovalWiringTest(unittest.TestCase):
    def test_pinned_control_can_return_receipt_but_cannot_select(self):
        provider = (APP / "NexusControlLibraryProvider.kt").read_text()
        dispatch = provider.split("override fun call(", 1)[1]
        self.assertLess(dispatch.index("NexusControlCaller.check(app(), uid)"), dispatch.index("return coreApproval("))
        receive = provider.split("private fun coreApproval(", 1)[1].split("private fun requireAuthority(", 1)[0]
        self.assertIn('extras?.keySet() != setOf("receipt_json")', receive)
        self.assertIn("returnControlReceipt(app(), who, receipt)", receive)
        for forbidden in ("NexusCoreAnalysisSelection.select(", "NexusCoreAnalysisSelection.withdraw(",
                          "openFile", "Start", "Resume"):
            self.assertNotIn(forbidden, receive)

    def test_both_picks_verify_before_single_owner_commit(self):
        s = (APP / "NexusCoreAnalysisSelection.kt").read_text()
        select = s.split("fun select(", 1)[1].split("// Issued only by reopening", 1)[0]
        self.assertLess(select.index("checkCurrent()\n        require("), select.index("NexusBaselineDocuments.read"))
        self.assertIn("receipt(values) == approvalReceipt", select)
        self.assertIn("NexusCoreAnalysisContract.Grant.reopen(raw, approval)", select)
        self.assertIn("NexusCoreAnalysisNative.verify(c, pending, grant", select)
        self.assertIn("finishAutomationControl(expected.generation)", select)
        self.assertIn("prefs(c).edit().remove(REQUEST).remove(RECEIPT)", select)
        self.assertIn("if (values[SELECTED] == stored) expected.authority", select)
        self.assertNotIn("takePersistableUriPermission", select)

    def test_actual_core_activity_keeps_choice_and_recovery_separate(self):
        shell = (APP / "NexusUnifiedWorkspace.kt").read_text().split('"Activity"->', 1)[1].split('"CoreGallery"', 1)[0]
        self.assertIn("NexusAnalysisChoiceAction()", shell)
        self.assertIn("NexusAnalysisRecoveryAction()", shell)
        screen = (APP / "NexusAnalysisChoiceAction.kt").read_text()
        self.assertIn("screen.enrolled && !busy", screen)
        self.assertIn("receipt == pick.receipt", screen)
        self.assertIn("NexusCoreAnalysisSelection.withdraw", screen)
        self.assertNotIn("requestBundledArtworkTaggerInstallation", screen)


if __name__ == "__main__":
    unittest.main()
