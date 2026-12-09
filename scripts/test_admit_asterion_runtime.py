#!/usr/bin/env python3
"""Synthetic byte-level tests; no licensed SDK bytes or native execution."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import zipfile
import admit_asterion_runtime as a

class NativeHandoffTests(unittest.TestCase):
    def make(self, root, omit=None, tamper=None, extra=None):
        data = b"synthetic"
        sha = hashlib.sha256(data).hexdigest()
        libs = [{"abi": "arm64-v8a", "name": n, "bytes": len(data), "sha256": sha}
                for n in sorted(a.QNN | a.RUNTIME)]
        receipt = {"schema": "asterion.phone-native-build/1", "profile": "phone", "nativeApi": 26,
                   "sdkLicenseLocalPackagingAcknowledged": True, "libraryReceipts": libs}
        dsp = {"schema": "asterion.qairt-dsp-assets/1", "architecture": "hexagon-v81",
               "sdk": "2.50.40.260831", "archiveSha256": a.QAIRT_SHA,
               "files": [{"name": n, "bytes": len(data), "sha256": sha} for n in sorted(a.DSP)]}
        with zipfile.ZipFile(root / a.FILES[0], "w") as z:
            z.writestr("classes.jar", data)
            z.writestr("AndroidManifest.xml", data)
            z.writestr("assets/asterion/native-build-receipt.json", json.dumps(receipt))
            z.writestr("assets/asterion/qairt/v81/manifest.json", json.dumps(dsp))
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

    def test_receipt_must_be_same_as_packaged(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            receipt = self.make(root)
            receipt["nativeApi"] = 35
            with self.assertRaises(ValueError):
                a.verify_aar(root, receipt, "phone")

if __name__ == "__main__":
    unittest.main()
