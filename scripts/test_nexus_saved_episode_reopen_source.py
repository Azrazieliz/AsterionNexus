#!/usr/bin/env python3
"""Exercise the exact Android saved-video lookup against a real SQLite fixture."""
import hashlib
from pathlib import Path
import re
import sqlite3

SOURCE = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
history = (SOURCE / "NexusSavedEpisodes.kt").read_text()
owner = (SOURCE / "NexusSavedEpisodePage.kt").read_text()
upload = (SOURCE / "NexusMediaEditionUpload.kt").read_text()
provider = (SOURCE / "NexusLibraryProvider.java").read_text()
columns = re.search(r'private const val COLUMNS="([^"]+)"', history).group(1)
query = re.search(r'return db.rawQuery\("""([^"]+\$eligibility[^"]+)"""', history).group(1)
eligibility = re.search(r'return """(FROM locations.+?)"""', upload, re.S).group(1)
timeline = re.search(r'val single=if\(assembliesOnly\)"" else "([^"]+)"', upload).group(1)
sql = query.replace("$COLUMNS", columns).replace("$eligibility", eligibility.replace("$single", timeline))

def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()

with sqlite3.connect(":memory:") as db:
    db.executescript("""
        CREATE TABLE originals(sha256 TEXT PRIMARY KEY, mime TEXT, byte_length INTEGER);
        CREATE TABLE locations(id INTEGER PRIMARY KEY, sha256 TEXT, display_name TEXT,
            source_kind TEXT, account_key TEXT, origin_key TEXT);
        CREATE TABLE jobs(job_key TEXT PRIMARY KEY, stage TEXT, received INTEGER, error_code TEXT);
        CREATE TABLE content_relations(output_sha TEXT, source_sha TEXT, operation TEXT, kind TEXT);
    """)
    asset, edit = digest("assembly-result"), digest("timeline-result")
    a, b, t = (digest(label) for label in ("original cut", "same media different cut", "timeline cut"))
    assembly = digest("exact-packet-assembly")
    timeline = digest("timeline-export")
    db.executemany("INSERT INTO originals VALUES(?,?,?)",
                   [(asset, "video/mp4", 42), (edit, "video/mp4", 72)])
    db.executemany("INSERT INTO locations VALUES(?,?,?,?,?,?)", [
        (90, asset, "Series.mp4", "nexus-assembly", "device", a),
        (91, asset, "Series.mp4", "nexus-assembly", "device", b),
        (92, edit, "Series.mp4", "nexus-video-edit", "device", t),
    ])
    db.executemany("INSERT INTO jobs VALUES(?,?,?,?)", [(a, "INDEXED", 42, ""), (b, "INDEXED", 42, ""), (t, "INDEXED", 72, "")])
    db.executemany("INSERT INTO content_relations VALUES(?,?,?,?)", [
        (asset, digest("source-1"), assembly, "assembled_from"),
        (edit, digest("source-2"), timeline, "derived_from"),
    ])

    def reopen(location, origin):
        return db.execute(sql, (assembly, timeline, location, origin)).fetchone()

    assert reopen(90, a)[0] == 90
    assert reopen(91, b)[0] == 91
    assert reopen(92, t)[0] == 92
    assert reopen(90, b) is None
    db.execute("UPDATE jobs SET stage='VERIFIED' WHERE job_key=?", (a,))
    assert reopen(90, a) is None
    assert reopen(91, b)[0] == 91
    db.execute("UPDATE jobs SET stage='INDEXED' WHERE job_key=?", (a,))
    db.execute("UPDATE locations SET origin_key=? WHERE id=90", (b,))
    assert reopen(90, a) is None
    db.execute("DELETE FROM locations WHERE id=90")
    assert reopen(90, a) is None
    assert reopen(91, b)[0] == 91

assert "c.saved().takeIf{it.selection==witness}" in history
assert "rememberSaveable{mutableStateOf<String?>(null)}" in owner
assert "NexusSavedEpisodes.selected(it.readableDatabase,selection)" in owner
assert "NexusFileOpen.open(activity,NexusLibraryProvider.uriForLocalReceipt(activity,item)" in owner
assert provider.index("if(localOnly(getContext(),uri))") < provider.index("return NexusCloudRetention.openExactRemote(getContext(),item);")
print("Saved episode exact reopen SQLite fixture and owner UI wiring passed")
