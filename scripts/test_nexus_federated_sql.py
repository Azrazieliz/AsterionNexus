#!/usr/bin/env python3
"""Compile actual source SQL assembly and execute it against SQLite/FTS4."""
import base64
import pathlib
import shutil
import sqlite3
import subprocess
import tempfile
import unicodedata
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/com/asterion/nexus"
CORE = ROOT / "rounder/src/main/java/com/openlocal/office/core"
HARNESS = r'''
package com.openlocal.office.core;
import com.asterion.nexus.NexusCjkTerms;
import java.io.*;
import java.util.*;
public class FederatedSqlHarness {
  static class android {static class os {static class Build {static class VERSION {static final int SDK_INT=30;}}}}
  static class SQLiteDatabase{List<String> statements=new ArrayList<>();void execSQL(String sql){statements.add(sql);}}
  /* MIGRATION */
  /* BOOK_QUERY_HELPERS */
  static class Query{String sql;List<String> args;Query(String s,List<String>a){sql=s;args=a;}}
  static final int PAGE=96;
  static String decode(String s){return new String(Base64.getDecoder().decode(s),java.nio.charset.StandardCharsets.UTF_8);}
  static String encode(String s){return Base64.getEncoder().encodeToString(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
  static String escapeLike(String s){return FgFilenameSearch.escapeLike(s);}
  static Query registry(String query,int offset,int limit,String order,String literalName,Long minimum,Long maximum){
    boolean deviceOnly=true;String category="All";
    /* REGISTRY */
    return new Query(/* REGISTRY_SQL */,arguments);
  }
  static Query device(String phrase,int offset,String order,String literalName,Long minimum,Long maximum){
    String root="fixture",filter="all";int gen=1;
    /* DEVICE */
    return new Query(sql,args);
  }
  static Query cloud(String text,int offset,String order,String filename,Long minimum,Long maximum){
    String scope="fixture",category="all";int gen=1,LIMIT=96;boolean affected=false;
    /* CLOUD */
    return new Query(sql,params);
  }
  static Query book(String query,int offset,int limit,String order,String literalName,Long minimum,Long maximum){
    String sanitized=query.trim(),escaped="\""+sanitized.replace("\"","\"\"")+"\"";
    boolean cjk=NexusCjkTerms.contains(sanitized);
    /* BOOK */
    return new Query(sql,args);
  }
  public static void main(String[] args)throws Exception{
    BufferedReader in=new BufferedReader(new InputStreamReader(System.in));String line;
    while((line=in.readLine())!=null){
      String[] p=line.split("\t",-1);for(int i=1;i<p.length;i++)p[i]=decode(p[i]);
      if(p[0].equals("migration") || p[0].equals("boundary-schema") || p[0].equals("native-schema")){
        SQLiteDatabase db=new SQLiteDatabase();
        if(p[0].equals("migration"))new FederatedSqlHarness().addV5(db);
        else if(p[0].equals("native-schema"))NexusDocumentTextIndex.install(db);
        else NexusPlainBoundary.install(db);
        System.out.println(String.join("\t",db.statements.stream().map(FederatedSqlHarness::encode).toArray(String[]::new)));continue;
      }
      Long minimum=p[4].isEmpty()?null:Long.valueOf(p[4]),maximum=p[5].isEmpty()?null:Long.valueOf(p[5]);
      Query q=p[0].equals("registry")?registry(p[2],Integer.parseInt(p[6]),Integer.parseInt(p[7]),p[1],p[3],minimum,maximum):
        p[0].equals("device")?device(p[2],Integer.parseInt(p[6]),p[1],p[3],minimum,maximum):
        p[0].equals("cloud")?cloud(p[2],Integer.parseInt(p[6]),p[1],p[3],minimum,maximum):
        book(p[2],Integer.parseInt(p[6]),Integer.parseInt(p[7]),p[1],p[3],minimum,maximum);
      System.out.print(encode(q.sql));for(String arg:q.args)System.out.print("\t"+encode(arg));System.out.println();
    }
  }
}
'''


class FederatedSqlTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        registry=(APP / "NexusRegistry.java").read_text()
        # Creator now has an independent keyset query using the same
        # matching predicate. Extract the actual ordinary offset search,
        # not its earlier Creator viewport.
        registry_method=registry.index("private List<Item> searchPage(String query,long offset,int limit,String category,boolean deviceOnly,String order,")
        start=registry.index("        String needle=FgFilenameSearch.needle(query);",registry_method)
        end=registry.index("        ArrayList<Item> found=",start)
        sqlstart=registry.index('"SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "',end)
        sqlend=registry.index(",\n            arguments.toArray",sqlstart)
        device=(CORE / "FgSearchIndex.java").read_text()
        devstart=device.index('                    FgFilenameSearch.Field column=')
        endtoken='                    args.add(Integer.toString(Math.max(0,offset)));'
        devend=device.index(endtoken,devstart)+len(endtoken)
        cloud=(CORE / "FgTeraboxSearchIndex.java").read_text()
        cloudstart=cloud.index('                    ArrayList<String> params=new ArrayList<>();',cloud.index('boolean affected="affected".equals(category)'))
        cloudendtoken='                    params.add(Integer.toString(Math.max(0,offset)));'
        cloudend=cloud.index(cloudendtoken,cloudstart)+len(cloudendtoken)
        book=(APP / "NexusBookIndex.java").read_text()
        bookstart=book.index('        boolean metadata=!order.equals("Relevance")')
        token='        args.add(Integer.toString(limit));args.add(Integer.toString(offset));'
        bookend=book.index(token,bookstart)+len(token)
        migrationstart=book.index('        private void addV5(SQLiteDatabase db){')
        migrationend=book.index('        private void addV4(',migrationstart)
        code=HARNESS.replace("/* REGISTRY */",registry[start:end]).replace("/* REGISTRY_SQL */",registry[sqlstart:sqlend])
        code=code.replace("/* DEVICE */",device[devstart:devend]).replace("/* BOOK */",book[bookstart:bookend])
        code=code.replace("/* CLOUD */",cloud[cloudstart:cloudend])
        code=code.replace("/* MIGRATION */",book[migrationstart:migrationend])
        # Include the exact current reader SQL helpers and boundary schema;
        # do not reimplement or stub the production predicates.
        helpers_start=book.index('    static String matchedColumns(boolean oneChapter)')
        helpers_end=book.index('    public Anchor resolveHit(',helpers_start)
        passage_start=book.index('    static String passageQuery(')
        passage_end=book.index('    public List<Hit> searchPage(String phrase,int offset,int limit,String order',passage_start)
        boundary=(APP/"NexusPlainBoundary.java").read_text()
        limit=boundary[boundary.index('    static final int LIMIT='):boundary.index('    private static final int SIDE=')]
        install=boundary[boundary.index('    static void install('):boundary.index('    private static final String LINK=')]
        link=boundary[boundary.index('    private static final String LINK='):boundary.index('    /** Update either neighbor')]
        union=boundary[boundary.index('    static String union('):boundary.index('    private static String fold(')]
        # Native projected documents and spreadsheet coordinates now gate
        # ordinary indexed hits. Extract their real additive schema methods
        # rather than providing empty or permissive substitutes.
        spreadsheet=(APP/"NexusSpreadsheetTextIndex.java").read_text()
        grid_install=spreadsheet[spreadsheet.index("    static void install("):spreadsheet.index("    record Cell(")]
        document=(APP/"NexusDocumentTextIndex.java").read_text()
        document_install=document[document.index("    static void install("):document.index("    record Binding(")]
        code=code.replace("/* BOOK_QUERY_HELPERS */",
            book[helpers_start:helpers_end]+book[passage_start:passage_end]+
            "static final class NexusSpreadsheetTextIndex {\n"+grid_install+"}\n"+
            "static final class NexusDocumentTextIndex {\n"+document_install+"}\n"+
            "static final class NexusPlainBoundary {\n"+limit+install+link+union+"}\n")
        cls.temp=tempfile.TemporaryDirectory(); harness=pathlib.Path(cls.temp.name)/"FederatedSqlHarness.java";harness.write_text(code)
        compiler=["javac"] if shutil.which("javac") else ["java","com.sun.tools.javac.Main"]
        # The extracted cloud query shares the real package-private MIME
        # filter; keep its production visibility rather than stubbing it.
        production=[CORE/name for name in ("FgDirectoryOrder.java","FgFilenameSearch.java","FgTeraboxVideoFormats.java")]
        subprocess.run(compiler+["-d",cls.temp.name,*map(str,production),str(APP/"NexusCjkTerms.java"),str(harness)],check=True)
        cls.java=subprocess.Popen(["java","-cp",cls.temp.name,"com.openlocal.office.core.FederatedSqlHarness"],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)

    @classmethod
    def tearDownClass(cls):
        cls.java.stdin.close();cls.java.wait(timeout=10);cls.java.stdout.close();cls.temp.cleanup()

    def query(self,kind,order="Relevance",phrase="needle",name="",minimum="",maximum="",offset=0,limit=64):
        values=[order,phrase,name,minimum,maximum,offset,limit]
        self.java.stdin.write("\t".join([kind]+[base64.b64encode(str(x).encode()).decode() for x in values])+"\n");self.java.stdin.flush()
        return [base64.b64decode(v).decode() for v in self.java.stdout.readline().strip().split("\t")]

    @staticmethod
    def install_fold(db):
        db.create_function("nexus_fold_name",1,lambda text: unicodedata.normalize("NFKC",text or "").lower().replace("ς","σ"))

    def population(self):
        db=sqlite3.connect(":memory:")
        self.install_fold(db)
        db.executescript("""
          CREATE TABLE originals(sha256 TEXT PRIMARY KEY,byte_length INTEGER,mime TEXT);
          CREATE TABLE locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT,source_kind TEXT,account_key TEXT,created_at INTEGER);
          CREATE TABLE publication_staging(sha256 TEXT);CREATE TABLE local_evictions(sha256 TEXT);
          CREATE TABLE files(root TEXT,generation INTEGER,doc TEXT,name TEXT,lookup TEXT,mime TEXT,kind TEXT,folder INTEGER,size INTEGER,modified INTEGER,parent_path TEXT);
          CREATE TABLE objects(scope TEXT,generation INTEGER,path TEXT,name TEXT,needle TEXT,kind TEXT,folder INTEGER,size INTEGER,modified INTEGER,parent TEXT,listing_page INTEGER,preview_missing INTEGER,fs_id INTEGER,checksum TEXT);
          CREATE TABLE preview_marks(scope TEXT,path TEXT,marked INTEGER);
          CREATE TABLE books(sha TEXT PRIMARY KEY,title TEXT,updated INTEGER,mime TEXT,chapter_count INTEGER,source_location INTEGER);
          CREATE TABLE chapters(rowid INTEGER PRIMARY KEY,sha TEXT,chapter INTEGER,title TEXT,cjk_ready INTEGER,cjk_full INTEGER,declared_title INTEGER,source_method TEXT NOT NULL DEFAULT 'legacy_text');
          CREATE VIRTUAL TABLE book_text USING fts4(chapter_id,title,body,tokenize=unicode61);
          CREATE VIRTUAL TABLE book_cjk USING fts4(terms,tokenize=unicode61);
          ATTACH ':memory:' AS registry;
          CREATE TABLE registry.originals(sha256 TEXT PRIMARY KEY,byte_length INTEGER,mime TEXT);
          CREATE TABLE registry.locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT);
        """)
        for sql in self.query("boundary-schema"):db.execute(sql)
        for sql in self.query("native-schema"):db.execute(sql)
        self.samples=[]
        for i in range(317):
            sha=f"{i:064x}"; name=["Same needle","same needle","Z needle","100%_needle","Α needle","α needle"][i%6]
            size=[1,7,10000000000][(i//6)%3];kind="cloud-verified" if i%17==0 else "device";modified=[0,1700000000000,1700000001000][i%3]
            self.samples.append((i,sha,name,size,kind,modified))
            db.execute("INSERT INTO originals VALUES(?,?,?)",(sha,size,"text/plain"))
            db.execute("INSERT INTO locations VALUES(?,?,?,?,?,?)",(i+1,sha,name,kind,"",i%20))
            db.execute("INSERT INTO registry.originals VALUES(?,?,?)",(sha,size,"text/plain"))
            db.execute("INSERT INTO registry.locations VALUES(?,?,?)",(i+1,sha,name))
            db.execute("INSERT INTO books VALUES(?,?,?,?,?,?)",(sha,"Outdated title",i,"text/plain",1,i+1))
            db.execute("INSERT INTO chapters(rowid,sha,chapter,title,cjk_ready,cjk_full,declared_title) VALUES(?,?,?,?,0,0,NULL)",(i+1,sha,0,"Chapter"))
            db.execute("INSERT INTO book_text(docid,chapter_id,title,body) VALUES(?,?,?,?)",(i+1,i+1,"Chapter","needle 日本髪"))
            db.execute("INSERT INTO files VALUES('fixture',1,?,?,?,?,?,?,?,?,?)",(f"{i:019}",name,name.lower(),"text/plain","document",0,[-1,0,7,10000000000][i%4],modified,"Folder"))
            db.execute("INSERT INTO objects VALUES('fixture',1,?,?,?,'document',0,?,?,'/',1,0,?,?)",(f"/{i}",name,name.lower(),size,modified,i+1,f"{i:032x}"))
        db.commit();return db

    def test_cloud_query_carries_exact_identity_and_checksum(self):
        with self.population() as db:
            db.execute("UPDATE objects SET name='Single witness',fs_id=? WHERE path='/1'",(9007199254740993,))
            sql,*args=self.query("cloud",phrase="witness")
            rows=db.execute(sql,args).fetchall()
            self.assertEqual([(9007199254740993,f"{1:032x}")],[(r[10],r[11]) for r in rows])

    def test_one_character_cloud_query_finds_an_exact_original_outside_the_open_folder(self):
        with self.population() as db:
            db.execute("UPDATE objects SET path='/album/雪景.jpeg', parent='/album', name='雪景.jpeg',fs_id=9007199254740993 WHERE path='/1'")
            db.execute("UPDATE objects SET path='/album/𠮷田.jpeg', parent='/album', name='𠮷田.jpeg',fs_id=9007199254740994 WHERE path='/2'")
            # These catalogue rows must not be used by the selected account/generation.
            db.execute("UPDATE objects SET scope='unselected', name='雪' WHERE path='/3'")
            db.execute("UPDATE objects SET generation=2, name='雪' WHERE path='/4'")
            for term,path,identity in (("雪","/album/雪景.jpeg",9007199254740993),("𠮷","/album/𠮷田.jpeg",9007199254740994)):
                sql,*args=self.query("cloud",phrase=term)
                rows=db.execute(sql,args).fetchall()
                self.assertEqual([(path,identity)],[(r[0],r[10]) for r in rows])

    def test_one_cjk_word_in_private_book_uses_index_and_exact_saved_location(self):
        with self.population() as db:
            body_sha = self.samples[1][1]
            title_sha = self.samples[3][1]
            db.execute("INSERT INTO registry.locations VALUES(?,?,?)", (990, body_sha, "Chosen original.txt"))
            db.execute("UPDATE books SET source_location=990 WHERE sha=?", (body_sha,))
            db.execute("UPDATE book_text SET body='庭に猫がいる' WHERE docid=2")
            db.execute("UPDATE books SET mime='application/epub+zip' WHERE sha=?", (title_sha,))
            db.execute("UPDATE chapters SET title='猫の町', declared_title=1 WHERE rowid=4")
            db.execute("UPDATE chapters SET title='猫', declared_title=0 WHERE rowid=5")
            # Include a stale posting and a synthetic section label. The
            # production literal evidence checks must still reject both.
            for rowid in (2, 3, 4, 5):
                db.execute("UPDATE chapters SET cjk_ready=1,cjk_full=1 WHERE rowid=?", (rowid,))
                db.execute("INSERT INTO book_cjk(docid,terms) VALUES(?, 'c732b')", (rowid,))
            rows = []
            for offset in range(3):
                sql,*args = self.query("book", phrase="猫", offset=offset, limit=1)
                rows += db.execute(sql,args).fetchall()
            self.assertEqual([(title_sha, "猫の町", 4), (body_sha, "庭に猫がいる", 990)],
                             [(row[0], row[3], row[5]) for row in rows])

    def test_unicode_literal_and_partitioned_words_match_old_indexes_without_reindex(self):
        # lookup / needle columns deliberately retain their old values.
        with self.population() as db:
            target="Ｅ́pisode_07% #１"
            db.execute("UPDATE files SET name=? WHERE doc=?",(target,f"{1:019}"))
            db.execute("UPDATE objects SET name=? WHERE path='/1'",(target,))
            db.execute("UPDATE locations SET display_name=? WHERE id=2",(target,))
            db.execute("UPDATE registry.locations SET display_name=? WHERE id=2",(target,))
            for kind in ("device","registry","cloud","book"):
                phrase="needle" if kind=="book" else "épisode 07"
                for order in ("Relevance","Name A–Z","Largest first"):
                    sql,*args=self.query(kind,order,phrase,"e\u0301pisode_07% #1")
                    rows=db.execute(sql,args).fetchall()
                    self.assertEqual(1,len(rows),(kind,order))
                    self.assertEqual(target,rows[0][2 if kind=="registry" else 1])
                    sql,*args=self.query(kind,order,phrase,"épisode%07_")
                    self.assertEqual([],db.execute(sql,args).fetchall())
                if kind!="book":
                    sql,*args=self.query(kind,phrase="07_")
                    self.assertEqual([],db.execute(sql,args).fetchall())

    def test_long_query_preserves_all_terms_without_sqlite_variable_or_expression_overflow(self):
        terms=[chr(0x4e00+i) for i in range(1200)]
        query=" ".join(terms); present="_".join(terms); absent=present.replace(terms[1150],"")
        with self.population() as db:
            for index,name in ((1,present),(2,absent)):
                db.execute("UPDATE files SET name=? WHERE doc=?",(name,f"{index:019}"))
                db.execute("UPDATE objects SET name=? WHERE path=?",(name,f"/{index}"))
                db.execute("UPDATE locations SET display_name=? WHERE id=?",(name,index+1))
            for kind in ("device","registry","cloud"):
                sql,*args=self.query(kind,phrase=query)
                self.assertIn("WITH RECURSIVE nxs_terms",sql)
                self.assertLess(len(args),24)
                rows=db.execute(sql,args).fetchall()
                self.assertEqual(1,len(rows),kind)
                self.assertEqual(present,rows[0][2 if kind=="registry" else 1])

    def test_targeted_cloud_refresh_can_settle_without_a_global_baseline(self):
        cloud=(CORE / "FgTeraboxSearchIndex.java").read_text()
        targeted=cloud.split("public boolean refreshRetainedDirectory(",1)[1]
        targeted_sql=targeted.split('db.execSQL("UPDATE accounts SET building=0',1)[1].split('"',1)[0]
        scanner=cloud.split("// A targeted directory check does not renew global freshness.",1)[1]
        baseline_sql=scanner.split('db.execSQL("UPDATE accounts SET building=0',1)[1].split('"',1)[0]
        prefix="UPDATE accounts SET building=0"
        with sqlite3.connect(":memory:") as db:
            db.execute("CREATE TABLE accounts(scope TEXT PRIMARY KEY,active INTEGER,building INTEGER,error TEXT,completed_at INTEGER,scan_retry_at INTEGER)")
            db.execute("INSERT INTO accounts VALUES('one',7,7,'Retry pending',0,1),('another',7,7,'Retry pending',0,1)")
            db.execute(prefix+targeted_sql,("one",7))
            self.assertEqual((7,0,0),db.execute("SELECT active,building,completed_at FROM accounts WHERE scope='one'").fetchone())
            self.assertEqual((7,7,0),db.execute("SELECT active,building,completed_at FROM accounts WHERE scope='another'").fetchone())
            db.execute("UPDATE accounts SET building=7 WHERE scope='one'")
            db.execute(prefix+baseline_sql,(1234,"one",7))
            self.assertEqual((7,0,1234),db.execute("SELECT active,building,completed_at FROM accounts WHERE scope='one'").fetchone())

    def test_device_and_registered_filters_apply_before_offset_and_limit(self):
        for kind in ["device","registry"]:
            for order in ["Relevance","Name A–Z","Name Z–A","Largest first","Smallest first","Newest first","Oldest first"]:
                with self.subTest(kind=kind,order=order),self.population() as db:
                    allrows=[];offset=0
                    while True:
                        sql,*args=self.query(kind,order,name="100%_",minimum=0,maximum=10000000000,offset=offset,limit=11)
                        page=db.execute(sql,args).fetchall();allrows.extend(page);offset+=len(page)
                        if len(page)<(97 if kind=="device" else 11):break
                    expected=[x for x in self.samples if "100%_" in x[2] and (kind!="registry" or x[4]!="cloud-verified")]
                    self.assertEqual(len(expected),len(allrows))
                    self.assertTrue(all("100%_" in r[1 if kind=="device" else 2] for r in allrows))
                    self.assertEqual(len(allrows),len({r[0] for r in allrows}))
                    if order=="Largest first":self.assertEqual(sorted([r[5 if kind=="device" else 6] for r in allrows],reverse=True),[r[5 if kind=="device" else 6] for r in allrows])

    def test_default_text_hits_use_the_indexed_copy_before_sort_and_limit(self):
        with self.population() as db:
            i,sha,title,*_=self.samples[-1]
            db.execute("INSERT INTO registry.locations VALUES(?,?,?)",(990,sha,"Chosen needle"))
            db.execute("UPDATE books SET source_location=990 WHERE sha=?",(sha,))
            def hits(name="",phrase="needle"):
                sql,*args=self.query("book",phrase=phrase,name=name,limit=1)
                return [(row[0],row[1],row[5]) for row in db.execute(sql,args)]
            self.assertEqual([(sha,"Chosen needle",990)],hits())
            self.assertEqual([(sha,"Chosen needle",990)],hits("needle","日本髪"))
            self.assertEqual([(sha,title,i+1)],hits(title))
            db.execute("DELETE FROM registry.locations WHERE id=990")
            self.assertNotEqual(sha,hits()[0][0])
            self.assertEqual([(sha,title,i+1)],hits(title))
            db.execute("UPDATE books SET source_location=NULL,title=? WHERE sha=?",(title,sha))
            db.execute("INSERT INTO registry.locations VALUES(?,?,?)",(991,sha,"Other"))
            self.assertEqual([(sha,title,i+1)],hits())
            db.execute("UPDATE registry.locations SET display_name=? WHERE id=991",(title,))
            self.assertNotEqual(sha,hits()[0][0])

    def test_text_metadata_join_uses_current_names_and_original_extents(self):
        for phrase in ["needle","日本髪"]:
            for order in ["Relevance","Name A–Z","Name Z–A","Largest first","Smallest first","Newest first","Oldest first"]:
                with self.subTest(phrase=phrase,order=order),self.population() as db:
                    found=[];offset=0
                    while True:
                        sql,*args=self.query("book",order,phrase,"100%_",7,10000000000,offset,9)
                        page=db.execute(sql,args).fetchall();found+=page;offset+=len(page)
                        if len(page)<9:break
                    expected=[x for x in self.samples if "100%_" in x[2] and x[3]>=7]
                    self.assertEqual(len(expected),len(found));self.assertTrue(all("100%_" in r[1] for r in found))
                    self.assertEqual(len(found),len({r[0] for r in found}))

    def test_additive_book_revision_is_transactional_and_preserves_searchable_text(self):
        with self.population() as db:
            before=db.execute("SELECT count(*) FROM book_text").fetchone()[0]
            for sql in self.query("migration"):db.execute(sql)
            db.commit();stamp=db.execute("SELECT epoch,revision FROM book_search_revision").fetchone()
            db.execute("UPDATE chapters SET title='Changed' WHERE rowid=1")
            self.assertEqual(stamp[1]+1,db.execute("SELECT revision FROM book_search_revision").fetchone()[0])
            db.rollback();self.assertEqual(stamp,db.execute("SELECT epoch,revision FROM book_search_revision").fetchone())
            self.assertEqual(before,db.execute("SELECT count(*) FROM book_text WHERE book_text MATCH 'needle'").fetchone()[0])

    def test_native_projection_requires_exact_ready_source_and_grid_coordinate(self):
        with self.population() as db:
            sha=self.samples[1][1]
            db.execute("UPDATE chapters SET source_method='native_projection_v1' WHERE rowid=2")
            db.execute("UPDATE book_text SET body='unique native projection witness' WHERE docid=2")
            db.execute("INSERT INTO registry.locations VALUES(?,?,?)",(990,sha,"Alternate copy.txt"))
            def result(name=""):
                sql,*args=self.query("book",phrase="unique native projection witness",name=name)
                return [(r[0],r[5]) for r in db.execute(sql,args)]
            self.assertEqual([],result())
            db.execute("INSERT INTO native_document_index(sha,location,scope,profile,ready) VALUES(?,2,'owner','native_projection_v1:grid_xlsx',0)",(sha,))
            self.assertEqual([],result())
            db.execute("UPDATE native_document_index SET ready=1 WHERE sha=?",(sha,))
            self.assertEqual([],result())  # no exact grid cell yet
            db.execute("INSERT INTO native_grid_locations(sha,chapter,sheet,sheet_name,r,c,field,part,start_cp,points,body_sha) VALUES(?,0,1,'Sheet 1',1,1,'value',0,1,32,?)",(sha,'a'*64))
            self.assertEqual([(sha,2)],result())
            self.assertEqual([],result("Alternate"))
            db.execute("UPDATE native_document_index SET location=990 WHERE sha=?",(sha,))
            self.assertEqual([],result())  # alternate proof never binds selected source
            db.execute("UPDATE books SET source_location=990 WHERE sha=?",(sha,))
            self.assertEqual([(sha,990)],result())

    def test_metadata_attachment_is_read_only_without_changing_live_writer_wal(self):
        with self.population() as source,tempfile.TemporaryDirectory() as directory:
            bookpath=pathlib.Path(directory)/"book.sqlite";registrypath=pathlib.Path(directory)/"registry.sqlite"
            with sqlite3.connect(bookpath) as books,sqlite3.connect(registrypath) as registry:
                source.backup(books);source.backup(registry)
                self.assertEqual("wal",books.execute("PRAGMA journal_mode=WAL").fetchone()[0])
                self.assertEqual("wal",registry.execute("PRAGMA journal_mode=WAL").fetchone()[0])
                reader=sqlite3.connect(bookpath.as_uri()+"?mode=ro",uri=True)
                try:
                    self.install_fold(reader)
                    reader.execute("ATTACH DATABASE ? AS registry",(registrypath.as_uri()+"?mode=ro",))
                    sql,*args=self.query("book","Largest first","needle","100%_",7,10000000000)
                    rows=reader.execute(sql,args).fetchall();self.assertGreater(len(rows),0)
                    with self.assertRaises(sqlite3.OperationalError):reader.execute("UPDATE books SET updated=updated+1")
                    books.execute("UPDATE books SET updated=updated+1");books.commit()
                    self.assertEqual("wal",books.execute("PRAGMA journal_mode").fetchone()[0])
                    self.assertEqual("wal",registry.execute("PRAGMA journal_mode").fetchone()[0])
                finally:reader.close()


if __name__=="__main__":unittest.main()
