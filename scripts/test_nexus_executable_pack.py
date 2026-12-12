#!/usr/bin/env python3
"""Wire, extent and preservation regressions; no real Files models are required."""

import hashlib
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest

import nexus_executable_pack as pack


class ExecutablePackTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name)
        self.paths, self.payloads, self.rows = {}, {}, []
        for i, role in enumerate(pack.PROFILES, 1):
            # Synthetic data exercises the transport only; Android's native
            # first-edition check must reject it as an actual package.
            payload = role.encode() * 120
            self.payloads[role] = payload
            if role in pack.EXECUTABLES:
                path = root / (role + ".asterion")
                path.write_bytes(payload)
                self.paths[role] = path
            self.rows.append({
                "profile": role, "namespace": f"de305d54-75b4-431b-adb2-{i:012x}",
                "revision": "1" * 64, "manifestChunk": "2" * 64, "closureDigest": "3" * 64,
                "candidateSha256": hashlib.sha256(payload).hexdigest(),
            })
        self.manifest = root / "manifest.json"
        self.output = root / "offline.nexexec"
        self.write_manifest()

    def write_manifest(self):
        self.manifest.write_text(json.dumps({"schema": pack.FORMAT, "files": self.rows}, indent=2))

    def export(self, limit=50000):
        return pack.export(self.manifest, self.paths, self.output, limit)

    def test_exact_wire_and_deterministic_digest(self):
        receipt = self.export()
        full = self.output.read_bytes()
        # Shared with NexusExecutableStreamTest: independent producer/reader parity.
        self.assertEqual(len(full), 9749)
        self.assertEqual(receipt["manifestSha256"], "6cc9517b60ec02c317ef2c29680d8610e66849d8953cca886a34e42f3fea27f0")
        self.assertEqual(receipt["packSha256"], "4408961a4ca23d21ae3693b7275bec5f5499a4811d0bbdc43abdae178d1a9603")
        wire = io.BytesIO(full)
        self.assertEqual(wire.read(8), b"NEXEXE01")
        size = struct.unpack(">I", wire.read(4))[0]
        manifest = wire.read(size)
        self.assertEqual(json.loads(manifest), {"schema": pack.FORMAT, "files": self.rows})
        for role in pack.EXECUTABLES:
            n = struct.unpack(">Q", wire.read(8))[0]
            self.assertEqual(wire.read(n), self.payloads[role])
        self.assertEqual(wire.read(1), b"")
        self.assertEqual(receipt, {
            "bytes": len(full), "packSha256": hashlib.sha256(full).hexdigest(),
            "manifestSha256": hashlib.sha256(manifest).hexdigest()
        })
        other = self.output.with_name("same.nexexec")
        self.assertEqual(pack.export(self.manifest, self.paths, other, len(full)), receipt)
        self.assertEqual(other.read_bytes(), full)

    def test_tampering_does_not_publish_partial_pack(self):
        p = self.paths["E09"]
        p.write_bytes(b"x" * p.stat().st_size)
        with self.assertRaisesRegex(ValueError, "exact preserved"):
            self.export()
        self.assertFalse(self.output.exists())
        self.assertEqual(list(self.output.parent.glob(".nexexec-*.pending")), [])

    def test_cannot_replace_or_deliver_over_ceiling(self):
        self.output.write_bytes(b"untouched")
        with self.assertRaises(FileExistsError):
            self.export()
        self.assertEqual(self.output.read_bytes(), b"untouched")
        self.output.unlink()
        with self.assertRaises(ValueError):
            self.export(32)
        self.assertFalse(self.output.exists())

    def test_missing_and_noncanonical_roster_rejected(self):
        path = self.paths.pop("E03")
        with self.assertRaises(ValueError):
            self.export()
        self.paths["E03"] = path
        self.rows[0], self.rows[1] = self.rows[1], self.rows[0]
        self.write_manifest()
        with self.assertRaises(ValueError):
            self.export()
        self.assertFalse(self.output.exists())

    def test_duplicate_json_field_rejected(self):
        self.manifest.write_text('{"schema":"shadow","schema":"actual","files":[]}')
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            self.export()


if __name__ == "__main__":
    unittest.main()
