#!/usr/bin/env python3
"""Check production format-selection SQL and durable targeted migration for archive-backed animation previews."""
from pathlib import Path
import re
import sqlite3

root = Path(__file__).resolve().parents[1]
src = root / 'app/src/main/java/com/asterion/nexus'
registry = (src / 'NexusRegistry.java').read_text()
inventory = (src / 'NexusCorpusInventory.kt').read_text()
worker = (src / 'NexusDevicePreviewJob.kt').read_text()
source = (src / 'NexusPreviewPreparationJob.kt').read_text()
frames = (src / 'NexusUgoiraDrawable.kt').read_text()
assert 'NexusOriginalImage.decode(context,uri,IntSize(1920,1920),ugoiraExpected=true)' in frames
assert 'NexusUgoiraDrawable.preview(c,uri)' in (src / 'NexusDevicePreviews.kt').read_text()
assert 'NexusUgoiraDrawable.preview(context,uri)' in (src / 'NexusPremiumHomeActivity.kt').read_text()
assert 'NexusUgoiraDrawable.preview(c,uri())' in (src / 'NexusCloudPreviewSource.kt').read_text()
assert 'NexusMediaPreviews.selectedPrepared(app,item)' in (src / 'NexusImageViewerActivity.kt').read_text()
assert 'inspectHistorical(item,"registry_animation_preview_gap")' in source

predicate = re.search(r'ANIMATION_PREVIEW_ADDED="([^"]+)"', registry).group(1)
entries = sqlite3.connect(":memory:")
entries.executescript('''
CREATE TABLE originals (sha256 TEXT, mime TEXT);
CREATE TABLE locations (id INTEGER, sha256 TEXT, display_name TEXT);
CREATE TABLE inventory_entries (inventory_id TEXT, ordinal INTEGER, mime TEXT, display_name TEXT);
''')
for ordinal, mime, title in [(1,'application/zip','retained.UGOIRA.ZIP'),(2,'image/x-ugoira','timed.bin'),(3,'application/zip','timed.ugoira'),(4,'image/jpeg','still.jpg'),(5,'application/zip','timing.zip')]:
    entries.execute('INSERT INTO originals VALUES (?,?)',(str(ordinal),mime))
    entries.execute('INSERT INTO locations VALUES (?,?,?)',(ordinal,str(ordinal),title))
    entries.execute('INSERT INTO inventory_entries VALUES (?,?,?,?)',('i',ordinal,mime,title))
assert [r[0] for r in entries.execute(f'SELECT l.id FROM locations l JOIN originals o USING(sha256) WHERE {predicate} ORDER BY id')] == [1,2,3]
# The production WHERE is compiled from two adjacent Kotlin string segments.
query = inventory.split('private fun previewFormatRows(',1)[1].split('scope(c,p,get(db,id));result',1)[0]
filtered = query.split('else "(mime=',1)[1].split('"',1)[0]+' ORDER BY ordinal LIMIT ?'
assert [r[0] for r in entries.execute('SELECT ordinal FROM inventory_entries WHERE inventory_id=? AND ordinal>=? AND ordinal<? AND (mime='+filtered,('i',0,4,10))] == [1,2,3]
assert [r[0] for r in entries.execute('SELECT ordinal FROM inventory_entries WHERE inventory_id=? AND ordinal>=? AND ordinal<? AND (mime='+filtered,('i',2,3,10))] == [2]

migrate = worker.split('private fun animationGap(',1)[1].split('private fun gridGap(',1)[0]
sql = re.findall(r'db.execSQL\("(.*?)"\)',migrate)
db=sqlite3.connect(':memory:')
db.executescript('CREATE TABLE work(collection TEXT PRIMARY KEY,inventory TEXT,next_ordinal INTEGER,enabled INTEGER,state TEXT,next_at INTEGER);')
db.executemany('INSERT INTO work VALUES (?,?,?,?,?,?)',[('a','i',100,1,'prepared',999),('b','i',80,0,'paused',99),('c','i',10,1,'revoked',999),('d','',30,1,'queued',0)])
for statement in sql: db.execute(statement)
assert db.execute('SELECT collection,cursor,ceiling FROM animation_gap ORDER BY collection').fetchall()==[('a',0,100),('b',0,80),('c',0,10)]
assert db.execute('SELECT collection,next_ordinal,state FROM work ORDER BY collection').fetchall()==[('a',100,'queued'),('b',80,'paused'),('c',10,'revoked'),('d',30,'queued')]
print('PASS: actual Ugoira producer on cloud/registry/device, filtered historical metadata cursor, preserved paused/revoked/ordinary frontiers')
