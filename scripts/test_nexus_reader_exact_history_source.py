#!/usr/bin/env python3
"""Exercise the production selection-scoped Reader SQL against an isolated schema."""
from pathlib import Path
import re
import sqlite3

SOURCE = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
registry = (SOURCE / "NexusRegistry.java").read_text()
reader = (SOURCE / "NexusReaderActivity.java").read_text()

def sql(method, clause):
    fragment = registry.split(method, 1)[1].split(clause, 1)[1].split("new String[]", 1)[0]
    return clause + "".join(re.findall(r'"([^"]*)"', '"' + fragment))

position = sql("int readingPositionForSelection", "SELECT position")
bookmark = sql("Bookmark boundRounderBookmark", "SELECT b.chapter")

with sqlite3.connect(":memory:") as db:
    db.executescript("""
        CREATE TABLE reading_progress(sha256 TEXT,selected_location INTEGER,position INTEGER);
        CREATE TABLE reader_bookmarks(sha256 TEXT,chapter INTEGER,fraction REAL,legacy_export TEXT,legacy_key TEXT);
        CREATE TABLE rounder_bookmark_sources(sha256 TEXT,selection TEXT);
        INSERT INTO reading_progress VALUES('shared-bytes',31,8),('legacy-edition',NULL,4);
        INSERT INTO reader_bookmarks VALUES('shared-bytes',21,0.25,'rounder-receipt','original-position');
        INSERT INTO rounder_bookmark_sources VALUES('shared-bytes','copy-A');
    """)
    assert db.execute(position, ('shared-bytes', '31')).fetchone() == (8,)
    assert db.execute(position, ('shared-bytes', '42')).fetchone() is None
    assert db.execute(position, ('legacy-edition', '31')).fetchone() is None
    assert db.execute(bookmark, ('shared-bytes', 'copy-A')).fetchone() == (21, .25)
    assert db.execute(bookmark, ('shared-bytes', 'copy-B')).fetchone() is None
    db.execute("UPDATE rounder_bookmark_sources SET selection='copy-B'")
    assert db.execute(bookmark, ('shared-bytes', 'copy-A')).fetchone() is None
    assert db.execute(bookmark, ('shared-bytes', 'copy-B')).fetchone() == (21, .25)
    db.execute("UPDATE reader_bookmarks SET legacy_key=NULL")
    assert db.execute(bookmark, ('shared-bytes', 'copy-B')).fetchone() is None

assert 'registeredSelection==null?revision:registeredSelection' in reader
assert 'registeredSelection==null?canonicalSha:null' in reader
assert 'saveBookmark(readerBookmarkSha(),sourceKey,mark)' in reader
assert 'readingPositionForSelection(canonicalSha' in reader
assert 'View older position' in reader
print('Exact Reader progress and bookmark scope verified against isolated SQLite')
