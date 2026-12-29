#!/usr/bin/env python3
"""Exercise the actual exact-publication read and cohort outbox SQL."""
import pathlib, re, sqlite3
root = pathlib.Path(__file__).resolve().parents[1]
store=(root/'app/src/main/java/com/asterion/nexus/NexusDownloadV11Store.kt').read_text()
public=(root/'app/src/main/java/com/asterion/nexus/NexusUnknownPublicIdentity.kt').read_text()
# Use production table DDL, not a second hand-written equivalent.
db=sqlite3.connect(':memory:')
for table in ('sources','works','members','objects','bindings'):
    sql=re.search(r'"""CREATE TABLE '+table+r'\(.*?"""',store,re.S).group()[3:-3]
    db.execute(sql)
select=re.search(r'"""SELECT DISTINCT w.id,w.source_id,w.metadata,s.url,b.metadata AS retained,m.version.*?"""',store,re.S).group()[3:-3]
db.execute("INSERT INTO sources VALUES('p','Artworks','https://publisher.org','P','web','{}',1)")
db.execute("INSERT INTO works(id,source_id,module,title,identity,edition,inventory,metadata,kind,explicit,followed,required,revision,changed) VALUES('w','p','Artworks','T','id','original',1,'{}','original',0,0,0,'r',1)")
db.execute("INSERT INTO members(work_id,id,url,name,mime,method,metadata,relative_path,ordinal,version) VALUES('w','m','https://publisher.org/a','a','image/png','direct','{}','a',0,'v')")
db.execute("INSERT INTO objects VALUES(1,'account','/a',1,10,'sha','checksum','Artworks',2,1)")
db.execute("INSERT INTO bindings VALUES('w','m','v',1,2,'{}')")
assert len(db.execute(select,('sha','10','account')).fetchall())==1
for sql,undo in [("UPDATE members SET version='other'", "UPDATE members SET version='v'"), ("UPDATE objects SET valid=0","UPDATE objects SET valid=1"), ("UPDATE sources SET enabled=0","UPDATE sources SET enabled=1"), ("UPDATE works SET removed=1","UPDATE works SET removed=0"),("UPDATE works SET inventory=0","UPDATE works SET inventory=1")]:
    db.execute(sql); assert not db.execute(select,('sha','10','account')).fetchall(); db.execute(undo)
assert not db.execute(select,('sha','10','other-account')).fetchall()
db.execute("INSERT INTO members(work_id,id,url,name,mime,method,metadata,relative_path,ordinal,version) VALUES('w','m2','https://publisher.org/b','b','image/png','direct','{}','b',1,'v')")
assert not db.execute(select,('sha','10','account')).fetchall()
# Durable threshold event exists only for exact groups, never an identity table.
db.execute('CREATE TABLE nx_unknown_group(id TEXT PRIMARY KEY, member_count INTEGER NOT NULL)')
db.execute("CREATE TABLE nx_unknown_public_eligibility(group_id TEXT PRIMARY KEY,due INTEGER NOT NULL DEFAULT 0,token TEXT NOT NULL DEFAULT '',after_image INTEGER NOT NULL DEFAULT 0,complete INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID")
db.execute("INSERT INTO nx_unknown_group VALUES('old',3),('late',2)")
for statement in re.findall(r'"""(CREATE (?:TABLE IF NOT EXISTS nx_unknown_public_[a-z_]+|TRIGGER IF NOT EXISTS nx_unknown_public_[a-z_]+).*?)"""',public,re.S):
    db.execute(statement)
# Actual migration seed and update trigger behavior.
seed=re.search(r'"(INSERT OR IGNORE INTO nx_unknown_public_eligibility\(group_id,token\) SELECT id,hex\(randomblob\(16\)\) FROM nx_unknown_group WHERE member_count>=3)"',public).group(1)
db.execute(seed)
assert db.execute('SELECT group_id FROM nx_unknown_public_eligibility').fetchall()==[('old',)]
db.execute("UPDATE nx_unknown_group SET member_count=3 WHERE id='late'")
assert db.execute('SELECT group_id FROM nx_unknown_public_eligibility ORDER BY group_id').fetchall()==[('late',),('old',)]
db.execute("UPDATE nx_unknown_group SET member_count=2 WHERE id='late'")
assert db.execute('SELECT group_id FROM nx_unknown_public_eligibility').fetchall()==[('old',)]
db.execute("DELETE FROM nx_unknown_group WHERE id='old'")
assert not db.execute('SELECT group_id FROM nx_unknown_public_eligibility').fetchall()
print('public identity exact publication SQL and durable threshold fixture PASS')
