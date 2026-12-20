#!/usr/bin/env python3
"""Offline regression of exact release matching: never Gradle, key or phone."""
import copy
import io
from pathlib import Path
import zipfile
import unittest
from unittest import mock

import nexus_release_checkpoint as revision


class ReleaseCheckpoint(unittest.TestCase):
    def setUp(self):
        self.work = revision.ReleaseIdentity("1"*40, "2"*40, "3"*40, "ndk-arm64")
        self.base = dict(source=self.work.wire(), nativeAarSha256="a"*64, nativeReceiptSha256="b"*64,
                         packageInputs="c"*64)

    def test_prefers_only_published_exact_outputs(self):
        receipt = {"schema": revision.SCHEMA, "stage": "unsigned-apk", "status": "complete",
                   "input": self.base, "outputs": {"unsigned": {"sha256": "d"*64, "bytes": 14}}}
        observer = mock.Mock(return_value=receipt["outputs"])
        self.assertTrue(revision.matches(receipt, "unsigned-apk", self.base, observer))
        observer.assert_called_once_with()
        for key, value in (("nativeAarSha256", "0"*64), ("nativeReceiptSha256", "0"*64),
                           ("packageInputs", "0"*64), ("source", {**self.work.wire(), "filesTree": "0"*40})):
            changed = copy.deepcopy(self.base); changed[key] = value
            observer.reset_mock()
            self.assertFalse(revision.matches(receipt, "unsigned-apk", changed, observer))
            observer.assert_not_called()
        receipt["status"] = "running"
        observer.reset_mock()
        self.assertFalse(revision.matches(receipt, "unsigned-apk", self.base, observer))
        observer.assert_not_called()

    def test_restored_graph_mismatch_fails_before_tool_checks(self):
        graph_names = revision.verifier.NEXUS_GRAPHS
        paths = {name: Path.cwd() for name in graph_names}
        expected = [{"sha256": pin, "bytes": 42} for name, (_, pin) in sorted(graph_names.items())]
        index = sorted(graph_names).index(revision.verifier.CREATOR_GRAPH)
        drifted = copy.deepcopy(expected)
        drifted[index]["sha256"] = "0"*64
        with mock.patch.object(revision, "artifact", side_effect=drifted+[{"sha256":"1"*64,"bytes":42}]), \
             mock.patch.object(revision.native, "content_id", return_value="2"*64) as gradle_inputs:
            with self.assertRaisesRegex(ValueError, "Source Creator graph differs"):
                revision.production_inputs(Path.cwd(), Path.cwd()/"gradle.bat", paths)
            gradle_inputs.assert_not_called()
        with mock.patch.object(revision, "artifact", side_effect=expected+[{"sha256":"1"*64,"bytes":42}]), \
             mock.patch.object(revision.native, "content_id", return_value="2"*64) as gradle_inputs:
            self.assertRegex(revision.production_inputs(Path.cwd(), Path.cwd()/"gradle.bat", paths),
                             r"^[0-9a-f]{64}$")
            gradle_inputs.assert_called_once()

    def test_output_is_reopened_before_skip(self):
        prior = {"schema": revision.SCHEMA, "stage": "unsigned-apk", "status": "complete",
                 "input": self.base, "outputs": {"unsigned": {"sha256": "d"*64, "bytes": 14}}}
        self.assertFalse(revision.matches(prior, "unsigned-apk", self.base,
                                          lambda: {"unsigned": {"sha256": "e"*64, "bytes": 14}}))
        self.assertFalse(revision.matches(prior, "unsigned-apk", self.base,
                                          mock.Mock(side_effect=ValueError("not a supported APK"))))

    def test_compiled_identity_must_bind_the_requested_sources(self):
        path = Path("/isolated/nexus.apk")
        tools = Path("/tools")
        badge = "package: name='com.asterion.nexus' versionCode='10011' versionName='0.1.10'"
        resources = 'resource 0x7f000001 string/nexus_source_revision\n  () "'+self.work.nexus+'"\n'
        with mock.patch.object(revision.subprocess,"check_output",side_effect=[badge,resources]):
            self.assertEqual(revision.compiled_identity(path,tools,self.work.nexus)["versionCode"],10011)
        with mock.patch.object(revision.subprocess,"check_output",side_effect=[badge,resources]):
            with self.assertRaisesRegex(ValueError,"compiled Nexus source"):
                revision.compiled_identity(path,tools,"0"*40)
        with mock.patch.object(revision.subprocess,"check_output",side_effect=[badge,resources]):
            with self.assertRaisesRegex(ValueError,"not a newer"):
                revision.compiled_identity(path,tools,self.work.nexus,10011)

    def test_signed_payload_may_add_signatures_but_not_replace_code(self):
        def apk(rows):
            stream = io.BytesIO()
            with zipfile.ZipFile(stream, "w") as archive:
                for name, value in rows:
                    archive.writestr(name, value)
            stream.seek(0)
            return stream
        core = [("classes.dex", b"actual dex"), ("AndroidManifest.xml", b"manifest"),
                ("assets/asterion/native-build-receipt.json", b"exact receipt")]
        v1 = [("META-INF/NEXUS.SF", b"metadata"), ("META-INF/NEXUS.RSA", b"signature")]
        self.assertTrue(revision.same_payload(apk(core),apk(core+v1)))
        substitute = [(name, value if name!="classes.dex" else b"altered dex") for name,value in core]
        self.assertFalse(revision.same_payload(apk(core),apk(substitute+v1)))
        self.assertFalse(revision.same_payload(apk(core),apk(core+v1+[("assets/extra",b"data")])))

    def test_interruption_never_commits_a_completed_stage(self):
        writes = []
        ledger = Path("receipt.json")
        with mock.patch.object(revision.native,"atomic",side_effect=lambda p,x:writes.append((p,copy.deepcopy(x)))):
            with self.assertRaises(KeyboardInterrupt):
                with revision.stage(ledger,"unsigned-apk",self.base) as outputs:
                    outputs["unsigned"] = {"bytes":42}
                    raise KeyboardInterrupt
        self.assertEqual([x["status"] for _,x in writes],["running","failed"])
        self.assertEqual(len({path for path,_ in writes}),1)
        self.assertEqual(writes[0][0].parent,Path("attempts"))
        self.assertNotIn(ledger,[path for path,_ in writes])
        self.assertIn("elapsedSeconds",writes[-1][1])
        self.assertNotIn("outputs",writes[-1][1])

    def test_received_artifact_cannot_broaden_authority(self):
        signed = {"sha256": "a"*64, "bytes": 42}
        transfer_id = "1"*32
        good = {"id": transfer_id, "state": "completed", "result": {
            "verified": True, "sha256": signed["sha256"], "size": signed["bytes"], "android_uri": "content://vault/exact",
            "location": "Downloads/Asterion Control/Nexus.apk"}}
        self.assertEqual(revision.transfer_evidence(good, transfer_id, signed)["installed"], False)
        for key, value in (("id", "2"*32), ("state", "running"),
                           ("result", {**good["result"], "verified": False}),
                           ("result", {**good["result"], "sha256": "b"*64}),
                           ("result", {**good["result"], "size": 43})):
            with self.subTest(key=key), self.assertRaises(ValueError):
                revision.transfer_evidence({**good, key:value}, transfer_id, signed)

if __name__ == "__main__":
    unittest.main()
