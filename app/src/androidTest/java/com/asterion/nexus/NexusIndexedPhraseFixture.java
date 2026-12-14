package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.nio.charset.StandardCharsets;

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

    public static void verify(){
        String body="An early echo and a café, then echo again.";
        try(SQLiteDatabase db=SQLiteDatabase.create(null)){
            db.execSQL("CREATE VIRTUAL TABLE book_text USING fts4(chapter_id,title,body,tokenize=unicode61)");
            db.execSQL("CREATE TABLE books(sha TEXT PRIMARY KEY,mime TEXT)");
            db.execSQL("CREATE TABLE chapters(rowid INTEGER PRIMARY KEY,sha TEXT,chapter INTEGER)");
            db.execSQL("INSERT INTO books VALUES('a','application/epub+zip'),('b','text/plain')");
            db.execSQL("INSERT INTO chapters VALUES(12345,'a',0),(12346,'b',0)");
            db.execSQL("INSERT INTO book_text(docid,chapter_id,title,body) VALUES(12345,12345,'Heading: echo again',?)",new Object[]{body});
            db.execSQL("INSERT INTO book_text(docid,chapter_id,title,body) VALUES(12346,12346,'Text section 1','Unrelated prose')");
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
