"""Authored source-only checks for immutable original evidence resolution."""
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from asterion.knowledge_providers import FileEvidenceResolver
from asterion.owned.contracts import Budget, OwnedFault


class OwnedEvidenceStreamingTests(unittest.TestCase):
    def test_authenticates_the_whole_binary_without_a_whole_file_buffer(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "original"
            blob = bytes(range(251)) * 20000
            path.write_bytes(blob)
            source = {"source": "attested-source", "revision": "exact",
                      "rights": {"use": True}, "path": str(path),
                      "bytes": len(blob), "sha256": sha256(blob).hexdigest(), "mime": "image/png"}
            def authorize(grant, record, purpose):
                self.assertEqual((grant, purpose), ("original-use", "knowledge-construction"))
            resolver = FileEvidenceResolver({"original": source}, authorize, maximum_bytes=len(blob))
            def reopen():
                return resolver(("original",), "original-use", Budget(96 << 10, len(blob)*2, 1024))
            row, = reopen()
            self.assertEqual(row["sha256"], source["sha256"])
            self.assertEqual(row["root"], "original")
            self.assertNotIn("raw", row)
            with path.open("r+b") as output:
                output.seek(-1, 2)
                output.write(b"\x00")
            with self.assertRaises(OwnedFault):
                reopen()

    def test_still_decodes_the_actual_native_descriptor(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "native"
            raw = b'{"value":43}'
            path.write_bytes(raw)
            source = {"source": "attested-source", "revision": "exact",
                      "rights": {"use": True}, "path": str(path),
                      "bytes": len(raw), "sha256": sha256(raw).hexdigest(), "mime": "application/asterion-native+json"}
            resolver = FileEvidenceResolver({"descriptor": source}, lambda *args: None, maximum_bytes=2048)
            row, = resolver(("descriptor",), "authorized", Budget(4096, 4096, 4096))
            self.assertEqual(row["native"], {"value": 43})

    def test_acquired_model_requires_the_exact_canonical_manifest(self):
        from types import SimpleNamespace
        from asterion.knowledge_providers import AcquiredModelResolver
        from asterion.owned.contracts import canonical, digest

        with TemporaryDirectory() as directory:
            path = Path(directory) / "manifest.json"
            manifest = {"origin": "asterion-developed", "architecture": {"profile": "E01"},
                        "state": "trained_candidate", "steps": 1, "parameters": {"kernel": {}},
                        "lineage": {"source": "observed"}, "evidence_roots": ["original"]}
            path.write_bytes(canonical(manifest))
            registry = {"authored": {"owned_model": directory, "revision": digest(manifest), "profile": "E01"}}
            resolver = AcquiredModelResolver(registry, lambda *args: None, maximum_manifest_bytes=4096)
            item = SimpleNamespace(grant="authorized", objective={})
            scope = {"model": "authored", "entries": [{"entry": "tensor"}]}
            def read():
                return resolver(scope, item, None, Budget(8192, 8192, 8192))
            self.assertEqual(read()["revision"], registry["authored"]["revision"])
            path.write_bytes(canonical({**manifest, "steps": 2}))
            with self.assertRaises(OwnedFault):
                read()
