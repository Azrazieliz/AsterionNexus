"""Offline SQLite qualification of the production Library similarity queries."""
import pathlib
import re
import sqlite3
import struct
import unittest
import unicodedata

RUNTIME = pathlib.Path(__file__).resolve().parents[1] / "fusion/src/main/java/com/ailm/android/runtime"
SOURCE = (RUNTIME / "FusionVisualSearchIndex.kt").read_text()
CATALOGUE = (RUNTIME / "NexusArtworkCatalogStore.kt").read_text()
ORDER = (RUNTIME / "FusionArtworkOrder.kt").read_text()
WIDTH = int(re.search(r"const val FEATURE_WIDTH = (\d+)", (RUNTIME / "FusionVisualOnlineHead.kt").read_text()).group(1))
AUTHORITY = re.search(r'const val AUTHORITY = "([^"]+)"', CATALOGUE).group(1)
SCOPE = CATALOGUE.split('const val ELIGIBLE_SCOPE = """', 1)[1].split('"""', 1)[0]
BINDING = CATALOGUE.split('const val VISUAL_BINDING = """', 1)[1].split('"""', 1)[0].replace("$AUTHORITY", AUTHORITY)
OBSERVED = re.search(r'const val observed="(.*?)"', ORDER).group(1)
FINGERPRINT = ORDER.split('const val currentFingerprint="""', 1)[1].split('"""', 1)[0].replace("$observed", OBSERVED)

def expand(sql):
    return sql.replace("${FusionArtworkOrder.currentFingerprint}", FINGERPRINT).replace(
        "${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}", SCOPE).replace(
        "${NexusArtworkCatalogStore.VISUAL_BINDING}", BINDING).replace(
        "${FusionVisualLinearMath.FEATURE_WIDTH}", str(WIDTH))

def field(name):
    return expand(SOURCE.split(f'val {name}="""', 1)[1].split('"""', 1)[0])

PUBLISHED = field("published")
ELIGIBLE = field("eligible").replace("$published", PUBLISHED)
STORE = expand(SOURCE.split("fun store(", 1)[1].split('"""', 2)[1]).replace("$published", PUBLISHED)
RECOVER = expand(SOURCE.split("fun recoverCachedPage(", 1)[1].split('"""', 2)[1]).replace("$published", PUBLISHED)
A, B, SHA, REPLACED = "a"*64, "b"*64, "c"*64, "d"*64
QUANTIZED = bytes([127] + [0]*(WIDTH-1))
ORIGINAL_FEATURE = struct.pack(f"<{WIDTH}f", 1, *([0]*(WIDTH-1)))

class VisualIndexTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.create_function("nexus_collection_fold",1,lambda text: unicodedata.normalize("NFKC",text or "").lower())
        for ddl in re.findall(r'db.execSQL\("""(CREATE TABLE .*?)"""\)', CATALOGUE, re.S):
            self.db.execute(ddl)
        self.db.executescript("""
            CREATE TABLE library_folders(folder_uri TEXT,enabled INTEGER);
            CREATE TABLE images(image_id INTEGER PRIMARY KEY,filename TEXT,uri TEXT,folder_uri TEXT,active INTEGER,
                size_bytes INTEGER,modified_at_ms INTEGER,last_modified_ms INTEGER,scanned_at_ms INTEGER);
            CREATE TABLE fusion_image_fingerprints(image_id INTEGER PRIMARY KEY,sha256 TEXT,source_size_bytes INTEGER,
                source_modified_ms INTEGER,updated_at_ms INTEGER);
            CREATE TABLE fusion_visual_feature_cache(image_id INTEGER,subject_index INTEGER,source_hash TEXT,encoder_hash TEXT,
                feature BLOB,updated_ms INTEGER,PRIMARY KEY(image_id,subject_index));
            CREATE TABLE fusion_tags(tag_id TEXT PRIMARY KEY,canonical_name TEXT);
            CREATE TABLE fusion_tag_aliases(tag_id TEXT,alias_value TEXT);
            CREATE TABLE fusion_image_canonical_tags(image_id INTEGER,tag_id TEXT,tag_scope TEXT,source TEXT,confidence REAL);
            CREATE TABLE fusion_automation_state(image_id INTEGER,state TEXT,pipeline_complete INTEGER,
                needs_review INTEGER,source_modified_at_ms INTEGER);
            CREATE TABLE fusion_visual_search_index(image_id INTEGER PRIMARY KEY,source_hash TEXT,encoder_hash TEXT,
                feature BLOB,updated_ms INTEGER);
        """)

    def original(self, image_id, *, folder="eligible", uri=None):
        uri = uri or f"content://provider/document/{image_id}"
        self.db.execute("INSERT INTO images VALUES(?,?,?, ?,1,16,101,101,101)", (image_id, f"{image_id}.png", uri, folder))
        self.db.execute("INSERT INTO fusion_image_fingerprints VALUES(?,?,16,101,101)", (image_id,SHA))

    def cache(self, image_id, *, observed=200, encoder=B, source=SHA, feature=ORIGINAL_FEATURE, subject=-1):
        self.db.execute("INSERT INTO fusion_visual_feature_cache VALUES(?,?,?,?,?,?)",
                        (image_id, subject, source, encoder, feature, observed))

    def publish(self, image_id, *, observed=100, encoder=A, source=SHA, feature=QUANTIZED):
        self.db.execute("INSERT INTO fusion_visual_search_index VALUES(?,?,?,?,?)",
                        (image_id, source, encoder, feature, observed))

    def read(self, image_id):
        return self.db.execute("SELECT source_hash,encoder_hash,updated_ms FROM fusion_visual_search_index WHERE image_id=?",
                               (image_id,)).fetchone()

    def test_exact_published_originals_recover_without_restamping_or_mixing_encoders(self):
        for item in range(1,11):
            self.original(item, folder="disabled" if item==4 else "eligible",
                          uri=f"content://{AUTHORITY}/document/stale" if item==10 else None)
        self.db.execute("INSERT INTO library_folders VALUES('disabled',0)")
        self.publish(1)                             # observed before the better cached encoder
        self.publish(2, observed=300, encoder=A)   # newer valid durable publication still wins
        self.publish(3, observed=300, feature=bytes(WIDTH))  # newer only because an invalid zero row was published
        self.publish(7, observed=300, source=REPLACED)      # previous revision's index row must not hide this revision
        self.publish(8, observed=300, encoder="unknown")
        self.publish(9,encoder=A)
        for item in (1,2,3,4,7,8,10):
            self.cache(item)
        self.cache(5,source=REPLACED)               # same row ID, but not the current original
        self.cache(6,subject=0)                     # subject vectors are not whole-image evidence
        self.cache(9,encoder="unknown")            # invalid encoders cannot be published
        candidates=self.db.execute(RECOVER,(0,)).fetchall()
        self.assertEqual([row[0] for row in candidates],[1,3,7,8])
        for image,source,encoder,vector,at in candidates:
            self.assertEqual(vector,ORIGINAL_FEATURE)
            self.db.execute(STORE,(encoder,QUANTIZED,at,image,source,at))
            self.assertEqual(self.read(image),(SHA,B,200))  # recovery is not a new inference
        self.assertEqual(self.read(2),(SHA,A,300))
        self.assertEqual(self.db.execute(RECOVER,(0,)).fetchall(),[])
        comparable=self.db.execute("SELECT s.image_id "+ELIGIBLE+" AND s.encoder_hash=? AND s.image_id<>? ORDER BY s.image_id",
                                   (B,1)).fetchall()
        self.assertEqual(comparable,[(3,),(7,),(8,)])

    def test_publish_rechecks_exact_revision_access_and_competing_observations(self):
        for item in (21,22,23):
            self.original(item, folder="disabled" if item==23 else "eligible")
            self.cache(item)
        snapshot=self.db.execute(RECOVER,(0,)).fetchall()
        self.assertEqual(len(snapshot),3)
        self.db.execute("UPDATE fusion_image_fingerprints SET sha256=? WHERE image_id=21",(REPLACED,))
        self.publish(22,observed=300)
        self.db.execute("INSERT INTO library_folders VALUES('disabled',0)")
        for image,source,encoder,_,at in snapshot:
            self.db.execute(STORE,(encoder,QUANTIZED,at,image,source,at))
        self.assertIsNone(self.read(21))
        self.assertEqual(self.read(22),(SHA,A,300))
        self.assertIsNone(self.read(23))

    def test_exact_saved_tag_search_feeds_the_eligible_visual_reference_picker(self):
        self.db.executescript("""
            INSERT INTO fusion_tags VALUES('tag-1','Café'),('tag-2','Café scenery'),('tag-3','Tea');
            INSERT INTO fusion_tag_aliases VALUES('tag-1','Café alias'),('tag-3','Past label');
            INSERT INTO library_folders VALUES('disabled',0);
        """)
        for item in range(1,38):
            folder="disabled" if item==6 else "eligible"
            self.original(item,folder=folder)
            self.publish(item,source=REPLACED if item==7 else SHA)
            tag="tag-2" if item==8 else "tag-1"
            scope="character_reference" if item==4 else "image"
            source="automatic" if item in (2,3,5) else "manual"
            self.db.execute("INSERT INTO fusion_image_canonical_tags VALUES(?,?,?,?,?)",
                (item,tag,scope,source,0.64 if item==5 else 0.9))
            if source=="automatic":
                self.db.execute("INSERT INTO fusion_automation_state VALUES(?,'complete',1,0,?)",
                    (item,100 if item==3 else 101))
        tagged=field("tagged").strip()
        def find(term,edge,last=False,limit=6):
            direction="<" if last else ">"
            order="DESC" if last else "ASC"
            return [row[0] for row in self.db.execute(
                "SELECT s.image_id "+ELIGIBLE+" AND "+tagged+
                f" AND s.image_id {direction} ? ORDER BY s.image_id {order} LIMIT ?",
                (term,term,term,edge,limit))]
        self.assertEqual(find("café",0),[1,2,9,10,11,12])
        self.assertEqual(find("café alias",12),list(range(13,19)))
        self.assertEqual(find("café",13,True),[12,11,10,9,2,1])
        self.assertEqual(find("tag-1",30,limit=40),list(range(31,38)))
        self.assertEqual(find("caf",0),[])
        self.assertEqual(find("café scenery",0),[8])
        self.assertEqual(find("past label",0),[])
        self.db.execute("UPDATE fusion_tags SET canonical_name='Updated' WHERE tag_id='tag-1'")
        self.assertEqual(find("café",0),[])
        self.assertEqual(find("updated",0),[1,2,9,10,11,12])
        # Exact filename routing must not fall through to tag membership.
        self.assertIn('if(tag!=null)return tagIds(tag,edge,backwards,count)',SOURCE)

    def test_recovery_keyset_reaches_later_exact_rows(self):
        for item in range(1,132):
            self.original(item)
            self.cache(item)
        first=self.db.execute(RECOVER,(0,)).fetchall()
        self.assertEqual(len(first),128)
        self.assertEqual([r[0] for r in self.db.execute(RECOVER,(first[-1][0],))],[129,130,131])

if __name__ == "__main__":
    unittest.main()
