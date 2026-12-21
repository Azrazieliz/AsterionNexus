#!/usr/bin/env python3
"""Verify the exact legacy save-only selection against real SQLite."""
from pathlib import Path
import re
import sqlite3

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/videoflow"
publication = (src / "VideoPublication.kt").read_text()
transfer = (src / "TransferService.kt").read_text()
ui = (root / "app/src/main/java/com/azrael/pixivdumpsync/UnifiedDownloadsUi.kt").read_text()
dialog = (root / "app/src/main/java/com/asterion/nexus/NexusBrowseSession.kt").read_text()

before, legacy = publication.split("private const val UNBOUND=", 1)[1].split("private const val LEGACY_UNBOUND=UNBOUND+", 1)
where = "".join(re.findall(r'"([^"]+)"', before)) + legacy.split('"', 2)[1]
db = sqlite3.connect(":memory:")
db.execute("""CREATE TABLE videos(id,url,lease,state,error,request_origin,saved_uri,
           publication_scope,publication_browser,publication_destination,publication_folder_id,
           publication_location,publication_request,publication_exact)""")
row = [21,"https://fixture.invalid/selection",7,"error","old hold","user","content://fixture.library/original/exact",
       None,None,None,0,0,None,0]
keys = (row[0], row[1], row[2], row[4], row[6])

def listed(record):
    db.execute("DELETE FROM videos")
    db.execute("INSERT INTO videos VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)", record)
    return bool(db.execute("SELECT 1 FROM videos WHERE " + where, keys).fetchone())

assert listed(row)
for i, alternative in [(0,22),(1,"other selected post"),(2,8),(3,"running"),(4,"different error"),
                        (5,"website"),(6,None),(6,"wrong retained original"),(7,"already bound"),
                        (8,"another browser"),(9,"a legacy folder"),(10,12),(11,19),(12,"existing request"),(13,1)]:
    edited = list(row)
    edited[i] = alternative
    assert not listed(edited), (i, alternative)
assert listed(row)
db.commit()
db.execute("BEGIN")
assert db.execute("UPDATE videos SET publication_request=?,publication_exact=1 WHERE "+where, ("new exact request",)+keys).rowcount == 1
assert db.execute("UPDATE videos SET publication_request=?,publication_exact=1 WHERE "+where, ("replacement",)+keys).rowcount == 0
db.rollback()
assert db.execute("SELECT 1 FROM videos WHERE "+where, keys).fetchone()

assert "legacyLocal(app,NexusRegistry(app),item)!=null" in publication
assert "NduCloudQueue(app).use{!it.hasAnyPublication(saved)}" in publication
assert "values,LEGACY_UNBOUND" in publication
assert "VideoPublication.bindRetainedDestination(context,db,item)&&db.retry(id)" in transfer
assert "VideoDb(context).use{db->db.changeDisplayed(item)" in transfer
retained = publication.split("fun retained(", 1)[1].split("fun commit(", 1)[0].split("// A pre-migration .library URI", 1)[1]
assert retained.count("return null") == 2  # no retained URI, or not our canonical Library path
assert retained.count("throw NeedsDestination(VideoDownloadRemedy.RETAINED_UNAVAILABLE") == 3
assert "registry.verifyOriginal(old)" in retained and "old.length,old.sha256" in retained
assert '"Retry saving original"' in ui and 'mayChooseDestination(app,it,shown)' in dialog
print("Legacy saving rejects stale/foreign/bound rows, uses exact retained proof, and cannot fall back to another publisher fetch.")
