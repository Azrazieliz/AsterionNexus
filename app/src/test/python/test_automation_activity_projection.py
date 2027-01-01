"""Execute production Activity SQL against disposable indexed multi-store fixtures.

This tests the same SQLite receipt predicates, materialized count triggers and
journal statements, not an independent approximation of the scoring/counting
algorithm. Android attachment, process death, native work and rendering still
require an integrated device.
"""
from pathlib import Path
import re, sqlite3, unittest

ROOT=Path(__file__).resolve().parents[4]
P=(ROOT/"app/src/main/java/com/asterion/nexus/NexusAutomationProgress.kt").read_text()
J=(ROOT/"fusion/src/main/java/com/ailm/android/runtime/NexusAutomationActivityJournal.kt").read_text()
D=(ROOT/"app/src/main/java/com/asterion/nexus/NexusLibraryOrganizationAgenda.kt").read_text()

def triple(text,name):
    return re.search(r'private const val '+name+r'="""(.*?)"""',text,re.S).group(1)
def string(text,name):
    return re.search(r'private const val '+name+r'="([^"]*)"',text).group(1)

IDENTITY=string(P,"IDENTITY")
MODIFIED=string(P,"MODIFIED")
CORE=triple(P,"CORE").replace("$MODIFIED",MODIFIED)
AGENDA=triple(P,"AGENDA").replace("$MODIFIED",MODIFIED)
VIDEO=triple(P,"VIDEO").replace("$MODIFIED",MODIFIED)
QUERY=re.search(r'return """(SELECT \$IDENTITY.*?)"""',P,re.S).group(1)
UPSERT=triple(P,"UPSERT")
def select(by=None, video=False):
    return (QUERY.replace("$IDENTITY",IDENTITY).replace("$visual",CORE).replace("$file",AGENDA)
        .replace("$coreSettled",CORE.replace("s.state IN ('complete','review_pending','organization_pending')","s.state='complete'"))
        .replace("$agendaSettled",AGENDA.replace("w.state IN ('COMPLETE','REVIEW','DEFERRED')","w.state='COMPLETE'"))
        .replace("$observedVideo",VIDEO if video else "0").replace("$selected", "" if by is None else " AND o.fs_id=?" if by=="id" else " AND o.fs_id<=0 AND o.path=?"))

def schema(text,prefix):
    return [s for s in re.findall(r'db.execSQL\("""(.*?)"""\)',text,re.S) if s.startswith(prefix)]

class Activity(unittest.TestCase):
    def setUp(self):
        self.src=sqlite3.connect(":memory:")
        self.src.execute("ATTACH ':memory:' AS core");self.src.execute("ATTACH ':memory:' AS agenda");self.src.execute("ATTACH ':memory:' AS video")
        self.src.executescript("""
            CREATE TABLE objects(scope,generation,path,name,kind,folder,size,modified,fs_id,checksum,intake_revision,PRIMARY KEY(scope,generation,path));
            CREATE INDEX objects_provider_identity ON objects(scope,generation,fs_id,path);
            CREATE INDEX objects_corpus_delta ON objects(scope,generation,intake_revision,path) WHERE folder=0;
            CREATE TABLE core.nexus_artwork_catalog_bindings(image_id INTEGER PRIMARY KEY,account,path,remote_id,authorized,conflicted,checksum);
            CREATE UNIQUE INDEX core.binding_identity ON nexus_artwork_catalog_bindings(account,remote_id);
            CREATE TABLE core.images(image_id INTEGER PRIMARY KEY,uri,active,size_bytes,modified_at_ms,last_modified_ms);
            CREATE TABLE core.fusion_automation_state(image_id INTEGER PRIMARY KEY,state,source_modified_at_ms,pipeline_complete);
            CREATE TABLE core.review_items(image_id,image_uri,status,review_type);
            CREATE INDEX core.review_image ON review_items(image_id);
            CREATE TABLE agenda.work(scope,path,id,bytes,modified,checksum,kind,state,handled,PRIMARY KEY(scope,path));
            CREATE TABLE video.work(account,fs_id,activity_path,activity_bytes,activity_modified,activity_checksum,state,PRIMARY KEY(account,fs_id));
        """)
        self.proj=sqlite3.connect(":memory:")
        for s in schema(P,"CREATE TABLE ") + schema(P,"CREATE TRIGGER "):self.proj.execute(s)
        self.sha="a"*32
    def file(self,i,kind="image",path=None,bytes_=500,time=1700000000,scope="s",generation=1,revision=1,fsid=None):
        path=path or f"/{i}.png"
        self.src.execute("INSERT OR REPLACE INTO objects VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            (scope,generation,path,path,kind,0,bytes_,time,i if fsid is None else fsid,self.sha,revision))
        return path
    def art(self,i,path,state="complete",pipeline=1,time=1700000000000,bytes_=500):
        self.src.execute("INSERT OR REPLACE INTO core.nexus_artwork_catalog_bindings VALUES(?,?,?,?,?,?,?)",(i,"s",path,i,1,0,self.sha))
        self.src.execute("INSERT OR REPLACE INTO core.images VALUES(?,?,?,?,?,?)",(i,"uri:"+path,1,bytes_,time,time))
        self.src.execute("INSERT OR REPLACE INTO core.fusion_automation_state VALUES(?,?,?,?)",(i,state,time,pipeline))
    def agenda(self,i,path,kind="image",state="COMPLETE",handled=0):
        self.src.execute("INSERT OR REPLACE INTO agenda.work VALUES(?,?,?,?,?,?,?,?,?)",("s",path,i,500,1700000000000,self.sha,kind,state,handled))
    def snapshot(self):
        return {row[0]:row[1:] for row in self.src.execute(select(),("s",1))}
    def put(self,row):
        self.proj.execute(UPSERT,("s",*row))
    def totals(self):
        return self.proj.execute("SELECT SUM(examined),SUM(population),SUM(settled) FROM counts").fetchone()
    def test_exact_scope_revision_no_duplicate_or_technical_inflation(self):
        p=self.file(1);self.art(1,p)
        ordinary=self.file(2);self.agenda(2,ordinary) # E08 delegated no-op
        card=self.file(3);self.agenda(3,card,handled=1)
        tech=self.file(4);self.art(4,tech,"review_pending",0)
        self.src.execute("INSERT INTO core.review_items VALUES(?,?,?,?)",(4,"uri:"+tech,"pending","unreadable_image"))
        owner=self.file(5);self.art(5,owner,"review_pending",0)
        self.src.execute("INSERT INTO core.review_items VALUES(?,?,?,?)",(5,"uri:"+owner,"pending","owner_analysis_review"))
        doc=self.file(6,"document");self.agenda(6,doc,"document","DEFERRED")
        self.file(7,scope="foreign");self.file(8,generation=2)
        self.file(9,fsid=0) # not an independently established provider identity
        x=self.snapshot()
        self.assertEqual(len(x),7)
        self.assertEqual(x["id:1"][1:],(1,p,1))
        self.assertEqual(x["id:2"][1],0)
        self.assertEqual(x["id:3"][1],1)
        self.assertEqual(x["id:4"][1],0)
        self.assertEqual(x["id:5"][1:],(1,owner,0))
        self.assertEqual(x["id:6"][1:],(1,doc,0))
        self.assertEqual(x["path:/9.png"][1],0)
        # Same provider id with contradictory revision cannot inherit another row's success.
        self.file(1,path="/alias.png",bytes_=501)
        self.assertEqual(self.snapshot()["id:1"][1],0)
    def test_large_baseline_incremental_upsert_and_removal(self):
        n=40000
        self.src.executemany("INSERT INTO objects VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            (("s",1,f"/book/{i}",str(i),"book",0,500,1700000000,i,self.sha,1) for i in range(1,n+1)))
        self.src.executemany("INSERT INTO agenda.work VALUES(?,?,?,?,?,?,?,?,?)",
            (("s",f"/book/{i}",i,500,1700000000000,self.sha,"book","COMPLETE",1) for i in range(1,1001)))
        for row in self.src.execute(select(),("s",1)):self.put(row)
        self.assertEqual(self.totals(),(1000,n,1000))
        self.agenda(1001,"/book/1001","book","REVIEW",1)
        # Real incremental identity query uses provider identity index.
        plan=" ".join(str(r) for r in self.src.execute("EXPLAIN QUERY PLAN "+select("id"),("s",1,1001)))
        self.assertIn("objects_provider_identity",plan)
        row=self.src.execute(select("id"),("s",1,1001)).fetchone()
        for _ in range(10):self.put(row)
        self.assertEqual(self.totals(),(1001,n,1000))
        self.agenda(1001,"/book/1001","book","COMPLETE",1)
        self.put(self.src.execute(select("id"),("s",1,1001)).fetchone())
        self.assertEqual(self.totals(),(1001,n,1001))
        self.src.execute("DELETE FROM objects WHERE scope='s' AND path='/book/1'")
        self.assertIsNone(self.src.execute(select("id"),("s",1,1)).fetchone())
        self.proj.execute("DELETE FROM files WHERE scope=? AND identity=?",("s","id:1"))
        self.assertEqual(self.totals(),(1000,n-1,1000))
    def test_independent_video_receipt_when_organization_disabled(self):
        path=self.file(1,"video")
        self.src.execute("INSERT INTO video.work VALUES(?,?,?,?,?,?,?)",("s",1,path,500,1700000000000,self.sha,"observed"))
        self.assertEqual(self.src.execute(select(video=True),("s",1)).fetchone()[2],1)
        self.assertEqual(self.src.execute(select(video=True),("s",1)).fetchone()[4],0) # not yet filed
        self.src.execute("UPDATE video.work SET state='partial'")
        self.assertEqual(self.src.execute(select(video=True),("s",1)).fetchone()[2],0)
        self.src.execute("UPDATE video.work SET state='observed'")
        self.file(1,"video",path,bytes_=501)
        self.assertEqual(self.src.execute(select(video=True),("s",1)).fetchone()[2],0)
    def test_dirty_key_replacement_not_stage_increment(self):
        # Actual producer trigger expression; outer OR IGNORE cannot
        # suppress the explicit dirty UPSERT when the real state changed.
        query=re.search(r'fun mark\(alias:String\)="(.*?)"',D).group(1).replace("$alias","NEW")
        db=sqlite3.connect(":memory:")
        db.execute("CREATE TABLE work(scope,id,state,PRIMARY KEY(scope,id))")
        db.execute(schema(D,"CREATE TABLE IF NOT EXISTS activity_dirty")[0])
        db.execute("CREATE TRIGGER dirty AFTER INSERT ON work BEGIN "+query+" END")
        db.execute("CREATE TRIGGER dirty_update AFTER UPDATE OF state ON work WHEN OLD.state<>NEW.state BEGIN "+query+" END")
        db.execute("INSERT OR IGNORE INTO work VALUES('s',1,'PENDING')")
        a=db.execute("SELECT seq FROM activity_dirty").fetchone()[0]
        db.execute("UPDATE OR IGNORE work SET state='COMPLETE' WHERE id=1")
        b=db.execute("SELECT seq FROM activity_dirty").fetchone()[0]
        self.assertGreater(b,a)
        db.execute("UPDATE work SET state='COMPLETE' WHERE id=1")
        self.assertEqual(db.execute("SELECT seq FROM activity_dirty").fetchone()[0],b)
        self.assertEqual(db.execute("SELECT COUNT(*) FROM activity_dirty").fetchone()[0],1)

class JournalTest(unittest.TestCase):
    def test_parallel_stage_completion_and_interrupted_recovery(self):
        db=sqlite3.connect(":memory:")
        db.execute(schema(J,"CREATE TABLE operation")[0])
        insert=re.search(r'db\(c\).execSQL\("""(INSERT INTO operation.*?)"""',J,re.S).group(1)
        update=re.search(r'db\(context\).execSQL\("""(UPDATE operation SET stage.*?)"""',J,re.S).group(1)
        for id in ["a","b"]:
            db.execute(insert,(id,"session","content://fixture/"+id,"/"+id+".png","image","s",1,500,10,"a"*32,"Recognition","Checking","running",2,3,"","[]","[]","",""))
        # Selecting/freezing receives a copied snapshot; neither mutates work.
        frozen=db.execute("SELECT stage,state FROM operation WHERE id='a'").fetchone()
        db.execute(update,("Analysing","running",4,None,None,None,None,None,"a","session"))
        db.execute(update,("Checking duplicate","running",4,None,None,None,None,None,"b","session"))
        db.execute(update,("Filed","complete",5,"Actual identity","[]",'["tag"]',"/dest/a.png","Verified","a","session"))
        self.assertEqual(frozen,("Checking","running"))
        self.assertEqual(db.execute("SELECT stage,state FROM operation WHERE id='b'").fetchone(),("Checking duplicate","running"))
        # An obsolete stage cannot rewrite the terminal result.
        db.execute(update,("stale","running",6,None,None,None,None,None,"a","session"))
        self.assertEqual(db.execute("SELECT stage,state FROM operation WHERE id='a'").fetchone(),("Filed","complete"))
        recover=re.search(r'db.execSQL\("""(UPDATE operation SET state=\'interrupted\'.*?)"""',J,re.S).group(1)
        db.execute(recover,("next-session",))
        self.assertEqual(db.execute("SELECT state FROM operation WHERE id='b'").fetchone()[0],"interrupted")
        self.assertEqual(db.execute("SELECT state FROM operation WHERE id='a'").fetchone()[0],"complete")

if __name__=="__main__":unittest.main()
