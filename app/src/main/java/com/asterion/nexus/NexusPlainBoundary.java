package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** The reader's fixed private sections are not literary breaks. Keep at
 * most queryLimit-1 code points on each side; no second copy of a book,
 * no combining distinct books, EPUB chapters, OCR pages or DOCX blocks.
 * Native document projections use the same fixed reader intervals. */
final class NexusPlainBoundary {
    static final int LIMIT=180;
    private static final int SIDE=LIMIT-1;
    private NexusPlainBoundary(){}

    static void install(SQLiteDatabase db){
        // The same boundary query also handles exact chunks of one
        // spreadsheet cell field. Never concatenate different coordinates.
        NexusSpreadsheetTextIndex.install(db);
        db.execSQL("CREATE TABLE book_plain_edges(left_id INTEGER PRIMARY KEY,right_id INTEGER UNIQUE NOT NULL,"+
            "pair TEXT NOT NULL,tail TEXT NOT NULL,head TEXT NOT NULL)");
        db.execSQL("CREATE INDEX book_plain_pair ON book_plain_edges(pair,left_id)");
        db.execSQL("CREATE TABLE book_plain_pending(right_id INTEGER PRIMARY KEY)");
        db.execSQL("INSERT INTO book_plain_pending SELECT c.rowid FROM chapters c JOIN books b ON c.sha=b.sha "+
            "WHERE lower(b.mime)='text/plain' AND c.chapter>0");
        db.execSQL("CREATE TRIGGER book_plain_clean AFTER DELETE ON chapters BEGIN "+
            "DELETE FROM book_plain_edges WHERE left_id=OLD.rowid OR right_id=OLD.rowid; "+
            "DELETE FROM book_plain_pending WHERE right_id=OLD.rowid; END");
        db.execSQL("CREATE TRIGGER book_plain_changed AFTER INSERT ON book_plain_edges BEGIN "+
            "UPDATE book_search_revision SET revision=revision+1 WHERE id=1; END");
    }

    private static final String LINK=" JOIN chapters r ON r.sha=c.sha AND r.chapter=c.chapter+1 "+
        "JOIN books b ON b.sha=c.sha AND (lower(b.mime)='text/plain' OR "+
        "(c.source_method='native_projection_v1' AND r.source_method='native_projection_v1')) "+
        "AND (NOT EXISTS(SELECT 1 FROM native_grid_locations g WHERE g.sha=c.sha) OR EXISTS("+
        "SELECT 1 FROM native_grid_locations g JOIN native_grid_locations h ON h.sha=g.sha AND h.chapter=r.chapter "+
        "WHERE g.sha=c.sha AND g.chapter=c.chapter AND h.sheet=g.sheet AND h.r=g.r AND h.c=g.c AND h.field=g.field "+
        "AND h.part=g.part+1 AND h.start_cp=g.start_cp+g.points)) ";
    /** Update either neighbor on a resumed or replaced page. Both inputs
     * are read inside the same writer snapshot as the full text row. */
    static void capture(SQLiteDatabase db,long row){
        db.execSQL("DELETE FROM book_plain_edges WHERE left_id=? OR right_id=?",new Object[]{row,row});
        for(String side:new String[]{"r.rowid","c.rowid"}){
            db.execSQL("INSERT OR REPLACE INTO book_plain_edges(left_id,right_id,pair,tail,head) "+
                "SELECT c.rowid,r.rowid,lower(substr(a.body,-1)||substr(z.body,1,1)),"+
                "substr(a.body,-"+SIDE+"),substr(z.body,1,"+SIDE+") FROM chapters c"+LINK+
                "JOIN book_text a ON a.docid=c.rowid JOIN book_text z ON z.docid=r.rowid "+
                "WHERE "+side+"=? AND c.chapter>=0 AND c.characters>0 AND r.characters>0",new Object[]{row});
        }
        db.execSQL("DELETE FROM book_plain_pending WHERE right_id=?",new Object[]{row});
    }

    static boolean backfill(SQLiteDatabase db,java.util.concurrent.atomic.AtomicBoolean stop){
        ArrayList<Long> rows=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT right_id FROM book_plain_pending ORDER BY right_id LIMIT 25",null)){
            while(c.moveToNext())rows.add(c.getLong(0));
        }
        if(rows.isEmpty())return false;
        db.beginTransactionNonExclusive();
        try{
            for(int i=0;i<Math.min(24,rows.size());i++){
                if(stop.get()||Thread.currentThread().isInterrupted())return true;
                capture(db,rows.get(i));
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        return rows.size()>24;
    }

    // Every boundary match contains the adjacent last/first character
    // pair. The pair index avoids scanning all retained text on each tap.
    // The suffix and prefix are both strictly shorter than the literal,
    // so even a repeated word can only match across the actual boundary.
    static String union(String query,boolean cjk,List<String> args){
        int[] points=query.codePoints().toArray();
        if(points.length<2 || points.length>LIMIT || query.indexOf(0)>=0)return "";
        LinkedHashSet<String> pairs=new LinkedHashSet<>();
        for(int i=1;i<points.length;i++)pairs.add(new String(points,i-1,2));
        args.addAll(pairs);
        args.add(query);
        int extent=points.length-1;
        String duplicate;
        if(cjk){
            duplicate="NOT EXISTS(SELECT 1 FROM book_text WHERE docid=e.left_id AND instr(body,?)>0)";
            args.add(query);
        }else{
            duplicate="NOT EXISTS(SELECT 1 FROM preferred WHERE chapter_row=e.left_id AND field=2)";
        }
        return " UNION ALL SELECT e.left_id AS chapter_row,e.tail||e.head AS passage,1 AS boundary "+
            "FROM book_plain_edges e JOIN chapters c ON c.rowid=e.left_id"+LINK+
            "WHERE r.rowid=e.right_id AND (b.chapter_count<=0 OR r.chapter<b.chapter_count) "+
            "AND e.pair IN ("+String.join(",",Collections.nCopies(pairs.size(),"lower(?)"))+") "+
            "AND instr(lower(substr(e.tail,-"+extent+")||substr(e.head,1,"+extent+")),lower(?))>0 AND "+duplicate;
    }

    private static String fold(String value){
        // SQLite's built-in lower() is ASCII-only. Keep the reader and
        // query comparison identical rather than widening one of them.
        StringBuilder out=new StringBuilder(value.length());
        for(int i=0;i<value.length();i++){
            char ch=value.charAt(i);
            out.append(ch>='A'&&ch<='Z'?(char)(ch+32):ch);
        }
        return out.toString();
    }
    static NexusBookIndex.Anchor locate(String query,String tail,String head,long leftBytes,String coverage){
        int n=query.codePointCount(0,query.length());
        if(n<2 || n>LIMIT || tail.isEmpty() || head.isEmpty())return null;
        int suffix=tail.offsetByCodePoints(tail.length(),-Math.min(n-1,tail.codePointCount(0,tail.length())));
        int prefix=head.offsetByCodePoints(0,Math.min(n-1,head.codePointCount(0,head.length())));
        String window=tail.substring(suffix)+head.substring(0,prefix);
        int match=fold(window).indexOf(fold(query));
        if(match<0)return null;
        int split=tail.length()-suffix-match;
        if(split<=0||split>=query.length())return null;
        String actual=window.substring(match,match+query.length());
        long offset=leftBytes-actual.substring(0,split).getBytes(StandardCharsets.UTF_8).length;
        if(offset<0)return null;
        return new NexusBookIndex.Anchor(actual,tail+head,"native_text_boundary",coverage,offset,
            actual.getBytes(StandardCharsets.UTF_8).length,split);
    }
    static int[] sectionRange(NexusBookIndex.Anchor anchor,String text,boolean continuation){
        if(!anchor.crossesSection())return null;
        String part=continuation?anchor.matched().substring(anchor.splitUnits()):
            anchor.matched().substring(0,anchor.splitUnits());
        int start=continuation?0:text.length()-part.length();
        if(start<0 || part.isEmpty() || !text.startsWith(part,start))return null;
        if(!continuation && text.substring(0,start).getBytes(StandardCharsets.UTF_8).length!=anchor.byteOffset())return null;
        return new int[]{start,start+part.length()};
    }

    static NexusBookIndex.Anchor resolve(SQLiteDatabase db,String sha,int chapter,String query){
        String sql="SELECT e.tail,e.head,length(CAST(a.body AS BLOB)),c.coverage "+
            "FROM chapters c"+LINK+" JOIN book_plain_edges e ON e.left_id=c.rowid AND e.right_id=r.rowid "+
            "JOIN book_text a ON a.docid=c.rowid JOIN book_text z ON z.docid=r.rowid "+
            "WHERE c.sha=? AND c.chapter=? AND (b.chapter_count<=0 OR r.chapter<b.chapter_count) "+
            "AND e.tail=substr(a.body,-"+SIDE+") AND e.head=substr(z.body,1,"+SIDE+")";
        try(Cursor c=db.rawQuery(sql,new String[]{sha,Integer.toString(chapter)})){
            if(c.moveToFirst())return locate(query,c.getString(0),c.getString(1),c.getLong(2),c.getString(3));
        }
        return null;
    }
}
