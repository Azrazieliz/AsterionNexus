#!/usr/bin/env python3
"""Execute actual collection metadata predicates, keysets and revisions."""
import base64
import hashlib
import pathlib
import random
import re
import shutil
import sqlite3
import subprocess
import tempfile
import unittest

ROOT=pathlib.Path(__file__).resolve().parents[1]
FUSION=ROOT/"fusion/src/main/java/com/ailm/android/runtime"
APP=ROOT/"app/src/main/java/com/asterion/nexus"
HARNESS=r'''
package com.asterion.nexus;
import java.io.*;
import java.util.*;
import com.ailm.android.runtime.FusionCollectionOrder;
public class CollectionSqlHarness {
  static class Cursor implements AutoCloseable{public boolean moveToFirst(){return true;}public boolean moveToNext(){return false;}public String getString(int col){return "";}public void close(){}}
  static class SQLiteDatabase{List<String> statements=new ArrayList<>();void execSQL(String s){statements.add(s);}Cursor rawQuery(String s,String[]a){return new Cursor();}}
  /* CORE_REVISION */
  /* REGISTRY_REVISION */
  /* REGISTRY_ALIAS */
  static class Query{String sql;List<String> args;Query(String s,List<String>a){sql=s;args=a;}}
  static Query registry(FusionCollectionOrder.View view,long after,int limit,FusionCollectionOrder.Anchor anchor,long added,String sha){
    String kind="manual",value="set";
    boolean videosOnly=false;
    List<String> scopes=List.of("connected");
    CollectionPopulation plan=new CollectionPopulation(kind,value,view,videosOnly,scopes);
    boolean membershipOrder=plan.membershipOrder;
    ArrayList<String> args=plan.args;
    String from=plan.from;
    /* REGISTRY_TAIL */
    return new Query(/* REGISTRY_QUERY */,args);
  }
  static String decode(String s){return new String(Base64.getDecoder().decode(s),java.nio.charset.StandardCharsets.UTF_8);}
  static String encode(String s){return Base64.getEncoder().encodeToString(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
  public static void main(String[] args)throws Exception{
    BufferedReader in=new BufferedReader(new InputStreamReader(System.in));String line;
    while((line=in.readLine())!=null){
      String[] p=line.split("\t",-1);for(int i=1;i<p.length;i++)p[i]=decode(p[i]);
      if(p[0].endsWith("revision")){
        SQLiteDatabase db=new SQLiteDatabase();if(p[0].equals("core-revision"))installCore(db);else installRegistry(db);
        System.out.println(String.join("\t",db.statements.stream().map(CollectionSqlHarness::encode).toArray(String[]::new)));continue;
      }
      FusionCollectionOrder.View view=new FusionCollectionOrder.View(p[1],p[2],p[3].isEmpty()?null:Long.valueOf(p[3]),p[4].isEmpty()?null:Long.valueOf(p[4]));
      long id=Long.parseLong(p[5]);
      FusionCollectionOrder.Anchor anchor=p.length==7?null:new FusionCollectionOrder.Anchor(id,p[7],Long.parseLong(p[8]),Long.parseLong(p[9]));
      if(p[0].equals("registry-page")){
        Query q=registry(view,id,Integer.parseInt(p[6]),anchor,p.length>10?Long.parseLong(p[10]):0L,p.length>11?p[11]:null);
        System.out.print(encode(q.sql));for(String arg:q.args)System.out.print("\t"+encode(arg));System.out.println();continue;
      }
      FusionCollectionOrder.Predicate filter=FusionCollectionOrder.filter(view),after=FusionCollectionOrder.after(view,id,anchor);
      List<String> bound=new ArrayList<>(filter.args);bound.addAll(after.args);bound.add(p[6]);
      String sql="SELECT i.image_id,i.filename,i.size_bytes,i.modified_at_ms FROM images i WHERE i.active=1 AND "+filter.sql+
        " AND ("+after.sql+") ORDER BY "+FusionCollectionOrder.orderBy(view)+" LIMIT ?";
      System.out.print(encode(sql));for(String arg:bound)System.out.print("\t"+encode(arg));System.out.println();
    }
  }
}
'''


class CollectionOrderTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        def installer(path,name):
            s=path.read_text();start=s.index("    static void install(SQLiteDatabase db){");end=s.index("    static String stamp",start)
            # Copy the production installer's declared constants as well as
            # its SQL. Do not duplicate trigger tables or event names here.
            declarations = "\n".join(line for line in s[:start].splitlines()
                                     if line.strip().startswith("private static final String[] "))
            return declarations+"\n"+s[start:end].replace("static void install(","static void "+name+"(",1)
        code=HARNESS.replace("/* CORE_REVISION */",installer(FUSION/"FusionCollectionRevision.java","installCore"))
        code=code.replace("/* REGISTRY_REVISION */",installer(APP/"NexusCollectionRevision.java","installRegistry"))
        registry=(APP/"NexusRegistry.java").read_text();start=registry.index('    public List<Item> collectionPage(String kind,String value,long after,int limit,')
        alias=registry.index("    private static final class CollectionPopulation",start)
        # The cover route follows the population class and is a distinct
        # Android query. Compile exactly the shared population builder.
        population_end=registry.index('    /** An exact cover is an eligible collection row',alias)
        code=code.replace("/* REGISTRY_ALIAS */",registry[alias:population_end])
        tail=registry.index('            String continuation;',population_end)
        tail_end=registry.index('            try(Cursor c=db.rawQuery(',tail)
        code=code.replace("/* REGISTRY_TAIL */",registry[tail:tail_end])
        query=registry.index('"SELECT i.image_id,i.sha256,i.filename,i.mime_type,i.source_kind,i.account_key,i.size_bytes,i.membership_added_at,i.selected_location"',tail_end)
        query_end=registry.index(',args.toArray',query)
        code=code.replace("/* REGISTRY_QUERY */",registry[query:query_end])
        cls.temp=tempfile.TemporaryDirectory();harness=pathlib.Path(cls.temp.name)/"CollectionSqlHarness.java";harness.write_text(code)
        compiler=["javac"] if shutil.which("javac") else ["java","com.sun.tools.javac.Main"]
        subprocess.run(compiler+["-d",cls.temp.name,str(FUSION/"FusionCollectionOrder.java"),str(APP/"NexusCollectionAlias.java"),str(harness)],check=True)
        cls.java=subprocess.Popen(["java","-cp",cls.temp.name,"com.asterion.nexus.CollectionSqlHarness"],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)

    @classmethod
    def tearDownClass(cls):
        cls.java.stdin.close();cls.java.wait(timeout=10);cls.java.stdout.close();cls.temp.cleanup()

    def query(self,order="Collection order",name="",minimum="",maximum="",after=0,limit=17,anchor=None,operation="page"):
        values=[order,name,minimum,maximum,after,limit]+([] if anchor is None else list(anchor))
        self.java.stdin.write("\t".join([operation]+[base64.b64encode(str(x).encode()).decode() for x in values])+"\n");self.java.stdin.flush()
        return [base64.b64decode(v).decode() for v in self.java.stdout.readline().strip().split("\t")]

    def population(self):
        db=sqlite3.connect(":memory:")
        db.create_function("nexus_collection_origin",1,lambda text:hashlib.sha256(text.encode()).hexdigest())
        db.executescript("CREATE TABLE local_evictions(sha256 TEXT);CREATE TABLE remote_locations(sha256 TEXT,account TEXT,fs_id INTEGER,bytes INTEGER,remote_md5 TEXT,pinned INTEGER);CREATE TABLE remote_content_proofs(sha256 TEXT,account TEXT,fs_id INTEGER,bytes INTEGER,md5 TEXT);")
        db.execute("CREATE TABLE images(image_id INTEGER PRIMARY KEY,filename TEXT,uri TEXT,size_bytes INTEGER,modified_at_ms INTEGER,mime_type TEXT,active INTEGER,scanned_at_ms INTEGER)")
        rng=random.Random(7713)
        rows=[(9000000000+i,rng.choice(["Same","same","A%_","Zebra","α"]),"content://fixture/"+str(i),rng.choice([None,-1,0,7,10000000000]),rng.choice([None,0,17,91]),"image/png",int(i%27!=0),0) for i in range(517)]
        rng.shuffle(rows);db.executemany("INSERT INTO images VALUES(?,?,?,?,?,?,?,?)",rows);db.commit();return db

    def expected(self,db,order,name,minimum,maximum):
        rows=db.execute("SELECT image_id,filename,size_bytes,modified_at_ms FROM images WHERE active=1").fetchall()
        rows=[r for r in rows if name.lower() in r[1].lower() and
            (minimum=="" or r[2] is not None and r[2]>=minimum) and
            (maximum=="" or r[2] is not None and 0<=r[2]<=maximum)]
        fold=lambda s:s.translate(str.maketrans("ABCDEFGHIJKLMNOPQRSTUVWXYZ","abcdefghijklmnopqrstuvwxyz"))
        if order=="Collection order":return sorted(rows,key=lambda r:r[0])
        if order=="Name Z–A":
            rows.sort(key=lambda r:r[0]);rows.sort(key=lambda r:fold(r[1]),reverse=True);return rows
        def key(r):
            tail=(fold(r[1]),r[0])
            if order=="Name A–Z":return tail
            dates=order in ["Newest first","Oldest first"];value=r[3] if dates else r[2]
            known=value is not None and (value>0 if dates else value>=0)
            metric=value if known else 0
            return (not known,-metric if order in ["Newest first","Largest first"] else metric,*tail)
        return sorted(rows,key=key)

    def test_whole_collection_keysets_keep_all_ties_unknowns_and_64_bit_registry_ids(self):
        for order in ["Collection order","Name A–Z","Name Z–A","Newest first","Oldest first","Largest first","Smallest first"]:
            for name,minimum,maximum in [("","",""),("a%_",0,10000000000),("",0,0)]:
                with self.subTest(order=order,name=name,minimum=minimum,maximum=maximum),self.population() as db:
                    result=[];after=0;anchor=None
                    while True:
                        sql,*args=self.query(order,name,minimum,maximum,after,17,anchor)
                        page=db.execute(sql,args).fetchall();result.extend(page)
                        if len(page)<17:break
                        last=page[-1];after=last[0];anchor=(last[1],-1 if last[2] is None else last[2],0 if last[3] is None else last[3])
                    self.assertEqual(self.expected(db,order,name,minimum,maximum),result)
                    self.assertEqual(len(result),len({r[0] for r in result}))

    def core_revision_schema(self, db):
        for column in ("folder_uri","folder_name","relative_path","imported_order","tags_text","taxonomy_text","metadata_text","last_modified_ms","extension","width","height","orientation"):
            db.execute("ALTER TABLE images ADD COLUMN "+column)
        db.execute("CREATE TABLE fusion_tags(tag_id,canonical_name)")
        db.execute("CREATE TABLE fusion_characters(character_id,canonical_name)")
        db.execute("CREATE TABLE fusion_character_aliases(character_id,alias_value)")
        db.execute("CREATE TABLE fusion_collections(collection_name,collection_id,collection_kind)")
        db.execute("CREATE TABLE library_folders(enabled,folder_uri,added_at_ms)")
        db.execute("CREATE TABLE fusion_automation_state(image_id,state,pipeline_complete,needs_review,source_modified_at_ms)")
        db.execute("CREATE TABLE nexus_artwork_catalog_accounts(authorized,account)")
        db.execute("CREATE TABLE nexus_artwork_catalog_bindings(authorized,conflicted,image_id,account,path,remote_id,checksum)")
        db.execute("CREATE TABLE fusion_image_fingerprints(image_id INTEGER PRIMARY KEY,sha256 TEXT,source_size_bytes INTEGER,source_modified_ms INTEGER,updated_at_ms INTEGER)")
        for table in ["fusion_visual_search_index","fusion_image_subjects","fusion_tag_aliases",
                      "nexus_artwork_catalog_exclusions","nexus_artwork_catalog_roots","fusion_collection_images",
                      "fusion_image_profiles","fusion_image_characters","fusion_image_series","fusion_image_artists","fusion_image_canonical_tags"]:
            db.execute("CREATE TABLE "+table+"(value TEXT)")
        for sql in self.query(operation="core-revision"):db.execute(sql)

    def test_core_collection_revision_tracks_relevant_changes_and_ignores_scan_ticks(self):
        with self.population() as db:
            self.core_revision_schema(db)
            db.commit();before=db.execute("SELECT epoch,revision FROM fusion_collection_revision").fetchone()
            db.execute("UPDATE images SET scanned_at_ms=123");db.commit()
            self.assertEqual(before,db.execute("SELECT epoch,revision FROM fusion_collection_revision").fetchone())
            db.execute("UPDATE images SET filename=filename");db.commit()
            self.assertEqual(before,db.execute("SELECT epoch,revision FROM fusion_collection_revision").fetchone())
            db.execute("UPDATE images SET filename='Changed' WHERE image_id=9000000001")
            self.assertEqual(before[1]+1,db.execute("SELECT revision FROM fusion_collection_revision").fetchone()[0]);db.rollback()
            self.assertEqual(before,db.execute("SELECT epoch,revision FROM fusion_collection_revision").fetchone())
            db.execute("INSERT INTO fusion_image_canonical_tags VALUES('actual-tag')");db.commit()
            self.assertEqual(before[1]+1,db.execute("SELECT revision FROM fusion_collection_revision").fetchone()[0])

    def test_visual_cursor_invalidates_only_when_the_legacy_fingerprint_cutoff_changes(self):
        with self.population() as db:
            self.core_revision_schema(db)
            old,modern,mismatched=(9000000001,9000000002,9000000003)
            for image in (old,modern,mismatched):
                db.execute("UPDATE images SET size_bytes=16,modified_at_ms=101,scanned_at_ms=100 WHERE image_id=?",(image,))
                db.execute("INSERT INTO fusion_image_fingerprints VALUES(?,?,?,?,200)",
                           (image,"a"*64,15 if image==mismatched else 16,101 if image==modern else None))
            db.commit()
            order=(FUSION/"FusionArtworkOrder.kt").read_text()
            observed=re.search(r'const val observed="(.*?)"',order).group(1)
            fingerprint=order.split('const val currentFingerprint="""',1)[1].split('"""',1)[0].replace("$observed",observed)
            def eligible():
                return db.execute("SELECT i.image_id FROM images i JOIN fusion_image_fingerprints f USING(image_id) WHERE "
                                  +fingerprint+" ORDER BY i.image_id").fetchall()
            def stamp():return db.execute("SELECT revision FROM fusion_collection_revision").fetchone()[0]
            before=stamp()
            self.assertEqual(eligible(),[(old,),(modern,)])
            db.execute("UPDATE images SET scanned_at_ms=200 WHERE image_id=?",(old,))
            self.assertEqual(eligible(),[(old,),(modern,)])
            self.assertEqual(stamp(),before)
            db.execute("UPDATE images SET scanned_at_ms=201 WHERE image_id IN (?,?,?)",(old,modern,mismatched))
            self.assertEqual(eligible(),[(modern,)])
            self.assertEqual(stamp(),before+1)
            db.execute("UPDATE images SET scanned_at_ms=202 WHERE image_id IN (?,?,?)",(old,modern,mismatched))
            self.assertEqual(stamp(),before+1)
            db.rollback()
            self.assertEqual(eligible(),[(old,),(modern,)])
            self.assertEqual(stamp(),before)
            db.execute("UPDATE images SET scanned_at_ms=201 WHERE image_id=?",(old,));db.commit()
            db.execute("UPDATE images SET scanned_at_ms=200 WHERE image_id=?",(old,))
            self.assertEqual(eligible(),[(old,),(modern,)])
            self.assertEqual(stamp(),before+2)

    def test_registered_collection_membership_and_metadata_are_paged_in_sql(self):
        for order in ["Collection order","Name A–Z","Name Z–A","Newest first","Oldest first","Largest first","Smallest first"]:
            with self.subTest(order=order),self.population() as db:
                db.executescript("CREATE TABLE originals(sha256 TEXT,byte_length INTEGER,mime TEXT);CREATE TABLE locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT,source_kind TEXT,account_key TEXT,origin_key TEXT);CREATE TABLE collection_members(collection_id TEXT,sha256 TEXT,added_at INTEGER,selected_location INTEGER);")
                expected=[]
                for id,name,size,_ in db.execute("SELECT image_id,filename,size_bytes,modified_at_ms FROM images").fetchall():
                    sha=f"{id:064x}";length=abs(size or 1)+1
                    db.execute("INSERT INTO originals VALUES(?,?,?)",(sha,length,"image/png"))
                    db.execute("INSERT INTO locations VALUES(?,?,?,?,?,NULL)",(id,sha,name,"device",""))
                    member=id%5!=0;added=1_800_000_000_000+(id%13)
                    db.execute("INSERT INTO collection_members(collection_id,sha256,added_at) VALUES(?,?,?)",("set" if member else "other",sha,added))
                    if member:expected.append((id,sha,name,"image/png","device","",length,added,None))
                # Another proven location of the same original is not another
                # collection item and must not change its canonical minimum ID.
                db.execute("INSERT INTO locations SELECT id+10000,sha256,'Other location',source_kind,account_key,origin_key FROM locations WHERE id=9000000001")
                result=[];after=0;anchor=None
                while True:
                    sql,*args=self.query(order,after=after,limit=17,anchor=anchor,operation="registry-page")
                    page=db.execute(sql,args).fetchall();result+=page
                    if len(page)<17:break
                    last=page[-1];after=last[0];anchor=(last[2],last[6],0,last[7],last[1])
                fold=lambda s:s.translate(str.maketrans("ABCDEFGHIJKLMNOPQRSTUVWXYZ","abcdefghijklmnopqrstuvwxyz"))
                if order=="Collection order":expected.sort(key=lambda r:(r[7],r[1]))
                elif order=="Name Z–A":
                    expected.sort(key=lambda r:r[0]);expected.sort(key=lambda r:fold(r[2]),reverse=True)
                else:
                    expected.sort(key=lambda r:(((-r[6] if order=="Largest first" else r[6]),) if order in ["Largest first","Smallest first"] else ())+(fold(r[2]),r[0]))
                self.assertEqual(expected,result)

    def test_disconnected_stale_and_filtered_aliases_do_not_consume_the_page(self):
        with self.population() as db:
            db.executescript("CREATE TABLE originals(sha256 TEXT,byte_length INTEGER,mime TEXT);CREATE TABLE locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT,source_kind TEXT,account_key TEXT,origin_key TEXT);CREATE TABLE collection_members(collection_id TEXT,sha256 TEXT,added_at INTEGER,selected_location INTEGER);")
            for i in range(1,7):
                sha=f"{i:064x}"
                db.execute("INSERT INTO originals VALUES(?,12,'image/png')",(sha,))
                db.execute("INSERT INTO collection_members(collection_id,sha256,added_at) VALUES('set',?,?)",(sha,i))
                account="connected" if i in (1,3,4,6) else "disconnected"
                origin=hashlib.sha256(f"terabox:{account}:{i}".encode()).hexdigest()
                db.execute("INSERT INTO locations VALUES(?,?,'outdated','cloud-verified',?,?)",(i,sha,account,origin))
                db.execute("INSERT INTO remote_locations VALUES(?,?,?,12,'abc',?)",(sha,account,99 if i==1 else i,int(i==5)))
                db.execute("INSERT INTO remote_content_proofs VALUES(?,?,?,12,?)",(sha,account,99 if i==1 else i,"changed" if i==3 else "abc"))
            db.execute("INSERT INTO locations SELECT 99,sha256,'actual','device','',NULL FROM locations WHERE id=4")
            sql,*args=self.query(limit=2,operation="registry-page")
            self.assertEqual([4,5],[r[0] for r in db.execute(sql,args)])
            sql,*args=self.query(name="actual",operation="registry-page")
            self.assertEqual([99],[r[0] for r in db.execute(sql,args)])
            db.execute("INSERT INTO local_evictions SELECT sha256 FROM locations WHERE id=5")
            sql,*args=self.query(limit=2,operation="registry-page")
            self.assertEqual([4,6],[r[0] for r in db.execute(sql,args)])

    def test_selected_membership_uses_only_its_exact_location_even_when_an_earlier_alias_matches(self):
        with self.population() as db:
            db.executescript("CREATE TABLE originals(sha256 TEXT,byte_length INTEGER,mime TEXT);CREATE TABLE locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT,source_kind TEXT,account_key TEXT,origin_key TEXT);CREATE TABLE collection_members(collection_id TEXT,sha256 TEXT,added_at INTEGER,selected_location INTEGER);")
            sha="c"*64
            db.execute("INSERT INTO originals VALUES(?,12,'image/png')",(sha,))
            db.execute("INSERT INTO locations VALUES(1,?,'earlier','device','','')",(sha,))
            db.execute("INSERT INTO locations VALUES(2,?,'selected','device','','')",(sha,))
            db.execute("INSERT INTO collection_members VALUES('set',?,55,2)",(sha,))
            sql,*args=self.query(operation="registry-page")
            self.assertEqual([2],[r[0] for r in db.execute(sql,args)])
            db.execute("UPDATE locations SET display_name='renamed' WHERE id=2")
            self.assertEqual('renamed',db.execute(sql,args).fetchone()[2])
            db.execute("DELETE FROM locations WHERE id=2")
            self.assertIsNone(db.execute(sql,args).fetchone())
            self.assertEqual((55,2),db.execute("SELECT added_at,selected_location FROM collection_members").fetchone())

    def test_registry_collection_frontier_is_additive_and_atomic(self):
        with sqlite3.connect(":memory:") as db:
            tables=["locations","originals","collection_members","file_ratings","remote_locations","remote_content_proofs","playback_progress","reading_progress","cloud_progress","device_progress","content_relations","local_evictions","publication_staging"]
            for table in tables:
                extra=",collection_id TEXT,added_at INTEGER,sha256 TEXT" if table=="collection_members" else ""
                db.execute("CREATE TABLE "+table+"(value TEXT"+extra+")")
            for sql in self.query(operation="registry-revision"):db.execute(sql)
            db.commit();before=db.execute("SELECT epoch,revision FROM collection_view_revision").fetchone()
            for table in tables:
                db.execute("INSERT INTO "+table+"(value) VALUES('kept')")
                self.assertEqual(before[1]+1,db.execute("SELECT revision FROM collection_view_revision").fetchone()[0])
                db.rollback();self.assertEqual(before,db.execute("SELECT epoch,revision FROM collection_view_revision").fetchone())

    def test_removed_page_tail_rewinds_to_the_last_surviving_membership_without_touching_originals(self):
        for order in ["Collection order","Name A–Z","Name Z–A","Largest first","Smallest first"]:
            with self.subTest(order=order),self.population() as db:
                db.executescript("CREATE TABLE originals(sha256 TEXT,byte_length INTEGER,mime TEXT);CREATE TABLE locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT,source_kind TEXT,account_key TEXT,origin_key TEXT);CREATE TABLE collection_members(collection_id TEXT,sha256 TEXT,added_at INTEGER,selected_location INTEGER);")
                for id,name,size,_ in db.execute("SELECT image_id,filename,size_bytes,modified_at_ms FROM images").fetchall():
                    sha=f"{id:064x}"
                    db.execute("INSERT INTO originals VALUES(?,?,?)",(sha,abs(size or 1)+1,"image/png"))
                    db.execute("INSERT INTO locations VALUES(?,?,?,?,?,NULL)",(id,sha,name,"device",""))
                    db.execute("INSERT INTO collection_members(collection_id,sha256,added_at) VALUES('set',?,?)",(sha,id%9))
                sql,*args=self.query(order,limit=17,operation="registry-page");loaded=db.execute(sql,args).fetchall()
                removed={loaded[0][1],loaded[-1][1]}
                db.executemany("DELETE FROM collection_members WHERE collection_id='set' AND sha256=?",[(s,) for s in removed])
                surviving=[r for r in loaded if r[1] not in removed];found=list(surviving)
                last=surviving[-1];after=last[0];anchor=(last[2],last[6],0,last[7],last[1])
                while True:
                    sql,*args=self.query(order,after=after,limit=17,anchor=anchor,operation="registry-page")
                    page=db.execute(sql,args).fetchall();found+=page
                    if len(page)<17:break
                    last=page[-1];after=last[0];anchor=(last[2],last[6],0,last[7],last[1])
                self.assertEqual(515,len(found));self.assertEqual(515,len({r[0] for r in found}))
                self.assertTrue(all(r[1] not in removed for r in found))
                self.assertEqual(517,db.execute("SELECT count(*) FROM originals").fetchone()[0])
                self.assertEqual(517,db.execute("SELECT count(*) FROM locations").fetchone()[0])


if __name__=="__main__":unittest.main()
