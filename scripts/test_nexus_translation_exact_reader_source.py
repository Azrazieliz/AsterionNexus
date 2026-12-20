#!/usr/bin/env python3
"""The actual Translation panel keeps navigation bound to its checked original."""
from pathlib import Path
import sqlite3

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
panel = (src / "NexusTranslationPanel.kt").read_text()
read = panel.split("private fun readSelected(", 1)[1].split("private fun render(", 1)[0]
assert 'NexusTranslationCopies.selected(app,uri)' in read
assert read.index('check(book==value.book)') < read.index('NexusLibraryProvider.uriForItem(app,selected)')
assert 'if(uri.getQueryParameter("location")==null)' in read
assert 'NexusLibraryProvider.uriForItem(app,selected) else uri' in read
assert 'openNative(activity,exact,book.mime,book.title,-1L)' in read
assert 'openNative(activity,uri,book.mime,book.title,-1L)' not in panel
assert 'Lifecycle.State.RESUMED' in read
assert 'queue.' not in read and 'observe(' not in read

render = panel.split("private fun render(", 1)[1]
pin = render.split('if(NexusLibraryProvider.retainedPin(app,uri))', 1)[1].split('return', 1)[0]
assert 'readSelected(value,"Read offline")' in pin and 'Use the registered original' in pin
other = render.split('job.location!=value.book.id', 1)[1].split('return', 1)[0]
assert 'readSelected(value,"Read this copy")' in other and 'Open the translation’s original' in other
assert 'readSelected(value,if(value.derivative)"Read this edition" else "Read original")' in render

# Use the live sole-copy SQL. A legacy digest does not disambiguate a sibling.
copies = (src / "NexusTranslationCopies.kt").read_text()
lookup = copies.split('db.rawQuery("', 1)[1].split('",', 1)[0]
db = sqlite3.connect(":memory:")
db.execute("CREATE TABLE locations(id INTEGER PRIMARY KEY, sha256 TEXT)")
db.execute("INSERT INTO locations VALUES (31, 'exact')")
assert db.execute(lookup, ("exact",)).fetchall() == [(31,)]
db.execute("INSERT INTO locations VALUES (42, 'exact')")
assert len(db.execute(lookup, ("exact",)).fetchall()) == 2
assert 'if(id>0 && !it.moveToNext())id else 0L' in copies
print("Translation panel exact reader and accessible selected copy: passed")
