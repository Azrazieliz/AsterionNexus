"""Verified registry-backed duration; missing or stale proof is never guessed."""
import sqlite3
import tempfile
import unittest
from pathlib import Path
from remote_corpus.knowledge import Knowledge
from remote_corpus.tests.test_gateway import metadata

class PlaybackKnowledgeTest(unittest.TestCase):
    def test_duration_requires_matching_verified_content(self):
        with tempfile.TemporaryDirectory() as directory:
            p=Path(directory)/"registry.db"
            asset=metadata()
            asset["mime"]="video/mp4"
            sha="a"*64
            with sqlite3.connect(p) as db:
                db.executescript("""
                    CREATE TABLE remote_content_proofs(account TEXT,fs_id INTEGER,sha256 TEXT,bytes INTEGER,md5 TEXT,verified_at INTEGER);
                    CREATE TABLE originals(sha256 TEXT,byte_length INTEGER);
                    CREATE TABLE file_ratings(sha256 TEXT,score INTEGER,updated_at INTEGER);
                    CREATE TABLE playback_progress(sha256 TEXT,duration_ms INTEGER,updated_at INTEGER);
                """)
                db.execute("INSERT INTO originals VALUES(?,?)",(sha,asset["size_bytes"]))
                db.execute("INSERT INTO remote_content_proofs VALUES(?,?,?,?,?,?)",
                    (asset["account"],int(asset["object_id"]),sha,asset["size_bytes"],asset["provider_md5"],10))
                db.execute("INSERT INTO playback_progress VALUES(?,?,?)",(sha,42000,11))
            knowledge=Knowledge(dict(snapshot_id="fixture",registry=str(p)))
            self.assertEqual(knowledge.asset(asset)["video_duration_ms"],42000)
            self.assertEqual(knowledge.asset(asset)["video_duration_provenance"]["revision"],11)
            asset["size_bytes"]+=1
            self.assertIsNone(knowledge.asset(asset)["video_duration_ms"])
