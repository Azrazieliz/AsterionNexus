#!/usr/bin/env python3
"""Exercise the actual retained-receipt migration SQL; no Library or media I/O."""
import pathlib
import re
import sqlite3

source = (pathlib.Path(__file__).resolve().parents[1] /
          "app/src/main/java/com/asterion/nexus/NexusLiterarySemantics.kt").read_text()
def sql(prefix):
    pattern = r'"(' + re.escape(prefix) + r'[^"\n]*)"'
    matches = re.findall(pattern, source)
    assert len(set(matches)) == 1, (prefix, matches)
    return matches[0]

with sqlite3.connect(":memory:") as db:
    db.execute("CREATE TABLE publications(sha TEXT PRIMARY KEY,stamp INTEGER NOT NULL,body TEXT NOT NULL)")
    db.executemany("INSERT INTO publications VALUES(?,?,?)",
                   [("a"*64, 10, "verified old A"), ("b"*64, 20, "verified old B"), ("c"*64, 30, "verified old C")])
    for prefix in ("CREATE TABLE IF NOT EXISTS representation_frontier",
                   "INSERT OR IGNORE INTO representation_frontier",
                   "CREATE TABLE IF NOT EXISTS representation_retry",
                   "CREATE INDEX IF NOT EXISTS representation_retry_due"):
        db.execute(sql(prefix))
    get_cursor = sql("SELECT after_sha,complete FROM representation_frontier")
    get_next = sql("SELECT sha FROM publications WHERE sha>?")
    set_cursor = sql("UPDATE representation_frontier SET after_sha=?")
    set_retry = sql("INSERT OR REPLACE INTO representation_retry VALUES(?,?)")
    get_retry = sql("SELECT sha FROM representation_retry WHERE due<=?")
    a, b, c = ("a"*64, "b"*64, "c"*64)
    assert db.execute(get_cursor).fetchone() == ("", 0)
    assert db.execute(get_next, ("",)).fetchone() == (a,)
    # A temporarily unavailable profile shouldn't prevent B from progressing.
    db.execute(set_retry, (a, 60000))
    db.execute(set_cursor, (a, ""))
    assert db.execute(get_next, (a,)).fetchone() == (b,)
    assert db.execute(get_retry, (59999,)).fetchone() is None
    db.execute(set_cursor, (b, a))
    assert db.execute(get_next, (b,)).fetchone() == (c,)
    # A new owner-triggered request should not erase a scheduled existing retry.
    db.execute(sql("INSERT OR IGNORE INTO representation_retry VALUES(?,0)"), (a,))
    assert db.execute(get_retry, (60000,)).fetchone() == (a,)
    db.execute("DELETE FROM representation_retry WHERE sha=?", (a,))
    db.execute(set_cursor, (c, b))
    assert db.execute(get_next, (c,)).fetchone() is None
    db.execute(sql("UPDATE representation_frontier SET complete=1"), (c,))
    assert db.execute(get_cursor).fetchone() == (c, 1)
    # Durable frontier and original retained evidence are not changed by
    # reopening the upgrade table; no 'reset all' or media scan.
    db.execute(sql("INSERT OR IGNORE INTO representation_frontier"))
    assert db.execute(get_cursor).fetchone() == (c, 1)
    assert db.execute("SELECT COUNT(*) FROM publications").fetchone() == (3,)
print("literary representation production SQL: PASS")
