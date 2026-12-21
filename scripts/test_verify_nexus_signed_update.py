#!/usr/bin/env python3
import hashlib
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
import warnings
import zipfile

import admit_asterion_runtime as runtime
import verify_nexus_signed_update as verify


class SignedUpdateTest(unittest.TestCase):
    def setUp(self):
        area = tempfile.TemporaryDirectory()
        self.addCleanup(area.cleanup)
        root = Path(area.name)
        self.inputs = {
            "AndroidManifest.xml": b"compiled-manifest",
            "classes.dex": b"compiled-code",
            "resources.arsc": b"compiled-source-marker",
            "assets/model": b"verified-model",
            runtime.RECEIPT_ASSET: b"exact native receipt bytes",
        }
        self.args = SimpleNamespace(
            build_tools=root, unsigned=root/"unsigned.apk", signed=root/"signed.apk",
            unsigned_receipt=root/"receipt.json", nexus="a"*40, files="b"*40,
            files_tree="c"*40, version=10011, installed_version=10009, version_name="0.1.10",
            installed_cert="d"*64, retained_cert="d"*64,
        )
        self.write_zip(self.args.unsigned, self.inputs)
        self.write_zip(self.args.signed, self.inputs, compression=zipfile.ZIP_DEFLATED)
        native_receipt = hashlib.sha256(self.inputs[runtime.RECEIPT_ASSET]).hexdigest()
        self.receipt = {
            "commit": self.args.nexus, "sha256": verify.file_hash(self.args.unsigned),
            "bytes": self.args.unsigned.stat().st_size, "signing": "unsigned_private_owner_signing_required",
            "component_sha256": {runtime.RECEIPT_ASSET: native_receipt},
            "native_runtime_handoff": {
                "sourceRevision": self.args.files, "sourceGitTree": self.args.files_tree,
                "qualificationFixtures": False, "aarSha256": "e"*64, "receiptSha256": native_receipt,
            },
        }
        self.save_receipt()
        self.output = {
            "aapt": "package: name='com.asterion.nexus' versionCode='10011' versionName='0.1.10' platformBuildVersionName='16'\n",
            "aapt2": f'Package name=com.asterion.nexus\n  type string\n    resource 0x7f123456 string/nexus_source_revision\n      () "{self.args.nexus}"\n',
            "apksigner": ("Verified using v2 scheme (APK Signature Scheme v2): true\n"
                          "Signer #1 certificate SHA-256 digest: " + self.args.installed_cert + "\n"),
        }

    @staticmethod
    def write_zip(path, contents, compression=zipfile.ZIP_STORED):
        with zipfile.ZipFile(path, "w", compression=compression) as apk:
            for name, payload in contents.items():
                apk.writestr(name, payload)

    def save_receipt(self):
        self.args.unsigned_receipt.write_text(json.dumps(self.receipt), encoding="utf-8")

    def tools(self, directory, tool, *args):
        self.assertEqual(self.args.build_tools, directory)
        self.assertEqual(self.args.signed, args[-1])
        return self.output[tool]

    def test_exact_package_emits_candidate_not_delivery_or_installation(self):
        result = verify.verify(self.args, tool=self.tools)
        self.assertEqual(result["source"], self.args.nexus)
        self.assertEqual(result["files_tree"], self.args.files_tree)
        self.assertEqual(result["sha256"], verify.file_hash(self.args.signed))
        self.assertFalse(result["installed"])
        self.assertFalse(result["phone_verified"])

    def test_wrong_signer_and_no_upgrade_fail_closed(self):
        self.args.retained_cert = "f"*64
        with self.assertRaisesRegex(ValueError, "retained signer"):
            verify.verify(self.args, tool=self.tools)
        self.args.retained_cert = self.args.installed_cert
        self.args.installed_version = self.args.version
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            verify.verify(self.args, tool=self.tools)

    def test_extra_signer_and_changed_compiled_revision_rejected(self):
        good = self.output["apksigner"]
        self.output["apksigner"] += "Signer #2 certificate SHA-256 digest: " + "f"*64 + "\n"
        with self.assertRaisesRegex(ValueError, "single retained"):
            verify.verify(self.args, tool=self.tools)
        self.output["apksigner"] = good
        self.output["aapt2"] = self.output["aapt2"].replace(self.args.nexus, "e"*40)
        with self.assertRaisesRegex(ValueError, "source revision"):
            verify.verify(self.args, tool=self.tools)

    def test_split_cannot_be_substituted_for_a_standalone_apk(self):
        self.output["aapt"] = self.output["aapt"].rstrip() + " split='feature_ui'\n"
        with self.assertRaisesRegex(ValueError, "standalone"):
            verify.verify(self.args, tool=self.tools)

    def test_only_real_signature_files_may_be_added(self):
        v1 = {"META-INF/MANIFEST.MF": b"manifest",
              "META-INF/NEXUS.SF": b"signatures", "META-INF/NEXUS.RSA": b"certificate"}
        self.write_zip(self.args.signed, dict(self.inputs, **v1))
        verify.verify(self.args, tool=self.tools)
        self.write_zip(self.args.signed, dict(self.inputs, **v1, **{"META-INF/NEW.SF": b"unexpected"}))
        with self.assertRaisesRegex(ValueError, "unexpected files"):
            verify.verify(self.args, tool=self.tools)

    def test_changed_dex_and_duplicate_entries_rejected(self):
        self.write_zip(self.args.signed, dict(self.inputs, **{"classes.dex": b"modified-code"}))
        with self.assertRaisesRegex(ValueError, "classes.dex"):
            verify.verify(self.args, tool=self.tools)
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(self.args.signed, "a") as apk:
                apk.writestr("classes.dex", b"duplicate")
        with self.assertRaisesRegex(ValueError, "Duplicate entry"):
            verify.verify(self.args, tool=self.tools)

    def test_receipt_must_describe_the_embedded_exact_runtime(self):
        self.receipt["native_runtime_handoff"]["receiptSha256"] = "0"*64
        self.receipt["component_sha256"][runtime.RECEIPT_ASSET] = "0"*64
        self.save_receipt()
        with self.assertRaisesRegex(ValueError, "admitted native receipt"):
            verify.verify(self.args, tool=self.tools)
        self.receipt["native_runtime_handoff"]["sourceGitTree"] = "1"*40
        self.save_receipt()
        with self.assertRaisesRegex(ValueError, "exact authorized production pair"):
            verify.verify(self.args, tool=self.tools)


if __name__ == "__main__":
    unittest.main()
