"""Authored source-only regressions for packaging an exact acquired bundle."""
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.package import _owned_parameter_spans, construct_digest


class OwnedParameterStagingTests(unittest.TestCase):
    def test_exact_native_ranges_and_whole_file_binding(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "parameter"
            raw = b"abcdefghij"
            path.write_bytes(raw)
            budget = Budget(1 << 20, 1 << 20, 1 << 20)
            ranges = _owned_parameter_spans(path, len(raw), sha256(raw).hexdigest(), budget, span_bytes=4)
            self.assertEqual([(a, b) for a, b, _, _ in ranges], [(0, 4), (4, 4), (8, 2)])
            domain = b"chunk/v1/" + (6).to_bytes(2, "little")
            for offset, length, native, digest in ranges:
                block = raw[offset:offset+length]
                old = b"ASTERION\0SHA256\0" + len(domain).to_bytes(8, "little") + domain + len(block).to_bytes(8, "little") + block
                self.assertEqual((native, digest), (sha256(old).hexdigest(), sha256(block).hexdigest()))
                self.assertEqual(native, construct_digest(6, block))
            for extent, pin in ((len(raw)-1, sha256(raw).hexdigest()), (len(raw), sha256(b"wrong").hexdigest())):
                with self.assertRaises(OwnedFault):
                    _owned_parameter_spans(path, extent, pin, budget, span_bytes=4)
