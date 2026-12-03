"""Native filesystem tests use an explicitly private synthetic directory."""
import json
import os
import shutil
import tempfile
import unittest
from pathlib import Path
from remote_corpus import securefs
from remote_corpus.bootstrap import initialize
from remote_corpus.client import _checkpoint
from remote_corpus.provider import private_file,CorpusError
from remote_corpus.service import Gateway

class SecureFilesystemTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.root=Path(self.temp.name)/"owner-private"
        securefs.create_private_directory(self.root)
    def tearDown(self):
        self.temp.cleanup()
    def test_native_private_file_and_lock_and_atomic_update(self):
        f=self.root/"file.json"
        _checkpoint(f,{"value":0})
        self.assertEqual(json.loads(private_file(f)),{"value":0})
        _checkpoint(f,{"value":1})
        self.assertEqual(json.loads(private_file(f)),{"value":1})
        lock=self.root/"lock"
        first=securefs.safe_fd(lock,os.O_RDWR|os.O_CREAT)
        second=securefs.safe_fd(lock,os.O_RDWR)
        try:
            securefs.lock_fd(first)
            with self.assertRaises(BlockingIOError):
                securefs.lock_fd(second)
        finally:
            os.close(first);os.close(second)
        again=securefs.safe_fd(lock,os.O_RDWR)
        try:
            securefs.lock_fd(again)
        finally:
            os.close(again)
    def test_hardlink_rejected_and_no_overwrite(self):
        file=self.root/"file"
        _checkpoint(file,{"value":1})
        link=self.root/"link"
        os.link(file,link)
        try:
            with self.assertRaises(CorpusError):
                private_file(file)
        finally:
            link.unlink()
        self.assertEqual(json.loads(private_file(file)),{"value":1})
        fd,temp=securefs.temp_file(self.root,"test-")
        os.close(fd)
        try:
            with self.assertRaises(OSError):
                securefs.publish_new_file(temp,file)
            self.assertTrue(temp.exists())
            self.assertEqual(json.loads(private_file(file)),{"value":1})
        finally:
            if temp.exists(): temp.unlink()
    def test_bootstrap_initializes_without_provider_or_grant(self):
        target=self.root/"host"
        report=initialize(target)
        self.assertFalse(report["live_corpus_ready"])
        config=Gateway(target/"nexus-corpus.json").config()
        self.assertEqual(config["grants"],[])
        self.assertEqual(config["accounts"],{})
        self.assertGreaterEqual(len(private_file(config["cursor_key_file"])),32)
        with self.assertRaises(CorpusError):
            Gateway(target/"nexus-corpus.json").run("not-a-real-credential"*2,"/v1/scopes",{})
        with self.assertRaises(OSError):
            initialize(target)
    @unittest.skipUnless(securefs.WINDOWS,"Windows native ACL test")
    def test_windows_default_temp_is_not_assumed_private(self):
        ordinary=Path(self.temp.name)/"ordinary"
        ordinary.mkdir()
        # Introduce a genuinely broad DACL on a synthetic test directory
        # using Windows' supported icacls command. No owner paths involved.
        import subprocess
        cmd=["icacls.exe",str(ordinary),"/grant","*S-1-1-0:(OI)(CI)F"]
        result=subprocess.run(cmd,capture_output=True,timeout=10)
        self.assertEqual(result.returncode,0)
        with self.assertRaises(OSError):
            securefs.private_directory(ordinary)
