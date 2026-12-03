import json
import tempfile
import unittest
from pathlib import Path
from remote_corpus.bootstrap import initialize
from remote_corpus.local_setup import provision
from remote_corpus.provider import private_file,CorpusError
from remote_corpus.service import Gateway
from remote_corpus.tests.test_gateway import Fake,ROOT

class LocalSetupTest(unittest.TestCase):
    def test_existing_account_session_creates_only_read_grant(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)/"host";initialize(root)
            cfg,token=provision(root,ROOT,prompt=lambda:"synthetic-session-padding==",reader_factory=Fake)
            config=Gateway(cfg).config()
            scope=next(iter(config["accounts"]))
            account=config["accounts"][scope]
            self.assertEqual(account["identity_binding"],"provisional_host_original_only")
            self.assertEqual(private_file(account["credential_file"]).strip(),b"synthetic-session-padding==")
            self.assertNotIn("synthetic-session-padding",cfg.read_text())
            self.assertEqual(config["grants"][0]["roots"][0]["permissions"],["read"])
            self.assertFalse(config["grants"][0]["taxonomy"])
            self.assertEqual(provision(root,ROOT,prompt=lambda:self.fail("asked twice"),reader_factory=Fake),(cfg,token))
            provision(root,ROOT,replace=True,prompt=lambda:"synthetic-replacement==",reader_factory=Fake)
            new=Gateway(cfg).config()
            self.assertEqual(new["grants"],config["grants"])
            self.assertEqual(private_file(new["accounts"][scope]["credential_file"]).strip(),b"synthetic-replacement==")
