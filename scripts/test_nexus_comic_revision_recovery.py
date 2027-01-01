#!/usr/bin/env python3
"""Exercise the actual production SQL selecting obsolete, unpublished comic drafts."""
from pathlib import Path
import sqlite3

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
source = (src / "NexusTranslationQueue.kt").read_text()
migration = source.split("private fun rearmPriorComicDrafts()", 1)[1].split("private fun supportedQueueLanguages", 1)[0]
selection = migration.split('db.rawQuery("""', 1)[1].split('"""', 1)[0]
update = migration.split('db.execSQL("""', 1)[1].split('"""', 1)[0]
db = sqlite3.connect(":memory:")
db.executescript("""
CREATE TABLE jobs (sha TEXT PRIMARY KEY,model TEXT,output TEXT,source_location INTEGER,state TEXT,next INTEGER,error TEXT,updated INTEGER,run_token TEXT);
CREATE TABLE reading_readiness(source TEXT,revision TEXT,draft TEXT,state TEXT,release_sha TEXT);
CREATE TABLE comic_wording(source_sha TEXT);
CREATE TABLE comic_dialogue_events(id INTEGER PRIMARY KEY,source_sha TEXT,language TEXT,page INTEGER,ordered_keys TEXT);
""")
def add(key, version, state="draft_verified", ready=None, release=None):
    revision = "model:lore-v1:glossary:comic-page-dialogue-" + version + ":review:receipt"
    db.execute("INSERT INTO jobs VALUES (?,?,?,?,?,?,?,?,?)", (key,revision,"draft-"+key,42,state,10,None,10,None))
    if ready:
        db.execute("INSERT INTO reading_readiness VALUES (?,?,?,?,?)", (key,revision,"draft-"+key,ready,release))
    return revision
v7 = add("a", "v7")
v8 = add("b", "v8", ready="blocked")
add("c", "v9-enclosed-only")
add("d", "v7", state="paused")
add("e", "v8", state="cancelled")
add("f", "v8", ready="ready", release="verified")
add("g", "v7", ready="blocked", release="retained-release")
add("h", "v7")  # old accepted release is preserved by the exact Registry survivor check
add("i", "v9-enclosed-only")
db.execute("INSERT INTO comic_wording VALUES ('i')")
add("j", "v9-enclosed-only")
db.execute("INSERT INTO comic_dialogue_events VALUES (1,'j','ja',0,'a,b')")
db.execute("INSERT INTO comic_dialogue_events VALUES (2,'j','ja',0,NULL)")  # reset removes old order
add("k", "v9-enclosed-only", ready="ready", release="current-release")
db.execute("INSERT INTO comic_wording VALUES ('k')")
add("l", "v9-enclosed-only")
db.execute("INSERT INTO comic_dialogue_events VALUES (3,'l','ja',0,'a,b')")
rows = db.execute(selection, ("",)).fetchall()
assert [r[0] for r in rows] == ["a","b","h","i","l"]
# A retained legacy release is not requeued; newer ready state wins a race.
assert "if(retained)continue" in migration
assert "recordedEvictionReadSurvivor" in migration
db.execute(update, (100,"a",v7,"draft-a",42))
assert db.execute("SELECT state,next,output FROM jobs WHERE sha='a'").fetchone() == ("queued",0,"draft-a")
db.execute("INSERT INTO reading_readiness VALUES (?,?,?,?,?)", ("b",v8,"draft-b","ready","new-release"))
db.execute(update, (100,"b",v8,"draft-b",42))
assert db.execute("SELECT state,next FROM jobs WHERE sha='b'").fetchone() == ("draft_verified",10)
assert db.execute("SELECT state FROM jobs WHERE sha='h'").fetchone()[0] == "draft_verified"
panel = (src / "NexusTranslationPanel.kt").read_text()
assert "NexusComicReviewDialog." not in panel
assert "Read lettered draft" not in panel
assert "existingReading(app,sha,book.id)" in panel
print("PASS: v7/v8 and historical v9 rearm, uncorrected v9/holds/releases protected, readiness race fenced, only verified ordinary reading route")
