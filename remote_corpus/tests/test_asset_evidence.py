import base64
import json
import sqlite3
import struct
from remote_corpus.provider import CorpusError
from remote_corpus.tests.test_knowledge_delta import KnowledgeDeltaTest
from remote_corpus.tests.test_gateway import ROOT,SCOPE,metadata

class EvidenceTest(KnowledgeDeltaTest):
    def setUp(self):
        super().setUp()
        self.sha="a"*64;self.encoder="b"*64
        with sqlite3.connect(self.fusion) as db:
            db.executescript("""
                CREATE TABLE fusion_image_fingerprints(image_id INTEGER,sha256 TEXT,source_size_bytes INTEGER,pixel_width INTEGER,pixel_height INTEGER,updated_at_ms INTEGER);
                CREATE TABLE fusion_visual_search_index(image_id INTEGER,source_hash TEXT,encoder_hash TEXT,feature BLOB,updated_ms INTEGER);
                CREATE TABLE fusion_visual_feature_cache(image_id INTEGER,subject_index INTEGER,source_hash TEXT,encoder_hash TEXT,feature BLOB,updated_ms INTEGER);
                CREATE TABLE fusion_characters(character_id TEXT PRIMARY KEY,metadata_json TEXT);
                CREATE TABLE fusion_collections(collection_id TEXT PRIMARY KEY,collection_kind TEXT);
                CREATE TABLE fusion_collection_images(collection_id TEXT,image_id INTEGER,ordinal INTEGER,added_at_ms INTEGER);
            """)
            db.execute("INSERT INTO fusion_image_fingerprints VALUES(1,?,?,2560,3840,10)",(self.sha,self.original["size_bytes"]))
            db.execute("INSERT INTO fusion_visual_search_index VALUES(1,?,?,?,10)",(self.sha,self.encoder,bytes([1])*768))
            db.execute("INSERT INTO fusion_visual_feature_cache VALUES(1,-1,?,?,?,11)",(self.sha,self.encoder,struct.pack("<768f",*([0.25]*768))))
            db.execute("INSERT INTO fusion_visual_feature_cache VALUES(1,0,?,?,?,12)",("c"*64,self.encoder,b"bad"))
            db.execute("INSERT INTO fusion_image_characters VALUES(1,'CH000001',1,'manual',10)")
            db.execute("INSERT INTO fusion_characters VALUES('CH000001',?)",(json.dumps(dict(entry_type="transformation",parent_character_id="CH000002",identity_group_id="CH000002")),))
            db.execute("INSERT INTO fusion_collections VALUES('COL1','manual')")
            db.execute("INSERT INTO fusion_collection_images VALUES('COL1',1,2,10)")
        with sqlite3.connect(self.registry) as db:
            db.executescript("""
                CREATE TABLE originals(sha256 TEXT PRIMARY KEY,byte_length INTEGER);
                CREATE TABLE remote_content_proofs(account TEXT,fs_id INTEGER,sha256 TEXT,bytes INTEGER,md5 TEXT,verified_at INTEGER);
                CREATE TABLE remote_locations(account TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,remote_md5 TEXT,sha256 TEXT);
                CREATE TABLE file_ratings(sha256 TEXT,score INTEGER,updated_at INTEGER);
                CREATE TABLE content_relations(output_sha TEXT,source_sha TEXT,kind TEXT,created_at INTEGER);
            """)
            for sha in (self.sha,"d"*64,"e"*64):
                db.execute("INSERT INTO originals VALUES(?,?)",(sha,self.original["size_bytes"]))
            for oid,path,sha in ((9,self.original["path"],self.sha),(10,ROOT+"/copy.png",self.sha),
                                 (12,"/Unapproved/private.png",self.sha),(13,ROOT+"/derived.png","d"*64),
                                 (14,"/Unapproved/derived.png","e"*64)):
                db.execute("INSERT INTO remote_content_proofs VALUES(?,?,?,?,?,10)",
                           (SCOPE,oid,sha,self.original["size_bytes"],self.original["provider_md5"]))
                db.execute("INSERT INTO remote_locations VALUES(?,?,?,?,?,?)",
                           (SCOPE,oid,path,self.original["size_bytes"],self.original["provider_md5"],sha))
            db.execute("INSERT INTO content_relations VALUES(?,?,'translated_from',10)",("d"*64,self.sha))
            db.execute("INSERT INTO content_relations VALUES(?,?,'translated_from',10)",("e"*64,self.sha))
        self.config["knowledge"]["registry"]=str(self.registry)
        self.save()
    def request(self):
        return dict(asset_id=self.original["asset_id"],revision=self.original["revision"])
    def test_features_are_source_bound_and_paginated(self):
        first=self.call("/v1/features",dict(self.request(),limit=1))
        self.assertEqual(first["items"][0]["format"],"signed_int8_maxabs_v1")
        self.assertEqual(len(base64.b64decode(first["items"][0]["feature"])),768)
        second=self.call("/v1/features",dict(self.request(),limit=1,cursor=first["next_cursor"]))
        self.assertEqual(second["items"][0]["format"],"float32_le")
        self.assertEqual(len(base64.b64decode(second["items"][0]["feature"])),3072)
        self.assertIsNone(second["next_cursor"])
        data=self.call("/v1/knowledge/changes",dict(assets=[self.request()]))["items"][0]["knowledge"]
        self.assertEqual(data["forms"][0]["lineage"]["parent_character_id"],"CH000002")
        self.assertEqual(data["collections"]["items"][0]["collection_id"],"COL1")
        self.assertEqual(data["encoder_features"]["whole_image"]["encoder_hash"],self.encoder)
    def test_related_objects_do_not_leak_outside_grants(self):
        duplicates=self.call("/v1/relations",dict(self.request(),kind="duplicate"))
        self.assertEqual([x["path"] for x in duplicates["items"]],[ROOT+"/copy.png"])
        derived=self.call("/v1/relations",dict(self.request(),kind="derivative"))
        self.assertEqual([x["path"] for x in derived["items"]],[ROOT+"/derived.png"])
        self.assertEqual(derived["items"][0]["recorded_relationships"][0]["kind"],"translated_from")
        outside=metadata("/Unapproved/private.png",12)
        with self.assertRaises(CorpusError):
            self.call("/v1/relations",dict(asset_id=outside["asset_id"],revision=outside["revision"]))
        self.config["grants"][0]["roots"][0]["permissions"]=["read"]
        self.save()
        with self.assertRaises(CorpusError):
            self.call("/v1/features",self.request())
for _name in tuple(dir(KnowledgeDeltaTest)):
    if _name.startswith("test_"):
        setattr(EvidenceTest,_name,None)
