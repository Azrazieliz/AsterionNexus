#!/usr/bin/env python3
"""Exercise production SQL that distinguishes recoverable historic decisions from explicit unresolved authority."""
from pathlib import Path
import re
import sqlite3

root = Path(__file__).resolve().parents[1]
source = (root / "app/src/main/java/com/asterion/nexus/NexusMixedComicAuthority.kt").read_text()
order = source.split('private const val CURRENT_ORDER="""', 1)[1].split('"""', 1)[0]
checks = re.findall(r'!exists\("""(.*?)"""\)', source, re.S)
assert len(checks) == 3
q = sqlite3.connect(":memory:")
q.executescript("""
CREATE TABLE comic_review_events(id INTEGER PRIMARY KEY, source_sha TEXT, draft_sha TEXT, page INTEGER,region_key TEXT,decision TEXT);
CREATE TABLE comic_wording(source_sha TEXT,page INTEGER,region_key TEXT,event_id INTEGER);
CREATE TABLE comic_dialogue_events(id INTEGER PRIMARY KEY,source_sha TEXT,language TEXT,page INTEGER,ordered_keys TEXT);
CREATE TABLE comic_acceptance(id INTEGER PRIMARY KEY,source_sha TEXT,draft_sha TEXT,page INTEGER,kind TEXT);
""")
def eligible(src):
    return all(q.execute(sql, (src,)).fetchone() is None for sql in checks)
def orders(src):
    return q.execute(f"SELECT count(*) FROM comic_dialogue_events e WHERE e.source_sha=? AND {order}", (src,)).fetchone()[0]
assert eligible('a')
q.execute("INSERT INTO comic_review_events VALUES (1,'a','d',1,'r','correct')")
assert not eligible('a') # no exact retained wording yet
q.execute("INSERT INTO comic_wording VALUES ('a',1,'r',1)")
assert eligible('a') # now eligible for source geometry and output verification, not accepted yet
q.execute("INSERT INTO comic_review_events VALUES (2,'a','d',1,'r','abstain')")
assert not eligible('a')
q.execute("INSERT INTO comic_review_events VALUES (3,'a','d',1,'r','reviewed')")
assert eligible('a')
q.execute("INSERT INTO comic_acceptance VALUES (4,'a','d',-1,'reopened')")
assert not eligible('a')
q.execute("INSERT INTO comic_acceptance VALUES (5,'a','d',-1,'accepted')")
assert eligible('a')
q.execute("INSERT INTO comic_dialogue_events VALUES (1,'a','ja',1,'x,y')")
q.execute("INSERT INTO comic_dialogue_events VALUES (2,'a','ko',1,'z,w')")
assert orders('a') == 2
q.execute("INSERT INTO comic_dialogue_events VALUES (3,'a','ja',1,NULL)")
assert orders('a') == 1
assert eligible('b') and orders('b') == 0
print('PASS: exact correction retained, unresolved/withdrawn authority held, latest per-language order/reset fenced')
