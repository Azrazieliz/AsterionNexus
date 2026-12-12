#!/usr/bin/env python3
"""Offline verification of guarded owner correction identity. No credentials or device calls."""
import importlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

BRANCH = "work/nexus-physical-acceptance-corrections-20261212"
HEAD = "139d8cb7db5253b842aeb51496229842db77936d"
ENV = {"NEXUS_DELIVERY_SHA": HEAD, "NEXUS_DELIVERY_BRANCH": BRANCH,
       "LOCALAPPDATA": tempfile.gettempdir()}
BADGE = "package: name='com.asterion.nexus' versionCode='10008' versionName='0.1.7' platformBuildVersionCode='36'"
TABLE = ('Binary APK\nPackage name=com.asterion.nexus id=7f\n  type string id=01 entryCount=1\n'
         '    resource 0x7f010000 string/nexus_source_revision\n      () "' + HEAD + '"\n')


class CorrectionDelivery(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with patch.dict(os.environ, ENV), patch.dict(sys.modules), patch.object(
                sys, "path", [str(Path(__file__).parent)] + sys.path):
            sys.modules.pop("deliver_verified_nexus_owner_windows", None)
            sys.modules.pop("deliver_interim_nexus_owner_windows", None)
            cls.module = importlib.import_module("deliver_interim_nexus_owner_windows")

    def test_in_place_only(self):
        m = self.module
        self.assertIn(BRANCH, m.APPROVED_RUNTIME)
        self.assertNotIn(BRANCH, m.delivery.FINAL_BRANCHES)
        self.assertEqual(m.BRANCH, BRANCH)
        self.assertNotEqual(BRANCH, m.delivery.FIRST_RELEASE_BRANCH)
        self.assertEqual(m.CORRECTION_BASE, HEAD)
        m.correction_identity(BADGE, TABLE, HEAD)
        for old, new in (("10008", "10007"), ("0.1.7", "0.1.6"),
                         ("nexus", "nexus.test"), ("nexus", "nexusX")):
            with self.subTest(wrong=new), self.assertRaises(AssertionError):
                m.correction_identity(BADGE.replace(old, new), TABLE, HEAD)

    def test_no_stale_or_ambiguous_revision(self):
        for bad in (TABLE.replace(HEAD, "unknown"), TABLE.replace(HEAD, "b" * 40),
                    TABLE * 2, TABLE + '       (fr) "another revision"\n',
                    TABLE.replace("string/nexus_source_revision", "string/not_this"), ""):
            with self.assertRaises(AssertionError):
                self.module.correction_identity(BADGE, bad, HEAD)

    def test_correction_history(self):
        m = self.module
        with patch.object(m, "git", return_value=HEAD) as run:
            m.correction_source(".", "a" * 40)
            run.assert_called_once_with(".", "merge-base", HEAD, "a" * 40)
        with patch.object(m, "git", return_value="b" * 40), self.assertRaises(AssertionError):
            m.correction_source(".", "a" * 40)

    def test_other_signer_stops_before_signing(self):
        m = self.module
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "android-sdk/build-tools/36.0.0"
            target.mkdir(parents=True)
            for name in ("apksigner.bat", "aapt.exe"):
                (target / name).touch()
            with patch.object(m.delivery, "TOOLS", Path(tmp)), patch.object(
                    m.delivery, "ensure_owner_signing_identity", return_value=(None, "0" * 64)), patch.object(
                    m.delivery, "run") as invoke:
                with self.assertRaisesRegex(AssertionError, "Unexpected signing identity"):
                    m.delivery.sign(Path(tmp) / "unsigned.apk", expected_cert=m.CERT)
                invoke.assert_not_called()

    def test_verified_ndk_only(self):
        m = self.module
        row = dict(profile="ndk", qualificationFixtures=False, sourceRevision=m.APPROVED_RUNTIME[BRANCH],
                   sourceGitTree=m.CORRECTION_TREE, aarSha256=m.CORRECTION_AAR,
                   receiptSha256=m.CORRECTION_RECEIPT)
        m.correction_handoff(row)
        for key in row:
            with self.subTest(key=key), self.assertRaises(AssertionError):
                m.correction_handoff({**row, key: "changed"})

    def test_correction_uses_all_three_exact_push_gates(self):
        m = self.module
        self.assertEqual(len(m.GATES), 3)
        runs = [dict(id=i, name=k, path=v, event="push", head_branch=BRANCH, head_sha=HEAD,
                     head_repository={"full_name": m.delivery.REPO},
                     status="completed", conclusion="success") for i, (k, v) in enumerate(m.GATE_PATHS.items())]
        def selected(entries):
            with patch.object(m.delivery, "api", side_effect=[{"commit":{"sha":HEAD}}, {"workflow_runs":entries}]):
                return m.source_runs(None, HEAD)
        self.assertEqual(set(selected(runs)), set(m.GATES))
        for key, value in (("head_sha", "a" * 40), ("head_branch", "other"), ("event", "pull_request"),
                           ("path", ".github/workflows/other.yml"), ("head_repository", {"full_name":"other/repo"})):
            with self.subTest(key=key):
                self.assertEqual(len(selected([{**runs[0], key:value}] + runs[1:])), 2)
        failed = {**runs[0], "id":1000, "conclusion":"failure"}
        self.assertEqual(selected(runs+[failed])[m.GATES[0]], failed)
        with patch.object(m.delivery, "api", return_value={"commit":{"sha":"a" * 40}}), self.assertRaises(AssertionError):
            m.source_runs(None, HEAD)

    def test_cannot_optimize_away_guards(self):
        p = Path(__file__).with_name("deliver_interim_nexus_owner_windows.py")
        result = subprocess.run([sys.executable, "-O", str(p)], env={**os.environ, **ENV},
                                capture_output=True, text=True, timeout=15)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("requires integrity assertions", result.stderr)

if __name__ == "__main__":
    unittest.main()
