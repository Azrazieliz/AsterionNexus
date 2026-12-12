"""SQL used by the active metadata sheet, not a device result."""
import pathlib
import re
import sqlite3
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1] / "fusion/src/main/java/com/ailm/android/runtime"
CATALOGUE = (ROOT / "NexusArtworkCatalogStore.kt").read_text()
RUNTIME = (ROOT / "StandaloneRuntime.kt").read_text()
SCOPE = re.search(r'const val ELIGIBLE_SCOPE = """(.*?)"""', CATALOGUE, re.S).group(1)
EVIDENCE = RUNTIME.split("fun nexusRetainedEvidence(",1)[1].split("fun viewerDetails(",1)[0]
STATE, NAMES, TAGS = [sql.replace("$" + "{NexusArtworkCatalogStore.ELIGIBLE_SCOPE}", SCOPE)
                      for sql in re.findall(r'"""(SELECT .*?)"""', EVIDENCE, re.S)]

class MetadataEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        for sql in re.findall(r'db.execSQL\("""(CREATE TABLE .*?)"""\)', CATALOGUE, re.S):
            self.db.execute(sql)
        self.db.executescript("""
            CREATE TABLE images(image_id INTEGER PRIMARY KEY,uri TEXT,active INTEGER,folder_uri TEXT,modified_at_ms INTEGER,last_modified_ms INTEGER);
            CREATE TABLE library_folders(folder_uri TEXT, enabled INTEGER);
            CREATE TABLE fusion_automation_state(image_id INTEGER,state TEXT,pipeline_complete INTEGER,needs_review INTEGER,source_modified_at_ms INTEGER);
            CREATE TABLE fusion_image_canonical_tags(image_id INTEGER,tag_name TEXT,source TEXT,confidence REAL);
            CREATE TABLE fusion_image_subjects(image_id INTEGER,resolved_character_id TEXT);
            CREATE TABLE fusion_characters(character_id TEXT,canonical_name TEXT);
            INSERT INTO images VALUES(1,'source-A',1,'folder',100,100),(2,'source-B',1,'other',100,100);
            INSERT INTO fusion_automation_state VALUES(1,'completed',1,0,100);
            INSERT INTO fusion_characters VALUES('A','First'),('B','Second');
            INSERT INTO fusion_image_subjects VALUES(1,'A'),(2,'B');
            INSERT INTO fusion_image_canonical_tags VALUES(1,'Retained','manual',0),(1,'Likely','vision',0.9),
                (1,'Weak','vision',0.05),(2,'Unrelated','manual',1);
        """)

    def test_selection_scope_and_authorization(self):
        self.assertIsNone(self.db.execute(STATE,(1,'source-B')).fetchone())
        self.assertEqual(self.db.execute(STATE,(1,'source-A')).fetchone(),('completed',1,0,1))
        self.assertEqual(self.db.execute(NAMES,(1,)).fetchall(),[('First',)])
        self.assertEqual(self.db.execute(TAGS,(1,"1")).fetchall(),[("Retained","manual"),("Likely","vision")])
        self.db.execute("INSERT INTO library_folders VALUES('folder',0)")
        self.assertIsNone(self.db.execute(STATE,(1,'source-A')).fetchone())

    def test_new_revision_does_not_offer_stale_model_tags(self):
        self.db.execute("UPDATE images SET modified_at_ms=101")
        self.assertEqual(self.db.execute(STATE,(1,'source-A')).fetchone()[-1],0)
        self.assertEqual(self.db.execute(TAGS,(1,"0")).fetchall(),[("Retained","manual")])


class MetadataPreviewSourceTest(unittest.TestCase):
    def test_source_cancellation_does_not_leave_the_preview_waiting(self):
        app = pathlib.Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
        source = (app / "NexusArtworkMetadataActivity.kt").read_text(encoding="utf-8")
        preview = source.split("private fun MetadataArtworkPreview(", 1)[1]
        recovery = preview.split("catch(_:CancellationException){", 1)[1].split("}catch(_:Exception)", 1)[0]
        self.assertIn("key(uri,retry)", preview)
        self.assertLess(recovery.index("coroutineContext.ensureActive()"),
                        recovery.index("if(value.bitmap==null)value=MetadataPreviewState(unavailable=true)"))
        self.assertIn('preview.unavailable->TextButton(onClick={retry++})', preview)


if __name__ == "__main__":
    unittest.main()
