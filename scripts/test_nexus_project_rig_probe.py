#!/usr/bin/env python3
"""Exercise the actual bounded project-rig probe SQL, not model quality."""
from pathlib import Path
import re
import sqlite3

src = (Path(__file__).resolve().parents[1] / 'app/src/main/java/com/asterion/nexus/NexusOriginalInitiative.kt').read_text()
part = src[src.index('private fun rigContinuation('):src.index('private fun visualContinuation(')]
schema = re.search(r'db\.execSQL\("(CREATE TABLE[^"\n]*rig_candidate_probes[^"\n]*)"', part)
if not schema:
    schema = re.search(r'execSQL\("(CREATE TABLE IF NOT EXISTS rig_candidate_probes[^"\n]*)"', part)
assert schema
where = part.split('val candidates=read(c){db->rows(db,',1)[1].split('arrayOf(receiver',1)[0]
where = ''.join(re.findall(r'"([^"\n]*)"', where))
assert where.startswith("profile='E03'") and 'rig_candidate_probes' in where
query = 'SELECT id FROM work WHERE ' + where + ' ORDER BY updated DESC,id DESC LIMIT 8'
db = sqlite3.connect(':memory:')
db.executescript('''CREATE TABLE work(id TEXT PRIMARY KEY,profile TEXT,project TEXT,phase TEXT,updated INTEGER);
CREATE TABLE visual_reference_uses(source TEXT,profile TEXT,initiative TEXT,PRIMARY KEY(source,profile));''')
db.execute(schema.group(1))
for i in range(13):
    db.execute('INSERT INTO work VALUES(?,?,?,?,?)',(f'w{i:02}', 'E03', f'p{i:02}', 'finished', i))
db.execute("INSERT INTO work VALUES('busy','E01','p12','native-worker',20)")
db.execute("INSERT INTO visual_reference_uses VALUES('w11','E04','used')")
def candidates(receiver='receiver', now=100):
    return [r[0] for r in db.execute(query, (receiver, now))]
assert candidates()==[f'w{i:02}' for i in range(10,2,-1)]
for source in candidates():
    stamp = db.execute('SELECT updated FROM work WHERE id=?',(source,)).fetchone()[0]
    db.execute('INSERT OR REPLACE INTO rig_candidate_probes VALUES(?,?,?,?)',(source,'receiver',stamp,500))
assert candidates()==['w02','w01','w00']
assert candidates('new-edition')==[f'w{i:02}' for i in range(10,2,-1)]
assert candidates(now=501)==[f'w{i:02}' for i in range(10,2,-1)]
db.execute("UPDATE work SET updated=30 WHERE id='w06'")
assert candidates()==['w06','w02','w01','w00']
print('project rig production SQL: PASS (bounded traversal, prior use, independent projects, exact source and receiver, durable deferral)')
