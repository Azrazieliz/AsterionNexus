#!/usr/bin/env python3
"""Execute the real cohort threshold, migration and reconsideration SQL.
The Android fixture covers Kotlin admission; this checks SQLite without Android.
"""
import pathlib
import re
import sqlite3

ROOT = pathlib.Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/com/asterion/nexus'
groups = (SOURCE / 'NexusUnknownSubjectGroups.kt').read_text()
reconsideration = (SOURCE / 'NexusUnknownSubjectReconsideration.kt').read_text()

def statements(source):
    return [a or b for a, b in re.findall(r'db\.execSQL\((?:"""(.*?)"""|"([^"\n]*)")\)', source, re.S)]

def statement(source, prefix):
    return next(q for q in statements(source) if q.lstrip().startswith(prefix))

def query(source, prefix):
    return next(q for q in re.findall(r'db\.rawQuery\("""(.*?)"""', source, re.S) if q.lstrip().startswith(prefix))

def main():
    db = sqlite3.connect(':memory:')
    db.execute('PRAGMA recursive_triggers=OFF')  # Android's default still runs distinct nested triggers.
    db.executescript('''CREATE TABLE nx_unknown_view(image INTEGER PRIMARY KEY,sha TEXT,proof TEXT,scope TEXT,raster TEXT,features TEXT,witness TEXT);
        CREATE TABLE nx_unknown_pair(id TEXT PRIMARY KEY,left_image INTEGER,right_image INTEGER);
        CREATE TABLE nx_unknown_pending(image INTEGER PRIMARY KEY,due INTEGER NOT NULL DEFAULT 0);
        CREATE TABLE fusion_native_recognition_evidence(image_id INTEGER PRIMARY KEY,proof TEXT,edition TEXT,authority INTEGER,evidence TEXT);
        CREATE TABLE fusion_automation_state(image_id INTEGER PRIMARY KEY,state TEXT,organization_complete INTEGER);
        CREATE TABLE fusion_e08_review_source_links(edition TEXT,authority INTEGER,source_sha TEXT,location_key TEXT);''')
    install = [q for q in statements(groups) if q.lstrip().startswith(('CREATE ', 'INSERT OR IGNORE INTO nx_unknown_group_frontier', 'INSERT OR IGNORE INTO nx_unknown_group_eligible'))]
    for q in install:
        if 'nx_unknown_group_eligible' not in q: db.execute(q)
    for q in statements(reconsideration):
        if q.lstrip().startswith('CREATE '): db.execute(q)
    def member(group, id, proof):
        db.execute('INSERT INTO nx_unknown_group_member VALUES(?,?,?,?,?,?,?,?)', (id,group,f'sha{id}',f'raster{id}',proof,None,1.,-1.))
    def group(name, id):
        proof=f'proof-{id}'
        db.execute('INSERT INTO nx_unknown_group(id,scope,anchor,anchor_proof) VALUES(?,?,?,?)',(name,'old',id,proof))
        db.execute('INSERT INTO nx_unknown_view VALUES(?,?,?,?,?,?,?)',(id,f'sha{id}',proof,'old',f'raster{id}','[]','{}'))
        db.execute('INSERT INTO fusion_native_recognition_evidence VALUES(?,?,?,?,?)',(id,proof,'native-edition',1,'{}'))
        db.execute('INSERT INTO fusion_automation_state VALUES(?,?,?)',(id,'complete',1))
        member(name,id,proof);member(name,id+1,'other')
        return proof
    # A previously qualified cohort exists before the schema upgrade.
    old=group('aa',1);member('aa',3,'other')
    db.execute("INSERT INTO nx_unknown_reconsider_cursor VALUES(1,'B','zz',1)")
    for q in install: db.execute(q)
    events=lambda: db.execute('SELECT group_id,anchor,proof FROM nx_unknown_group_eligible ORDER BY group_id').fetchall()
    assert events()==[('aa',1,old)]
    db.execute("INSERT INTO nx_unknown_reconsider_attempt VALUES(1,'B',?,'','attempted')",(old,))
    # Run actual production enqueue SQL, with attempt dedup.
    enq=next(q for q in re.findall(r'db\.execSQL\("""(.*?)"""',reconsideration,re.S) if q.lstrip().startswith('INSERT OR IGNORE INTO nx_unknown_reconsider_pending(image,proof,group_id,scope,due)'))
    db.execute(enq,(1,old,'aa','B',1,'B',old))
    assert db.execute('SELECT COUNT(*) FROM nx_unknown_reconsider_pending').fetchone()==(0,)
    db.execute('DELETE FROM nx_unknown_group_eligible')
    late=group('bb',4)
    assert events()==[]
    member('bb',6,'other')
    assert events()==[('bb',4,late)]
    raw=query(reconsideration,'SELECT group_id,anchor,proof FROM nx_unknown_group_eligible')
    assert db.execute(raw,(0,)).fetchall()==[('bb',4,late)]
    witness=query(reconsideration,'SELECT n.evidence,a.state,a.organization_complete')
    assert db.execute(witness,('native-edition',1,'bb',4,late)).fetchone()==('{}','complete',1)
    assert db.execute(witness,('wrong-edition',1,'bb',4,late)).fetchone() is None
    assert db.execute(witness,('native-edition',2,'bb',4,late)).fetchone() is None
    db.execute(enq,(4,late,'bb','B',4,'B',late));db.execute(enq,(4,late,'bb','B',4,'B',late))
    assert db.execute('SELECT image,proof,scope FROM nx_unknown_reconsider_pending').fetchall()==[(4,late,'B')]
    db.execute('DELETE FROM nx_unknown_group_member WHERE image=6')
    assert events()==[]
    member('bb',6,'other')
    assert events()==[('bb',4,late)]
    db.execute('DELETE FROM nx_unknown_view WHERE image=4')
    assert events()==[] and db.execute(witness,('native-edition',1,'bb',4,late)).fetchone() is None
    assert db.execute("SELECT after_group,complete FROM nx_unknown_reconsider_cursor").fetchone()==('zz',1)
    # A non-anchor exact member becomes a legitimate independent candidate,
    # but a withdrawn/different member proof cannot substitute for it.
    def observed(group, id):
        proof=f'proof-{id}'
        member(group,id,proof)
        db.execute('INSERT INTO nx_unknown_view VALUES(?,?,?,?,?,?,?)',(id,f'sha{id}',proof,'old',f'raster{id}','[]','{}'))
        db.execute('INSERT INTO fusion_native_recognition_evidence VALUES(?,?,?,?,?)',(id,proof,'native-edition',1,'{}'))
        db.execute('INSERT INTO fusion_automation_state VALUES(?,?,?)',(id,'complete',1))
        return proof
    held=group('cc',10)
    p12=observed('cc',12);p13=observed('cc',13)
    current=query(reconsideration,'SELECT 1 FROM nx_unknown_group g JOIN nx_unknown_group_member m')
    assert db.execute(current,('cc',12,p12)).fetchone()==(1,)
    assert db.execute(current,('cc',12,p13)).fetchone() is None
    alternates=query(reconsideration,'SELECT m.image,m.proof,m.sha,m.raster,n.evidence')
    rows=db.execute(alternates,('native-edition','1','cc','10','B')).fetchall()
    assert [r[:2] for r in rows]==[(12,p12),(13,p13)]
    # The actual Kotlin basis excludes fit roots/raster before selection; an
    # already attempted exact peer also cannot be scheduled a second time.
    db.execute("INSERT INTO nx_unknown_reconsider_attempt VALUES(12,'B',?,'','source-overlap')",(p12,))
    assert [r[:2] for r in db.execute(alternates,('native-edition','1','cc','10','B')).fetchall()]==[(13,p13)]
    db.execute("DELETE FROM nx_unknown_view WHERE image=13")
    assert db.execute(current,('cc',13,p13)).fetchone() is None
    db.executemany("INSERT INTO fusion_e08_review_source_links VALUES(?,?,?,?)",[
        ('native-edition',1,'a','loc-1'),('native-edition',1,'b','loc-1'),
        ('native-edition',1,'b','loc-2'),('native-edition',1,'c','loc-2'),
        ('different-edition',1,'c','loc-3'),('different-edition',1,'d','loc-3')])
    lineage=query(reconsideration,'WITH RECURSIVE linked(sha)')
    assert db.execute(lineage,('a','native-edition',1,'c')).fetchone()==(1,)
    assert db.execute(lineage,('a','native-edition',1,'d')).fetchone() is None
    print('late cohort production SQL: PASS (migration, late threshold, exact edition/authority, dedup, withdrawal, independent non-anchor current proof, linked reviewed source family)')

if __name__ == '__main__': main()
