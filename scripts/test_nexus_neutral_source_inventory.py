#!/usr/bin/env python3
"""Exercise the exact ordinary-source SQL against mixed real inventory states."""
from pathlib import Path
import re
import sqlite3

source = (Path(__file__).resolve().parents[1] / 'app/src/main/java/com/asterion/nexus/NexusCorpusInventory.kt').read_text()
predicate = re.search(r'private const val ORDINARY_INVENTORY="([^"]+)"', source).group(1)
queries = [q.replace('$ORDINARY_INVENTORY', predicate) for q in re.findall(r'" FROM inventory WHERE ([^"]*\$ORDINARY_INVENTORY[^"]*)"', source)]
assert len(queries) == 3, queries
assert 'ordinaryInventory(i.operationKey)' in source
with sqlite3.connect(':memory:') as db:
    db.execute('CREATE TABLE inventory(id TEXT,pkg TEXT,signer TEXT,collection_id TEXT,connection_epoch TEXT,purpose TEXT,state TEXT,operation_key TEXT,created INTEGER)')
    db.execute('CREATE TABLE inventory_retained_refresh(inventory_id TEXT)')
    def add(id, key, state, created):
        db.execute('INSERT INTO inventory VALUES(?,?,?,?,?,?,?,?,?)',(id,'nexus','signed','registry','epoch','library_read',state,key,created))
    add('visual','neutral-visual:job','READY',9)
    add('sound','neutral-sound:job','READY',10)
    add('pending','neutral-visual:pending','PENDING',11)
    add('ordinary','normal-uuid','READY',1)
    for suffix in queries:
        row=db.execute('SELECT id FROM inventory WHERE '+suffix,('nexus','signed','registry','epoch')).fetchone()
        assert row==('ordinary',), (suffix,row)
    # Exact retained course lookup does not use this discovery exclusion.
    assert db.execute('SELECT id FROM inventory WHERE pkg=? AND signer=? AND operation_key=?',('nexus','signed','neutral-visual:job')).fetchone()==('visual',)
    db.execute("DELETE FROM inventory WHERE id='ordinary'")
    for suffix in queries:
        assert db.execute('SELECT id FROM inventory WHERE '+suffix,('nexus','signed','registry','epoch')).fetchone() is None
print('Exact neutral visual/sound courses remain isolated from all three ordinary inventory selection paths.')
