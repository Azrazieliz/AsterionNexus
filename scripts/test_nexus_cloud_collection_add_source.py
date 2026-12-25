#!/usr/bin/env python3
"""Retire manual grouping without weakening original verification or deleting history."""
from pathlib import Path
import re
import sqlite3

source = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
details = (source / "NexusFileDetails.kt").read_text()
cloud = (source / "NexusCloudActions.kt").read_text()
identity = (source / "NexusCloudIdentity.kt").read_text()
registry = (source / "NexusRegistry.java").read_text()

assert "NexusCollectionActions" not in details
assert not (source / "NexusCollectionsPane.kt").exists()

verification = cloud.split("internal fun verifyForCollection", 1)[1].split("internal fun selectedBookRevision", 1)[0]
assert "revisionForUri(uri)?:return@runCatching false" in verification
assert "file.scope==expected.account" in verification and "revision.objectId==expected.fsId" in verification
assert "revision.matchesChecksum(expected.md5)" in verification
assert verification.index('setPositiveButton(if(expected==null)"Verify" else "Verify and continue")') < verification.index("NexusCloudIdentity.verifySelected")
assert "if(!active(a)||stop.get())return@runOnUiThread" in verification
assert "result.onSuccess(complete)" in verification
for unrelated in ("NexusBookIndex", "registerVerifiedRemote", "pin(", "offerUpload", "addCollectionMember"):
    assert unrelated not in verification

assert "pin.bind(file.scope,file.path,file.size,requested,row)" in identity
assert "check(expected==null||expected==remote)" in identity
assert "registerVerifiedRemote(fingerprint,remote.account,remote.fsId,remote.path" in identity
assert "getLong(0)!=location" in registry and "Its existing membership was preserved." in registry

# Execute the actual membership table and selected-location query. A
# byte-identical second location must not displace a prior explicit choice.
schema = re.search(r'db.execSQL\("(CREATE TABLE IF NOT EXISTS collection_members[^"]+)"\)', registry).group(1)
read_location = re.search(r'rawQuery\("(SELECT selected_location FROM collection_members WHERE collection_id=\? AND sha256=\?)"', registry).group(1)
assert 'insertWithOnConflict("collection_members",null,row,SQLiteDatabase.CONFLICT_IGNORE)' in registry
with sqlite3.connect(":memory:") as db:
    db.execute("PRAGMA foreign_keys=ON")
    db.execute("CREATE TABLE originals (sha256 TEXT PRIMARY KEY)")
    db.execute(schema)
    sha = "a" * 64
    db.execute("INSERT INTO originals VALUES(?)", (sha,))
    for location in (41, 97):
        db.execute("INSERT OR IGNORE INTO collection_members(collection_id,sha256,added_at,selected_location) VALUES(?,?,?,?)",
                   ("chosen-collection",sha,1,location))
        actual = db.execute(read_location, ("chosen-collection",sha)).fetchone()
        assert actual == (41,)
        assert (actual[0] == location) == (location == 41)

print("Retired manual grouping UI preserves exact cloud identity and historical membership storage")
