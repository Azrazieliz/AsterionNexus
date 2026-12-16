package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Isolated Android FTS4 fixture; no owner books or provider connections. */
public final class NexusIndexedPhraseFixture {
    private static void check(boolean value){if(!value)throw new AssertionError("Book phrase projection");}

    private static Cursor query(SQLiteDatabase db,String phrase,boolean oneChapter){
        String escaped="\""+phrase+"\"";
        String sql=NexusBookIndex.matchedColumns(oneChapter)+
            "SELECT preferred.field,offsets(book_text),snippet(book_text,'','','…',preferred.field,36) "+
            "FROM book_text JOIN preferred ON preferred.chapter_row=book_text.docid "+
            "JOIN chapters c ON book_text.docid=c.rowid JOIN books b ON c.sha=b.sha "+
            "WHERE book_text MATCH ?"+NexusBookIndex.READER_FIELD;
        return db.rawQuery(sql,oneChapter?
            new String[]{escaped,"a","0",escaped,"a","0",escaped}:new String[]{escaped,escaped,escaped});
    }

    private static Cursor spans(SQLiteDatabase db,String text){
        boolean cjk=NexusCjkTerms.contains(text);
        String literal="\""+text+"\"";
        ArrayList<String> args=new ArrayList<>(cjk?List.of(text,text,NexusCjkTerms.query(text),text,text):
            List.of(literal,literal,literal));
        String sql=NexusBookIndex.passageQuery(text,cjk,args)+
            "SELECT m.chapter_row,m.passage,m.boundary FROM reader_passages m "+
            "JOIN chapters c ON c.rowid=m.chapter_row ORDER BY c.sha,c.chapter";
        return db.rawQuery(sql,args.toArray(new String[0]));
    }
    private static void boundaries(){
        try(SQLiteDatabase db=SQLiteDatabase.create(null)){
            db.execSQL("CREATE VIRTUAL TABLE book_text USING fts4(chapter_id,title,body,tokenize=unicode61)");
            db.execSQL("CREATE VIRTUAL TABLE book_cjk USING fts4(terms,tokenize=unicode61)");
            db.execSQL("CREATE TABLE books(sha TEXT PRIMARY KEY,mime TEXT,chapter_count INTEGER)");
            db.execSQL("CREATE TABLE book_search_revision(id INTEGER,revision INTEGER)");
            db.execSQL("INSERT INTO book_search_revision VALUES(1,0)");
            db.execSQL("CREATE TABLE chapters(rowid INTEGER PRIMARY KEY,sha TEXT,chapter INTEGER,characters INTEGER,"+
                "title TEXT,coverage TEXT,cjk_ready INTEGER,cjk_full INTEGER,declared_title INTEGER)");
            db.execSQL("INSERT INTO books VALUES('x','text/plain',2),('y','application/epub+zip',2)");
            for(int i=1;i<=4;i++){
                String body=(i%2==1)?"barley tea earlier. 🪶日𠮷":"本語 barley tea";
                String sha=i<=2?"x":"y";
                db.execSQL("INSERT INTO chapters VALUES(?,?,?,?,'','native_text',0,0,NULL)",
                    new Object[]{i,sha,(i-1)%2,body.length()});
                db.execSQL("INSERT INTO book_text(docid,chapter_id,title,body) VALUES(?,?,'',?)",new Object[]{i,i,body});
            }
            NexusPlainBoundary.install(db);
            check(!NexusPlainBoundary.backfill(db,new AtomicBoolean(false)));
            try(Cursor c=spans(db,"𠮷本")){
                check(c.moveToFirst()&&c.getInt(0)==1&&c.getInt(2)==1&&!c.moveToNext());
            }
            var ref=NexusPlainBoundary.resolve(db,"x",0,"𠮷本");
            check(ref!=null&&ref.crossesSection()&&ref.splitUnits()==2&&ref.byteLength()==7);
            var item=new NexusRegistry.Item(834,"x","A.txt","text/plain","document","device",237);
            var signal=new android.os.CancellationSignal();
            var current=NexusBookIndex.inside(db,item,"barley tea",0,2,false,4,signal);
            check(current.size()==2 && current.get(0).chapter==0 && current.get(1).chapter==1);
            check(current.stream().allMatch(hit->hit.location==834 && hit.sha256.equals("x")));
            var earlier=NexusBookIndex.inside(db,item,"barley tea",0,2,true,1,signal);
            check(earlier.size()==1 && earlier.get(0).chapter==1);
            var boundary=NexusBookIndex.inside(db,item,"𠮷本",0,2,false,3,signal);
            check(boundary.size()==1 && NexusReaderFind.same(boundary.get(0),ref,2));
            check(!NexusReaderFind.same(boundary.get(0),ref,1));
            check(NexusBookIndex.inside(db,item,"𠮷本",1,2,false,3,signal).isEmpty());
            signal.cancel();
            try{NexusBookIndex.inside(db,item,"tea",0,2,false,4,signal);throw new AssertionError();}
            catch(android.os.OperationCanceledException stopped){}
            check(ref.byteOffset()=="barley tea earlier. 🪶日".getBytes(StandardCharsets.UTF_8).length);
            try{
                String first=NexusReaderActivity.plainReadingHtml("barley tea earlier. 🪶日𠮷",ref,false,true);
                String second=NexusReaderActivity.plainReadingHtml("本語 barley tea",ref,true,false);
                check(first.contains("column-fill:auto")&&first.contains(">𠮷</mark>"));
                check(!second.contains("column-fill:auto")&&second.contains(">本</mark>語"));
                String inert=NexusReaderActivity.plainReadingHtml("  空白\n\n<script>&",null,false,true);
                check(inert.contains("white-space:pre-wrap")&&inert.contains("  空白\n\n&lt;script&gt;&amp;")&&
                    !inert.contains("<script>"));
            }catch(java.io.IOException e){throw new AssertionError(e);}
            try{
                NexusReaderActivity.plainReadingHtml("wrong page",ref,false,true);
                throw new AssertionError("Mismatched text shown as a search result");
            }catch(java.io.IOException expected){}
            check(NexusPlainBoundary.resolve(db,"y",0,"𠮷本")==null);
            db.execSQL("UPDATE book_text SET body='barley tea earlier. barley ' WHERE docid=1");
            db.execSQL("UPDATE book_text SET body='tea has arrived' WHERE docid=2");
            NexusPlainBoundary.capture(db,2);
            try(Cursor c=spans(db,"barley tea")){
                check(c.moveToFirst()&&c.getInt(0)==1&&c.getInt(2)==0);
                check(c.moveToNext()&&c.getInt(0)==3);
            }
            db.execSQL("UPDATE book_text SET body='A cup of BARLEY ' WHERE docid=1");
            NexusPlainBoundary.capture(db,1);
            try(Cursor c=spans(db,"barley tea")){
                check(c.moveToFirst()&&c.getInt(0)==1&&c.getInt(2)==1);
                check(c.moveToNext()&&c.getInt(0)==3);
            }
            var after=NexusPlainBoundary.resolve(db,"x",0,"barley tea");
            check(after!=null&&after.matched().equals("BARLEY tea"));
            check(NexusPlainBoundary.sectionRange(after,"A cup of BARLEY ",false)[0]==9);
            check(NexusPlainBoundary.sectionRange(after,"tea has arrived",true)[1]==3);
            check(NexusPlainBoundary.sectionRange(after,"edited BARLEY ",false)==null);
            db.execSQL("UPDATE chapters SET title='本の見出し',declared_title=0 WHERE rowid=3");
            try(Cursor c=spans(db,"見出し")){check(!c.moveToFirst());}
            db.execSQL("UPDATE chapters SET declared_title=1 WHERE rowid=3");
            try(Cursor c=spans(db,"見出し")){check(c.moveToFirst()&&c.getInt(0)==3&&!c.moveToNext());}
            db.execSQL("DELETE FROM chapters WHERE rowid=2");
            check(NexusPlainBoundary.resolve(db,"x",0,"barley tea")==null);
        }
    }
    private static void scriptWindows(){
        try(SQLiteDatabase db=SQLiteDatabase.create(null)){
            db.execSQL("CREATE TABLE books(sha TEXT PRIMARY KEY,translation_checked INTEGER)");
            db.execSQL("CREATE TABLE chapters(rowid INTEGER PRIMARY KEY,sha TEXT,cjk_full INTEGER,cjk_ready INTEGER)");
            db.execSQL("INSERT INTO books VALUES('old-full',1),('old-part',1)");
            db.execSQL("INSERT INTO chapters VALUES(2,'old-full',1,1),(3,'old-part',0,1)");
            NexusBookIndex.addScriptEvidence(db);
            try(Cursor c=db.rawQuery("SELECT translation_checked,cjk_ready,script_sample FROM books JOIN chapters USING(sha) ORDER BY chapters.rowid",null)){
                check(c.moveToFirst()&&c.getInt(0)==1&&c.getInt(1)==1&&c.isNull(2));
                check(c.moveToNext()&&c.getInt(0)==0&&c.getInt(1)==0&&c.isNull(2));
            }
            db.execSQL("CREATE VIRTUAL TABLE book_text USING fts4(chapter_id,title,body,tokenize=unicode61)");
            // More than 2 MiB of UTF-8. A supplementary Han at the end of
            // the first 65536-scalar SQL window must join the next scalar.
            StringBuilder body=new StringBuilder();
            for(int i=0;i<65535;i++)body.append('漢');
            body.append("𠀀字");
            for(int i=0;i<680000;i++)body.append('漢');
            body.append("かな한");
            db.execSQL("INSERT INTO book_text(docid,chapter_id,title,body) VALUES(3,3,'',?)",new Object[]{body.toString()});
            check(NexusBookIndex.scanScripts(db,3,new AtomicBoolean(true))==null);
            var actual=NexusBookIndex.scanScripts(db,3,new AtomicBoolean(false));
            check(actual.complete&&actual.text.contains("g20000x5b57")&&actual.scripts.equals("漢か한"));
        }
    }
    private static void bookmarks(){
        try(SQLiteDatabase db=SQLiteDatabase.create(null)){
            db.setForeignKeyConstraintsEnabled(true);
            db.execSQL("CREATE TABLE reader_bookmarks(sha256 TEXT PRIMARY KEY,chapter INTEGER,fraction REAL,updated_at INTEGER,legacy_key TEXT)");
            String sha=NexusOriginalStore.sourceKey("private book");
            String first=NexusOriginalStore.sourceKey("reader-revision:old");
            String next=NexusOriginalStore.sourceKey("reader-revision:new");
            db.execSQL("INSERT INTO reader_bookmarks VALUES(?,2,0.25,1,'legacy')",new Object[]{sha});
            var old=NexusRegistry.readBookmark(db,sha,null);
            check(old.chapter==2&&old.fraction==0.25&&old.layout<0&&old.available(0,3));
            check(NexusRegistry.readBookmark(db,null,first)==null);
            // The dominant page and the leading partially visible page
            // are not always the same. Restore the actual leading offset.
            NexusRegistry.writeBookmark(db,sha,null,new NexusRegistry.Bookmark(7,0.8,2,1,6));
            var comic=NexusRegistry.readBookmark(db,sha,null);
            check(comic.chapter==7&&comic.anchor==6&&comic.layout==1&&comic.fraction==0.8);
            check(comic.available(2,8)&&!comic.available(1,8)&&!comic.available(2,7));
            check(NexusReaderPagePolicy.anchorOffset(comic.fraction,1800)==1440);
            check(NexusReaderPagePolicy.restoreLayout(comic.layout,true)==2);
            try(Cursor c=db.rawQuery("SELECT legacy_key FROM reader_bookmarks",null)){
                check(c.moveToFirst()&&"legacy".equals(c.getString(0)));
            }
            NexusRegistry.writeBookmark(db,null,first,new NexusRegistry.Bookmark(7,0.25,1,2,7));
            check(NexusRegistry.readBookmark(db,null,first).fraction==0.25);
            check(NexusRegistry.readBookmark(db,null,next)==null);
            NexusRegistry.writeBookmark(db,sha,null,new NexusRegistry.Bookmark(3,0.0));
            check(NexusRegistry.readBookmark(db,sha,null).mode==-1);
            check(NexusRegistry.readBookmark(db,null,first).mode==1);
            NexusRegistry.writeBookmark(db,null,next,new NexusRegistry.Bookmark(3,0.875,4,2,3));
            var plain=NexusRegistry.readBookmark(db,null,next);
            check(plain.available(4,4)&&plain.layout==2&&plain.fraction==0.875&&plain.anchor==3);
            check(NexusReaderPagePolicy.restoreLayout(plain.layout,false)==1);
            try{
                new NexusRegistry.Bookmark(3,0.875,4,2,2);
                throw new AssertionError("TXT bookmark cannot address an adjacent page");
            }catch(IllegalArgumentException expected){}
        }
    }
    private static void plainResume()throws java.io.IOException{
        try(SQLiteDatabase db=SQLiteDatabase.create(null)){
            db.execSQL("CREATE TABLE books(sha TEXT PRIMARY KEY,source_location INTEGER,state TEXT,next_chapter INTEGER,chapter_count INTEGER,error TEXT,updated INTEGER)");
            db.execSQL("CREATE TABLE chapters(rowid INTEGER PRIMARY KEY,sha TEXT,chapter INTEGER,source_method TEXT,characters INTEGER)");
            db.execSQL("CREATE VIRTUAL TABLE book_text USING fts4(chapter_id,title,body,tokenize=unicode61)");
            db.execSQL("INSERT INTO books VALUES('old',12,'running',1,0,NULL,1)");
            char[] chars=new char[NexusBookIndex.PLAIN_PAGE];
            java.util.Arrays.fill(chars,'漢');
            String page=new String(chars);
            long prefix=chars.length*3L,length=prefix+4;
            db.execSQL("INSERT INTO chapters VALUES(1,'old',0,'native_text',?)",new Object[]{chars.length});
            db.execSQL("INSERT INTO book_text(docid,chapter_id,title,body) VALUES(1,1,'',?)",new Object[]{page});
            NexusBookIndex.addPlainOffset(db);
            var old=NexusBookIndex.resumePlain(db,"old",12,length,1);
            check(old.cursor().bytes()==prefix&&old.cursor().units()==chars.length&&old.previous().equals(page));
            String tail="😀";
            var after=old.cursor().advance(tail,length);
            var pending=new NexusBookIndex.PlainWrite(12,after,4,after.stamp("old",12,length,tail));
            for(boolean commit:new boolean[]{false,true}){
                db.beginTransactionNonExclusive();
                try{
                    db.execSQL("INSERT INTO chapters VALUES(2,'old',1,'native_text',2)");
                    db.execSQL("INSERT INTO book_text(docid,chapter_id,title,body) VALUES(2,2,'',?)",new Object[]{tail});
                    NexusBookIndex.commitPlain(db,"old",1,pending);
                    if(commit)db.setTransactionSuccessful();
                }finally{db.endTransaction();}
                check(NexusBookIndex.resumePlain(db,"old",12,length,commit?2:1).cursor().equals(commit?after:old.cursor()));
            }
            try{NexusBookIndex.resumePlain(db,"old",13,length,2);throw new AssertionError();}
            catch(NexusPlainCursor.Mismatch expected){}
            db.execSQL("UPDATE books SET plain_bytes=plain_bytes-1 WHERE sha='old'");
            try{NexusBookIndex.resumePlain(db,"old",12,length,2);throw new AssertionError();}
            catch(NexusPlainCursor.Mismatch expected){}
        }
    }
    private static void pageWork(){
        check(NexusPdfSession.supportsPages(30_001)&&NexusPdfSession.supportsPages(100_000));
        check(!NexusPdfSession.supportsPages(0)&&!NexusPdfSession.supportsPages(100_001));
        var pending=new NexusBookIndex.Pending("hash","application/vnd.comicbook+zip","Comic",31_000,7,38_000);
        try{pending.requireExtent(38_000);}catch(java.io.IOException e){throw new AssertionError(e);}
        for(int changed:new int[]{0,30_999,37_999,38_001}){
            try{pending.requireExtent(changed);throw new AssertionError("Changed comic extent");}
            catch(java.io.IOException expected){}
        }
        var fast=new NexusBookIndex.Turn(100,100_000);
        check(fast.admits(100)&&fast.admits(110)&&fast.admits(120)&&fast.admits(130));
        check(!fast.admits(45_100));
        var slow=new NexusBookIndex.Turn(500,100_000);
        check(slow.admits(500)&&!slow.admits(30_500));
        var nearDeadline=new NexusBookIndex.Turn(100,110);
        check(nearDeadline.admits(100)&&!nearDeadline.admits(106));
        check(!new NexusBookIndex.Turn(100,50).admits(100));
        check(NexusBookIndex.indexHeadroom(100,4,8,4096)==4L*136+16L*4096);
    }
    public static void verify(){
        pageWork();
        try{plainResume();}catch(java.io.IOException unexpected){throw new AssertionError(unexpected);}
        bookmarks();
        scriptWindows();
        boundaries();
        String body="An early echo and a café, then echo again.";
        try(SQLiteDatabase db=SQLiteDatabase.create(null)){
            db.execSQL("CREATE VIRTUAL TABLE book_text USING fts4(chapter_id,title,body,tokenize=unicode61)");
            db.execSQL("CREATE TABLE books(sha TEXT PRIMARY KEY,mime TEXT)");
            db.execSQL("CREATE TABLE chapters(rowid INTEGER PRIMARY KEY,sha TEXT,chapter INTEGER,title TEXT,declared_title INTEGER)");
            db.execSQL("INSERT INTO books VALUES('a','application/epub+zip'),('b','text/plain')");
            db.execSQL("INSERT INTO chapters VALUES(12345,'a',0,'Heading: echo again',NULL),(12346,'b',0,'Text section 1',NULL)");
            db.execSQL("INSERT INTO book_text(docid,chapter_id,title,body) VALUES(12345,12345,'Heading: echo again',?)",new Object[]{body});
            db.execSQL("INSERT INTO book_text(docid,chapter_id,title,body) VALUES(12346,12346,'Text section 1','Unrelated prose')");
            db.execSQL("INSERT INTO books VALUES('c','application/epub+zip')");
            db.execSQL("INSERT INTO chapters VALUES(12347,'c',0,'Chapter 1',NULL)");
            db.execSQL("INSERT INTO book_text(docid,chapter_id,title,body) VALUES(12347,12347,'Chapter 1','The river')");
            // Legacy ambiguous display label remains private until its actual
            // NAV/NCX declaration is seen. The body is always searchable.
            try(Cursor c=query(db,"Chapter 1",false)){check(!c.moveToFirst());}
            try(Cursor c=query(db,"river",false)){check(c.moveToFirst()&&c.getInt(0)==2);}
            db.execSQL("UPDATE chapters SET declared_title=1 WHERE rowid=12347");
            try(Cursor c=query(db,"Chapter 1",false)){check(c.moveToFirst()&&c.getInt(0)==1&&!c.moveToNext());}
            db.execSQL("UPDATE chapters SET declared_title=0 WHERE rowid=12347");
            try(Cursor c=query(db,"Chapter 1",false)){check(!c.moveToFirst());}
            for(boolean one:new boolean[]{false,true}){
                try(Cursor c=query(db,"12345",one)){check(!c.moveToFirst());}
                try(Cursor c=query(db,"section",one)){check(!c.moveToFirst());}
                try(Cursor c=query(db,"heading",one)){check(c.moveToFirst()&&c.getInt(0)==1&&c.getString(2).contains("Heading"));}
                try(Cursor c=query(db,"echo again",one)){
                    check(c.moveToFirst()&&c.getInt(0)==2&&c.getString(2).contains("café"));
                    int[] span=NexusBookIndex.firstPhraseSpan(c.getString(1));
                    check(span!=null&&span[0]==body.substring(0,body.indexOf("echo again")).getBytes(StandardCharsets.UTF_8).length);
                    check(span[1]=="echo again".length()&&!c.moveToNext());
                }
            }
        }
    }
}
