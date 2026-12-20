import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import restore_nexus_retained_assets as restore


class RestoreRetainedAssets(unittest.TestCase):
    def setUp(self):
        self.home = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.source = self.home / "source"
        self.target = self.home / "target"
        self.source.mkdir()
        self.target.mkdir()
        self.receipt = self.home / "receipt.json"
        self.paths = {
            "assets/one.bin": "fusion/src/main/assets/one.bin",
            "assets/two.bin": "app/src/main/assets/two.bin",
        }
        self.enterContext(patch.object(restore, "ASSETS", self.paths))
        self.enterContext(patch.object(restore, "git_head", side_effect=lambda p: ("a" if p == self.source else "b") * 40))
        pins = {}
        for name, relative in self.paths.items():
            f = self.source / relative
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_bytes(name.encode())
            pins[name] = hashlib.sha256(name.encode()).hexdigest()
        self.receipt.write_text(json.dumps({"commit": "a" * 40, "component_sha256": pins}))
        self.pin = hashlib.sha256(self.receipt.read_bytes()).hexdigest()

    def stage(self, **kw):
        args = dict(donor=self.source, checkout=self.target, receipt=self.receipt,
                    receipt_sha=self.pin, nexus_revision="b" * 40)
        return restore.stage_assets(**(args | kw))

    def test_exact_assets_are_copied_and_repeat_is_idempotent(self):
        one = self.stage()
        two = self.stage()
        self.assertEqual(len(one), 2)
        self.assertEqual(two, [])
        for rel in self.paths.values():
            self.assertEqual((self.target / rel).read_bytes(), (self.source / rel).read_bytes())

    def test_wrong_donor_bytes_prevent_any_publication(self):
        (self.source / self.paths["assets/two.bin"]).write_bytes(b"altered")
        with self.assertRaisesRegex(ValueError, "Donor bytes"):
            self.stage()
        self.assertEqual(list(self.target.iterdir()), [])

    def test_existing_mismatch_is_not_overwritten(self):
        bad = self.target / self.paths["assets/two.bin"]
        bad.parent.mkdir(parents=True)
        bad.write_bytes(b"keep")
        with self.assertRaisesRegex(ValueError, "Existing checkout asset"):
            self.stage()
        self.assertEqual(bad.read_bytes(), b"keep")
        self.assertFalse((self.target / self.paths["assets/one.bin"]).exists())

    def test_overlapping_roots_and_unverified_receipt_are_rejected(self):
        with self.assertRaisesRegex(ValueError, "distinct"):
            self.stage(checkout=self.source)
        with self.assertRaisesRegex(ValueError, "receipt digest"):
            self.stage(receipt_sha="0" * 64)
        with self.assertRaisesRegex(ValueError, "checkout revision"):
            self.stage(nexus_revision="0" * 40)
        self.assertEqual(list(self.target.iterdir()), [])

    def test_rejects_link_outside_the_checkout(self):
        private = self.home / "private"
        private.mkdir()
        (self.target / "app").symlink_to(private, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "escapes"):
            self.stage()
        self.assertEqual(list(private.iterdir()), [])
