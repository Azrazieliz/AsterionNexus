"""Exercise production Core identity and manual-rating SQL (not a device test)."""
import pathlib
import re
import sqlite3
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = (ROOT / "fusion/src/main/java/com/ailm/android/runtime/NexusArtworkCatalogStore.kt").read_text()
SCOPE = re.search(r'const val ELIGIBLE_SCOPE = """(.*?)"""', SRC, re.S).group(1)
def query(name):
    body = SRC.split("fun " + name + "(", 1)[1]
    return body.split('"""', 2)[1].replace("$ELIGIBLE_SCOPE", SCOPE)

READ = query("storedSelection")
MATCH = query("matchesVerifiedBoundOriginal")
CANON = "content://provider/document/scoped.128"
GALLERY = CANON + "~44~1760000000000"
CHECKSUM = "ab" * 16
IDENTITY = ("a", "/image", "44", CHECKSUM)

class RatingSourceTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = pathlib.Path(directory.name) / "art.sqlite"
        self.db = sqlite3.connect(self.path)
        self.addCleanup(lambda: self.db.close())
        self.db.executescript("""
            CREATE TABLE images(image_id INTEGER PRIMARY KEY,uri TEXT,active INTEGER,size_bytes INTEGER,folder_uri TEXT);
            CREATE TABLE library_folders(folder_uri TEXT, enabled INTEGER);
            CREATE TABLE fusion_image_profiles(image_id INTEGER PRIMARY KEY,rating INTEGER,metadata_json TEXT);
        """)
        for schema in re.findall(r'db.execSQL\("""(CREATE TABLE .*?)"""\)', SRC, re.S):
            self.db.execute(schema)
        self.db.execute("INSERT INTO images VALUES(7,?,1,128,'root')", (CANON,))
        self.db.execute("INSERT INTO nexus_artwork_catalog_accounts(account,authorized) VALUES ('a',1)")
        self.db.execute("INSERT INTO nexus_artwork_catalog_bindings(image_id,account,path,remote_id,checksum) VALUES(7,?,?,?,?)", IDENTITY)

    def read(self, identity=IDENTITY, size="128"):
        return self.db.execute(READ, (GALLERY,CANON,*identity,size,GALLERY,CANON)).fetchone()

    def test_versioned_selection_uses_canonical_binding_after_reopen(self):
        self.assertEqual(self.read(), (7,CANON,None,None,0))
        self.assertIsNotNone(self.db.execute(MATCH,("7",CANON,"128",*IDENTITY)).fetchone())
        self.assertIsNone(self.db.execute(MATCH,("7",GALLERY,"128",*IDENTITY)).fetchone())
        manual = '{"precision_overall_set":true,"aesthetic_score":0.99}'
        self.db.execute("INSERT INTO fusion_image_profiles VALUES(7,63,?)",(manual,))
        self.db.commit()
        self.db.close()
        self.db = sqlite3.connect(self.path)
        self.assertEqual(self.read(), (7,CANON,63,manual,0))
        self.db.execute("INSERT INTO images VALUES(8,?,1,128,'root')",(GALLERY,))
        self.assertEqual(self.read()[-1],1)  # conflict, never silently merge

    def test_exact_cloud_proof_outside_recent_page_and_replacement(self):
        registry = (ROOT / "app/src/main/java/com/asterion/nexus/NexusRegistry.java").read_text()
        body = registry.split("boolean hasVerifiedCloudLocation(",1)[1]
        exact = re.search(r'"(SELECT 1 FROM remote_locations r JOIN remote_content_proofs p [^"]+)"',body).group(1)
        self.db.executescript("""
            CREATE TABLE remote_locations(account TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,
                remote_md5 TEXT,sha256 TEXT,PRIMARY KEY(account,fs_id));
            CREATE TABLE remote_content_proofs(account TEXT,fs_id INTEGER,sha256 TEXT,bytes INTEGER,
                md5 TEXT,verified_at INTEGER,PRIMARY KEY(account,fs_id));
        """)
        sha = "cd" * 32
        scope = "10000000-0000-4000-8000-000000000001"
        for n in range(1,103):
            self.db.execute("INSERT INTO remote_locations VALUES(?,?,?,?,?,?)",
                            (scope,n,"/original-"+str(n),128,CHECKSUM,sha))
            self.db.execute("INSERT INTO remote_content_proofs VALUES(?,?,?,?,?,?)",
                            (scope,n,sha,128,CHECKSUM,n))
        selection = (scope,"1","/original-1","128",CHECKSUM,sha)
        self.assertEqual(self.db.execute(exact,selection).fetchone(),(1,))
        for i, bad in enumerate(("other","2","/moved","127","ef"*16,"fe"*32)):
            changed = list(selection)
            changed[i] = bad
            self.assertIsNone(self.db.execute(exact,changed).fetchone())
        self.db.execute("UPDATE remote_content_proofs SET md5=? WHERE fs_id=1",("ef"*16,))
        self.assertIsNone(self.db.execute(exact,selection).fetchone())

    def test_suggestion_requires_current_scoped_metadata_without_mutating_owner_score(self):
        source = (ROOT / "fusion/src/main/java/com/ailm/android/runtime/StandaloneRuntime.kt").read_text()
        body = source.split("fun nexusRetainedRatingSuggestion(", 1)[1].split("fun artworkRating(", 1)[0]
        sql = body.split('"""', 2)[1].replace("${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}", SCOPE)
        self.db.executescript("""
            ALTER TABLE images ADD COLUMN modified_at_ms INTEGER;
            ALTER TABLE images ADD COLUMN last_modified_ms INTEGER;
            UPDATE images SET modified_at_ms=41;
            CREATE TABLE fusion_automation_state(image_id INTEGER PRIMARY KEY, source_modified_at_ms INTEGER);
            INSERT INTO fusion_automation_state VALUES (7,41);
        """)
        record = '{"precision_overall_set":true,"aesthetic_score":7.8,"aesthetic_model_source":"source"}'
        self.db.execute("INSERT INTO fusion_image_profiles VALUES(7,99,?)", (record,))
        def read(uri=CANON):
            return self.db.execute(sql, ("7", uri)).fetchone()
        self.assertEqual(read(), (record,))
        self.assertIsNone(read(GALLERY))  # only a separately verified binding can resolve the alias
        for change in ("UPDATE nexus_artwork_catalog_accounts SET authorized=0",
                       "UPDATE nexus_artwork_catalog_bindings SET conflicted=1",
                       "UPDATE images SET modified_at_ms=42", "UPDATE images SET active=0",
                       "INSERT INTO library_folders VALUES('root',0)"):
            self.db.execute("SAVEPOINT prior")
            self.db.execute(change)
            self.assertIsNone(read())
            self.db.execute("ROLLBACK TO prior")
            self.db.execute("RELEASE prior")
        self.assertEqual(self.db.execute("SELECT rating FROM fusion_image_profiles").fetchone(), (99,))
        self.assertNotIn("writableDatabase", body)
        self.assertNotIn("ensureArtworkRatingProfile", body)

    def test_stale_or_out_of_scope_cannot_read_or_confirm_write(self):
        for field, changed in enumerate(("other","/other","45","cd"*16)):
            identity=list(IDENTITY)
            identity[field]=changed
            self.assertIsNone(self.read(identity))
            self.assertIsNone(self.db.execute(MATCH,("7",CANON,"128",*identity)).fetchone())
        self.assertIsNone(self.read(size="127"))
        for sql in ("UPDATE nexus_artwork_catalog_accounts SET authorized=0",
                    "UPDATE nexus_artwork_catalog_bindings SET conflicted=1",
                    "UPDATE images SET active=0", "INSERT INTO library_folders VALUES('root',0)"):
            self.db.execute("SAVEPOINT revoked")
            self.db.execute(sql)
            self.assertIsNone(self.read())
            self.assertIsNone(self.db.execute(MATCH,("7",CANON,"128",*IDENTITY)).fetchone())
            self.db.execute("ROLLBACK TO revoked")
            self.db.execute("RELEASE revoked")

if __name__ == "__main__":
    unittest.main()
