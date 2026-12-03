"""Real SQLite read-only fixtures for existing Nexus table contracts.
No provider credentials or owner data are used.
"""
import json
import sqlite3
import unittest
from remote_corpus.provider import CorpusError
from remote_corpus.service import Gateway
from remote_corpus.tests.test_gateway import TestGateway, ROOT, SCOPE, metadata


class KnowledgeDeltaTest(TestGateway):
    def setUp(self):
        super().setUp()
        self.catalogue = self.dir/"catalogue.db"
        self.fusion = self.dir/"fusion.db"
        self.registry = self.dir/"registry.db"
        self.original = metadata()
        with sqlite3.connect(self.catalogue) as db:
            db.executescript("""
                CREATE TABLE accounts(scope TEXT PRIMARY KEY,active INTEGER,building INTEGER,completed_at INTEGER);
                CREATE TABLE objects(scope TEXT,generation INTEGER,path TEXT,name TEXT,kind TEXT,
                    size INTEGER,modified INTEGER,checksum TEXT,fs_id INTEGER,folder INTEGER);
            """)
            db.execute("INSERT INTO accounts VALUES(?,1,0,123)",(SCOPE,))
            for asset in (self.original,metadata("/Unapproved/private.png",12)):
                db.execute("INSERT INTO objects VALUES(?,1,?,?,?, ?,?,?,?,0)",
                    (SCOPE,asset["path"],asset["filename"],"image",asset["size_bytes"],
                     asset["modified_at_ms"],asset["provider_md5"],int(asset["object_id"])))
        with sqlite3.connect(self.fusion) as db:
            db.executescript("""
                CREATE TABLE images(image_id INTEGER PRIMARY KEY,width INTEGER,height INTEGER,size_bytes INTEGER,modified_at_ms INTEGER,active INTEGER);
                CREATE TABLE nexus_artwork_catalog_accounts(account TEXT,authorized INTEGER);
                CREATE TABLE nexus_artwork_catalog_bindings(image_id INTEGER,account TEXT,remote_id INTEGER,authorized INTEGER,conflicted INTEGER,checksum TEXT);
                CREATE TABLE nexus_artwork_catalog_exclusions(image_id INTEGER);
                CREATE TABLE fusion_image_profiles(image_id INTEGER,rating INTEGER,metadata_json TEXT,updated_at_ms INTEGER);
                CREATE TABLE fusion_image_canonical_tags(image_id INTEGER,tag_id TEXT,tag_name TEXT,tag_scope TEXT,confidence REAL,source TEXT,added_at_ms INTEGER);
                CREATE TABLE fusion_image_subjects(image_id INTEGER,subject_id INTEGER,subject_index INTEGER,prominence REAL,observations_json TEXT,candidates_json TEXT,resolved_character_id TEXT,resolution_confidence REAL,status TEXT,updated_at_ms INTEGER);
                CREATE TABLE fusion_image_characters(image_id INTEGER,character_id TEXT,confidence REAL,source TEXT,added_at_ms INTEGER);
                CREATE TABLE fusion_image_series(image_id INTEGER,series_code TEXT,confidence REAL,source TEXT,added_at_ms INTEGER);
                CREATE TABLE fusion_image_artists(image_id INTEGER,artist_id TEXT,confidence REAL,source TEXT,added_at_ms INTEGER);
                CREATE TABLE fusion_review_decisions(image_id INTEGER,review_type TEXT,cause TEXT,status TEXT,correction_json TEXT);
            """)
            db.execute("INSERT INTO images VALUES(1,2560,3840,?,?,1)",
                (self.original["size_bytes"],self.original["modified_at_ms"]))
            db.execute("INSERT INTO nexus_artwork_catalog_accounts VALUES(?,1)",(SCOPE,))
            db.execute("INSERT INTO nexus_artwork_catalog_bindings VALUES(1,?,9,1,0,?)",
                       (SCOPE,self.original["provider_md5"]))
            db.execute("INSERT INTO fusion_image_canonical_tags VALUES(1,'RT01','Fixture','content_rating',0.9,'wd_rating_classifier',1)")
            db.execute("INSERT INTO fusion_image_profiles VALUES(1,5,?,10)",(json.dumps({
                "precision_overall_set":True,"precision_overall_score":0,
                "precision_overall_updated_at_ms":10,"aesthetic_score":0.8,
                "automatic_artwork_rating":5,"native_tagger_model_id":"fixture-wd-vit",
                "native_subject_regions":[{"subject_index":0,"bbox":[0,0,1,1]}]
            }),))
        self.config["knowledge"]=dict(snapshot_id="fixture-1",catalogue=str(self.catalogue),fusion=str(self.fusion))
        self.save()
        # This route must not touch the live provider.
        def forbidden(*args):
            raise AssertionError("unexpected provider access")
        self.gateway=Gateway(self.cfg,forbidden)

    def test_selected_rating_delta_zero_then_clear_and_provenance(self):
        request=dict(asset_id=self.original["asset_id"],revision=self.original["revision"])
        first=self.call("/v1/knowledge/changes",dict(assets=[request]))
        item=first["items"][0]
        self.assertEqual(item["state"],"changed")
        ratings=item["knowledge"]["ratings"]
        self.assertEqual(ratings["owner"]["score"],0)
        self.assertEqual(ratings["owner"]["revision"],10)
        self.assertEqual(ratings["technical_quality"]["automatic_artwork_stars"],5)
        self.assertEqual(ratings["content_classification"][0]["tag_id"],"RT01")
        self.assertEqual(item["knowledge"]["wd_vit"]["model_id"],"fixture-wd-vit")
        self.assertIsNone(item["knowledge"]["wd_vit"]["model_version"])
        self.assertEqual(item["knowledge"]["subject_regions"][0]["subject_index"],0)
        request["knowledge_etag"]=item["knowledge_etag"]
        second=self.call("/v1/knowledge/changes",dict(assets=[request]))
        self.assertEqual(second["items"][0]["state"],"unchanged")
        self.assertNotIn("knowledge",second["items"][0])
        with sqlite3.connect(self.fusion) as db:
            db.execute("UPDATE fusion_image_profiles SET metadata_json=?,updated_at_ms=11",
                (json.dumps({"precision_overall_set":False,"precision_overall_updated_at_ms":11}),))
        self.config["knowledge"]["snapshot_id"]="fixture-2";self.save()
        with self.assertRaises(CorpusError) as changed:
            self.call("/v1/knowledge/changes",dict(assets=[request],knowledge_revision=first["knowledge_revision"]))
        self.assertEqual(changed.exception.code,"knowledge_snapshot_changed")
        third=self.call("/v1/knowledge/changes",dict(assets=[request]))["items"][0]
        self.assertEqual(third["state"],"changed")
        self.assertEqual(third["knowledge"]["ratings"]["status"],"unrated")
        self.assertIsNone(third["knowledge"]["ratings"]["owner"])
        self.assertEqual(third["knowledge"]["ratings"]["core"]["revision"],11)

    def test_scope_and_revision_are_enforced_without_provider_traffic(self):
        private=metadata("/Unapproved/private.png",12)
        items=self.call("/v1/knowledge/changes",dict(assets=[
            dict(asset_id=private["asset_id"],revision=private["revision"]),
            dict(asset_id=self.original["asset_id"],revision="0"*64)]))["items"]
        self.assertEqual(items[0],dict(asset_id=private["asset_id"],state="not_available_in_authorized_snapshot"))
        self.assertEqual(items[1]["state"],"source_revision_changed")
        self.assertNotIn("knowledge",items[1])
        self.config["grants"][0]["roots"][0]["permissions"]=["read"]
        self.save()
        with self.assertRaises(CorpusError) as denied:
            self.call("/v1/knowledge/changes",dict(assets=[dict(asset_id=self.original["asset_id"],revision=self.original["revision"])]))
        self.assertEqual(denied.exception.status,403)

# The fixture subclass adds two tests; inherited gateway tests exercise live
# transport and intentionally use a different gateway. Suppress those here.
for _name in tuple(dir(TestGateway)):
    if _name.startswith("test_"):
        setattr(KnowledgeDeltaTest,_name,None)
