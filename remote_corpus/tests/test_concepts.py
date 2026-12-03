import json
import sqlite3
from remote_corpus.knowledge import Knowledge
from remote_corpus.provider import CorpusError
from remote_corpus.tests.test_taxonomy_delta import TaxonomyDeltaTest

class ConceptTest(TaxonomyDeltaTest):
    def setUp(self):
        super().setUp()
        for config,updated in ((self.config["previous_knowledge"][0],False),(self.config["knowledge"],True)):
            with sqlite3.connect(config["fusion"]) as db:
                db.executescript("""
                    CREATE TABLE fusion_characters(character_id TEXT PRIMARY KEY,canonical_name TEXT,localized_name TEXT,romaji_name TEXT,primary_series_code TEXT,updated_at_ms INTEGER,recognition_profile_json TEXT,metadata_json TEXT);
                    CREATE TABLE fusion_character_aliases(character_id TEXT,alias_value TEXT);
                    CREATE TABLE fusion_character_features(character_id TEXT,feature_id TEXT,canonical_weight REAL);
                    CREATE TABLE fusion_character_sheets(sheet_asset_id TEXT,character_id TEXT,asset_path TEXT,sha256 TEXT,updated_at_ms INTEGER);
                """)
                for key in ("CH000001","CH000002"):
                    db.execute("INSERT INTO fusion_characters VALUES(?,?, '', '', 'S1', 100,?,?)",(key,key,json.dumps(dict(aliases=["base alias"])),json.dumps(dict(entry_type="identity",identity_group_id="CH000001") if key=="CH000001" else dict(entry_type="transformation",parent_character_id="CH000001" if updated else "CH000003"))))
                db.execute("INSERT INTO fusion_character_aliases VALUES('CH000002','alt name')")
                db.execute("INSERT INTO fusion_character_features VALUES('CH000002','A',1)")
                db.execute("INSERT INTO fusion_character_sheets VALUES('sheet-fixture','CH000002','/private/never-return.png',?,10)",("a"*64,))
        self.old_revision=Knowledge(self.config["previous_knowledge"][0]).revision()
        self.save()
    def test_character_lineage_delta_and_no_sheet_path(self):
        first=self.call("/v1/taxonomy/concepts",dict(kind="character",limit=1))
        second=self.call("/v1/taxonomy/concepts",dict(kind="character",limit=1,cursor=first["next_cursor"]))
        self.assertEqual(second["items"][0]["lineage"]["parent_character_id"],"CH000001")
        self.assertEqual(second["items"][0]["aliases"],["alt name","base alias"])
        self.assertNotIn("asset_path",second["items"][0]["existing_nexus_sheet_refs"][0])
        self.assertEqual(second["concept_revision"],second["knowledge_revision"])
        page=self.call("/v1/taxonomy/concepts/changes",dict(kind="character",from_knowledge_revision=self.old_revision))
        self.assertEqual([x["id"] for x in page["items"]],["CH000002"])
        self.config["grants"][0]["taxonomy"]=False
        self.save()
        with self.assertRaises(CorpusError):
            self.call("/v1/taxonomy/concepts",dict(kind="character"))
for _name in tuple(dir(TaxonomyDeltaTest)):
    if _name.startswith("test_"):
        setattr(ConceptTest,_name,None)
