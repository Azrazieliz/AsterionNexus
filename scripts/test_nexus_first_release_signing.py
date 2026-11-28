#!/usr/bin/env python3
"""No-secret contract checks for the first Nexus release signer."""
import os
from pathlib import Path
import runpy
import tempfile
from types import SimpleNamespace
import unittest

SCRIPT = Path(__file__).with_name("deliver_verified_nexus_owner_windows.py")


class SigningContract(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        os.environ["NEXUS_DELIVERY_SHA"] = "a" * 40
        os.environ.setdefault("LOCALAPPDATA", tempfile.gettempdir())
        cls.ns = runpy.run_path(str(SCRIPT), run_name="signing_policy_not_main")

    def test_exact_source_all_three_gates_required(self):
        module = self.ns["gate"].__globals__
        original = module["api"]
        try:
            def fixture(path, authorization):
                if path.startswith("/branches/"):
                    return {"commit": {"sha": "a" * 40}}
                return {"workflow_runs": [
                    {"id": idx + 1, "name": name, "head_sha": "a" * 40,
                     "status": "completed", "conclusion": "success"}
                    for idx, name in enumerate(self.ns["GATES"])
                ]}
            module["api"] = fixture
            release_id, result = self.ns["gate"]("not-a-real-credential")
            self.assertEqual(release_id, 3)
            self.assertEqual(len(result), 3)
            def rejected(path, authorization):
                out = fixture(path, authorization)
                if "workflow_runs" in out:
                    out["workflow_runs"][1]["conclusion"] = "failure"
                return out
            module["api"] = rejected
            with self.assertRaisesRegex(RuntimeError, "Gate failed"):
                self.ns["gate"]("not-a-real-credential")
        finally:
            module["api"] = original

    def test_pinned_certificate_parsing(self):
        module = self.ns["certificate_digest_from_keytool"].__globals__
        original = module["run"]
        try:
            module["run"] = lambda *a, **k: SimpleNamespace(
                stdout="Alias name: nexus\nSHA256: " + ":".join(["AB"] * 32))
            env = {"NEXUS_OWNER_STORE_PASS": "not-a-real-secret"}
            self.assertEqual(self.ns["certificate_digest_from_keytool"](
                "keytool", "local-test.p12", env), "ab" * 32)
            module["run"] = lambda *a, **k: SimpleNamespace(stdout="no signing certificate")
            with self.assertRaises(AssertionError):
                self.ns["certificate_digest_from_keytool"](
                    "keytool", "local-test.p12", env)
        finally:
            module["run"] = original

    def test_first_key_only_after_gates_and_private_password(self):
        source = SCRIPT.read_text(encoding="utf-8")
        self.assertNotIn('CERT = "', source)
        self.assertIn("user_dpapi(password.encode", source)
        self.assertIn("assert all(existing)", source)
        self.assertIn("certificate_digest_from_keytool(keytool, key, env) == expected", source)
        self.assertLess(source.index("run_id,gates=gate(authorization)"),
                        source.index("signed=sign(unsigned)"))
        self.assertIn('"installed":False', source)


if __name__ == "__main__":
    unittest.main()
