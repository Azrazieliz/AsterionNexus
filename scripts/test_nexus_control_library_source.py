"""Regression checks for the manifest and the cross-app scope handoff."""
import unittest
import re
from pathlib import Path
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
SOURCE = APP / "java" / "com" / "asterion" / "nexus"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class ControlLibrarySource(unittest.TestCase):
    def manifest(self, kind, name):
        return next(e for e in ElementTree.parse(APP / "AndroidManifest.xml").findall("application/" + kind)
                    if e.get(ANDROID + "name") == name)

    def test_scoped_bridge_does_not_export_corpus_or_general_uri_grants(self):
        corpus = self.manifest("provider", "com.asterion.nexus.NexusCorpusProvider")
        separate = self.manifest("provider", "com.asterion.nexus.NexusControlLibraryProvider")
        self.assertEqual(corpus.get(ANDROID + "exported"), "false")
        self.assertEqual(corpus.get(ANDROID + "grantUriPermissions"), "false")
        self.assertEqual(separate.get(ANDROID + "authorities"), "${applicationId}.control-library")
        self.assertEqual(separate.get(ANDROID + "grantUriPermissions"), "false")
        self.assertEqual(self.manifest("activity", "com.asterion.nexus.NexusControlLibraryManageActivity")
                         .get(ANDROID + "exported"), "false")

    def test_binder_and_read_callback_do_not_take_caller_identity_or_paths(self):
        source = (SOURCE / "NexusControlLibraryProvider.kt").read_text()
        original = (APP / "java" / "com" / "asterion" / "bridge" / "AsterionControlBridgeProvider.java").read_text()
        saved = (SOURCE / "NexusControlGrants.kt").read_text()
        owner = re.search(r'OWNER_SHA256\s*=\s*"([0-9a-f]{64})"', original).group(1)
        self.assertIn(f'CERTIFICATE = "{owner}"', source)
        self.assertIn(f'"{owner}"', saved)
        self.assertIn('getPackagesForUid(uid)?.toList() != listOf(PACKAGE)', source)
        self.assertIn('info.applicationInfo?.uid != uid', source)
        self.assertIn("getApkContentsSigners", (APP / "java" / "com" / "asterion" / "bridge" /
                                               "AsterionControlBridgeProvider.java").read_text())
        self.assertIn("apkContentsSigners?.singleOrNull()", source)
        self.assertIn("scope.requireRead(principal, a.token, a.item, a.revision) != item", source)
        self.assertIn("val raw = source.read(offset + done, n)", source)
        self.assertLess(source.index("val raw = source.read(offset + done, n)"),
                        source.index("live() // don't return data after an in-flight revocation"))
        self.assertIn("pin.descriptor()", source)
        self.assertNotIn("putString(\"source_pin\"", source)
        self.assertIn('override fun insert(uri: Uri, values: ContentValues?): Uri? = closed()', source)

    def test_idle_read_cleanup_is_on_the_real_binder_and_owner_paths(self):
        source = (SOURCE / "NexusControlLibraryProvider.kt").read_text()
        grant = (SOURCE / "NexusControlGrants.kt").read_text()
        owner = (SOURCE / "NexusControlLibraryConsentActivity.kt").read_text()
        self.assertIn("scope.reserveRead(principal, a.token, a.item, a.revision)", source)
        self.assertIn("lease.attach(asNexus { NexusControlSources.open(app(), pin, ::live) })", source)
        self.assertIn("val source = lease.reader()", source)
        self.assertIn("override fun onRelease() = lease.close()", source)
        self.assertIn("ControlReadLease.revoke(id)", grant)
        self.assertIn("ControlReadLease.revoke(entry.scope.id, expired = true)", grant)
        self.assertIn("ControlApprovalDetails.summary(record)", owner)
        self.assertIn("ControlApprovalDetails.summary(row)", owner)
        self.assertIn("Lifecycle.State.RESUMED", owner)
        self.assertNotIn("choices(applicationContext).take(64)", owner)

    def test_structural_budget_is_host_owned_after_exact_binding(self):
        read = (SOURCE / "NexusControlSources.kt").read_text()
        write = (SOURCE / "NexusControlArtifactStore.kt").read_text()
        self.assertIn("return Session.openCharacter(source { file.inputStream() }, pin, check", read)
        self.assertLess(read.index("val session = open(stream, pin, check, current)"), read.index("inspect()"))
        self.assertEqual(read.count("signed(c, pin, file, receipt)"), 1)
        self.assertIn("inspectionBudget(pin.bytes, MAX_BYTES)", read)
        self.assertLess(write.index("NexusOriginalStore.matches(file, q.bytes, q.sha256)"),
                        write.index("inspectionBudget(q.bytes, binding.grant.maxBytes)"))
        self.assertIn("NativePackage(file, options.toString())", write)
        for data in (read, write):
            self.assertIn('.put("compute", false).put("edit", false)', data)
            self.assertNotIn("configureProcessMemory", data)

    def test_write_needs_its_own_foreground_selection_and_no_path_input(self):
        provider = (SOURCE / "NexusControlLibraryProvider.kt").read_text()
        activity = (SOURCE / "NexusControlLibraryConsentActivity.kt").read_text()
        self.assertIn('CREATE -> setOf(SCOPE, "request_json", "source")', provider)
        self.assertIn("OsConstants.S_ISREG(stat.st_mode)", provider)
        self.assertIn("OsConstants.O_RDONLY", provider)
        self.assertIn("NexusControlArtifactStore.create(", provider)
        self.assertIn("callingPackage != NexusControlCaller.PACKAGE", activity)
        self.assertIn("grants.issueRead(principal, items, expiresAt)", activity)
        self.assertIn("grants.issueWrite(principal, write, expiresAt)", activity)
        self.assertIn("store.revokeId(row.id)", activity)
        write = activity.split("@Composable private fun WriteConsent()",1)[1].split("class NexusControlLibraryManageActivity",1)[0]
        self.assertIn("ActivityResultContracts.OpenDocument()", write)
        self.assertIn("NexusNativeDocumentSession.validatedTrust(raw)", write)
        self.assertIn("ControlWrite(project, checkNotNull(trust)", write)
        self.assertIn("confirmButton = { TextButton", write)
        self.assertLess(write.index("confirmButton = { TextButton"), write.index("grants.issueWrite("))
        self.assertNotIn("intent", write)
        self.assertNotIn("grants.issueRead", write)


if __name__ == "__main__":
    unittest.main()
