"""SQLite regressions using the exact Nexus artwork search predicates."""
import pathlib
import re
import sqlite3
import unicodedata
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
TERM = sql("search").replace("$evidence",EVIDENCE).replace("$current",CURRENT)
TRAITS = (RUNTIME / "FusionSubjectTraits.kt").read_text()
NAME_TEMPLATE = TRAITS.split('fun names(word:String) = """',1)[1].split('"""',1)[0]
SHADOW_TEMPLATE = TRAITS.split('fun legacyShadow(name:String,word:String)="""',1)[1].split('"""',1)[0]
PREFIX = re.search(r'val familyClause = .*? else "(.*?)"',TRAITS).group(1)

def typed_name(word):
    return NAME_TEMPLATE.replace("$word",word)

def legacy_shadow(word):
    return SHADOW_TEMPLATE.replace("$name",typed_name(word)).replace("$word",word)

def single(family=False):
    return TRAITS.split('val legacy = ',1)[1].split('terms += """',1)[1].split('"""',1)[0].replace(
        "$familyClause",PREFIX if family else "").replace("$name",typed_name("?")).replace(
        "$shadow",legacy_shadow("?")).replace("$legacy","i.taxonomy_text" if family else "i.tags_text").replace("$current",CURRENT)

FAMILY = single(family=True)
GROUP_OBSERVED = TRAITS.split('val observed=if(options.sameSubject)',1)[1].split('}else{',1)[1].split('"""',2)[1]
GROUP = TRAITS.split('terms+="""',1)[1].split('"""',1)[0]

def group(count, require_all=False, negative=False):
    observed = GROUP_OBSERVED.replace("$same",typed_name("wanted.word")).replace(
        "$shadow",legacy_shadow("wanted.word")).replace("$current",CURRENT)
    return GROUP.replace("${outer}","NOT " if require_all or negative else "").replace(
        "${inner}","NOT " if require_all else "").replace("$rows",",".join(["(?)"]*count)).replace("$observed",observed)

COVERAGE = REPO.split("fun artworkSearchCoverage(",1)[1].split('"""',2)[1].replace(
    "$scope",SCOPE).replace("$eligible","i.active=1")

class ArtworkSearchSqlTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.create_function("nexus_collection_fold",1,lambda text: unicodedata.normalize("NFKC",text or "").lower())
        for ddl in re.findall(r'db.execSQL\("""(CREATE TABLE .*?)"""\)',CATALOGUE,re.S):
            self.db.execute(ddl)
        self.db.executescript("""
            CREATE TABLE library_folders(folder_uri TEXT,enabled INTEGER);
            CREATE TABLE images(image_id INTEGER PRIMARY KEY,filename TEXT,relative_path TEXT,
                folder_uri TEXT,metadata_text TEXT,tags_text TEXT,taxonomy_text TEXT,
                modified_at_ms INTEGER,last_modified_ms INTEGER,active INTEGER);
            CREATE TABLE fusion_image_canonical_tags(image_id INTEGER,tag_id TEXT,tag_name TEXT,source TEXT,confidence REAL,tag_scope TEXT);
            CREATE TABLE fusion_image_subjects(image_id INTEGER,resolved_character_id TEXT,subject_index INTEGER);
            CREATE TABLE fusion_characters(character_id TEXT,canonical_name TEXT,localized_name TEXT,romaji_name TEXT);
            CREATE TABLE fusion_character_aliases(character_id TEXT,alias_value TEXT);
            CREATE TABLE fusion_tags(tag_id TEXT,canonical_name TEXT);
            CREATE TABLE fusion_tag_aliases(tag_id TEXT,alias_value TEXT);
            CREATE TABLE fusion_automation_state(image_id INTEGER,state TEXT,source_modified_at_ms INTEGER,
                pipeline_complete INTEGER,needs_review INTEGER);
            INSERT INTO images VALUES(1,'one.png','/one.png','root','','','',100,NULL,1),
                (2,'two.png','/two.png','root','','','',100,NULL,1),
                (3,'third.png','/third.png','root','','','',101,NULL,1);
            INSERT INTO fusion_automation_state VALUES(1,'complete',100,1,0),(3,'complete',100,1,0);
            INSERT INTO fusion_image_canonical_tags VALUES(1,'AA001','Water','vision',.9,'image'),
                (2,'AA0010','Rain','manual',1,'image'),(3,'AA001','Water','vision',.95,'image'),
                (2,'AA001','Water','manual',1,'character_reference');
            INSERT INTO fusion_characters VALUES('CH1','Example Name','千夏','Chinatsu');
            INSERT INTO fusion_image_subjects VALUES(1,'CH1',0);
            INSERT INTO fusion_character_aliases VALUES('CH1','Ｌｕｎｅ');
            INSERT INTO fusion_tag_aliases VALUES('AA001','OcÉan');
        """)

    def fetch(self,condition,args):
        where=" FROM images i WHERE i.active=1 AND "+SCOPE+" AND "+condition
        rows=self.db.execute("SELECT i.image_id"+where,args).fetchall()
        self.assertEqual(len(rows),self.db.execute("SELECT COUNT(*)"+where,args).fetchone()[0])
        return rows

    def test_exact_taxonomy_and_recognition_without_stale_rows(self):
        self.assertEqual(REPO.count("=imageCriteria(options,signal)"),2)
        for word in ("water","example name","lune","chinatsu","千夏","océan"):
            self.assertEqual(self.fetch(TERM,[word]*TERM.count("?")),[(1,)])
        self.assertEqual(self.fetch(TERM,["%"]*TERM.count("?")),[])
        for label in ("aa001","océan"):
            group=["aa"]+[label]*3
            self.assertEqual(self.fetch(FAMILY,group+[f"|aa={label}|"]+group+[label]),[(1,)])
        self.assertEqual(self.fetch(TERM,["rain"]*TERM.count("?")),[(2,)])
        self.assertEqual(self.db.execute(COVERAGE).fetchone(),(3,1,0))

    def test_current_name_replaces_stale_spelling(self):
        self.db.execute("INSERT INTO fusion_tags VALUES('AA001','Été')")
        self.assertEqual(self.fetch(TERM,["water"]*TERM.count("?")),[])
        self.assertEqual(self.fetch(TERM,["été"]*TERM.count("?")),[(1,)])

    def test_renamed_labels_do_not_return_through_any_all_excluded_or_family_legacy_fallback(self):
        self.db.executescript("""
            INSERT INTO fusion_tags VALUES('AA001','Été');
            UPDATE images SET tags_text='water|landscape|wide|daytime|blue',taxonomy_text='aa=water'
              WHERE image_id IN (1,3);
            INSERT INTO images VALUES(4,'legacy.png','/legacy.png','root','','water|landscape|wide|daytime|blue','aa=water',100,NULL,1);
        """)
        def args(label, family=False):
            exact = (["aa"] if family else [])+[label]*3
            return exact+[f"|aa={label}|" if family else f"|{label}|"]+exact+[label]
        # Only the genuinely legacy image matches the old spelling. Both
        # current and stale structured observations shadow their old copy.
        self.assertEqual(self.fetch(single(),args("water")),[(4,)])
        self.assertEqual(self.fetch(FAMILY,args("water",True)),[(4,)])
        self.assertEqual(self.fetch(group(1),["water"]),[(4,)])
        self.assertEqual(self.fetch(group(1,negative=True),["water"]),[(1,),(2,),(3,)])
        self.assertEqual(self.fetch(group(5,require_all=True),["water","landscape","wide","daytime","blue"]),[(4,)])
        self.assertEqual(self.fetch(single(),args("été")),[(1,)])
        self.assertEqual(self.fetch(group(1),["océan"]),[(1,)])
        self.assertEqual(self.fetch(group(5,require_all=True),["été","landscape","wide","daytime","blue"]),[(1,)])
        self.db.execute("INSERT INTO fusion_tag_aliases VALUES('AA001','Water')")
        # An actual current alias remains valid and is still source-scoped.
        self.assertEqual(self.fetch(group(1),["water"]),[(1,),(4,)])

    def test_numeric_artwork_names_tags_and_explicit_internal_id_are_disjoint(self):
        self.db.executescript("""
            INSERT INTO images VALUES(4,'932.png','/album/932.png','root','','','',100,NULL,1),
                (5,'tagged.png','/album/tagged.png','root','','932','',100,NULL,1),
                (932,'another.png','/album/another.png','root','','','',100,NULL,1);
        """)
        internal_id = re.search(r'options\.imageId\?\.let \{\s+whereClauses \+= "([^"]+)"', FILTERS).group(1)
        self.assertEqual(self.fetch(TERM,["932"]*TERM.count("?")),[(4,),(5,)])
        self.assertEqual(self.fetch(internal_id,["932"]),[(932,)])
        self.assertEqual(self.fetch(internal_id,["-1"]),[])

    def test_revocation_removes_results_and_coverage(self):
        self.db.execute("INSERT INTO library_folders VALUES('root',0)")
        self.assertEqual(self.fetch(TERM,["water"]*TERM.count("?")),[])
        self.assertEqual(self.db.execute(COVERAGE).fetchone(),(0,0,0))

if __name__=="__main__":
    unittest.main()
