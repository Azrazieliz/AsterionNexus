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

    def test_only_authenticated_current_control_read_changes_delivery_status(self):
        provider = (APP / "NexusControlLibraryProvider.kt").read_text()
        dispatch = provider.split("NexusCoreApproval.REQUEST ->", 1)[1].split("NexusCoreApproval.APPROVE ->", 1)[0]
        self.assertLess(dispatch.index("!extras.isEmpty"), dispatch.index("controlRequest(app(), who)"))
        self.assertLess(dispatch.index("NexusControlCaller.check(app(), uid)"), dispatch.index("controlRequest(app(), who)"))
        source = (APP / "NexusCoreAnalysisSelection.kt").read_text()
        read = source.split("fun controlRequest(", 1)[1].split("fun returnControlReceipt(", 1)[0]
        mark = read.index("putString(READ_REQUEST, expected.encode().toString())")
        for gate in ("caller != NexusControlGrants.OWNER", "finishAutomationControl(expected.generation)",
                     "synchronized(lock)", "request(values) != expected", "recheck(c, values"):
            self.assertLess(read.index(gate), mark)
        self.assertEqual(source.count("putString(READ_REQUEST,"), 1)
        self.assertNotIn("putString(RECEIPT", read)
        direct = source.split("fun returnControlReceipt(", 1)[1].split("fun select(", 1)[0]
        self.assertNotIn("READ_REQUEST", direct)  # diagnostic only, never an approval gate
        self.assertIn("current != null && runCatching { readRequest(values) == current }", source)

    def test_unopened_request_is_not_proof_of_an_incompatible_client(self):
        screen = (APP / "NexusAnalysisChoiceAction.kt").read_text()
        self.assertIn("!screen.controlPeerPresent", screen)
        self.assertIn("screen.openedInControl", screen)
        self.assertIn("Independent approval is still pending.", screen)
        self.assertIn("hasn’t opened this request yet", screen)
        self.assertIn("If it isn’t listed, use a Control release", screen)
        opening = screen.split("screen.openedInControl ->", 1)[1].split("} else {", 1)[0]
        self.assertNotIn("packagePicker", opening)
        self.assertNotIn("grantPicker", opening)

    def test_request_witness_is_cleared_on_owner_mutations_and_not_needed_for_restore(self):
        source = (APP / "NexusCoreAnalysisSelection.kt").read_text()
        for start, end in (("fun requestControlApproval(", "fun cancelRequest("),
                           ("fun cancelRequest(", "fun controlRequest("),
                           ("fun select(", "class RestoreTicket"),
                           ("fun withdraw(", "fun analyse(")):
            self.assertIn("remove(READ_REQUEST)", source.split(start, 1)[1].split(end, 1)[0])
        restore = source.split("fun restoreApprovedPackage(", 1)[1].split("fun withdraw(", 1)[0]
        for field in ("REQUEST", "readRequest(", "requestControlApproval("):
            self.assertNotIn(field, restore)
        self.assertIn("finishAutomationControl(ticket.generation)", restore)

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
        self.assertIn("screen.canRequestReview && !busy", screen)
        self.assertIn("receipt == pick.receipt", screen)
        self.assertIn("NexusCoreAnalysisSelection.withdraw", screen)
        self.assertNotIn("requestBundledArtworkTaggerInstallation", screen)


if __name__ == "__main__":
    unittest.main()
