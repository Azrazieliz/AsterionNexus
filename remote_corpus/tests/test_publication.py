"""Snapshot publication uses real SQLite backups, never owner data."""
import json
import os
import sqlite3
from pathlib import Path
from unittest.mock import patch
from remote_corpus.publication import publish,publication_config
from remote_corpus.knowledge import Knowledge
from remote_corpus.provider import CorpusError
from remote_corpus.tests.test_knowledge_delta import KnowledgeDeltaTest
from remote_corpus.tests.test_gateway import ROOT

class PublicationTest(KnowledgeDeltaTest):
    def setUp(self):
        super().setUp()
        self.snapshot_dir=self.dir/"snapshots";self.snapshot_dir.mkdir(mode=0o700)
        self.pointer=self.dir/"publication.json"
        for source in (self.catalogue,self.fusion):
            source.chmod(0o600)
        self.config.update(source_knowledge=dict(catalogue=str(self.catalogue),fusion=str(self.fusion)),
                           snapshot_directory=str(self.snapshot_dir),
                           knowledge_publication_file=str(self.pointer),retain_publications=2)
        self.save()

    def test_publication_changes_atomic_pointer_and_preserves_history(self):
        original_config=self.cfg.read_bytes()
        first=publish(self.config)
        self.assertEqual(self.cfg.read_bytes(),original_config)
        self.assertEqual(self.pointer.stat().st_mode&0o777,0o600)
        self.assertEqual(self.call("/v1/population",dict(root=ROOT))["knowledge_revision"],first["knowledge_revision"])
        old=publication_config(self.config)["knowledge"]
        with sqlite3.connect(self.fusion) as db:
            db.execute("UPDATE fusion_image_profiles SET metadata_json=?,updated_at_ms=11",
                (json.dumps({"precision_overall_set":False,"precision_overall_updated_at_ms":11}),))
        second=publish(self.config)
        self.assertNotEqual(first["knowledge_revision"],second["knowledge_revision"])
        published=publication_config(self.config)
        self.assertEqual(Knowledge(old).revision(),first["knowledge_revision"])
        self.assertEqual(published["previous_knowledge"],[old])
        page=self.call("/v1/population/changes",dict(root=ROOT,from_knowledge_revision=first["knowledge_revision"]))
        self.assertEqual(page["items"][0]["asset"]["knowledge"]["ratings"]["status"],"unrated")

    def test_source_change_never_advances_pointer(self):
        publish(self.config)
        prior=self.pointer.read_bytes()
        import remote_corpus.publication as module
        real=module._fingerprint
        calls={}
        def changing(path):
            result=real(path)
            calls[path]=calls.get(path,0)+1
            if calls[path]>1:
                return result+[("changed",)]
            return result
        with patch("remote_corpus.publication._fingerprint",side_effect=changing):
            with self.assertRaises(CorpusError) as changed:
                publish(self.config)
        self.assertEqual(changed.exception.code,"knowledge_sources_changed_retry")
        self.assertEqual(self.pointer.read_bytes(),prior)
        self.assertFalse(any(x.name.startswith(".nexus-staging-") for x in self.snapshot_dir.iterdir()))

    def test_missing_pointer_is_not_fake_knowledge(self):
        self.assertEqual(publication_config(self.config)["knowledge"],{})
        self.assertIsNone(self.call("/v1/scopes",{})["knowledge_revision"])
        with self.assertRaises(CorpusError):
            self.call("/v1/population",dict(root=ROOT))

for _name in tuple(dir(KnowledgeDeltaTest)):
    if _name.startswith("test_"):
        setattr(PublicationTest,_name,None)
