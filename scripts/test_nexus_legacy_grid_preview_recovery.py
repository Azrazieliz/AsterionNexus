#!/usr/bin/env python3
"""Exercise the exact SQL and route selection of the BIFF stored-cell reader migration."""
from pathlib import Path
import re
import sqlite3

root=Path(__file__).resolve().parents[1]
app=root/'app/src/main/java/com/asterion/nexus'
rounder=root/'rounder/src/main/java/com/openlocal/office/core'
registry=(app/'NexusRegistry.java').read_text()
inventory=(app/'NexusCorpusInventory.kt').read_text()
worker=(app/'NexusDevicePreviewJob.kt').read_text()
prepared=(app/'NexusPreviewPreparationJob.kt').read_text()
cloud=(rounder/'FgTeraboxSearchIndex.java').read_text()
assert 'NexusSpreadsheetStream.xls(this,this::selectedDocumentStream' in (app/'NexusReaderActivity.java').read_text()
assert 'kind=="xls"->NexusSpreadsheetStream.xls(c' in (app/'NexusTextPagePreview.kt').read_text()
assert 'NexusSpreadsheetStream.xlsFile(app,original.getFile())' in (app/'NexusDocumentTextIndex.java').read_text()
assert 'LEGACY_GRID_PREVIEW_ADDED,true' in registry
assert 'inspectHistorical(item,"registry_grid_preview_gap")' in prepared
assert 'table="preview_grid_gap"' in prepared and 'previewLegacyGridGapPage' in prepared
assert 'legacyGridTextCandidatesAfter' in (app/'NexusBookIndex.java').read_text()
assert 'grid_xls"' in (app/'NexusSpreadsheetTextIndex.java').read_text()
assert '|xls|xlsx|' in (rounder/'FgTextPagePreview.java').read_text()

q=sqlite3.connect(':memory:')
q.executescript('''
CREATE TABLE originals (sha256 TEXT, mime TEXT);
CREATE TABLE locations (id INTEGER, sha256 TEXT, display_name TEXT);
CREATE TABLE inventory_entries (inventory_id TEXT, ordinal INTEGER, mime TEXT, display_name TEXT);
CREATE TABLE objects(scope TEXT,generation INTEGER,folder INTEGER,path TEXT,name TEXT,kind TEXT,size INTEGER,modified INTEGER,fs_id TEXT,parent TEXT,listing_page INTEGER,intake_revision INTEGER,checksum TEXT);
''')
for ordinal,mime,name in [(1,'application/octet-stream','sparse.XLS'),(2,'application/vnd.ms-excel','legacy.dat'),(3,'application/vnd.ms-excel','modern.xlsx'),(4,'application/vnd.ms-excel','plain.csv'),(5,'application/pdf','report.pdf'),(6,'application/vnd.ms-excel','new.xls')]:
    q.execute('INSERT INTO originals VALUES (?,?)',(str(ordinal),mime))
    q.execute('INSERT INTO locations VALUES (?,?,?)',(ordinal,str(ordinal),name))
    q.execute('INSERT INTO inventory_entries VALUES (?,?,?,?)',('i',ordinal,mime,name))
    q.execute('INSERT INTO objects VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)',('owner',7,0,'/books/'+name,name,'unknown',10,1,str(ordinal),'/books',1,ordinal,'a'*32))
predicate=re.search(r'LEGACY_GRID_PREVIEW_ADDED="([^"]+)"',registry).group(1)
assert [r[0] for r in q.execute(f'SELECT l.id FROM locations l JOIN originals o USING(sha256) WHERE l.id<=5 AND {predicate} ORDER BY id')]==[1,2]
filter_sql=inventory.split('val format=if(grid)"',1)[1].split('"',1)[0]
assert [r[0] for r in q.execute(f'SELECT ordinal FROM inventory_entries WHERE inventory_id=? AND ordinal>=? AND ordinal<? AND {filter_sql} ORDER BY ordinal',('i',0,6))]==[1,2]
preview_sql=re.search(r'PREVIEW_ROWS="([^"]+)"',cloud).group(1)
cloud_filter=re.search(r'legacyGridOnly\?"([^"]+)"',cloud).group(1)
assert [r[0] for r in q.execute(preview_sql+cloud_filter+' AND (intake_revision<? OR (intake_revision=? AND path<=?)) ORDER BY intake_revision,path',('owner',7,5,5,'/books/report.pdf'))]==['/books/sparse.XLS']
# No post-migration source beyond the retained historical cursor is visited.
assert '/books/new.xls' not in [r[0] for r in q.execute(preview_sql+cloud_filter+' AND intake_revision<=5',('owner',7))]

migrate=worker.split('private fun gridGap(',1)[1].split('private fun results(',1)[0]
device=sqlite3.connect(':memory:')
device.executescript('CREATE TABLE work(collection TEXT PRIMARY KEY,inventory TEXT,next_ordinal INTEGER,enabled INTEGER,state TEXT,next_at INTEGER);')
device.executemany('INSERT INTO work VALUES (?,?,?,?,?,?)',[('a','i',100,1,'prepared',999),('b','i',80,0,'paused',99),('c','i',10,1,'revoked',999)])
for statement in re.findall(r'db.execSQL\("(.*?)"\)',migrate):device.execute(statement)
assert device.execute('SELECT collection,cursor,ceiling FROM legacy_grid_gap ORDER BY collection').fetchall()==[('a',0,100),('b',0,80),('c',0,10)]
assert device.execute('SELECT collection,next_ordinal,state FROM work ORDER BY collection').fetchall()==[('a',100,'queued'),('b',80,'paused'),('c',10,'revoked')]
reader=(app/'NexusSpreadsheetStream.java').read_text()
grid_query=reader.split('Bitmap firstPreview()',1)[1].split('db.rawQuery("',1)[1].split('\",null)',1)[0].replace('"+\n            "','')
# Actual first occupied cell can be far from A1 and even in a later sheet.
spread=sqlite3.connect(':memory:')
spread.executescript('''CREATE TABLE sheet(s INTEGER,name TEXT); CREATE TABLE cell(s INTEGER,r INTEGER,c INTEGER,txt TEXT,f TEXT); CREATE TABLE bounds(s INTEGER,lastrow INTEGER,lastcol INTEGER);''')
spread.executemany('INSERT INTO sheet VALUES (?,?)',[(1,'Empty'),(2,'Measurements')])
spread.execute("INSERT INTO bounds VALUES (2,60000,256)")
spread.execute("INSERT INTO cell VALUES (2,1,1,'  ','')")
spread.execute("INSERT INTO cell VALUES (2,60000,256,'Actual body','')")
assert spread.execute(grid_query).fetchone()==(2,'Measurements',60000,256,60000,256)
spread.execute('DELETE FROM cell WHERE r=60000')
assert spread.execute(grid_query).fetchone() is None
print('PASS: BIFF grid reader/preview/index routes; sparse actual preview; bounded device/cloud/registry repair; no ordinary cursor reset')
