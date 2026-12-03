"""Loopback HTTPS, credential re-use and revocation without a live provider."""
import hashlib
import json
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch

from remote_corpus import securefs
from remote_corpus.bootstrap import initialize
from remote_corpus.client import _checkpoint
from remote_corpus.provider import CorpusError
from remote_corpus.tests.test_gateway import SCOPE, TOKEN
from remote_corpus.training_host import connect


class TrainingHostTest(unittest.TestCase):
    def test_https_reuse_and_revoked_token(self):
        with tempfile.TemporaryDirectory() as parent:
            root = Path(parent) / "host"
            initialize(root)
            config = root / "nexus-corpus.json"
            value = json.loads(config.read_text())
            value["accounts"] = {SCOPE: {}}
            value["grants"] = [dict(token_sha256=hashlib.sha256(TOKEN.encode()).hexdigest(),
                                    expires_at=int(time.time()) + 600, roots=[], account_read_scopes=[SCOPE])]
            _checkpoint(config, value)
            with os.fdopen(securefs.safe_fd(root / "machine.token", os.O_CREAT | os.O_EXCL | os.O_WRONLY), "w") as f:
                f.write(TOKEN)
            with socket.socket() as sock:
                sock.bind(("127.0.0.1", 0))
                port = sock.getsockname()[1]
            launch = subprocess.Popen
            children = []

            def remember_child(*args, **kwargs):
                child = launch(*args, **kwargs)
                children.append(child)
                return child

            with patch("remote_corpus.training_host.subprocess.Popen", side_effect=remember_child):
                try:
                    client = connect(root, port)
                    self.assertTrue(client.scopes()["roots"][0]["account_wide_read"])
                    count = len(children)
                    self.assertEqual(connect(root, port).base, client.base)
                    self.assertEqual(len(children), count)
                    self.assertNotIn(TOKEN, (root / "training-client.json").read_text())
                    value["grants"][0]["revoked"] = True
                    _checkpoint(config, value)
                    with self.assertRaises(CorpusError) as revoked:
                        client.scopes()
                    self.assertEqual(revoked.exception.status, 401)
                finally:
                    for child in children:
                        if child.poll() is None:
                            child.terminate()
                        child.wait(timeout=10)
