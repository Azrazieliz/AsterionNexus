import json
import tempfile
import unittest
from pathlib import Path
from remote_corpus.bootstrap import initialize
from remote_corpus.local_setup import provision
from remote_corpus.provider import private_file,CorpusError
from remote_corpus.service import Gateway
from remote_corpus.tests.test_gateway import Fake,ROOT
from remote_corpus.provider import original_id

class ScopedFake(Fake):
    def directory_identity(self,path):
        value=super().directory_identity(path)
        value.update(account=self.scope,asset_id=original_id(self.scope,111))
        return value

class LocalSetupTest(unittest.TestCase):
    def test_existing_account_session_creates_only_read_grant(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)/"host";initialize(root)
            cfg,token=provision(root,ROOT,prompt=lambda:"synthetic-session-padding==",reader_factory=ScopedFake)
            config=Gateway(cfg).config()
            scope=next(iter(config["accounts"]))
            account=config["accounts"][scope]
            self.assertEqual(account["identity_binding"],"provisional_host_original_only")
            self.assertEqual(private_file(account["credential_file"]).strip(),b"synthetic-session-padding==")
            self.assertNotIn("synthetic-session-padding",cfg.read_text())
            self.assertEqual(config["grants"][0]["roots"][0]["permissions"],["read"])
            self.assertFalse(config["grants"][0]["taxonomy"])
            self.assertEqual(provision(root,ROOT,prompt=lambda:self.fail("asked twice"),reader_factory=ScopedFake),(cfg,token))
            provision(root,ROOT,replace=True,prompt=lambda:"synthetic-replacement==",reader_factory=ScopedFake)
            new=Gateway(cfg).config()
            self.assertEqual(new["grants"],config["grants"])
            self.assertEqual(private_file(new["accounts"][scope]["credential_file"]).strip(),b"synthetic-replacement==")

    def test_verified_session_can_retry_without_reentry(self):
        class Temporary(ScopedFake):
            fail=True
            def check_login(self):
                return True
            def directory_identity(self,path):
                if Temporary.fail:
                    raise CorpusError("provider_metadata_error",502)
                return super().directory_identity(path)
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)/"host";initialize(root)
            with self.assertRaises(CorpusError):
                provision(root,ROOT,prompt=lambda:"synthetic-session-padding==",reader_factory=Temporary)
            self.assertTrue((root/"pending-enrollment.json").is_file())
            self.assertFalse((root/"machine.token").exists())
            Temporary.fail=False
            cfg,token=provision(root,ROOT,prompt=lambda:self.fail("asked twice"),reader_factory=Temporary)
            self.assertTrue(token.is_file())
            self.assertFalse((root/"pending-enrollment.json").exists())
