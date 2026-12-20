#!/usr/bin/env python3
"""Current mounted TeraBox connection intent and nonpersistent credentials."""
from pathlib import Path
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"


def connection_guard(workspace, dialog):
    assert "val saved=access.snapshot?:return" in workspace
    assert "val firstAvailable=saved.uploadChoice()==NexusCloudAccess.UploadChoice.CONNECT_FIRST" in workspace
    assert "val canAdd=accounts.isNotEmpty()||firstAvailable" in workspace
    assert "saved.firstConnection(connectOnOpen,access.retries)" in workspace
    connect, submit = workspace.split("if(addingAccount&&canAdd)ConnectNexusAccount(", 1)
    assert "if(canAdd)UnifiedButton(" in connect and "addingAccount=true" in connect
    request = submit.split("val linked=readSavingMode()", 1)[0]
    verified = request.index("check(saved.sameDownloadSettings(before))")
    first = request.index("if(first)check(before.uploadChoice()==NexusCloudAccess.UploadChoice.CONNECT_FIRST)")
    issued = request.index("NexusCloudPublication.addAccount(ctx,label,token,firstOnly=first)")
    assert verified < first < issued
    assert "var session by remember{mutableStateOf(\"\")}" in dialog
    assert "rememberSaveable" not in dialog and "PasswordVisualTransformation()" in dialog
    assert dialog.index("val token=session.trim()") < dialog.rindex('session=""') < dialog.index("submit(label.trim(),token,automatic)")


class CloudContextConnectionsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workspace = (SOURCE / "NexusUnifiedWorkspace.kt").read_text().split("private fun NexusUnifiedCloud(", 1)[1]
        cls.workspace = cls.workspace.split("private fun NexusUnifiedOrganize(", 1)[0]
        cls.dialog = (SOURCE / "NexusBrowseSession.kt").read_text().split("fun ConnectNexusAccount(", 1)[1]
        cls.dialog = cls.dialog.split("private class DownloadAccounts", 1)[0]

    def test_explicit_and_eligible_connection_owns_ephemeral_input(self):
        connection_guard(self.workspace, self.dialog)

    def test_guard_detects_unconditional_form_and_unverified_submission(self):
        for marker in ("if(addingAccount&&canAdd)ConnectNexusAccount(", "check(saved.sameDownloadSettings(before))"):
            self.assertIn(marker, self.workspace)
            with self.assertRaises((AssertionError, ValueError)):
                connection_guard(self.workspace.replace(marker, "REMOVED_GUARD", 1), self.dialog)
        with self.assertRaises(AssertionError):
            connection_guard(self.workspace, self.dialog.replace("var session by remember", "var session by rememberSaveable", 1))


if __name__ == "__main__":
    unittest.main()
