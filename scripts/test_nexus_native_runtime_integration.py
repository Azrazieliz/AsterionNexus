#!/usr/bin/env python3
"""Source-only assertions for the exact shared native retained export bridge."""
from pathlib import Path
import json
import subprocess
import unittest
import admit_asterion_runtime as admission

ROOT = Path(__file__).resolve().parents[1]
class NativeRuntimeIntegration(unittest.TestCase):
    def test_explicit_arm64_ndk_profile_preserves_dual_by_default(self):
        self.assertEqual(admission.runtime_profile("ndk"), ("ndk", {"arm64-v8a", "x86_64"}))
        self.assertEqual(admission.runtime_profile("ndk-arm64"), ("ndk", {"arm64-v8a"}))
        self.assertEqual(admission.runtime_profile("phone"), ("phone", {"arm64-v8a"}))
        with self.assertRaises(Exception): admission.runtime_profile("unknown")
        script = (ROOT / "scripts/build_asterion_runtime.sh").read_text()
        self.assertIn('ndk:arm64) profile=ndk-arm64', script)
        self.assertIn('if [[ "$profile" == ndk ]]; then',script)
        self.assertIn('abis+=(x86_64)',script)
        gradle = (ROOT / "app/build.gradle.kts").read_text()
        self.assertIn('nativeRuntimeProfile in setOf("phone", "ndk-arm64")',gradle)

    def test_retained_export_is_bound_to_explicit_current_document(self):
        source = (ROOT / "app/src/main/java/com/asterion/nexus/NexusNativeSurface.kt").read_text()
        self.assertIn("surface.setOutputPicker", source)
        self.assertIn("Intent.ACTION_CREATE_DOCUMENT", source)
        self.assertIn("choice.surface!==view", source)
        self.assertIn("Intent.FLAG_GRANT_WRITE_URI_PERMISSION", source)
        self.assertIn("val protected=listOf(source)+dependencyUris+sessionInputs", source)
        self.assertIn("NexusNativeOutputGrant.admitted", source)
        self.assertIn("Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION", source)
        self.assertIn("choice.selection.selected(uri)", source)
        self.assertIn("inputChoice=null;outputChoice=null", source)

    def test_native_view_worker_drains_before_session_release(self):
        source = (ROOT / "app/src/main/java/com/asterion/nexus/NexusNativeSurface.kt").read_text()
        self.assertIn("val hold=methodologyReplayHold;methodologyReplayHold=null", source)
        self.assertIn("if(old==null){hold?.close();drained.countDown()}", source)
        self.assertIn("old.closeWithRelease{hold?.close();drained.countDown()}", source)
        self.assertIn("drained.await()\n                val previous=active;active=null", source)
        self.assertIn("try{drained.await();active?.close()}", source)
        self.assertIn('outState.putString("nexus.inspectedRevision",it)', source)
        self.assertIn("open(null,retainedRevision())", source)
        self.assertIn('private fun retainedRevision():String?=privateReview?.revision?:retainedState?.getString("nexus.inspectedRevision")', source)
        session = (ROOT / "app/src/main/java/com/asterion/nexus/NexusNativeDocumentSession.kt").read_text()
        self.assertIn("signal.setOnCancelListener(native::cancel)", session)
        self.assertIn("signal.setOnCancelListener(null)", session)

    def test_contract_retains_source_only_boundary(self):
        contract = json.loads((ROOT / "spec/nexus-corpus-contract.v1.json").read_text())
        consumer = contract["reviewedConsumer"]
        self.assertEqual(consumer["nativeSourceLayout"], "vendored-tree")
        self.assertEqual(consumer["nativeSourcePath"], "vendor/asterion-format")
        current = subprocess.check_output(["git", "rev-parse", "HEAD:vendor/asterion-format"], cwd=ROOT, text=True).strip()
        self.assertEqual(subprocess.check_output(["git", "cat-file", "-t", current], cwd=ROOT, text=True).strip(), "tree")
        self.assertEqual(current, admission.FILES_COMMIT)
        self.assertEqual(current, admission.FILES_TREE)
        self.assertEqual(admission.CHECKPOINT["identityKind"], "git-tree")
        self.assertTrue(admission.creator_required(), "Exact current Files pin must verify the Creator Java and mapped JNI surface")
        self.assertTrue(contract["reviewedConsumer"]["readOnly"])
        self.assertIn("researchBegin", contract["methods"])
        self.assertIn("researchCheck", contract["methods"])
        self.assertIs(contract["completeContractAdmission"], False)
        self.assertIn("Compilation and empirical qualification are not established",
                      contract["reviewedConsumer"]["runtimeStatus"])
        script = (ROOT / "scripts/build_asterion_runtime.sh").read_text()
        self.assertIn("ASTERION_QAIRT_LOCAL_LICENSE_ACK", script)
        self.assertNotIn("rustup target add", script)
        self.assertNotIn("sdkmanager", script)

if __name__ == "__main__":
    unittest.main()
