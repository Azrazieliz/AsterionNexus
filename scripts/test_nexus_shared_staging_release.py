#!/usr/bin/env python3
"""Actual Registry owner projection and NDU/Registry evidence shapes, offline."""
from pathlib import Path
import re
import sqlite3
import unittest

BASE = Path(__file__).resolve().parents[1]
APP = BASE / "app/src/main/java/com/asterion"
REG = (APP / "nexus/NexusRegistry.java").read_text()
INDEX = (APP / "videoflow/DirectTransferIndex.kt").read_text()
ENGINE = (BASE / "app/src/main/java/com/azrael/pixivdumpsync/NduUploadEngine.kt").read_text()
QUEUE = (BASE / "app/src/main/java/com/azrael/pixivdumpsync/NduCloudQueue.kt").read_text()
REGISTRY_SQL = "".join(re.findall(r'"([^"\n]+)"',REG.split("private StagingRequirements stagingRequirements",1)[1]
                                 .split("new String[]{sha}",1)[0].split("db.rawQuery(",1)[1]))
VIDEO_DESTINATION_DDL = re.search(r'db.execSQL\("(CREATE TABLE IF NOT EXISTS video_selection_destinations.*?)"\)', REG).group(1)
NDU_DDL = re.search(r'db.execSQL\("""(CREATE TABLE jobs\(.*?)"""\)', QUEUE, re.S).group(1)
SHA = "a"*64
MD5 = "b"*32
A = "11111111-1111-4111-8111-111111111111"
B = "22222222-2222-4222-8222-222222222222"
URI = "content://com.asterion.nexus.library/original/" + SHA


class StagingEvidence(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            CREATE TABLE locations(id INTEGER PRIMARY KEY, sha256 TEXT, display_name TEXT,
              source_kind TEXT, account_key TEXT, origin_key TEXT);
            CREATE TABLE gallery_routes(origin_key TEXT PRIMARY KEY, account_scope TEXT, category TEXT,
              destination TEXT, folder_object INTEGER);
            CREATE TABLE adaptive_gallery_folders(origin_key TEXT PRIMARY KEY,browser_scope TEXT);
            CREATE TABLE shared_public_video(job TEXT PRIMARY KEY,origin_key TEXT);
            CREATE TABLE verified(account TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,md5 TEXT,sha TEXT);
        """)
        self.db.execute(VIDEO_DESTINATION_DDL)
        self.db.execute(NDU_DDL)
        self.db.execute("ALTER TABLE jobs ADD COLUMN edition_location INTEGER")
        self.browser = {A: "browser-A", B: "browser-B"}

    def registry(self, location=81, scope=A, target="/Videos", folder=719):
        origin=f"owner-{location}"
        self.db.execute("INSERT INTO locations VALUES(?,?,?,?,?,?)",
                        (location,SHA,"approved.mp4","downloader/videos",scope,origin))
        if folder is not None:
            self.db.execute("INSERT INTO gallery_routes VALUES(?,?,'videos',?,?)",(origin,scope,target,folder))
            self.db.execute("INSERT INTO shared_public_video VALUES(?,?)",(f"job-{location}",origin))

    def obligation(self, location=81, scope=A, target="/Videos", folder=719,
                   fsid=800, state="VERIFIED", remote=True):
        real_path=target+"/approved.mp4"
        key=f"{location}:{target}:{folder}:{fsid}"
        self.db.execute("""INSERT INTO jobs(category,name,content_uri,account_scope,destination_folder,
                destination_folder_id,edition_location,obligation_key,state,remote_path,remote_size,
                remote_fs_id,remote_md5,remote_sha256,receipt_path,verified_at,readback_at)
                VALUES('videos','approved.mp4',?,?,?,?,?,?,?,?,?,?,?,?,?,1,1)""",
                        (URI,scope,target,folder,location,key,state,real_path,100,fsid,MD5,SHA,real_path))
        if remote:
            self.db.execute("INSERT INTO verified VALUES(?,?,?,?,?,?)",
                            (self.browser[scope],fsid,real_path,100,MD5,SHA))

    def model(self,candidate=(A,800,"/Videos/approved.mp4")):
        """Only the narrowed StagingGate evidence, not an eviction/device operation."""
        rows=self.db.execute(REGISTRY_SQL,(SHA,)).fetchall()
        legacy={r[1] for r in rows if r[4] is None}
        shared=[r for r in rows if r[4] is not None]
        valid="""state='VERIFIED' AND remote_size=100 AND remote_md5=? AND remote_sha256=?
            AND verified_at>0 AND readback_at>0 AND receipt_path=destination_folder||'/'||name"""
        if self.db.execute("SELECT 1 FROM jobs WHERE content_uri=? AND NOT ("+valid+")",(URI,MD5,SHA)).fetchone():
            return False
        for scope in legacy:
            if not self.db.execute("SELECT 1 FROM jobs WHERE content_uri=? AND account_scope=? "+
                                   "AND (category<>'videos' OR edition_location IS NULL) AND "+valid,
                                   (URI,scope,MD5,SHA)).fetchone():
                return False
        selected=None
        for source,scope,name,target,folder,category,exact_browser in shared:
            if exact_browser is not None and exact_browser != self.browser.get(scope):
                return False
            found=self.db.execute("SELECT remote_fs_id,remote_path FROM jobs WHERE content_uri=? AND "+
                          "account_scope=? AND name=? AND category=? AND edition_location=? "+
                          "AND destination_folder=? AND destination_folder_id=? AND "+valid,
                          (URI,scope,name,category,source,target,folder,MD5,SHA)).fetchall()
            if len(found)!=1 or scope not in self.browser:
                return False
            fsid,path=found[0]
            if not self.db.execute("SELECT 1 FROM verified WHERE account=? AND fs_id=? AND path=? "+
                                   "AND bytes=100 AND md5=? AND sha=?",
                                   (self.browser[scope],fsid,path,MD5,SHA)).fetchone():
                return False
            if (scope,fsid,path)==candidate:
                selected=source
        selector="edition_location=?" if selected is not None else "edition_location IS NULL"
        scope,fsid,path=candidate
        return self.db.execute("SELECT 1 FROM jobs WHERE content_uri=? AND account_scope=? AND remote_fs_id=? "+
                     "AND remote_path=? AND "+selector+" AND "+valid,
                     (URI,scope,fsid,path)+((selected,) if selected is not None else ())+(MD5,SHA)).fetchone() is not None

    def test_selected_video_needs_its_own_exact_folder_and_browser(self):
        self.db.execute("INSERT INTO locations VALUES (?,?,?,?,?,?)",
                        (91,SHA,"approved.mp4","downloader/video-selection",A,"source"))
        self.db.execute("INSERT INTO video_selection_destinations VALUES (?,?,?,?)", (91,B,"/Videos",719))
        self.obligation(location=91)
        self.assertFalse(self.model())
        self.browser[A]=B
        self.db.execute("UPDATE verified SET account=?", (B,))
        self.assertTrue(self.model())
        self.db.execute("UPDATE video_selection_destinations SET folder_object=999")
        self.assertFalse(self.model())

    def test_shared_only_cleans_with_local_activity_removed_but_exact_gallery_route_retained(self):
        self.registry()
        self.obligation()
        self.assertIsNone(self.db.execute("SELECT 1 FROM jobs WHERE edition_location IS NULL").fetchone())
        self.assertTrue(self.model())
        self.db.execute("DELETE FROM shared_public_video")
        self.assertTrue(self.model(), "completed activity is independent of exact Library custody")
        self.browser[A]="replaced-browser"
        self.assertFalse(self.model(), "same SHA/old upload row does not grant another browser account")

    def test_shared_plus_legacy_of_same_scope_wait_for_both(self):
        self.registry()
        self.registry(location=82,folder=None)
        self.obligation()
        self.assertFalse(self.model(), "shared cannot satisfy a separate legacy obligation")
        self.obligation(location=None,fsid=801,state="PAUSED")
        self.assertFalse(self.model())
        self.db.execute("UPDATE jobs SET state='VERIFIED' WHERE edition_location IS NULL")
        self.assertTrue(self.model())
        self.assertTrue(self.model((A,801,"/Videos/approved.mp4")))

    def test_two_shared_same_bytes_do_not_merge_location_folder_or_account(self):
        self.registry()
        self.registry(location=82,scope=B,target="/Second",folder=720)
        self.obligation()
        self.obligation(location=90,scope=B,target="/Second",folder=720,fsid=801)
        self.assertFalse(self.model(), "a foreign location in the right folder is not this original")
        self.db.execute("UPDATE jobs SET edition_location=82,destination_folder_id=721 WHERE account_scope=?",(B,))
        self.assertFalse(self.model(), "matching location but different folder object")
        self.db.execute("UPDATE jobs SET destination_folder_id=720 WHERE account_scope=?",(B,))
        self.assertTrue(self.model())
        self.db.execute("DELETE FROM verified WHERE account='browser-B'")
        self.assertFalse(self.model(), "foreign same-digest receipt cannot replace missing Registry proof")

    def test_production_preserves_independent_legacy_and_initial_only_scheduler_exemption(self):
        self.assertIn("legacy.all{scope->",ENGINE)
        self.assertIn("shared.all{required->",ENGINE)
        self.assertIn("knownCloud.matches(browser,id,path,row.size,md5)",ENGINE)
        self.assertIn("required.destination(),required.folder(),required.location()",ENGINE)
        self.assertIn("&&queue.exactStagingReceipt(uri,account.scope,location,phoneOwned,oneOff,selectedShared)",ENGINE)
        self.assertIn("if(info==null&&!t.listed&&(t.shared&&t.job==t.root||",INDEX)
        self.assertIn("System.currentTimeMillis()-t.offered<2*60*60*1000L",INDEX)
        self.assertLess(INDEX.index("val infos=work.getWorkInfos(query).get"),
                        INDEX.index("for(t in batch)reconcile(t,infos[t.job])"))


if __name__=="__main__":
    unittest.main()
