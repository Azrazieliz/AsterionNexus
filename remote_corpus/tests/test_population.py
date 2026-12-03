"""Existing SQLite population queries: no new database or live provider."""
import json
import shutil
import sqlite3
from remote_corpus.knowledge import Knowledge
from remote_corpus.provider import CorpusError
from remote_corpus.tests.test_knowledge_delta import KnowledgeDeltaTest
from remote_corpus.tests.test_gateway import ROOT, SCOPE, metadata

class PopulationTest(KnowledgeDeltaTest):
    def add_asset(self,path,oid,kind="image"):
        asset=metadata(path,oid)
        with sqlite3.connect(self.catalogue) as db:
            db.execute("INSERT INTO objects VALUES(?,1,?,?,?, ?,?,?,?,0)",
                (SCOPE,asset["path"],asset["filename"],kind,asset["size_bytes"],
                 asset["modified_at_ms"],asset["provider_md5"],int(asset["object_id"])))
        return asset

    def test_owner_filters_zero_and_unknown_and_stable_pages(self):
        self.add_asset(ROOT+"/unrated.png",13)
        self.add_asset(ROOT+"Other/private.png",14)
        self.add_asset(ROOT+"/sub/child.png",15)
        result=self.call("/v1/population",dict(root=ROOT,filters={
            "owner_rating_min":0,"owner_rating_max":0,"tag_ids_all":["RT01"],
            "width_min":2000,"height_max":4000}))
        self.assertEqual(len(result["items"]),1)
        self.assertEqual(result["items"][0]["asset_id"],self.original["asset_id"])
        self.assertEqual(result["items"][0]["knowledge"]["ratings"]["owner"]["score"],0)
        self.assertEqual(result["excluded_unknown"],2)
        direct=self.call("/v1/population",dict(root=ROOT,recursive=False,limit=1))
        self.assertEqual(direct["items"][0]["asset_id"],self.original["asset_id"])
        self.assertIsNotNone(direct["next_cursor"])
        follow=self.call("/v1/population",dict(root=ROOT,recursive=False,limit=1,cursor=direct["next_cursor"]))
        self.assertEqual(follow["items"][0]["path"],ROOT+"/unrated.png")
        self.assertIsNone(follow["next_cursor"])
        with self.assertRaises(CorpusError):
            self.call("/v1/population",dict(root=ROOT,recursive=True,limit=1,cursor=direct["next_cursor"]))
        with self.assertRaises(CorpusError):
            self.call("/v1/population",dict(root="/Unapproved"))

    def test_bounded_scan_returns_cursor_for_empty_page(self):
        with sqlite3.connect(self.catalogue) as db:
            db.execute("DELETE FROM objects WHERE path=?",(self.original["path"],))
            for i in range(140):
                path=ROOT+"/%03d.png"%i
                db.execute("INSERT INTO objects VALUES(?,1,?,?,?, ?,?,?,?,0)",
                    (SCOPE,path,path.split("/")[-1],"image",1,1700000000000,None,1000+i))
        body=dict(root=ROOT,filters={"owner_rating_min":80})
        page=self.call("/v1/population",body)
        self.assertEqual(page["scanned"],128)
        self.assertEqual(page["items"],[])
        self.assertIsNotNone(page["next_cursor"])
        second=self.call("/v1/population",dict(body,cursor=page["next_cursor"]))
        self.assertEqual(second["scanned"],12)
        self.assertIsNone(second["next_cursor"])

    def test_population_delta_covers_add_move_and_rating_clear(self):
        moved=self.add_asset(ROOT+"/moved.png",13)
        self.add_asset(ROOT+"/removed.png",14)
        old_catalogue=self.dir/"old_catalogue.db";old_fusion=self.dir/"old_fusion.db"
        shutil.copyfile(self.catalogue,old_catalogue);shutil.copyfile(self.fusion,old_fusion)
        previous=dict(snapshot_id="old",catalogue=str(old_catalogue),fusion=str(old_fusion))
        self.config["previous_knowledge"]=[previous]
        previous_revision=Knowledge(previous).revision()
        with sqlite3.connect(self.catalogue) as db:
            db.execute("UPDATE objects SET path=?,name=? WHERE path=?",
                       (ROOT+"/renamed.png","renamed.png",moved["path"]))
            db.execute("DELETE FROM objects WHERE path=?",(ROOT+"/removed.png",))
        self.add_asset(ROOT+"/new.png",15)
        with sqlite3.connect(self.fusion) as db:
            db.execute("UPDATE fusion_image_profiles SET metadata_json=?,updated_at_ms=11",
                (json.dumps({"precision_overall_set":False,"precision_overall_updated_at_ms":11}),))
        self.config["knowledge"]["snapshot_id"]="new"
        self.save()
        body=dict(root=ROOT,from_knowledge_revision=previous_revision,limit=1)
        changes={}
        for _ in range(10):
            page=self.call("/v1/population/changes",body)
            changes.update({x["path"]:x for x in page["items"]})
            if not page["next_cursor"]:
                break
            body["cursor"]=page["next_cursor"]
        else:
            self.fail("change cursor did not terminate")
        self.assertEqual(len(changes),5)
        self.assertEqual(changes[ROOT+"/image.png"]["asset"]["knowledge"]["ratings"]["status"],"unrated")
        self.assertEqual(changes[moved["path"]]["operation"],"location_removed_from_snapshot")
        self.assertEqual(changes[ROOT+"/renamed.png"]["asset"]["asset_id"],moved["asset_id"])
        self.assertEqual(changes[ROOT+"/removed.png"]["operation"],"location_removed_from_snapshot")
        self.assertEqual(changes[ROOT+"/new.png"]["operation"],"upsert")
        self.assertNotIn("/Unapproved/private.png",changes)

for _name in tuple(dir(KnowledgeDeltaTest)):
    if _name.startswith("test_"):
        setattr(PopulationTest,_name,None)
