#!/usr/bin/env python3
"""Exercise the Java production PDF migration statements against real SQLite.
No device, APK, account, model, or user originals are read by this check."""
from pathlib import Path
import re
import sqlite3

policy = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus/NexusPdfIndexPolicy.java"
source = policy.read_text(encoding="utf-8")

def statement(name):
    found = re.search(r'\b' + name + r'\s*=\s*"""(.*?)""";', source, re.S)
    assert found, name
    return found[1]

def main():
    upgrade, retry = statement("UPGRADE"), statement("RETRY_UNRECONCILED")
    db = sqlite3.connect(":memory:")
    db.executescript("""
    CREATE TABLE books(sha TEXT PRIMARY KEY, source_location INTEGER, mime TEXT,state TEXT,next_chapter INTEGER,error TEXT,updated INTEGER);
    CREATE TABLE chapters(sha TEXT,chapter INTEGER,source_method TEXT,coverage TEXT,model_id TEXT,model_version TEXT,PRIMARY KEY(sha,chapter));
    CREATE TABLE book_text(sha TEXT,chapter INTEGER,body TEXT,PRIMARY KEY(sha,chapter));
    """)
    def add(sha, location, mime, state, rows):
        db.execute("INSERT INTO books VALUES(?,?,?,?,?,?,?)", (sha, location, mime, state, len(rows), None, 100))
        for i, (method, coverage, model, version, body) in enumerate(rows):
            db.execute("INSERT INTO chapters VALUES(?,?,?,?,?,?)", (sha, i, method, coverage, model, version))
            db.execute("INSERT INTO book_text VALUES(?,?,?)", (sha, i, body))
    add("old",12,"application/pdf","complete",[("native_text","native_text","","","native header")])
    add("other",13,"application/pdf","complete",[("native_text","native_text","","","another copy")])
    add("new",14,"application/pdf","complete",[("pdf_native_rendered_v1","native_text","m","1","verified")])
    add("missing",15,"application/pdf","partial",[("pdf_native_rendered_v1","native_text","m","1","a"),("pdf_native_rendered_v1","native_text_unreconciled_visual","","","b"),("pdf_native_rendered_v1","native_text","m","1","c")])
    add("mixed",16,"application/pdf","partial",[("pdf_native_rendered_v1","ocr_reconciled","m","1","mixed source")])
    add("disagree",17,"application/pdf","partial",[("pdf_native_rendered_v1","native_text_unreconciled_visual","m","1","native despite disagreement")])
    add("comic",18,"application/zip","partial",[("native_ocr","ocr_partial_regions","m","1","other")])
    before = db.execute("SELECT * FROM book_text ORDER BY sha,chapter").fetchall()
    assert db.execute(upgrade,(110,"old",99)).rowcount == 0
    assert db.execute(upgrade,(111,"old",12)).rowcount == 1
    assert db.execute(upgrade,(112,"new",14)).rowcount == 0
    assert db.execute(upgrade,(113,"old",12)).rowcount == 0
    assert db.execute(upgrade,(113,"comic",18)).rowcount == 0
    assert db.execute(retry,(114,)).rowcount == 1
    assert db.execute(retry,(115,)).rowcount == 0
    expected = {"old":("queued",0),"other":("complete",1),"new":("complete",1),"missing":("queued",1),"mixed":("partial",1),"disagree":("partial",1),"comic":("partial",1)}
    assert dict((x[0],x[1:]) for x in db.execute("SELECT sha,state,next_chapter FROM books")) == expected
    assert db.execute("SELECT * FROM book_text ORDER BY sha,chapter").fetchall() == before
    print("Passed exact PDF source-index migration/recovery: seven originals, location fence, no text loss or repeated observed-OCR retry.")

if __name__ == "__main__":
    main()
