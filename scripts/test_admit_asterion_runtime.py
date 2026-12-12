#!/usr/bin/env python3
"""Synthetic byte-level tests; no licensed SDK bytes or native execution."""
import hashlib
import io
from unittest import mock
import json
from pathlib import Path
import tempfile
import unittest
import zipfile
import admit_asterion_runtime as a

class NativeHandoffTests(unittest.TestCase):
    def setUp(self):
        self.manifest = b"<manifest/>"
        substitute = mock.patch.object(a, "MANIFEST_SHA", hashlib.sha256(self.manifest).hexdigest())
        substitute.start()
        self.addCleanup(substitute.stop)

    def make(self, root, omit=None, tamper=None, extra=None, *, change=None,
             omit_class=None, abi=183, manifest=None, receipt_suffix=b""):
        data = b"\x7fELF\x02\x01\x01" + bytes(9) + bytes((3, 0, abi, 0)) + b"synthetic"
        sha = hashlib.sha256(data).hexdigest()
        libs = [{"abi": "arm64-v8a", "name": n, "bytes": len(data), "sha256": sha}
                for n in sorted(a.QNN | a.RUNTIME)]
        receipt = {"schema": "asterion.phone-native-build/1", "profile": "phone", "nativeApi": 26,
                   "sdkLicenseLocalPackagingAcknowledged": True, "libraryReceipts": libs,
                   "sourceCheckpoint": dict(a.CHECKPOINT), "qualificationFixtures": False}
        dsp = {"schema": "asterion.qairt-dsp-assets/1", "architecture": "hexagon-v81",
               "sdk": "2.50.40.260831", "archiveSha256": a.QAIRT_SHA,
               "files": [{"name": n, "bytes": len(data), "sha256": sha} for n in sorted(a.DSP)]}
        encoded = json.dumps(dsp).encode()
        receipt["qairtDspManifestSha256"] = hashlib.sha256(encoded).hexdigest()
        if change:
            change(receipt)
        raw = json.dumps(receipt).encode()
        (root / a.FILES[1]).write_bytes(raw)
        jar = io.BytesIO()
        with zipfile.ZipFile(jar, "w") as classes:
            for name in a.BRIDGE_CLASSES - {omit_class}:
                classes.writestr("org/asterion/runtime/" + name + ".class",
                                 bytes.fromhex("cafebabe00000034") + b"synthetic")
        with zipfile.ZipFile(root / a.FILES[0], "w") as z:
            z.writestr("classes.jar", jar.getvalue())
            z.writestr("AndroidManifest.xml", self.manifest if manifest is None else manifest)
            z.writestr(a.RECEIPT_ASSET, raw + receipt_suffix)
            z.writestr("assets/asterion/qairt/v81/manifest.json", encoded)
            members = ["jni/arm64-v8a/" + n for n in a.QNN | a.RUNTIME]
            members += ["assets/asterion/qairt/v81/" + n for n in a.DSP]
            for name in members:
                if name != omit:
                    z.writestr(name, b"tampered!" if name == tamper else data)
            if extra:
                z.writestr(extra, data)
        return receipt

    def test_exact_recorded_components(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            receipt = self.make(root)
            self.assertEqual(a.verify_aar(root, receipt, "phone"), a.sha(root / a.FILES[0]))

    def test_missing_modified_or_additional_components(self):
        for args in ({"omit": "jni/arm64-v8a/libasterion_store.so"},
                     {"tamper": "assets/asterion/qairt/v81/libQnnHtpV81.so"},
                     {"extra": "jni/x86_64/libasterion_store.so"},
                     {"extra": "../bad.so"}):
            with tempfile.TemporaryDirectory() as d:
                root = Path(d)
                receipt = self.make(root, **args)
                with self.assertRaises((ValueError, KeyError)):
                    a.verify_aar(root, receipt, "phone")

    def test_source_tree_and_linked_mode_cannot_be_relabelled(self):
        changes = [
            lambda v: v.pop("sourceCheckpoint"),
            lambda v: v["sourceCheckpoint"].update(commit="0"*40),
            lambda v: v["sourceCheckpoint"].update(gitTree="1"*40),
            lambda v: v["sourceCheckpoint"].update(scope="unchecked"),
            lambda v: v.pop("qualificationFixtures"),
            lambda v: v.update(qualificationFixtures=True),
            lambda v: v.update(qualificationFixtures=0),
            lambda v: v.update(qairtDspManifestSha256="2"*64),
        ]
        for change in changes:
            with self.subTest(change=change), tempfile.TemporaryDirectory() as d:
                root = Path(d)
                receipt = self.make(root, change=change)
                with self.assertRaises(ValueError):
                    a.verify_aar(root, receipt, "phone")

    def test_exact_source_abi_bridge_and_raw_receipt(self):
        for kwargs in ({"manifest": b"different"}, {"omit_class": "NexusAcquisition"},
                       {"abi": 62}, {"receipt_suffix": b"\n"}):
            with self.subTest(**kwargs), tempfile.TemporaryDirectory() as d:
                root = Path(d)
                receipt = self.make(root, **kwargs)
                with self.assertRaises(ValueError):
                    a.verify_aar(root, receipt, "phone")
        with self.assertRaises(ValueError):
            a.parse_meta(b'{"qualificationFixtures":true,"qualificationFixtures":false}')

    def test_source_admission_rejects_non_gitlink_and_local_repin(self):
        pin = a.FILES_COMMIT.encode()
        exact = b"160000 commit " + pin + b"\tvendor/asterion-format"
        staged = b"160000 " + pin + b" 0\tvendor/asterion-format"
        with mock.patch.dict(a.os.environ, {"ASTERION_EXPECTED_SOURCE_REVISION": a.FILES_COMMIT}):
            with mock.patch.object(a, "git", side_effect=[pin, exact, staged]):
                self.assertEqual(a.pin(Path(".")), a.FILES_COMMIT)
            for rows in ([b"0"*40], [pin, b"040000 tree " + pin], [pin, exact, b"staged change"]):
                with mock.patch.object(a, "git", side_effect=rows), self.assertRaises(ValueError):
                    a.pin(Path("."))

    def test_ndk_prepared_admission_requires_independent_pins(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            (root / a.FILES[0]).write_bytes(b"synthetic AAR")
            (root / a.FILES[1]).write_bytes(b"synthetic receipt")
            record = {"aarSha256": a.sha(root / a.FILES[0]), "receiptSha256": a.sha(root / a.FILES[1])}
            pins = {"ASTERION_ANDROID_HOST": "ndk",
                    "ASTERION_PREPARED_RUNTIME_AAR_SHA256": record["aarSha256"],
                    "ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256": record["receiptSha256"]}
            with mock.patch.dict(a.os.environ, pins, clear=True), mock.patch.object(
                    a, "verify_record", return_value=record) as verify:
                self.assertEqual(a.verify_prepared_record(root, root, "ndk", initialize=True), record)
                verify.assert_called_once_with(root, root, "ndk", initialize=True)
                for key in pins:
                    with mock.patch.dict(a.os.environ, {key: ""}), self.assertRaises(ValueError):
                        a.verify_prepared_record(root, root, "ndk")
                (root / a.FILES[1]).write_bytes(b"changed receipt")
                with self.assertRaises(ValueError):
                    a.verify_prepared_record(root, root, "ndk")
            with mock.patch.object(a, "verify_record", return_value=record) as verify:
                self.assertEqual(a.verify_prepared_record(root, root, "phone"), record)
                verify.assert_called_once_with(root, root, "phone", initialize=False)

    def test_receipt_must_be_same_as_packaged(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            receipt = self.make(root)
            receipt["nativeApi"] = 35
            with self.assertRaises(ValueError):
                a.verify_aar(root, receipt, "phone")

if __name__ == "__main__":
    unittest.main()
