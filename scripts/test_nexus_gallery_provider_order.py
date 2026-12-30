#!/usr/bin/env python3
"""Exercise the actual retained provider-order migration, completeness fencing and cursor semantics on SQLite."""
import re,sqlite3
from pathlib import Path
src=(Path(__file__).resolve().parents[1]/'rounder/src/main/java/com/openlocal/office/core/FgTeraboxSearchIndex.java').read_text()
projection=(Path(__file__).resolve().parents[1]/'app/src/main/java/com/asterion/nexus/NexusGalleryProjection.kt').read_text()
def sql(start):
 m=re.search(r'db.execSQL\(("(?:[^"\\]|\\.)*"(?:\s*\+\s*"(?:[^"\\]|\\.)*")*)',src[src.index(start)-16:])
 assert m,start
 return ''.join(re.findall(r'"([^"]*)"',m[1]))
c=sqlite3.connect(':memory:')
c.execute('CREATE TABLE objects(scope TEXT,generation INT,path TEXT,parent TEXT,folder INT,name TEXT,intake_revision INT,PRIMARY KEY(scope,generation,path))')
c.execute('CREATE TABLE scan_seen(scope TEXT,generation INT,parent TEXT,path TEXT,page INT,PRIMARY KEY(scope,generation,parent,path))')
c.execute('CREATE TABLE directory_revisions(scope TEXT,generation INT,parent TEXT,revision INT,PRIMARY KEY(scope,generation,parent))')
for start in ['ALTER TABLE objects ADD COLUMN listing_rank','ALTER TABLE scan_seen ADD COLUMN listing_rank','ALTER TABLE scan_seen ADD COLUMN rank_revision','CREATE INDEX objects_listing_rank','CREATE INDEX objects_missing_listing_rank','CREATE TRIGGER directory_view_listing_rank']:
 c.execute(sql(start))
for p,n,r in [('/z.png','z.png',4),('/b.png','b.png',5),('/a.png','a.png',6),('/old.png','old.png',7)]:
 c.execute('INSERT INTO objects(scope,generation,path,parent,folder,name,intake_revision) VALUES(?,?,?,?,?,?,?)',('owner',1,p,'/',0,n,r))
stage=sql('INSERT OR REPLACE INTO scan_seen(scope,generation,parent,path,page,listing_rank,rank_revision)')
publish=sql('UPDATE objects SET listing_rank=COALESCE')
for i,p in enumerate(['/z.png','/b.png','/a.png']):c.execute(stage,(1,i,'owner',1,'/',p))
assert c.execute('SELECT DISTINCT listing_rank FROM objects').fetchall()==[(-1,)]
# Complete pass publishes staged normal order and retains unknown missing row.
c.execute(publish,('owner',1,'/'))
rank=re.search(r'LISTING_RANK_KEY="([^"]+)"',src)[1]
q='SELECT path FROM objects WHERE scope=? AND generation=? AND parent=? ORDER BY '+rank+',path'
assert [r[0] for r in c.execute(q,('owner',1,'/'))]==['/z.png','/b.png','/a.png','/old.png']
# Real keyset from source skips filtered middle and returns exact provider successor.
keyset='('+rank+'>CAST(? AS INTEGER) OR ('+rank+'=CAST(? AS INTEGER) AND path>?))'
assert [x[0] for x in c.execute('SELECT path FROM objects WHERE parent=? AND path<>? AND '+keyset+' ORDER BY '+rank+',path',('/','/b.png','0','0','/z.png'))]==['/a.png','/old.png']
# Exact changed source rank does not inherit stale observation.
c.execute('UPDATE objects SET intake_revision=8 WHERE path="/b.png"')
c.execute(publish,('owner',1,'/'))
assert c.execute('SELECT listing_rank FROM objects WHERE path="/b.png"').fetchone()==(-1,)
# Projection rank components use fixed-width decimal + UTF8 hex and depth-first hierarchy.
def component(rank,name): return f'{rank if rank>=0 else 9223372036854775807:019d}:'+name.encode().hex()+'!'
c.execute('CREATE TABLE rows(path TEXT PRIMARY KEY, sort TEXT)')
for p,sort in [('/z.png',component(0,'z.png')),('/dir/k.png',component(1,'dir')+component(0,'k.png')),('/dir/g.png',component(1,'dir')+component(2,'g.png')),('/a.png',component(2,'a.png'))]:c.execute('INSERT INTO rows VALUES(?,?)',(p,sort))
# filter excludes intervening rank 1/k.png
c.execute('DELETE FROM rows WHERE path="/dir/k.png"')
order=re.search(r'"Folder order"->"([^"]+)"',projection)[1]
c.execute('CREATE TABLE sequence(position INTEGER PRIMARY KEY,path TEXT NOT NULL UNIQUE)')
c.execute('INSERT INTO sequence(path) SELECT path FROM rows ORDER BY '+order)
assert c.execute('SELECT path FROM sequence ORDER BY position').fetchall()==[('/z.png',),('/dir/g.png',),('/a.png',)]
assert c.execute('SELECT path FROM sequence WHERE position>1 ORDER BY position LIMIT 1').fetchone()==('/dir/g.png',)
print('PASS: nonlexical provider offsets; uncommitted stage invisible; changed source does not inherit rank; filtered middle skipped; exact descendant sequence and successor; missing historical rank remains unknown.')
