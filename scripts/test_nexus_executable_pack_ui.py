#!/usr/bin/env python3
"""Source contracts for the Nexus owner-facing pack path, not Android execution."""
from pathlib import Path
import unittest
from xml.etree import ElementTree

MAIN = Path(__file__).resolve().parents[1] / 'app/src/main'
NEXUS = MAIN / 'java/com/asterion/nexus'
SCREEN = 'NexusExecutablePackActivity'
UI = (NEXUS / f'{SCREEN}.kt').read_text(encoding="utf-8")


class ExecutablePackEntry(unittest.TestCase):
    def test_from_asterion_documents_to_private_screen(self):
        manifest = ElementTree.parse(MAIN / 'AndroidManifest.xml')
        android = '{http://schemas.android.com/apk/res/android}'
        entries = [a for a in manifest.findall('application/activity')
                   if a.get(android + 'name') == 'com.asterion.nexus.' + SCREEN]
        self.assertEqual(len(entries), 1)
        self.assertEqual(entries[0].get(android + 'exported'), 'false')
        self.assertIsNone(entries[0].find('intent-filter'))
        home = (NEXUS / 'NexusPremiumHomeActivity.kt').read_text(encoding='utf-8')
        self.assertIn('NexusAsterionWorkspaceActivity::class.java', home)
        workspace = (NEXUS / 'NexusAsterionWorkspaceActivity.kt').read_text(encoding='utf-8')
        self.assertIn('NexusAsterionShelf(this,', workspace)
        self.assertIn(SCREEN + '::class.java', workspace)  # upstream fallback
        for source in ['NexusAsterionShelf.kt', 'NexusFirstFilesActivity.kt']:
            self.assertIn(SCREEN + '::class.java', (NEXUS / source).read_text(encoding='utf-8'))

    def test_two_independent_picks_one_explicit_install(self):
        callbacks = UI.split('val pickGrant =', 1)[1].split('fun install()', 1)[0]
        self.assertEqual(callbacks.count('rememberLauncherForActivityResult(LocalDocument())'), 2)
        self.assertIn('Intent.EXTRA_LOCAL_ONLY, true', UI)
        self.assertIn('NexusExecutablePack.readGrant(app, uri, signal)', callbacks)
        self.assertIn('reviewed = uri to it', callbacks)
        self.assertNotIn('install(', callbacks)
        self.assertIn('val (grantUri, grant) = reviewed ?: return', UI)
        self.assertIn('if (!importing || uri == grantUri) return', UI)
        self.assertIn('source != null && chosen != null && source != chosen.first', UI)
        self.assertEqual(UI.count('NexusExecutablePack.install('), 1)
        self.assertIn('NexusExecutablePack.install(app, uri, grantUri, grant, signal, progress)', UI)
        self.assertIn('onClick = { install() }', UI)
        for pin in ('grant.packSha256', 'grant.manifestSha256', 'grant.grantSha256', '"trustedKeys"', '"revokedKeys"'):
            self.assertIn(pin, UI)
        for forbidden in ('rememberSaveable', 'takePersistableUriPermission', 'intent.data', 'getStringExtra('):
            self.assertNotIn(forbidden, UI)

    def test_saved_list_is_not_a_verification_or_execution(self):
        self.assertIn('NexusExecutablePack.installed(app) { unavailable++ }', UI)
        self.assertIn('PackIdentity(edition, false)', UI)
        self.assertIn('onClick = { check(edition.id) }', UI)
        self.assertIn('NexusExecutablePack.verify(app, id, signal, progress)', UI)
        self.assertIn('NexusExecutablePack.opening(app, current.id, entry.profile)', UI)
        self.assertEqual(UI.count('startActivity('), 1)
        for forbidden in ('NexusNativeExecutionGate', 'NexusNativeAcquisitionActivity', 'runtime.request(', 'compute('):
            self.assertNotIn(forbidden, UI)

    def test_all_nine_status_only_follows_an_independent_native_readback(self):
        self.assertIn("mutableStateOf<NexusExecutablePack.Verified?>(null)", UI)
        self.assertIn("current.readbackSha256", UI)
        receiver = (NEXUS / 'NexusExecutablePack.kt').read_text(encoding="utf-8")
        index = receiver.split('private fun saved(', 1)[1].split('fun verify(', 1)[0]
        self.assertNotIn("Reopened(", index)
        self.assertNotIn("NexusExecutableReadback", index)
        live = receiver.split('private fun inspect(', 1)[1].split('private fun receipt(', 1)[0]
        ordered = ["roster(raw, owner)", "baseline.opening(c, plan, file, row, false",
                   "NexusFirstRevision.verify(", "checkBinding(", "derivativeValidate",
                   "NexusInitialRoutes.observe(", "NexusExecutableReadback.digest(", "return Reopened("]
        positions = [live.index(step) for step in ordered]
        self.assertEqual(positions, sorted(positions))
        for forbidden in ("NexusCreatorTraining", "NexusCreatorJobs", "NexusCreatorFit", "NexusCreatorCore"):
            self.assertNotIn(forbidden, live)

    def test_stop_discards_worker_result_and_errors_are_public(self):
        self.assertIn('if (running != null) return', UI)
        self.assertIn('withContext(Dispatchers.IO)', UI)
        self.assertIn('signal.throwIfCanceled()\n                    done(result)', UI)
        self.assertIn('override fun onStop() {\n        running?.cancel()', UI)
        self.assertIn('running === signal && !signal.isCanceled && !isDestroyed', UI)
        self.assertIn('catch (e: LinkageError)', UI)
        self.assertIn('NexusExecutablePack.problem(e)', UI)
        self.assertNotIn('e.message', UI)


if __name__ == '__main__':
    unittest.main()
