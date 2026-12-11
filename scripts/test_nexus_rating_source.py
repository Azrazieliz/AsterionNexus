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
