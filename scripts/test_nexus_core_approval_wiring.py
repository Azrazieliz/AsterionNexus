"""Native-only Core authority regression, including retired Control requests."""
import pathlib
import unittest

ROOT=pathlib.Path(__file__).resolve().parents[1]
APP=ROOT/"app/src/main/java/com/asterion/nexus"
CORE=ROOT/"fusion/src/main/java/com/ailm/android/runtime"

class NativeAuthorityWiring(unittest.TestCase):
    def test_control_legacy_methods_cannot_activate_a_model(self):
        provider=(APP/"NexusControlLibraryProvider.kt").read_text().split("private fun coreApproval(",1)[1].split("private fun requireAuthority",1)[0]
        self.assertIn("NexusControlCaller.check(app(),uid)!=who",provider)
        self.assertIn('return failure("UNSUPPORTED")',provider)
        self.assertNotIn("returnControlReceipt",provider)
        self.assertNotIn("controlRequest",provider)
    def test_no_new_approval_or_old_execution(self):
        body=(APP/"NexusCoreAnalysisSelection.kt").read_text()
        retired=body.split("fun requestControlApproval(",1)[1]
        self.assertIn("Boolean=false",retired)
        self.assertIn("NexusCoreApproval.Request?=null",retired)
        self.assertIn("Ref?=null",retired)
        self.assertIn("Legacy Analysis execution is retired",retired)
        self.assertNotIn("prefs(c).edit()",retired)
        active=body.split("fun install(context:",1)[1].split("private fun liveSelection",1)[0]
        self.assertIn("nativeRecognition.selection()",active)
        self.assertIn("nativeRecognition.analyze",active)
        self.assertNotIn("state(c)",active)

if __name__=="__main__":
    unittest.main()
