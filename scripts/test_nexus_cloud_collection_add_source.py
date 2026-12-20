#!/usr/bin/env python3
"""Check the real Add to collection handoff, consent and original boundaries."""
from pathlib import Path
import re
import sqlite3

source = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
details = (source / "NexusFileDetails.kt").read_text()
collections = (source / "NexusCollectionsPane.kt").read_text()
cloud = (source / "NexusCloudActions.kt").read_text()
identity = (source / "NexusCloudIdentity.kt").read_text()
registry = (source / "NexusRegistry.java").read_text()

assert 'NexusCollectionActions.add(activity,uri,type,title?:"File",::visible)' in details
resolve = collections.split("private fun resolve(ctx:android.content.Context,uri:Uri,mime:String,registeredCloud", 1)[1].split("fun add(", 1)[0]
assert "NexusCloudIdentity.selected(ctx,uri)" in resolve
assert "if(images&&!registeredCloud)" in resolve
assert "verifiedRegistration(ctx,remote)" in resolve
assert "throw NeedsCloudVerification(remote)" in resolve

add = collections.split("fun add(activity:Activity,", 1)[1].split("internal fun addRegistered", 1)[0]
assert "check(resolve(ctx,uri,mime,registeredCloud)==expected)" in add
assert "store.withManual(row)" in add
assert "addCollectionMember(row.id,checkNotNull(expected.sha),expected.location)" in add
assert "else if(failure is NeedsCloudVerification)" in add
assert "verifyForCollection(activity,uri,title,mime,failure.original)" in add
assert "if(stillHere())chooseManual(activity,{" in add
assert "Member(sha=item.sha256,location=item.locationId,remote=failure.original)" in add
picker = collections.split("private fun <T:Any> chooseManual(", 1)[1]
assert "if(!stillHere())return@runOnUiThread" in picker
assert "else->save(rows[index-2],selected)" in picker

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

print("Cloud Add to collection verifies only the selected object with consent and retains exact location in SQLite")
