#!/usr/bin/env python3
"""Exercise the exact ordinary-source SQL against mixed real inventory states."""
from pathlib import Path
import re
import sqlite3

root = Path(__file__).resolve().parents[1] / 'app/src/main/java/com/asterion/nexus'
source = (root / 'NexusCorpusInventory.kt').read_text()
predicate = re.search(r'private const val ORDINARY_INVENTORY="([^"]+)"', source).group(1)
queries = [q.replace('$ORDINARY_INVENTORY', predicate) for q in re.findall(r'" FROM inventory WHERE ([^"]*\$ORDINARY_INVENTORY[^"]*)"', source)]
assert len(queries) == 3, queries
assert source.count('ordinaryInventory(db,i)') == 2
index = re.search(r'"(CREATE INDEX IF NOT EXISTS inventory_entries_local_only[^"]+)"',source).group(1)
ordinary_rows = re.search(r'"(SELECT l.id,l.sha256,l.display_name,o.mime,o.byte_length,o.verified_at,l.source_kind FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id>\?[^"]+ORDER BY l.id LIMIT \?)"',source).group(1)
exact_rows = re.search(r'"(SELECT l.id,l.sha256,l.display_name,o.mime,o.byte_length,o.verified_at,l.source_kind FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id=\? AND l.sha256=\? AND l.source_kind=\?)"',source).group(1)
sanitize = re.search(r'"(SELECT fs_id FROM inventory_entries old WHERE inventory_id=\? AND registered_donor IN [^"]+registry_delta_touched[^"]+)"',source).group(1)
revision = (root / 'NexusRegistryInventoryRevision.java').read_text()
revision_body = re.search(r'return db.rawQuery\(("SELECT c.location_id,[\s\S]+?),\s*new String\[\]',revision).group(1)
revision_rows = ''.join(re.findall(r'"([^"]+)"',revision_body))
with sqlite3.connect(':memory:') as db:
    db.execute('CREATE TABLE inventory(id TEXT,pkg TEXT,signer TEXT,collection_id TEXT,connection_epoch TEXT,purpose TEXT,state TEXT,operation_key TEXT,created INTEGER)')
    db.execute('CREATE TABLE inventory_retained_refresh(inventory_id TEXT)')
    db.execute('CREATE TABLE inventory_entries(inventory_id TEXT,fs_id INTEGER,registered_donor TEXT)')
    db.execute(index)
    def add(id, key, state, created):
        db.execute('INSERT INTO inventory VALUES(?,?,?,?,?,?,?,?,?)',(id,'nexus','signed','registry','epoch','library_read',state,key,created))
    add('visual','neutral-visual:job','READY',9)
    add('sound','neutral-sound:job','READY',10)
    add('geometry','neutral-geometry:job','READY',12)
    add('animation','neutral-animation:job','READY',13)
    add('pending','neutral-visual:pending','PENDING',11)
    add('legacy-mixed','normal-legacy','READY',15)
    db.execute('INSERT INTO inventory_entries VALUES(?,?,?)',('legacy-mixed',3,'nexus-neutral-public-geometry'))
    db.execute('INSERT INTO inventory_entries VALUES(?,?,?)',('legacy-mixed',4,'local'))
    add('ordinary','normal-uuid','READY',1)
    for suffix in queries:
        row=db.execute('SELECT id FROM inventory WHERE '+suffix,('nexus','signed','registry','epoch')).fetchone()
        assert row==('ordinary',), (suffix,row)
        plan=' '.join(str(r) for r in db.execute('EXPLAIN QUERY PLAN SELECT id FROM inventory WHERE '+suffix,('nexus','signed','registry','epoch')))
        assert 'inventory_entries_local_only' in plan, plan
    # Exact retained course lookup does not use this discovery exclusion.
    for key in ('visual','sound','geometry','animation'):
        assert db.execute('SELECT id FROM inventory WHERE pkg=? AND signer=? AND operation_key=?',('nexus','signed','neutral-'+key+':job')).fetchone()==(key,)
    db.execute("DELETE FROM inventory WHERE id='ordinary'")
    for suffix in queries:
        assert db.execute('SELECT id FROM inventory WHERE '+suffix,('nexus','signed','registry','epoch')).fetchone() is None
    db.execute('CREATE TEMP TABLE registry_delta_touched(fs_id INTEGER PRIMARY KEY)')
    assert db.execute(sanitize,('legacy-mixed',)).fetchall()==[(3,)]
    db.execute('INSERT INTO registry_delta_touched VALUES(3)')
    assert db.execute(sanitize,('legacy-mixed',)).fetchall()==[]
    # The source kinds themselves are absent from ordinary registry full and
    # delta capture, not merely their dedicated preparation-journal names.
    db.execute('CREATE TABLE locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT,source_kind TEXT)')
    db.execute('CREATE TABLE originals(sha256 TEXT,mime TEXT,byte_length INTEGER,verified_at INTEGER)')
    db.execute('CREATE TABLE publication_staging(sha256 TEXT)')
    db.execute('CREATE TABLE corpus_registry_changes(location_id INTEGER,revision INTEGER)')
    donors=('local','nexus-neutral-visual-laboratory','nexus-neutral-sound-laboratory','nexus-neutral-public-geometry','nexus-neutral-public-animation','nexus-geometry-laboratory','cloud-verified')
    for id,kind in enumerate(donors,1):
        sha=str(id)*64;db.execute('INSERT INTO locations VALUES(?,?,?,?)',(id,sha,kind,kind))
        db.execute('INSERT INTO originals VALUES(?,?,?,?)',(sha,'model/gltf-binary',72,1))
        db.execute('INSERT INTO corpus_registry_changes VALUES(?,?)',(id,10))
    assert [r[0] for r in db.execute(ordinary_rows,(0,9,100))]==[1,6]
    delta=list(db.execute(revision_rows,(0,20)))
    assert [(r[0],r[1]) for r in delta]==[(1,1),(2,None),(3,None),(4,None),(5,None),(6,6),(7,None)]
    for id in (2,3,4,5):
        kind=donors[id-1]
        exact=db.execute(exact_rows,(str(id),str(id)*64,kind)).fetchone()
        assert exact[0]==id and exact[-1]==kind
        assert db.execute(exact_rows,(str(id),str(id)*64,'local')).fetchone() is None
print('Exact neutral visual/sound/geometry/animation populations isolated from all ordinary retained, full and delta captures; exact scoped originals remain accessible.')
