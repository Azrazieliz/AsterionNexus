import hashlib
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from remote_corpus.enumerate import scan
from remote_corpus.provider import CorpusError
from remote_corpus.tests.test_gateway import ROOT, SCOPE, metadata


class FakeClient:
    base = "https://fixture.example"
    def __init__(self):
        self.calls = []
    def list_page(self, account, root, cursor, **options):
        self.calls.append(cursor)
        if cursor is None:
            return dict(items=[metadata()], next_cursor="resume-first",
                        state="rate_limited", retry_after_seconds=90)
        if cursor == "resume-first":
            return dict(items=[metadata(ROOT+"/second.png", 13)], next_cursor=None,
                        state="page")
        raise AssertionError("unexpected cursor")


class DurableManifestTest(unittest.TestCase):
    def test_mid_scan_throttle_and_crash_suffix_recover(self):
        client = FakeClient()
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)/"selected.jsonl"
            with patch("remote_corpus.enumerate.time.time", return_value=100):
                first = scan(client, SCOPE, ROOT, path, "image")
                self.assertEqual(first["count"], 1)
                self.assertFalse(first["done"])
                self.assertEqual(first["retry_not_before"], 190)
                committed = path.read_bytes()
                with self.assertRaises(CorpusError) as waiting:
                    scan(client, SCOPE, ROOT, path, "image")
                self.assertEqual(waiting.exception.status, 429)
                self.assertEqual(client.calls, [None])
            # Simulate power loss after flushing the next page, before its
            # checkpoint commits. Recovery must discard ONLY that suffix.
            with path.open("ab") as output:
                output.write(b"uncommitted")
            with patch("remote_corpus.enumerate.time.time", return_value=191):
                last = scan(client, SCOPE, ROOT, path, "image")
                self.assertTrue(last["done"])
                self.assertEqual(last["count"], 2)
                self.assertEqual(client.calls, [None, "resume-first"])
                raw = path.read_bytes()
                self.assertTrue(raw.startswith(committed))
                self.assertNotIn(b"uncommitted", raw)
                self.assertEqual(last["manifest_sha256"], hashlib.sha256(raw).hexdigest())
                self.assertEqual(len([json.loads(l) for l in raw.splitlines()]), 2)
                self.assertEqual(scan(client, SCOPE, ROOT, path, "image"), last)
                self.assertEqual(client.calls, [None, "resume-first"])

    def test_scope_and_integrity_changes_are_not_silently_accepted(self):
        client = FakeClient()
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)/"selected.jsonl"
            scan(client, SCOPE, ROOT, path, "image")
            with self.assertRaises(CorpusError) as changed:
                scan(client, SCOPE, ROOT, path, "video")
            self.assertEqual(changed.exception.code, "manifest_scope_changed")
            raw = path.read_bytes()
            path.write_bytes(b"X"+raw[1:])
            with self.assertRaises(CorpusError) as damaged:
                scan(client, SCOPE, ROOT, path, "image")
            self.assertEqual(damaged.exception.code, "manifest_prefix_integrity_failed")

    def test_http_429_without_a_page_keeps_existing_cursor(self):
        class Interrupted(FakeClient):
            def list_page(self, account, root, cursor, **options):
                if cursor is None:
                    return super().list_page(account, root, cursor, **options)
                raise CorpusError("provider_rate_limited", 429, 120)
        client = Interrupted()
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)/"selected.jsonl"
            with patch("remote_corpus.enumerate.time.time", return_value=100):
                scan(client, SCOPE, ROOT, path, "image")
            before = path.read_bytes()
            with patch("remote_corpus.enumerate.time.time", return_value=200):
                with self.assertRaises(CorpusError):
                    scan(client, SCOPE, ROOT, path, "image")
            self.assertEqual(path.read_bytes(), before)
            state = json.loads(path.with_name(path.name+".nexus-enumeration.json").read_text())
            self.assertEqual(state["cursor"], "resume-first")
            self.assertEqual(state["retry_not_before"], 320)

    def test_does_not_replace_unowned_manifest(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)/"selected.jsonl"
            path.write_text("owner file")
            with self.assertRaises(CorpusError) as error:
                scan(FakeClient(), SCOPE, ROOT, path, "image")
            self.assertEqual(error.exception.code, "unowned_manifest_preserved")
            self.assertEqual(path.read_text(), "owner file")
