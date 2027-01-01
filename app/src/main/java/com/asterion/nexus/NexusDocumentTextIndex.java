package com.asterion.nexus;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Source-bound private text staging shared with the actual mode-4 reader.
 * No originals retained here. An entire supported projection must finish
 * source verification before any of its chunks may enter ordinary FTS.
 * Issuing each FTS page consumes the corresponding temporary derived row
 * atomically; an interrupted index resumes without reopening the original. */
final class NexusDocumentTextIndex {
    static final String METHOD="native_projection_v1";
    private static final Set<String> KINDS=Set.of("doc","xls","pptx","odt","ods","odp","sdocx",
        "rtf","html","htm","xhtml","md","markdown","txt","fb2","mobi");
    private static final Set<String> MIMES=Set.of("application/msword","application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.oasis.opendocument.text","application/vnd.oasis.opendocument.spreadsheet",
        "application/vnd.oasis.opendocument.presentation","application/x-sdocx","application/rtf","text/rtf",
        "text/html","application/xhtml+xml","text/markdown","application/x-fictionbook+xml","application/x-fictionbook","application/fb2+xml","application/x-mobipocket-ebook","application/x-mobi","application/vnd.amazon.ebook");
    private NexusDocumentTextIndex(){}
    static String profile(String mime,String name){
        if(mime==null)return null;
        String m=NexusFileOpen.normalizedMime(mime);
        if(m==null)return null;
        // Native grids are searchable via their actual stored cell fields,
        // including spreadsheets registered under a generic original MIME.
        String lower=name==null?"":name.toLowerCase(java.util.Locale.ROOT);
        boolean generic=Set.of("application/octet-stream","text/plain","application/zip","application/x-zip-compressed","*/*","application/vnd.ms-excel").contains(m);
        if("text/csv".equals(m)||generic&&lower.endsWith(".csv"))return NexusSpreadsheetTextIndex.CSV;
        if(NexusSpreadsheet.XLSX.equals(m)||generic&&lower.endsWith(".xlsx"))return NexusSpreadsheetTextIndex.XLSX;
        if(NexusSpreadsheet.xls(m,name)&&(generic||"application/vnd.ms-excel".equals(m)))return NexusSpreadsheetTextIndex.XLS;
        String kind=NexusOfficeDocuments.INSTANCE.kind(m,name);
        if(!KINDS.contains(kind))return null;
        if(m.equals("text/plain")&&Set.of("txt","md","markdown").contains(kind))return null; // existing exact TXT cursor
        if("fb2".equals(kind)&&Set.of("application/xml","text/xml").contains(m))return METHOD+":"+kind;
        if(!MIMES.contains(m)&&!Set.of("text/plain","application/octet-stream","*/*").contains(m)&&
            !(NexusFileOpen.zipReader(m)&&NexusOfficeTextStream.supported(kind)))return null;
        return METHOD+":"+kind;
    }
    static String scope(NexusRegistry.Item item,String profile){
        // Renaming without changing the interpreter does not invalidate
        // previously acquired text. Account, location, original digest,
        // byte extent and actual format/profile are still exact.
        return NexusOriginalStore.sourceKey(item.locationId+":"+item.length+":"+item.sha256+":"+
            item.mime.length()+":"+item.mime+":"+item.sourceKind.length()+":"+item.sourceKind+":"+
            item.accountKey.length()+":"+item.accountKey+":"+profile);
    }
    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE native_document_index(sha TEXT PRIMARY KEY,location INTEGER NOT NULL,scope TEXT NOT NULL,profile TEXT NOT NULL,"+
            "total INTEGER NOT NULL DEFAULT 0,ready INTEGER NOT NULL DEFAULT 0,issued INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE native_document_pages(sha TEXT NOT NULL,page INTEGER NOT NULL,body TEXT NOT NULL,PRIMARY KEY(sha,page)) WITHOUT ROWID");
        db.execSQL("CREATE TRIGGER native_document_removed AFTER DELETE ON books BEGIN DELETE FROM native_document_pages WHERE sha=old.sha; "+
            "DELETE FROM native_document_index WHERE sha=old.sha; END");
    }
    record Binding(long location,String scope,String profile,int total,boolean ready,boolean issued){}
    record Work(Binding binding,int next){}
    static Binding binding(SQLiteDatabase db,String sha){
        try(Cursor row=db.rawQuery("SELECT location,scope,profile,total,ready,issued FROM native_document_index WHERE sha=?",new String[]{sha})){
            return row.moveToFirst()?new Binding(row.getLong(0),row.getString(1),row.getString(2),row.getInt(3),row.getInt(4)!=0,row.getInt(5)!=0):null;
        }
    }
    static boolean same(Binding b,NexusRegistry.Item item,String profile){
        return b!=null&&b.location()==item.locationId&&b.profile().equals(profile)&&b.scope().equals(scope(item,profile));
    }
    /** Call within the book ledger's writer transaction only; never bind a
     * coincident digest to another location. Old plain-text rows from a
     * mislabeled HTML/RTF original cannot locate pages in another parser. */
    static boolean ensure(SQLiteDatabase db,NexusRegistry.Item item,String profile,boolean allowResolvedLegacy){
        if(!db.inTransaction())throw new IllegalStateException("Unbound document profile");
        try(Cursor row=db.rawQuery("SELECT source_location FROM books WHERE sha=?",new String[]{item.sha256})){
            if(!row.moveToFirst()||row.isNull(0)&&!allowResolvedLegacy||!row.isNull(0)&&row.getLong(0)!=item.locationId)return false;
        }
        Binding current=binding(db,item.sha256);
        if(same(current,item,profile))return true;
        reset(db,item,profile);return true;
    }
    private static void reset(SQLiteDatabase db,NexusRegistry.Item item,String profile){
        if(!db.inTransaction())throw new IllegalStateException("Unbound document reset");
        String[] sha={item.sha256};
        // These are derived index rows for only the exact selected original,
        // never owner metadata/content or a different copy's contribution.
        db.execSQL("DELETE FROM book_text WHERE docid IN (SELECT rowid FROM chapters WHERE sha=?)",sha);
        db.execSQL("DELETE FROM book_cjk WHERE docid IN (SELECT rowid FROM chapters WHERE sha=?)",sha);
        db.delete("chapters","sha=?",sha);
        db.delete("native_document_pages","sha=?",sha);
        db.delete("native_grid_locations","sha=?",sha);
        db.execSQL("INSERT OR REPLACE INTO native_document_index(sha,location,scope,profile,total,ready,issued) VALUES(?,?,?,?,0,0,0)",
            new Object[]{item.sha256,item.locationId,scope(item,profile),profile});
        db.execSQL("UPDATE books SET source_location=?,next_chapter=0,chapter_count=0,error=NULL,translation_checked=1,"+
            "plain_bytes=NULL,plain_units=NULL,plain_stamp=NULL,state=CASE WHEN state='running' THEN 'running' ELSE 'queued' END WHERE sha=?",
            new Object[]{item.locationId,item.sha256});
    }
    private static int scalar(SQLiteDatabase db,String sql,String[] args){
        try(Cursor row=db.rawQuery(sql,args)){if(!row.moveToFirst())throw new IllegalStateException("Missing document index extent");return row.getInt(0);}
    }
    private static int next(SQLiteDatabase db,NexusRegistry.Item item){
        return scalar(db,"SELECT next_chapter FROM books WHERE sha=? AND source_location=?",new String[]{item.sha256,Long.toString(item.locationId)});
    }
    private static boolean prefixComplete(SQLiteDatabase db,NexusRegistry.Item item,int count){
        return count>=0&&scalar(db,"SELECT count(*) FROM chapters c JOIN book_text ON book_text.docid=c.rowid "+
            "WHERE c.sha=? AND c.chapter>=0 AND c.chapter<? AND c.source_method=? AND c.coverage IN ('native_text','empty') "+
            "AND c.characters BETWEEN 0 AND 32769",new String[]{item.sha256,Integer.toString(count),METHOD})==count;
    }
    private static boolean valid(SQLiteDatabase db,NexusRegistry.Item item,Binding b,int next){
        if(b==null||!b.ready()||b.total()<1||next<0||next>b.total()||b.issued()!=(next==b.total()))return false;
        if(NexusSpreadsheetTextIndex.grid(b.profile())){
            // Full stage extent was independently checked before ready=1.
            // Every issued field body and its exact next cursor commit in a
            // single writer transaction. Bound the resumed validation to
            // the frontier, not a complete million-cell SQL rescan after
            // each time slice. Final coverage still checks the full roster.
            String sha=item.sha256;
            int ends=scalar(db,"SELECT count(*) FROM native_grid_locations WHERE sha=? AND chapter IN (0,?)",
                new String[]{sha,Integer.toString(b.total()-1)});
            if(ends!=(b.total()==1?1:2))return false;
            if(next>0&&scalar(db,"SELECT count(*) FROM chapters c JOIN book_text ON book_text.docid=c.rowid "+
                "WHERE c.sha=? AND c.chapter=? AND c.source_method=? AND c.coverage IN ('native_text','empty')",
                new String[]{sha,Integer.toString(next-1),METHOD})!=1)return false;
            if(next>0&&scalar(db,"SELECT count(*) FROM native_document_pages WHERE sha=? AND page=?",
                new String[]{sha,Integer.toString(next-1)})!=0)return false;
            if(next<b.total()&&scalar(db,"SELECT count(*) FROM native_document_pages WHERE sha=? AND page=?",
                new String[]{sha,Integer.toString(next)})!=1)return false;
            if(next==b.total()&&scalar(db,"SELECT EXISTS(SELECT 1 FROM native_document_pages WHERE sha=?)",new String[]{sha})!=0)return false;
            return true;
        }
        return prefixComplete(db,item,next)&&
            scalar(db,"SELECT count(*) FROM native_document_pages WHERE sha=? AND page>=? AND page<?",
                new String[]{item.sha256,Integer.toString(next),Integer.toString(b.total())})==b.total()-next&&
            scalar(db,"SELECT count(*) FROM native_document_pages WHERE sha=?",new String[]{item.sha256})==b.total()-next;
    }
    private static void active(AtomicBoolean stop)throws InterruptedIOException{
        if(stop.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Private document indexing cancelled");
    }
    private static void current(Context app,NexusRegistry.Item item,String profile)throws IOException{
        NexusRegistry.Item actual=new NexusRegistry(app).findLocation(item.locationId,item.sha256);
        if(actual==null||!scope(item,profile).equals(scope(actual,profile))||
            !Objects.equals(profile,profile(actual.mime,actual.displayName)))throw new IOException("Selected document changed");
        NexusCloudRetention.requireProcessingSource(app,actual);
    }
    static Work prepare(Context app,NexusRegistry.Item item,String profile,AtomicBoolean stop)throws Exception{
        active(stop);current(app,item,profile);
        try(NexusBookIndex.DB helper=new NexusBookIndex.DB(app)){
            SQLiteDatabase db=helper.getWritableDatabase();db.beginTransactionNonExclusive();
            try{
                if(!ensure(db,item,profile,true))throw new IOException("Private text index belongs to a different original");
                Binding b=binding(db,item.sha256);int next=next(db,item);
                if(valid(db,item,b,next)){db.setTransactionSuccessful();return new Work(b,next);}
                reset(db,item,profile);db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
        String kind=profile.substring(METHOD.length()+1);
        NexusSpreadsheetStream.StreamSource input=()->new android.os.ParcelFileDescriptor.AutoCloseInputStream(
            NexusCloudRetention.openProcessingDescriptor(app,item));
        boolean projected=false;
        try{
            int total;
            if(NexusSpreadsheetTextIndex.grid(profile)){
                // The registered original is authenticated byte-for-byte.
                // This is a short-lived processing lease, never an offline
                // copy, and a complete grid projection is independently
                // verified before any searchable posting is issued.
                try(NexusCloudRetention.ProcessingFile original=NexusCloudRetention.processingFile(app,item,stop::get);
                    NexusSpreadsheetStream grid=NexusSpreadsheetTextIndex.CSV.equals(profile)?
                        NexusSpreadsheetStream.csv(app,new FileInputStream(original.getFile()),item.length):
                        NexusSpreadsheetTextIndex.XLS.equals(profile)?NexusSpreadsheetStream.xlsFile(app,original.getFile()):
                        NexusSpreadsheetStream.workbook(app,android.os.ParcelFileDescriptor.open(original.getFile(),
                            android.os.ParcelFileDescriptor.MODE_READ_ONLY),item.length,()->new FileInputStream(original.getFile()))){
                    active(stop);
                    total=stageGrid(app,item,grid,stop);
                    if(!NexusOriginalStore.matches(original.getFile(),item.length,item.sha256,bytes->{
                        if(stop.get()||Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                    }))throw new IOException("Spreadsheet original changed during indexing");
                }
            }else try(NexusOfficeTextStream projection=NexusOfficeTextStream.supported(kind)?
                NexusOfficeTextStream.open(app,NexusCloudRetention.openProcessingDescriptor(app,item),item.length,input,kind):
                Set.of("doc","xls").contains(kind)?NexusOfficeTextStream.legacy(app,input,item.length,item.sha256,kind):
                NexusOfficeTextStream.raw(app,input,item.length,item.sha256,kind)){
                active(stop);total=projection.count();
                try(NexusBookIndex.DB helper=new NexusBookIndex.DB(app)){
                    SQLiteDatabase db=helper.getWritableDatabase();
                    for(int at=0;at<total;){
                        db.beginTransactionNonExclusive();
                        try{
                            int end=(int)Math.min((long)total,at+16L);
                            for(;at<end;at++){active(stop);stageBody(app,db,item.sha256,at,projection.page(at));}
                            db.setTransactionSuccessful();
                        }finally{db.endTransaction();}
                    }
                }
            }
            current(app,item,profile);active(stop);
            try(NexusBookIndex.DB helper=new NexusBookIndex.DB(app)){
                SQLiteDatabase db=helper.getWritableDatabase();
                db.beginTransactionNonExclusive();
                try{
                    Binding b=binding(db,item.sha256);
                    if(total<1||!same(b,item,profile)||b.ready()||next(db,item)!=0||
                        scalar(db,"SELECT count(*) FROM native_document_pages WHERE sha=?",new String[]{item.sha256})!=total||
                        (NexusSpreadsheetTextIndex.grid(profile)&&!NexusSpreadsheetTextIndex.complete(db,item.sha256,total)))
                        throw new IOException("Incomplete private document projection");
                    db.execSQL("UPDATE native_document_index SET total=?,ready=1 WHERE sha=? AND location=? AND scope=?",
                        new Object[]{total,item.sha256,item.locationId,scope(item,profile)});
                    db.execSQL("UPDATE books SET chapter_count=?,translation_checked=1 WHERE sha=? AND source_location=? AND state='running'",
                        new Object[]{total,item.sha256,item.locationId});
                    db.setTransactionSuccessful();projected=true;
                    return new Work(new Binding(item.locationId,scope(item,profile),profile,total,true,false),0);
                }finally{db.endTransaction();}
            }
        }finally{
            // A cancelled or failed parser is not an acquisition receipt.
            // Reclaim unverified fragments and coordinate metadata, but keep
            // the complete source-bound stage across FTS issue interruptions.
            if(!projected){
                try(NexusBookIndex.DB helper=new NexusBookIndex.DB(app)){
                    SQLiteDatabase db=helper.getWritableDatabase();
                    db.beginTransactionNonExclusive();
                    try{
                        for(String table:new String[]{"native_document_pages","native_grid_locations"})
                            db.execSQL("DELETE FROM "+table+" WHERE sha=? AND EXISTS(SELECT 1 FROM native_document_index "+
                                "WHERE sha=? AND location=? AND scope=? AND ready=0)",
                                new Object[]{item.sha256,item.sha256,item.locationId,scope(item,profile)});
                        db.setTransactionSuccessful();
                    }finally{db.endTransaction();}
                }catch(RuntimeException ignored){/* A later exact reset reclaims interrupted fragments. */}
            }
        }
    }
    private static void stageBody(Context app,SQLiteDatabase db,String sha,int page,String text)throws IOException{
        if(text.length()>NexusBookIndex.PLAIN_PAGE+1)throw new IOException("Private text chunk extent differs");
        long required=NexusBookIndex.indexHeadroom(3L*text.length(),0,0,db.getPageSize());
        if(NexusPhoneBudget.INSTANCE.spendable(app.getFilesDir())<required)throw new NexusBookIndex.TextIndexStorage();
        db.execSQL("INSERT INTO native_document_pages(sha,page,body) VALUES(?,?,?)",new Object[]{sha,page,text});
    }
    private static int stageGrid(Context app,NexusRegistry.Item item,NexusSpreadsheetStream grid,AtomicBoolean stop)throws Exception{
        try(NexusBookIndex.DB helper=new NexusBookIndex.DB(app)){
            SQLiteDatabase db=helper.getWritableDatabase();
            final boolean[] transaction={false};
            try{
                int total=grid.indexCells((chapter,coordinate,body)->{
                    active(stop);
                    if(!transaction[0]){db.beginTransactionNonExclusive();transaction[0]=true;}
                    stageBody(app,db,item.sha256,chapter,body);
                    NexusSpreadsheetTextIndex.stage(db,item.sha256,chapter,coordinate,body);
                    if(chapter%16==15){
                        db.setTransactionSuccessful();try{db.endTransaction();}finally{transaction[0]=false;}
                    }
                });
                if(transaction[0])db.setTransactionSuccessful();
                return total;
            }finally{if(transaction[0])db.endTransaction();}
        }
    }
    static String page(SQLiteDatabase db,String sha,Binding binding,int index)throws IOException{
        Binding actual=binding(db,sha);
        if(actual==null||!actual.ready()||actual.issued()||!actual.equals(binding)||index<0||index>=actual.total())
            throw new IOException("Private document projection changed");
        try(Cursor row=db.rawQuery("SELECT body FROM native_document_pages WHERE sha=? AND page=?",new String[]{sha,Integer.toString(index)})){
            if(!row.moveToFirst()||row.isNull(0))throw new IOException("Missing verified document page");
            String body=row.getString(0);if(body.length()>NexusBookIndex.PLAIN_PAGE+1)throw new IOException("Invalid projected document page");return body;
        }
    }
    /** Atomic with the existing FTS/CJK/edge write and book cursor. */
    static void consume(SQLiteDatabase db,String sha,Binding b,int page,String body){
        if(!db.inTransaction()||b==null||!b.equals(binding(db,sha))||!b.ready()||page<0||page>=b.total())
            throw new IllegalStateException("Unbound verified document page");
        if(db.delete("native_document_pages","sha=? AND page=? AND body=?",new String[]{sha,Integer.toString(page),body})!=1)
            throw new IllegalStateException("Document page was replaced");
        android.content.ContentValues update=new android.content.ContentValues();
        update.put("next_chapter",page+1);update.put("chapter_count",b.total());update.put("updated",System.currentTimeMillis());update.putNull("error");
        if(db.update("books",update,"sha=? AND next_chapter=? AND state='running' AND source_location=?",
                new String[]{sha,Integer.toString(page),Long.toString(b.location())})!=1)
            throw new IllegalStateException("Document index cursor changed");
        if(page+1==b.total())db.execSQL("UPDATE native_document_index SET issued=1 WHERE sha=?",new Object[]{sha});
    }
    static int completed(SQLiteDatabase db,NexusRegistry.Item item,String profile){
        Binding b=binding(db,item.sha256);
        if(!same(b,item,profile)||!b.ready()||!b.issued()||b.total()<1)return 0;
        try(Cursor row=db.rawQuery("SELECT next_chapter,chapter_count,state FROM books WHERE sha=? AND source_location=?",
                new String[]{item.sha256,Long.toString(item.locationId)})){
            if(!row.moveToFirst()||row.getInt(0)!=b.total()||row.getInt(1)!=b.total()||
                !Set.of("complete","partial").contains(row.getString(2)))return 0;
        }
        return prefixComplete(db,item,b.total())&&(!NexusSpreadsheetTextIndex.grid(profile)||
            NexusSpreadsheetTextIndex.complete(db,item.sha256,b.total()))?b.total():0;
    }
    static String completedPage(SQLiteDatabase db,NexusRegistry.Item item,String profile,int count,int page)throws IOException{
        Binding b=binding(db,item.sha256);
        if(!same(b,item,profile)||!b.ready()||!b.issued()||b.total()!=count||page<0||page>=count)
            throw new IOException("Selected document index changed");
        try(Cursor row=db.rawQuery("SELECT book_text.body,c.characters FROM books b JOIN chapters c ON c.sha=b.sha "+
            "JOIN book_text ON book_text.docid=c.rowid WHERE b.sha=? AND b.source_location=? AND b.chapter_count=? "+
            "AND b.next_chapter=b.chapter_count AND b.state IN ('complete','partial') AND c.chapter=? AND c.source_method=? "+
            "AND c.coverage IN ('native_text','empty') AND c.characters BETWEEN 0 AND 32769",
            new String[]{item.sha256,Long.toString(item.locationId),Integer.toString(count),Integer.toString(page),METHOD})){
            if(!row.moveToFirst()||row.isNull(0))throw new IOException("Selected document index page unavailable");
            String body=row.getString(0);if(body.length()!=row.getInt(1))throw new IOException("Selected document page changed");return body;
        }
    }
}
