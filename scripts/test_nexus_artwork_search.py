"""SQLite regressions using the exact Nexus artwork search predicates."""
import pathlib
import re
import sqlite3
import unittest

RUNTIME = pathlib.Path(__file__).resolve().parents[1] / "fusion/src/main/java/com/ailm/android/runtime"
REPO = (RUNTIME / "LocalRepository.kt").read_text()
FILTERS = REPO.split("private fun imageCriteria(",1)[1].split("fun artworkSearchCoverage(",1)[0]
CATALOGUE = (RUNTIME / "NexusArtworkCatalogStore.kt").read_text()
SCOPE = re.search(r'const val ELIGIBLE_SCOPE = """(.*?)"""',CATALOGUE,re.S).group(1)
def sql(name):
    return FILTERS.split("val "+name+'="""',1)[1].split('"""',1)[0]

CURRENT = sql("current")
EVIDENCE = sql("evidence").replace("$current",CURRENT)
TAG = sql("tagMatch").replace("$evidence",EVIDENCE)
TERM, FAMILY = [expr.replace("$tagMatch",TAG).replace("$evidence",EVIDENCE).replace("$current",CURRENT)
                for expr in re.findall(r'whereClauses\+="""(.*?)"""',FILTERS,re.S)]
COVERAGE = REPO.split("fun artworkSearchCoverage(",1)[1].split('"""',2)[1].replace(
    "$scope",SCOPE).replace("$eligible","i.active=1")

class ArtworkSearchSqlTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        for ddl in re.findall(r'db.execSQL\("""(CREATE TABLE .*?)"""\)',CATALOGUE,re.S):
            self.db.execute(ddl)
        self.db.executescript("""
            CREATE TABLE library_folders(folder_uri TEXT,enabled INTEGER);
            CREATE TABLE images(image_id INTEGER PRIMARY KEY,filename TEXT,relative_path TEXT,
                folder_uri TEXT,metadata_text TEXT,tags_text TEXT,taxonomy_text TEXT,
                modified_at_ms INTEGER,last_modified_ms INTEGER,active INTEGER);
            CREATE TABLE fusion_image_canonical_tags(image_id INTEGER,tag_id TEXT,tag_name TEXT,source TEXT,confidence REAL);
            CREATE TABLE fusion_image_subjects(image_id INTEGER,resolved_character_id TEXT);
            CREATE TABLE fusion_characters(character_id TEXT,canonical_name TEXT);
            CREATE TABLE fusion_automation_state(image_id INTEGER,state TEXT,source_modified_at_ms INTEGER,
                pipeline_complete INTEGER,needs_review INTEGER);
            INSERT INTO images VALUES(1,'one.png','/one.png','root','','','',100,NULL,1),
                (2,'two.png','/two.png','root','','','',100,NULL,1),
                (3,'third.png','/third.png','root','','','',101,NULL,1);
            INSERT INTO fusion_automation_state VALUES(1,'complete',100,1,0),(3,'complete',100,1,0);
            INSERT INTO fusion_image_canonical_tags VALUES(1,'AA001','Water','vision',.9),
                (2,'AA0010','Rain','manual',1),(3,'AA001','Water','vision',.95);
            INSERT INTO fusion_characters VALUES('CH1','Example Name');
            INSERT INTO fusion_image_subjects VALUES(1,'CH1');
        """)

    def fetch(self,condition,args):
        where=" FROM images i WHERE i.active=1 AND "+SCOPE+" AND "+condition
        rows=self.db.execute("SELECT i.image_id"+where,args).fetchall()
        self.assertEqual(len(rows),self.db.execute("SELECT COUNT(*)"+where,args).fetchone()[0])
        return rows

    def test_exact_taxonomy_and_recognition_without_stale_rows(self):
        self.assertEqual(REPO.count("=imageCriteria(options)"),2)
        self.assertEqual(self.fetch(TERM,["water"]*8),[(1,)])
        self.assertEqual(self.fetch(TERM,["example name"]*8),[(1,)])
        self.assertEqual(self.fetch(TERM,["%"]*8),[])
        self.assertEqual(self.fetch(FAMILY,["aa","aa001","aa001","|aa=aa001|"]),[(1,)])
        self.assertEqual(self.fetch(TERM,["rain"]*8),[(2,)])
        self.assertEqual(self.db.execute(COVERAGE).fetchone(),(3,1,0))

    def test_revocation_removes_results_and_coverage(self):
        self.db.execute("INSERT INTO library_folders VALUES('root',0)")
        self.assertEqual(self.fetch(TERM,["water"]*8),[])
        self.assertEqual(self.db.execute(COVERAGE).fetchone(),(0,0,0))

if __name__=="__main__":
    unittest.main()
