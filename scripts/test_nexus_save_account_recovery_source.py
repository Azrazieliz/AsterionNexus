#!/usr/bin/env python3
"""The ordinary Save action must reach real download authorization, not browsing."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/com/asterion/nexus"
NOTICE = (APP / "NexusOriginalAdmission.kt").read_text(encoding="utf-8").split(
    "internal fun NexusOriginalNotice(", 1
)[1]
ACCESS = (APP / "NexusBrowseSession.kt").read_text(encoding="utf-8").split(
    "internal fun NexusDownloadAccess(", 1
)[1].split("internal fun showRemoteImportReconnect(", 1)[0]


class OriginalAccountRecoverySourceTest(unittest.TestCase):
    def test_account_hold_reaches_the_existing_authorized_download_actions(self):
        self.assertIn('if(result.cloud)TextButton(onClick={repairingAccount=true}){Text("Download account")}', NOTICE)
        self.assertIn("if(repairingAccount)NexusDownloadAccess(", NOTICE)
        self.assertNotIn('onRoute("CloudConnect")', NOTICE)
        self.assertIn('NexusCloudPublication.selectAccount(app,browser,shown.active,before.epoch)', ACCESS)
        self.assertIn('check(directory.read().activeFor(browser))', ACCESS)

    def test_account_repair_is_bound_to_the_failed_notice_and_never_resubmits(self):
        self.assertIn('var repairingAccount by remember(notice)', NOTICE)
        self.assertIn('var accountChecked by remember(notice)', NOTICE)
        self.assertIn('repairingAccount=false;accountChecked=true', NOTICE)
        self.assertIn('Check Downloads before selecting again.', NOTICE)
        for submit in ('acquireNexusEntry(', 'admission.submit(', 'enqueue(', 'CloudConnect'):
            self.assertNotIn(submit, NOTICE)


if __name__ == "__main__":
    unittest.main()
