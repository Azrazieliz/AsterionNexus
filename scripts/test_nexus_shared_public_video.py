#!/usr/bin/env python3
"""Nexus Registry/NDU SQLite plus a minimal model of pinned AndroidX 2.10.0's
unnamed WorkSpec primary-key insertion. No Android or provider calls."""
import concurrent.futures
import hashlib
import os
import time
from pathlib import Path
import re
import sqlite3
import tempfile
import threading
import unittest
import uuid

BASE = Path(__file__).resolve().parents[1]
APP = BASE / "app/src/main/java/com/asterion"
REGISTRY = (APP / "nexus/NexusRegistry.java").read_text()
WORKER = (APP / "videoflow/NexusDirectAcquisitionWorker.kt").read_text()
CLOUD = (APP / "nexus/NexusCloudPublication.kt").read_text()
SCREEN = (APP / "nexus/NexusUnifiedWorkspace.kt").read_text()


def registry_sql(first):
    return next(s for s in re.findall(r'"([^"\n]+)"', REGISTRY) if s.startswith(first))


CREATE_ROUTES = registry_sql("CREATE TABLE IF NOT EXISTS gallery_routes")
FOLDER_COLUMN = registry_sql("ALTER TABLE gallery_routes ADD COLUMN folder_object")
CREATE_OWNERS = registry_sql("CREATE TABLE IF NOT EXISTS shared_public_video")
INSERT_FOLDER = registry_sql("INSERT INTO gallery_routes(origin_key,category,account_scope,destination,folder_object)")
INSERT_OWNER = registry_sql("INSERT INTO shared_public_video(")
QUERY = registry_sql("SELECT plan_key,job,origin_key,seal,stamp,phase FROM shared_public_video WHERE ")
CAS = registry_sql("plan_key=? AND job=? AND phase=?")
DELETE_WHERE = registry_sql("job=?")
FORGET_EMPTY = registry_sql("DELETE FROM gallery_routes WHERE origin_key=? AND category='videos' AND folder_object>0 ")
FORGET_NO_LOCATION = registry_sql("AND NOT EXISTS (SELECT 1 FROM locations l WHERE l.origin_key=gallery_routes.origin_key ")
FORGET_KIND = registry_sql("AND l.source_kind='downloader/videos' AND l.account_key=gallery_routes.account_scope)")
PLAN = (APP / "videoflow/SharedDirectVideo.kt").read_text()
TRANSFER = (APP / "videoflow/NexusDirectAcquisition.kt").read_text()
NDU = (BASE / "app/src/main/java/com/azrael/pixivdumpsync/NduCloudQueue.kt").read_text()
NDU_JOBS = re.search(r'db.execSQL\("""(CREATE TABLE jobs\(.*?)"""\)', NDU, re.S).group(1)
NDU_LOCATION = next(line for line in re.findall(r'"([^"\n]+)"', NDU)
                    if line.startswith("ALTER TABLE jobs ADD COLUMN edition_location"))


def replay_process(work_file, owner_file, key, rendezvous):
    """Model the two DB writes specified by the pinned AndroidX sources."""
    with sqlite3.connect(owner_file, timeout=5) as db:
        owner = db.execute(QUERY + "plan_key=?", (key,)).fetchone()
        assert owner[5] == 1
    with sqlite3.connect(work_file, timeout=5) as work:
        assert work.execute("SELECT id FROM workspec WHERE id=?", (owner[1],)).fetchone() is None
        (Path(rendezvous) / ("read-" + str(os.getpid()))).touch()
        until = time.monotonic() + 5
        while len(list(Path(rendezvous).glob("read-*"))) < 2:
            if time.monotonic() > until:
                raise TimeoutError("Both work processes must read before inserting")
            time.sleep(.01)
        return work.execute("INSERT OR IGNORE INTO workspec VALUES(?,?,'ENQUEUED')",
                            (owner[1], owner[3])).rowcount


def digest(s):
    return hashlib.sha256(s.encode()).hexdigest()


class SharedPublicVideoSql(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.file = Path(self.tmp.name) / "registry.sqlite"
        with self.open() as db:
            db.execute("PRAGMA journal_mode=WAL")
            db.execute(CREATE_ROUTES)
            db.execute("INSERT INTO gallery_routes VALUES(?,?,?,?)", ("legacy", "videos", "earlier", "/Videos"))
            db.execute(FOLDER_COLUMN)
            db.execute(CREATE_OWNERS)
            db.execute("CREATE TABLE locations(origin_key TEXT,source_kind TEXT,account_key TEXT)")

    def open(self):
        db = sqlite3.connect(self.file, timeout=5)
        db.execute("PRAGMA foreign_keys=ON")
        return db

    def reserve(self, key, job, scope="account-A", path="/Videos", folder=719):
        with self.open() as db:
            db.execute("BEGIN IMMEDIATE")  # Android's SQLite non-exclusive WAL writer
            row = db.execute(QUERY + "plan_key=?", (key,)).fetchone()
            if row is None:
                db.execute(INSERT_FOLDER, (digest(job), scope, path, folder))
                db.execute(INSERT_OWNER, (key, job, digest(job), "sealed:" + job, 100))
                row = db.execute(QUERY + "plan_key=?", (key,)).fetchone()
            return row

    def advance(self, key, job, before):
        with self.open() as db:
            return db.execute("UPDATE shared_public_video SET phase=? WHERE " + CAS,
                              (before + 1, key, job, before)).rowcount

    def test_paste_search_and_repeated_paste_have_one_atomic_owner(self):
        start = threading.Barrier(6)
        key = digest("public exact provenance")
        proposals = [str(uuid.uuid4()) for _ in range(6)]

        def resolve(job):
            start.wait(timeout=5)
            row = self.reserve(key, job)
            return row[1], self.advance(key, row[1], 0)

        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
            results = list(pool.map(resolve, proposals))
        self.assertEqual(len({result[0] for result in results}), 1)
        self.assertEqual(sum(r[1] for r in results), 1)
        with self.open() as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM shared_public_video").fetchone(), (1,))
            self.assertEqual(db.execute("SELECT account_scope,destination,folder_object FROM gallery_routes WHERE origin_key='legacy'").fetchone(),
                             ("earlier", "/Videos", None))

    def test_reopen_before_ipc_reuses_root_and_uncertain_offer_is_not_reissued(self):
        key = digest("selected item")
        first = self.reserve(key, "first")
        self.assertEqual(first[5], 0)
        self.assertEqual(self.reserve(key, "after-process-loss"), first)
        self.assertEqual(self.advance(key, "foreign-worker", 0), 0)
        self.assertEqual(self.advance(key, first[1], 0), 1)
        self.assertEqual(self.reserve(key, "after-IPC-loss")[1:2], ("first",))
        self.assertEqual(self.advance(key, first[1], 0), 0)
        self.assertEqual(self.advance(key, first[1], 1), 1)
        self.assertEqual(self.reserve(key, "after-completion")[5], 2)
        self.assertEqual(self.advance(key, first[1], 0), 0)

    def test_uncommitted_folder_rolls_back_and_distinct_destinations_stay_distinct(self):
        key = digest("crash before commit")
        dead = self.open()
        dead.execute("BEGIN IMMEDIATE")
        dead.execute(INSERT_FOLDER, (digest("crashed"), "account-A", "/Videos", 719))
        dead.close()
        self.assertEqual(self.reserve(key, "reopened")[1], "reopened")
        self.reserve(digest("different account"), "different-account", scope="account-B")
        self.reserve(digest("different path"), "different-path", path="/Other")
        self.reserve(digest("different object"), "different-object", folder=720)
        with self.open() as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM gallery_routes").fetchone(), (5,))
            self.assertIsNone(db.execute("SELECT 1 FROM gallery_routes WHERE origin_key=?",
                                         (digest("crashed"),)).fetchone())
            # Explicit removal only forgets the dispatch identity. The
            # prior registered copy and exact destination outlive this.
            db.execute("INSERT INTO locations VALUES(?,?,?)",
                       (digest("reopened"), "downloader/videos", "account-A"))
            db.execute("DELETE FROM shared_public_video WHERE " + DELETE_WHERE, ("reopened",))
            db.execute(FORGET_EMPTY + FORGET_NO_LOCATION + FORGET_KIND, (digest("reopened"),))
            db.execute("DELETE FROM shared_public_video WHERE " + DELETE_WHERE, ("different-object",))
            db.execute(FORGET_EMPTY + FORGET_NO_LOCATION + FORGET_KIND, (digest("different-object"),))
            self.assertIsNone(db.execute("SELECT 1 FROM gallery_routes WHERE origin_key=?",
                                         (digest("different-object"),)).fetchone())
        self.assertEqual(self.reserve(key, "explicitly-reselected")[1], "explicitly-reselected")
        with self.open() as db:
            self.assertEqual(db.execute("SELECT folder_object FROM gallery_routes WHERE origin_key=?",
                                        (digest("reopened"),)).fetchone(), (719,))

    def test_two_process_replays_use_one_non_replacing_workspec_after_crash(self):
        key = digest("same retained public plan")
        root = self.reserve(key, "deterministic-root")[1]
        self.assertEqual(self.advance(key, root, 0), 1)
        work_file = Path(self.tmp.name) / "workspec.sqlite"
        with sqlite3.connect(work_file) as db:
            db.execute("CREATE TABLE workspec(id TEXT NOT NULL PRIMARY KEY,payload TEXT NOT NULL,state TEXT NOT NULL)")
        with concurrent.futures.ProcessPoolExecutor(max_workers=2) as pool:
            results = [pool.submit(replay_process, work_file, self.file, key, self.tmp.name) for _ in range(2)]
            self.assertEqual(sum(f.result(timeout=10) for f in results), 1)
        with sqlite3.connect(work_file) as db:
            db.execute("UPDATE workspec SET state='SUCCEEDED' WHERE id=?", (root,))
            self.assertEqual(db.execute("INSERT OR IGNORE INTO workspec VALUES(?,?,'ENQUEUED')",
                                        (root, "stale schedule reply")).rowcount, 0)
            self.assertEqual(db.execute("SELECT * FROM workspec").fetchall(),
                             [(root, "sealed:" + root, "SUCCEEDED")])
        self.assertEqual(self.advance(key, root, 1), 1)
        with sqlite3.connect(work_file) as db:
            db.execute("DELETE FROM workspec WHERE id=?", (root,))
        self.assertEqual(self.reserve(key, "never-used-after-prune")[5], 2)

    def test_authoritative_scheduler_read_failure_is_not_empty(self):
        key = digest("uncertain request")
        root = self.reserve(key, "same owner")[1]
        self.assertEqual(self.advance(key, root, 0), 1)
        with self.assertRaises(sqlite3.OperationalError):
            sqlite3.connect("file:" + str(Path(self.tmp.name) / "unavailable") + "?mode=ro", uri=True)
        self.assertEqual(self.reserve(key, "never-used-after-error")[1:2], (root,))
        self.assertIn("catch(problem:Exception)", WORKER)
        self.assertIn("throw Unconfirmed(root)", WORKER)

    def test_shared_location_does_not_merge_legacy_or_same_digest_foreign_account(self):
        db = sqlite3.connect(":memory:")
        db.execute(NDU_JOBS)
        db.execute(NDU_LOCATION)
        uri = "content://com.asterion.nexus.library/original/" + "a" * 64
        items = [("account-A", 719, None, "legacy"),
                 ("account-A", 719, 11, "exact"),
                 ("account-B", 719, 12, "foreign-same-sha"),
                 ("account-A", 728, 13, "other-folder")]
        db.executemany("INSERT INTO jobs(category,name,content_uri,account_scope,destination_folder,destination_folder_id,edition_location,obligation_key) "+
                       "VALUES('videos','approved.mp4',?,?,'/Videos',?,?,?)",
                       [(uri,) + item for item in items])
        base = "SELECT obligation_key FROM jobs WHERE category='videos' AND content_uri=? AND account_scope=? AND destination_folder_id=?"
        self.assertEqual(db.execute(base+" AND edition_location IS NULL",(uri,"account-A",719)).fetchall(),[("legacy",)])
        self.assertEqual(db.execute(base+" AND edition_location=?",(uri,"account-A",719,11)).fetchall(),[("exact",)])
        self.assertEqual(db.execute(base+" AND edition_location=?",(uri,"account-A",719,12)).fetchall(),[])
        self.assertEqual(db.execute(base+" AND edition_location=?",(uri,"account-A",719,13)).fetchall(),[])
        self.assertIn("if(privateSource)checkNotNull(localPlan)", CLOUD)
        self.assertIn("if(privateSource) ::privateOriginal else null", CLOUD)
        self.assertIn("registry.findLocation(id,sha)", CLOUD)
        self.assertIn("shared-video-location=", NDU)

    def test_production_calls_use_common_dispatch_and_exact_publication(self):
        self.assertIn("submitSharedPublic(context,shared,job,fromSearch=false)?.let{return it}", WORKER)
        self.assertIn("return submitSharedPublic(context,shared,UUID.randomUUID(),fromSearch=true)", WORKER)
        self.assertIn("NexusDirectAcquisitionWorker.submitSharedPublicResult(", SCREEN)
        self.assertLess(WORKER.index("val observed=work.getWorkInfoById(root)"),
                        WORKER.index("operation=work.enqueue(buildDirect"))
        self.assertLess(WORKER.index("}?:return null"),
                        WORKER.index("checkNotNull(operation).result.get"))
        self.assertIn('androidx.work:work-runtime-ktx:2.10.0', (BASE / "app/build.gradle.kts").read_text())
        self.assertIn('if(retained.phase()==0)check(registry.advanceSharedPublicVideo(key,retained.job(),0))', WORKER)
        self.assertIn("if(owner.phase()==1&&id==root)check(registry.advanceSharedPublicVideo(key,owner.job(),1))", WORKER)
        self.assertEqual(CLOUD.count("route?.destination,route?.folderObject,"), 4)
        self.assertIn("route.destination,route.folderObject,", CLOUD)
        self.assertIn("if(current!=plan.folder)throw", PLAN)
        self.assertLess(TRANSFER.index("exactBinding?.invoke(true)"), TRANSFER.index("NativeMediaDownloader.download"))
        self.assertIn("binding.openAnonymous(selected)", TRANSFER)
        self.assertIn("(!dispatched||owner.phase()>0)", PLAN)
        self.assertIn("AND r.folder_object=?)", REGISTRY)


if __name__ == "__main__":
    unittest.main()
