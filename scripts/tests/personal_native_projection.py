"""Verify the production Core native preference outbox's SQL boundaries."""
import pathlib
import re
import sqlite3

source = pathlib.Path("fusion/src/main/java/com/ailm/android/runtime/CoreNativePersonalEvidence.kt").read_text()
db = sqlite3.connect(":memory:")
db.executescript("""
CREATE TABLE images(image_id INTEGER PRIMARY KEY,active INTEGER);
CREATE TABLE fusion_image_fingerprints(image_id INTEGER PRIMARY KEY,sha256 TEXT);
CREATE TABLE fusion_native_recognition_evidence(image_id INTEGER,source_revision TEXT,edition TEXT,
 authority INTEGER,proof TEXT,evidence TEXT,PRIMARY KEY(image_id,source_revision,edition,authority));
CREATE TABLE fusion_e08_feature_recovery(image_id INTEGER,source_revision TEXT,edition TEXT,
 authority INTEGER,prior_proof TEXT,source_sha TEXT,features TEXT,
 PRIMARY KEY(image_id,source_revision,edition,authority));
""")
for sql in re.findall(r'db.execSQL\("""(CREATE TABLE IF NOT EXISTS fusion_personal_native_.*?)"""',source,re.S):
    db.execute(sql)
template=re.search(r'db.execSQL\("""(CREATE TRIGGER IF NOT EXISTS personal_native_.*?)"""',source,re.S)[1]
for table in ("fusion_native_recognition_evidence","fusion_e08_feature_recovery"):
    for op in ("INSERT","UPDATE"):
        db.execute(template.replace('${table}',table).replace('${op.lowercase()}',op.lower()).replace('$op',op).replace('$table',table))
query=re.search(r'db.rawQuery\("""(SELECT f.sha256,n.edition.*?WHERE p.id=\?)"""',source,re.S)[1]
db.execute("INSERT INTO images VALUES(1,1)")
db.execute("INSERT INTO fusion_image_fingerprints VALUES(1,'original')")
db.execute("INSERT INTO fusion_native_recognition_evidence VALUES(1,'source','edition',1,'proof','receipt')")
first=db.execute("SELECT id FROM fusion_personal_native_pending").fetchone()[0]
row=db.execute(query,(first,)).fetchone()
assert row[:6]==('original','edition',1,'proof','receipt',None)
# Later exact feature recovery supersedes the pending generation; an old
# acknowledgment cannot delete the replacement.
db.execute("INSERT INTO fusion_e08_feature_recovery VALUES(1,'source','edition',1,'proof','original','features')")
second=db.execute("SELECT id FROM fusion_personal_native_pending").fetchone()[0]
assert second>first
db.execute("DELETE FROM fusion_personal_native_pending WHERE id=?",(first,))
assert db.execute(query,(second,)).fetchone()[5]=='features'
# Foreign recovery proof cannot contribute a vector, and a retired original
# cannot be reopened by a pending row.
db.execute("UPDATE fusion_e08_feature_recovery SET prior_proof='foreign'")
third=db.execute("SELECT id FROM fusion_personal_native_pending").fetchone()[0]
assert db.execute(query,(third,)).fetchone()[5] is None
db.execute("UPDATE images SET active=0")
assert db.execute(query,(third,)).fetchone() is None
print("Native personal projection: exact recovery, superseding generation and retired-source boundaries passed")
