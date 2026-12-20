#!/usr/bin/env python3
"""Exercise production reading/watching SQL without reading original media."""
import base64
import hashlib
import pathlib
import random
import shutil
import sqlite3
import subprocess
import tempfile
import unittest

ROOT=pathlib.Path(__file__).resolve().parents[1]
APP=ROOT/"app/src/main/java/com/asterion/nexus"
HARNESS=r'''
package com.asterion.nexus;
import java.io.*;
import java.util.*;
import com.ailm.android.runtime.FusionCollectionOrder;
public class HistorySqlHarness {
  static class Cursor implements AutoCloseable{int row=-1;String[]names;Cursor(String[] n){names=n;}boolean moveToNext(){return ++row<names.length;}String getString(int i){return names[row];}public void close(){}}
  static class SQLiteDatabase{
    final BufferedReader in; SQLiteDatabase(BufferedReader i){in=i;}
    String call(String operation,String sql){
      System.out.println(operation+"\t"+encode(sql));
      try{return Objects.requireNonNull(in.readLine());}catch(IOException e){throw new UncheckedIOException(e);}
    }
    void execSQL(String s){if(!call("EXEC",s).equals("OK"))throw new IllegalStateException(s);}
    Cursor rawQuery(String s,String[]a){
      String v=call("QUERY",s);
      return new Cursor(v.isEmpty()?new String[0]:Arrays.stream(v.split("\t",-1)).map(HistorySqlHarness::decode).toArray(String[]::new));
    }
  }
  /* MIGRATION */
  static String decode(String s){return new String(Base64.getDecoder().decode(s),java.nio.charset.StandardCharsets.UTF_8);}
  static String encode(String s){return Base64.getEncoder().encodeToString(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
  public static void main(String[] args)throws Exception{
    BufferedReader in=new BufferedReader(new InputStreamReader(System.in));String line;
    while((line=in.readLine())!=null){
      String[] p=line.split("\t",-1);for(int i=1;i<p.length;i++)p[i]=decode(p[i]);
      if(p[0].equals("migration")){
        new HistorySqlHarness().ensureHistoryMetadata(new SQLiteDatabase(in));
        System.out.println("DONE");continue;
      }
      FusionCollectionOrder.View view=new FusionCollectionOrder.View(p[1],p[2],p[3].isEmpty()?null:Long.valueOf(p[3]),p[4].isEmpty()?null:Long.valueOf(p[4]));
      NexusContinuationOrder.Plan plan=new NexusContinuationOrder.Plan(p[5].equals("1"),view,Arrays.asList("a","b"));
      NexusContinuationOrder.Anchor anchor=p.length==7?null:new NexusContinuationOrder.Anchor(p[7],p[8],Long.parseLong(p[9]),Long.parseLong(p[10]));
      NexusContinuationOrder.Query q=plan.page(anchor,Integer.parseInt(p[6]));
      System.out.print(encode(q.sql));for(String arg:q.args)System.out.print("\t"+encode(arg));System.out.println();
    }
  }
}
'''


class ContinuationOrderTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        registry=(APP/"NexusRegistry.java").read_text();start=registry.index('        private void ensureHistoryMetadata(SQLiteDatabase db){');end=registry.index('        @Override public void onCreate',start)
        methods=registry[start:end]
        for name in ["createCloudProgress","createDeviceProgress"]:
            begin=registry.index('        private void '+name+'(SQLiteDatabase db){');finish=registry.index('\n        }',begin)+len('\n        }')
            methods+=registry[begin:finish]
        code=HARNESS.replace("/* MIGRATION */",methods)
        cls.temp=tempfile.TemporaryDirectory();harness=pathlib.Path(cls.temp.name)/"HistorySqlHarness.java";harness.write_text(code)
        compiler=["javac"] if shutil.which("javac") else ["java","com.sun.tools.javac.Main"]
        subprocess.run(compiler+["-d",cls.temp.name,str(APP/"NexusContinuationOrder.java"),str(APP/"NexusCollectionAlias.java"),str(ROOT/"fusion/src/main/java/com/ailm/android/runtime/FusionCollectionOrder.java"),str(ROOT/"rounder/src/main/java/com/openlocal/office/core/FgDirectoryOrder.java"),str(harness)],check=True)
        cls.java=subprocess.Popen(["java","-cp",cls.temp.name,"com.asterion.nexus.HistorySqlHarness"],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)

    @classmethod
    def tearDownClass(cls):
        cls.java.stdin.close();cls.java.wait(timeout=10);cls.java.stdout.close();cls.temp.cleanup()

    def query(self,order="Collection order",name="",minimum="",maximum="",watching=False,limit=17,anchor=None):
        fields=[order,name,minimum,maximum,int(watching),limit]+([] if anchor is None else list(anchor))
        self.java.stdin.write("\t".join(["page"]+[base64.b64encode(str(x).encode()).decode() for x in fields])+"\n");self.java.stdin.flush()
        line=self.java.stdout.readline().strip()
        return [] if not line else [base64.b64decode(v).decode() for v in line.split("\t")]

    def migrate(self,db):
        # Feed production PRAGMA reads from the same real SQLite database to
        # which we apply each preceding statement, including CREATE on recovery.
        self.java.stdin.write("migration\n");self.java.stdin.flush()
        statements=[]
        while True:
            line=self.java.stdout.readline().rstrip("\n")
            if line=="DONE":return statements
            operation,encoded=line.split("\t",1)
            sql=base64.b64decode(encoded).decode()
            if operation=="EXEC":
                statements.append(sql)
                try:
                    db.execute(sql)
                except sqlite3.Error:
                    self.java.stdin.write("ERROR\n");self.java.stdin.flush()
                    raise
                result="OK"
            else:
                self.assertEqual("QUERY",operation)
                result="\t".join(base64.b64encode(r[1].encode()).decode() for r in db.execute(sql))
            self.java.stdin.write(result+"\n");self.java.stdin.flush()

    def population(self,legacy=False):
        db=sqlite3.connect(":memory:")
        db.create_function("nexus_collection_origin",1,lambda value:hashlib.sha256(value.encode()).hexdigest())
        db.executescript("""
          CREATE TABLE local_evictions(sha256 TEXT);
          CREATE TABLE remote_locations(account TEXT,fs_id INTEGER,bytes INTEGER,sha256 TEXT,remote_md5 TEXT,pinned INTEGER);
          CREATE TABLE remote_content_proofs(account TEXT,fs_id INTEGER,bytes INTEGER,sha256 TEXT,md5 TEXT);
          CREATE TABLE originals(sha256 TEXT,byte_length INTEGER,mime TEXT);CREATE TABLE locations(id INTEGER,sha256 TEXT,display_name TEXT,source_kind TEXT,account_key TEXT,origin_key TEXT);
          CREATE TABLE playback_progress(sha256 TEXT,position_ms INTEGER,duration_ms INTEGER,updated_at INTEGER);
          CREATE TABLE reading_progress(sha256 TEXT,position INTEGER,total INTEGER,updated_at INTEGER);
          CREATE TABLE device_progress(uri TEXT,kind TEXT,name TEXT,mime TEXT,identity TEXT,position INTEGER,total INTEGER,updated_at INTEGER);
          CREATE TABLE cloud_progress(uri TEXT,kind TEXT,scope TEXT,name TEXT,mime TEXT,identity TEXT,position INTEGER,total INTEGER,updated_at INTEGER);
        """)
        if not legacy:
            self.migrate(db)
        rng=random.Random(9203);self.rows=[]
        for i in range(317):
            sha=f"{i:064x}";name=rng.choice(["same","Same","A%_","Zebra","α"]);size=rng.choice([-1,0,7,10000000000]);modified=rng.choice([0,1700000000000,1700000001000]);updated=i%23;position=0 if i%7==0 else 4;total=5 if i%11==0 else 10
            kind="watch" if i%2 else "read";mime="video/mp4" if kind=="watch" else "text/plain"
            source=i%3
            if source==0:
                db.execute("INSERT INTO originals VALUES(?,?,?)",(sha,max(size,1),mime));db.execute("INSERT INTO locations VALUES(?,?,?,'device','','')",(i+1,sha,name))
                table="playback_progress" if kind=="watch" else "reading_progress"
                columns="sha256,position_ms,duration_ms,updated_at" if kind=="watch" else "sha256,position,total,updated_at"
                db.execute(f"INSERT INTO {table}({columns}) VALUES(?,?,?,?)",(sha,position,total,updated))
                self.rows.append(("local",sha,name,mime,sha,position,total,updated,max(size,1),0,"local:"+sha))
            elif source==1:
                uri="content://device/"+str(i);row=(uri,kind,name,mime,"device-revision:"+sha,position,total,updated)
                db.execute("INSERT INTO device_progress VALUES("+",".join(["?"]*(8 if legacy else 11))+")",row if legacy else (*row,size,modified,0))
                self.rows.append(("device",uri,name,mime,row[4],position,total,updated,size,modified,"device:"+uri))
            else:
                scope="revoked" if i%13==0 else "a" if i%2 else "b";uri="content://cloud/"+scope+"/"+str(i);identity=scope+":"+sha
                row=(uri,kind,scope,name,mime,identity,position,total,updated)
                db.execute("INSERT INTO cloud_progress VALUES("+",".join(["?"]*(9 if legacy else 12))+")",row if legacy else (*row,size,modified,0))
                if scope!="revoked":self.rows.append(("cloud",uri,name,mime,identity,position,total,updated,size,modified,"cloud:"+uri))
                # Invalid newer evidence cannot supersede the admitted scope.
                if not legacy:db.execute("INSERT INTO cloud_progress VALUES(?,?,?,?,?,?,?,?,?,?,?,0)",(uri,kind,scope,name,mime,"wrong:"+sha,position,total,updated+100,size,modified))
        db.commit();return db

    def expected(self,order,name,minimum,maximum,watching):
        rows=[r for r in self.rows if (r[3].startswith("video/") and r[5]>0 if watching else not r[3].startswith("video/") and r[5]<r[6]-1) and
            name.lower() in r[2].lower() and (minimum=="" or r[8]>=minimum) and (maximum=="" or 0<=r[8]<=maximum)]
        fold=lambda s:s.translate(str.maketrans("ABCDEFGHIJKLMNOPQRSTUVWXYZ","abcdefghijklmnopqrstuvwxyz"))
        if order=="Collection order":return sorted(rows,key=lambda r:(-r[7],r[10]))
        if order=="Name Z–A":
            rows.sort(key=lambda r:r[10]);rows.sort(key=lambda r:fold(r[2]),reverse=True);return rows
        def key(r):
            tail=(fold(r[2]),r[10])
            if order=="Name A–Z":return tail
            dates=order in ["Newest first","Oldest first"];value=r[9] if dates else r[8];known=value>0 if dates else value>=0
            return (not known,-(value if known else 0) if order in ["Newest first","Largest first"] else value if known else 0,*tail)
        return sorted(rows,key=key)

    def test_entire_multi_source_history_orders_and_filters_before_pagination(self):
        for watching in [False,True]:
            for order in ["Collection order","Name A–Z","Name Z–A","Newest first","Oldest first","Largest first","Smallest first"]:
                for name,minimum,maximum in [("","",""),("a%_",0,10000000000)]:
                    with self.subTest(watching=watching,order=order,name=name),self.population() as db:
                        found=[];anchor=None
                        while True:
                            sql,*args=self.query(order,name,minimum,maximum,watching,17,anchor)
                            page=db.execute(sql,args).fetchall();found+=page
                            if len(page)<17:break
                            r=page[-1];anchor=(r[10],r[2],r[8],r[11])
                        self.assertEqual(self.expected(order,name,minimum,maximum,watching),[r[:11] for r in found])
                        self.assertEqual(len(found),len({r[10] for r in found}))

    def test_registry_history_uses_the_eligible_selected_location_and_exact_pin(self):
        with self.population() as db:
            sha="a"*64
            db.execute("INSERT INTO originals VALUES(?,12,'text/plain')",(sha,))
            db.execute("INSERT INTO reading_progress(sha256,position,total,updated_at) VALUES(?,4,10,99999)",(sha,))
            for location,scope,pinned in [(601,"gone",0),(602,"offline",1),(603,"a",0)]:
                origin=hashlib.sha256(f"terabox:{scope}:{location}".encode()).hexdigest()
                db.execute("INSERT INTO locations VALUES(?,?,?,'cloud-verified',?,?)",(location,sha,scope,scope,origin))
                db.execute("INSERT INTO remote_locations VALUES(?,?,12,?,'abc',?)",(scope,location,sha,pinned))
                db.execute("INSERT INTO remote_content_proofs VALUES(?,?,12,?,'abc')",(scope,location,sha))
            sql,*args=self.query(limit=1)
            self.assertEqual((602,1),db.execute(sql,args).fetchone()[12:])
            db.execute("INSERT INTO local_evictions VALUES(?)",(sha,))
            self.assertEqual((603,0),db.execute(sql,args).fetchone()[12:])
            db.execute("UPDATE remote_content_proofs SET md5='changed' WHERE account='a'")
            self.assertNotEqual(sha,db.execute(sql,args).fetchone()[1])

    def test_bound_history_does_not_follow_another_filename_or_promote_an_offline_selection_to_network(self):
        for watching in (False, True):
            with self.subTest(watching=watching),self.population() as db:
                table="playback_progress" if watching else "reading_progress"
                sha="d"*64
                db.execute("INSERT INTO originals VALUES(?,12,?)",(sha,"video/mp4" if watching else "text/plain"))
                offsets="position_ms,duration_ms" if watching else "position,total"
                db.execute(f"INSERT INTO {table}(sha256,{offsets},updated_at,selected_location,local_pin) VALUES(?,4,10,99999,802,0)",(sha,))
                db.execute("INSERT INTO locations VALUES(801,?,'earlier','device','','')",(sha,))
                origin=hashlib.sha256(b"terabox:a:802").hexdigest()
                db.execute("INSERT INTO locations VALUES(802,?,'selected','cloud-verified','a',?)",(sha,origin))
                db.execute("INSERT INTO remote_locations VALUES('a',802,12,?,'abc',1)",(sha,))
                db.execute("INSERT INTO remote_content_proofs VALUES('a',802,12,?,'abc')",(sha,))
                def selected(name=""):
                    sql,*args=self.query(watching=watching,name=name,limit=1)
                    row=db.execute(sql,args).fetchone()
                    return row[12:] if row and row[1]==sha else None
                self.assertEqual((802,1),selected())
                self.assertIsNone(selected("earlier"))
                db.execute(f"UPDATE {table} SET local_pin=1 WHERE sha256=?",(sha,))
                db.execute("UPDATE remote_locations SET pinned=0 WHERE fs_id=802")
                self.assertIsNone(selected())
                db.execute(f"UPDATE {table} SET local_pin=0 WHERE sha256=?",(sha,))
                self.assertEqual((802,0),selected())
                db.execute("DELETE FROM locations WHERE id=802")
                self.assertIsNone(selected())
                self.assertEqual(802,db.execute(f"SELECT selected_location FROM {table} WHERE sha256=?",(sha,)).fetchone()[0])

    def test_unfinished_final_chapter_remains_without_inventing_an_extra_page(self):
        with self.population() as db:
            sha="f"*64
            db.execute("INSERT INTO originals VALUES(?,100,'text/plain')",(sha,))
            db.execute("INSERT INTO locations VALUES(901,?,'one-section local','device','','')",(sha,))
            db.execute("INSERT INTO reading_progress(sha256,position,total,updated_at,selected_location,remaining_scroll) VALUES(?,0,1,99999,901,1)",(sha,))
            db.execute("INSERT INTO device_progress(uri,kind,name,mime,identity,position,total,updated_at,remaining_scroll) VALUES('content://device/one','read','one-section device','text/plain','device-revision:f',0,1,99998,1)")
            db.execute("INSERT INTO cloud_progress(uri,kind,scope,name,mime,identity,position,total,updated_at,remaining_scroll) VALUES('content://cloud/a/one','read','a','one-section cloud','text/plain','a:f',0,1,99997,1)")
            sql,*args=self.query(name="one-section")
            rows=db.execute(sql,args).fetchall()
            self.assertEqual(["local","device","cloud"],[row[0] for row in rows])
            self.assertTrue(all(row[5:7]==(0,1) for row in rows))
            for table in ("reading_progress","device_progress","cloud_progress"):
                db.execute(f"UPDATE {table} SET remaining_scroll=0")
            self.assertEqual([],db.execute(sql,args).fetchall())

    def test_history_metadata_upgrade_preserves_positions_and_missing_values(self):
        with self.population(legacy=True) as db:
            before=db.execute("SELECT uri,identity,position,total FROM device_progress ORDER BY uri").fetchall()
            self.migrate(db)
            self.assertEqual(before,db.execute("SELECT uri,identity,position,total FROM device_progress ORDER BY uri").fetchall())
            self.assertTrue(all(r==(None,None) for r in db.execute("SELECT source_bytes,source_modified FROM device_progress")))
            for table in ("reading_progress","device_progress","cloud_progress"):
                self.assertEqual(0,db.execute(f"SELECT count(*) FROM {table} WHERE remaining_scroll<>0").fetchone()[0])
            for table in ("playback_progress","reading_progress"):
                self.assertEqual(0,db.execute(f"SELECT count(*) FROM {table} WHERE local_receipt<>0").fetchone()[0])
            warm=self.migrate(db)
            self.assertFalse(any("ALTER TABLE" in sql for sql in warm))
            self.assertEqual(before,db.execute("SELECT uri,identity,position,total FROM device_progress ORDER BY uri").fetchall())

    def test_missing_history_artifact_is_recovered_without_changing_other_history(self):
        with self.population(legacy=True) as db:
            before=db.execute("SELECT uri,identity,position,total FROM device_progress ORDER BY uri").fetchall()
            db.execute("DROP TABLE cloud_progress")
            self.migrate(db)
            self.assertEqual(before,db.execute("SELECT uri,identity,position,total FROM device_progress ORDER BY uri").fetchall())
            columns={r[1] for r in db.execute("PRAGMA table_info(cloud_progress)")}
            self.assertTrue({"scope","identity","position","total","source_bytes","source_modified"}.issubset(columns))
            self.assertEqual(0,db.execute("SELECT count(*) FROM cloud_progress").fetchone()[0])


if __name__=="__main__":unittest.main()
