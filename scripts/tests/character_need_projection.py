"""Execute the current native Library evidence query over SQLite; no model,
owner data or network is consulted. Verify exact source and correction fences."""
from pathlib import Path
import re
import sqlite3

root = Path(__file__).resolve().parents[2] / "fusion/src/main/java/com/ailm/android/runtime"
def literal(file, name):
    return re.search(r'\b' + name + r'\s*=\s*"""(.*?)"""', (root / file).read_text(), re.S).group(1)
sql = literal("NexusCharacterNeeds.kt", "sourceSql")
correction = literal("NexusCharacterNeeds.kt", "sql")
for key, filename in [
    ("FusionArtworkOrder.currentFingerprint", "FusionArtworkOrder.kt"),
    ("NexusArtworkCatalogStore.ELIGIBLE_SCOPE","NexusArtworkCatalogStore.kt"),
    ("NexusArtworkCatalogStore.VISUAL_BINDING","NexusArtworkCatalogStore.kt"),
]:
    value=literal(filename,key.split(".")[-1]).replace("$AUTHORITY","com.asterion.nexus.terabox.documents")
    sql = sql.replace("${" + key + "}",value)
    correction = correction.replace("${" + key + "}",value)
sql = sql.replace("$observed", re.search(r'const val observed="([^"]*)"', (root / "FusionArtworkOrder.kt").read_text()).group(1))
correction = correction.replace("$observed", re.search(r'const val observed="([^"]*)"', (root / "FusionArtworkOrder.kt").read_text()).group(1))
db=sqlite3.connect(":memory:")
db.executescript("""
CREATE TABLE images(image_id INTEGER PRIMARY KEY, active INTEGER, uri TEXT, size_bytes INTEGER, modified_at_ms INTEGER,last_modified_ms INTEGER,mime_type TEXT,folder_uri TEXT,scanned_at_ms INTEGER);
CREATE TABLE fusion_native_series_membership(image_id INTEGER,series_code TEXT,character_id TEXT,series_name TEXT,character_name TEXT,source_sha TEXT,proof TEXT,subject_index INTEGER,owner_confirmed INTEGER,source_revision TEXT);
CREATE TABLE fusion_image_fingerprints(image_id INTEGER,sha256 TEXT,source_size_bytes INTEGER,source_modified_ms INTEGER,updated_at_ms INTEGER,perceptual_hash TEXT,pixel_width INTEGER,pixel_height INTEGER);
CREATE TABLE nexus_artwork_catalog_bindings(image_id INTEGER,account TEXT,path TEXT,remote_id INTEGER,checksum TEXT,authorized INTEGER,conflicted INTEGER);
CREATE TABLE nexus_artwork_catalog_accounts(account TEXT,authorized INTEGER);
CREATE TABLE nexus_artwork_catalog_exclusions(image_id INTEGER);
CREATE TABLE library_folders(folder_uri TEXT,enabled INTEGER);
CREATE TABLE nexus_artwork_catalog_roots(account TEXT,folder_uri TEXT,path TEXT);
CREATE TABLE fusion_image_subjects(image_id INTEGER,subject_index INTEGER,status TEXT,resolved_character_id TEXT,updated_at_ms INTEGER);
CREATE TABLE fusion_native_recognition_evidence(image_id INTEGER,source_revision TEXT,proof TEXT,evidence TEXT);
CREATE TABLE nexus_exact_original_character_correction(image_id INTEGER, source_sha TEXT,source_revision TEXT,proof TEXT,subject_index INTEGER,corrected_at INTEGER);
""")
sha = "a"*64
db.execute("INSERT INTO images VALUES(1,1,'file:///original.png',100,20,20,'image/png','file:///root',20)")
db.execute("INSERT INTO fusion_image_fingerprints VALUES(1,?,100,20,20,'aaaaaaaaaaaaaaaa',100,100)",(sha,))
db.execute("INSERT INTO fusion_native_series_membership VALUES(1,'SE1','CH1','Series','Character',?,'proof',0,1,'rev')",(sha,))
db.execute("INSERT INTO fusion_image_subjects VALUES(1,0,'corrected','CH1',500)")
def rows():
    return db.execute(sql + " AND n.image_id=?", (1,)).fetchall()
assert len(rows())==1 and rows()[0][2]=="CH1"
db.execute("INSERT INTO fusion_image_subjects VALUES(1,1,'resolved','CH3',500)")
assert rows()==[], "ambiguous whole original"
db.execute("DELETE FROM fusion_image_subjects WHERE subject_index=1")
db.execute("UPDATE images SET size_bytes=101 WHERE image_id=1")
assert rows()==[], "stale fingerprint"
db.execute("UPDATE images SET size_bytes=100 WHERE image_id=1")
db.execute("INSERT INTO library_folders VALUES('file:///root',0)")
assert rows()==[], "excluded source scope"
db.execute("DELETE FROM library_folders")
db.execute("UPDATE fusion_native_series_membership SET character_id='CH2'")
assert db.execute(sql + " AND n.source_sha=? AND n.character_id<>? AND n.owner_confirmed=1", (sha,"CH1")).fetchone()[2]=="CH2"
assert rows()[0][2]=="CH2"
print("Character evidence projection: valid current original, ambiguous/stale/out-of-scope rejection and owner correction passed")


# Exercise exact production correction SQL. Distinguish correction from a model update,
# an unproved original designation, or correction against a replaced original.
db.execute("UPDATE fusion_image_subjects SET resolved_character_id='CH2'")
db.execute("INSERT INTO fusion_native_recognition_evidence VALUES(1,'rev','proof','{}')")
def witnesses(): return db.execute(correction,(sha,"CH1")).fetchall()
assert len(witnesses())==1
db.execute("UPDATE fusion_native_series_membership SET owner_confirmed=0")
assert witnesses()==[]
db.execute("DELETE FROM fusion_native_series_membership")
db.execute("UPDATE fusion_image_subjects SET resolved_character_id=NULL,status='original_character'")
assert witnesses()==[], "original-character designation without exact signed owner event"
db.execute("INSERT INTO nexus_exact_original_character_correction VALUES(1,?,'rev','proof',0,500)",(sha,))
assert len(witnesses())==1
db.execute("UPDATE fusion_image_subjects SET updated_at_ms=501")
assert witnesses()==[], "old correction no longer matches current subject"
db.execute("UPDATE fusion_image_subjects SET updated_at_ms=500")
db.execute("UPDATE images SET size_bytes=101 WHERE image_id=1")
assert witnesses()==[], "stale original"
print("Exact owner correction projection: current proof, original-character event and source fences passed")
