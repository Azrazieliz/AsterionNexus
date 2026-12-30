package com.asterion.nexus;

import android.content.Context;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.util.*;
import java.util.zip.ZipEntry;

/** Private derived text catalogue of one exact ZIP revision. No original
 * member is retained, extracted, registered or sent anywhere. Only a fully
 * CRC/extent/SHA-verified member publishes its indexed text. Ordinals and
 * per-member FTS issuance survive cancellation without making partial
 * postings searchable. The local cache is an evictable search index. */
final class NexusZipTextCatalogue implements Closeable{
    private static final int ENTRY_WINDOW=32,PAGE_WINDOW=32,CANDIDATE_WINDOW=48;
    private static final long RETRY_WAIT=60000L,EXPIRE=14L*24*60*60*1000;
    private final Context app;
    private final File file,lock;
    private final String parent;
    private final long files;
    private final SQLiteDatabase db;
    private NexusZipTextCatalogue(Context app,File file,String parent,long files,SQLiteDatabase db){
        this.app=app;this.file=file;this.parent=parent;this.files=files;this.db=db;lock=new File(file.getPath()+".hold");
    }
    record Position(long ordinal,int page){
        static final Position START=new Position(0L,-1);
        Position{if(ordinal<0||page< -1)throw new IllegalArgumentException("Invalid archive text position");}
    }
    record Hit(Position position,String path,long bytes,String memberWitness,String memberSha,NexusArchiveMemberText.Hit match){}
    record Coverage(long inspected,long total,long complete,long deferred,boolean busy){
        boolean finished(){return inspected==total;}
        String label(){return inspected+" / "+total+" archive entries inspected · "+complete+" verified text members"+
            (deferred==0?"":" · "+deferred+" unavailable (retry Find)")+(busy?" · indexing already in progress":"");}
    }
    private record Member(long ordinal,String path,long bytes,String witness,String sha,int pages,int next,String state){}
    private static class StorageUnavailable extends IOException{StorageUnavailable(){super("Not enough private space for the archive text index");}}
    private static void active(CancellationSignal stop)throws InterruptedIOException{
        stop.throwIfCanceled();
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Archive text indexing cancelled");
    }
    private static void require(boolean valid,String reason)throws IOException{if(!valid)throw new IOException(reason);}
    private static String[] args(Object... values){return Arrays.stream(values).map(Object::toString).toArray(String[]::new);}
    private static File directory(Context c)throws IOException{
        File dir=new File(c.getCacheDir(),"nexus-archive-text-catalogues").getCanonicalFile();
        require(dir.isDirectory()||dir.mkdirs()||dir.isDirectory(),"Archive text index storage unavailable");return dir;
    }
    private static void expire(File dir){
        File[] files=dir.listFiles();if(files==null)return;
        long cutoff=System.currentTimeMillis()-EXPIRE;
        for(File f:files){
            if(!f.isFile()||f.lastModified()>=cutoff||!f.getName().matches("[0-9a-f]{64}\\.sqlite"))continue;
            File hold=new File(f.getPath()+".hold");
            try(RandomAccessFile guard=new RandomAccessFile(hold,"rw");FileLock owned=guard.getChannel().tryLock()){
                if(owned!=null&&f.lastModified()<cutoff)SQLiteDatabase.deleteDatabase(f);
            }catch(IOException|OverlappingFileLockException ignored){}
        }
    }
    static NexusZipTextCatalogue open(Context context,String parent,long files)throws IOException{
        if(!NexusArchiveMemberText.witness(parent)||files<0||files==Long.MAX_VALUE)throw new IOException("Invalid archive text source");
        Context app=context.getApplicationContext();File dir=directory(app);
        File file=new File(dir,parent+".sqlite");
        if(file.isFile())file.setLastModified(System.currentTimeMillis());
        expire(dir);
        SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(file,null);
        boolean ok=false;
        try{
            db.execSQL("PRAGMA cache_size=-4096");db.execSQL("PRAGMA temp_store=FILE");db.execSQL("PRAGMA synchronous=FULL");
            db.beginTransactionNonExclusive();
            try{
                db.execSQL("CREATE TABLE IF NOT EXISTS catalogue(k INTEGER PRIMARY KEY CHECK(k=1),schema INTEGER NOT NULL,parent TEXT NOT NULL,files INTEGER NOT NULL,next_ordinal INTEGER NOT NULL)");
                db.execSQL("CREATE TABLE IF NOT EXISTS member(ordinal INTEGER PRIMARY KEY,path TEXT NOT NULL,bytes INTEGER NOT NULL,witness TEXT NOT NULL,raw_sha TEXT,pages INTEGER NOT NULL,next_page INTEGER NOT NULL,state TEXT NOT NULL,retry_at INTEGER NOT NULL DEFAULT 0,problem TEXT)");
                db.execSQL("CREATE INDEX IF NOT EXISTS member_state ON member(state,retry_at,ordinal)");
                db.execSQL("CREATE TABLE IF NOT EXISTS text_page(id INTEGER PRIMARY KEY AUTOINCREMENT,ordinal INTEGER NOT NULL,page INTEGER NOT NULL,body TEXT NOT NULL,head TEXT NOT NULL,body_sha TEXT NOT NULL,head_sha TEXT NOT NULL,UNIQUE(ordinal,page))");
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS archive_terms USING fts4(terms,tokenize=unicode61)");
                db.execSQL("INSERT OR IGNORE INTO catalogue(k,schema,parent,files,next_ordinal) VALUES(1,1,?,?,1)",new Object[]{parent,files});
                try(Cursor row=db.rawQuery("SELECT schema,parent,files,next_ordinal FROM catalogue WHERE k=1",null)){
                    require(row.moveToFirst()&&row.getInt(0)==1&&parent.equals(row.getString(1))&&row.getLong(2)==files&&
                        row.getLong(3)>=1&&row.getLong(3)<=files+1L,"Archive text index belongs to a different directory");
                }
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            ok=true;file.setLastModified(System.currentTimeMillis());return new NexusZipTextCatalogue(app,file,parent,files,db);
        }finally{if(!ok)db.close();}
    }
    @Override public void close(){db.close();}
    private long scalar(String sql,String... values)throws IOException{
        try(Cursor row=db.rawQuery(sql,values)){require(row.moveToFirst(),"Missing archive index receipt");return row.getLong(0);}
    }
    private long next()throws IOException{return scalar("SELECT next_ordinal FROM catalogue WHERE k=1");}
    private Member member(long ordinal){
        try(Cursor c=db.rawQuery("SELECT ordinal,path,bytes,witness,raw_sha,pages,next_page,state FROM member WHERE ordinal=?",args(ordinal))){
            return c.moveToFirst()?new Member(c.getLong(0),c.getString(1),c.getLong(2),c.getString(3),c.getString(4),
                c.getInt(5),c.getInt(6),c.getString(7)):null;
        }
    }
    Coverage coverage(boolean busy)throws IOException{
        return new Coverage(Math.min(files,next()-1),files,scalar("SELECT count(*) FROM member WHERE state='complete'"),
            scalar("SELECT count(*) FROM member WHERE state='deferred'"),busy);
    }
    /** Unicode literal candidate narrowing. Terms are folded code-point
     * uni/bigrams, not words, so short substrings, punctuation and CJK do
     * not disappear merely because a tokenizer sees an entire word.
     * Every candidate is checked against exact retained page text again. */
    private static int fold(int cp){return Character.toLowerCase(Character.toUpperCase(cp));}
    private static void token(StringBuilder out,char prefix,long value,int width){
        if(out.length()!=0)out.append(' ');
        out.append(prefix);
        for(int shift=(width-1)*4;shift>=0;shift-=4)out.append(Character.forDigit((int)(value>>>shift&15L),16));
    }
    private static String terms(String text,boolean includeSingles){
        int[] units=text.codePoints().map(NexusZipTextCatalogue::fold).toArray();int n=units.length;
        StringBuilder result=new StringBuilder();
        if(includeSingles){
            int[] singles=units.clone();Arrays.sort(singles);
            for(int i=0;i<n;i++)if(i==0||singles[i]!=singles[i-1])token(result,'u',singles[i],6);
        }
        if(n>=2){
            long[] pairs=new long[n-1];
            for(int i=0;i+1<n;i++)pairs[i]=((long)units[i]<<21)|units[i+1];
            Arrays.sort(pairs);
            for(int i=0;i<pairs.length;i++)if(i==0||pairs[i]!=pairs[i-1])token(result,'b',pairs[i],11);
        }
        return result.toString();
    }
    static String queryTerms(String query){
        if(!NexusArchiveMemberText.canFind(query))throw new IllegalArgumentException("Invalid archive text query");
        return terms(query,query.codePointCount(0,query.length())==1);
    }
    static String pageTerms(String body,String head){return terms(body+head,true);}
    private void removePages(long ordinal){
        db.execSQL("DELETE FROM archive_terms WHERE docid IN (SELECT id FROM text_page WHERE ordinal=?)",new Object[]{ordinal});
        db.delete("text_page","ordinal=?",args(ordinal));
    }
    private void advanceOrdinal(long ordinal)throws IOException{
        if(next()==ordinal){
            ContentValues update=new ContentValues();update.put("next_ordinal",Math.addExact(ordinal,1L));
            require(db.update("catalogue",update,"k=1 AND next_ordinal=?",args(ordinal))==1,"Archive text frontier changed");
        }
    }
    private void skip(long ordinal,CancellationSignal stop)throws IOException{
        db.beginTransactionNonExclusive();
        try{active(stop);advanceOrdinal(ordinal);db.setTransactionSuccessful();}finally{db.endTransaction();}
    }
    private void defer(long ordinal,String path,long bytes,String witness,String problem,CancellationSignal stop)throws IOException{
        db.beginTransactionNonExclusive();
        try{
            active(stop);Member previous=member(ordinal);
            if(previous!=null&&!previous.witness.equals(witness)){removePages(ordinal);db.delete("member","ordinal=?",args(ordinal));previous=null;}
            if(previous==null){
                db.execSQL("INSERT INTO member(ordinal,path,bytes,witness,pages,next_page,state,retry_at,problem) VALUES(?,?,?,?,0,0,'deferred',?,?)",
                    new Object[]{ordinal,path,bytes,witness,System.currentTimeMillis()+RETRY_WAIT,problem});
            }else db.execSQL("UPDATE member SET state='deferred',retry_at=?,problem=? WHERE ordinal=?",
                new Object[]{System.currentTimeMillis()+RETRY_WAIT,problem,ordinal});
            advanceOrdinal(ordinal);db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    private void room(String body,String head,String tokens)throws StorageUnavailable{
        long bytes=Math.addExact(Math.multiplyExact((long)body.length()+head.length(),12L),
            Math.multiplyExact((long)tokens.length(),5L));
        if(Math.addExact(bytes,65536L)>NexusPhoneBudget.INSTANCE.spendable(file.getParentFile()))throw new StorageUnavailable();
    }
    private void recordPage(long ordinal,int page,String body,String head)throws IOException{
        String encoded=pageTerms(body,head);room(body,head,encoded);
        ContentValues row=new ContentValues();row.put("ordinal",ordinal);row.put("page",page);row.put("body",body);row.put("head",head);
        row.put("body_sha",NexusOriginalStore.sourceKey(body));row.put("head_sha",NexusOriginalStore.sourceKey(head));
        long id=db.insertOrThrow("text_page",null,row);require(id>0,"Archive text page registration failed");
        db.execSQL("INSERT INTO archive_terms(docid,terms) VALUES(?,?)",new Object[]{id,encoded});
        ContentValues progress=new ContentValues();progress.put("next_page",Math.addExact(page,1));
        require(db.update("member",progress,"ordinal=? AND next_page=? AND state='building'",args(ordinal,page))==1,
            "Archive member text cursor changed");
    }
    private void indexMember(NexusZipBrowser archive,NexusArchiveMemberText.Selection selected,NexusZipPathSearch.Guard guard,
                             CancellationSignal stop)throws Exception{
        long ordinal=selected.ordinal();active(stop);guard.verify();
        Member old=member(ordinal);
        if(old!=null&&old.witness.equals(selected.witness())&&old.state.equals("complete")&&
            NexusArchiveMemberText.witness(old.sha)&&old.next==old.pages&&old.pages>0){
            db.beginTransactionNonExclusive();
            try{advanceOrdinal(ordinal);db.setTransactionSuccessful();}finally{db.endTransaction();}
            return;
        }
        // The complete source member must pass raw CRC + extent + SHA first.
        // No partially decoded body or failed parser can contribute a hit.
        try(NexusOfficeTextStream source=NexusArchiveMemberText.open(app,archive,selected)){
            active(stop);guard.verify();String sha=source.rawSourceSha();int pages=source.count(),page;
            require(pages>0&&NexusArchiveMemberText.witness(sha),"Incomplete archive member projection");
            db.beginTransactionNonExclusive();
            try{
                old=member(ordinal);
                boolean resume=old!=null&&old.witness.equals(selected.witness())&&sha.equals(old.sha)&&old.pages==pages&&
                    old.next>=0&&old.next<=pages&&
                    scalar("SELECT count(*) FROM text_page p JOIN archive_terms t ON t.docid=p.id WHERE p.ordinal=?",args(ordinal))==old.next&&
                    scalar("SELECT count(*) FROM text_page WHERE ordinal=?",args(ordinal))==old.next;
                if(!resume){
                    removePages(ordinal);db.delete("member","ordinal=?",args(ordinal));
                    db.execSQL("INSERT INTO member(ordinal,path,bytes,witness,raw_sha,pages,next_page,state) VALUES(?,?,?,?,?,?,0,'building')",
                        new Object[]{ordinal,selected.path(),selected.bytes(),selected.witness(),sha,pages});
                    page=0;
                }else{
                    page=old.next;
                    db.execSQL("UPDATE member SET state='building',retry_at=0,problem=NULL WHERE ordinal=?",new Object[]{ordinal});
                }
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            String body=page<pages?source.page(page):"";
            while(page<pages){
                active(stop);int end=(int)Math.min((long)pages,(long)page+PAGE_WINDOW);
                db.beginTransactionNonExclusive();
                try{
                    for(;page<end;page++){
                        active(stop);String following=page+1<pages?source.page(page+1):"";
                        recordPage(ordinal,page,body,NexusArchiveMemberText.prefix(following));body=following;
                    }
                    db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }
            active(stop);guard.verify();require(selected.equals(archive.textMember(ordinal)),"Indexed archive member identity changed");
            db.beginTransactionNonExclusive();
            try{
                require(scalar("SELECT count(*) FROM text_page p JOIN archive_terms t ON t.docid=p.id WHERE p.ordinal=?",args(ordinal))==pages,
                    "Incomplete searchable archive member extent");
                ContentValues ready=new ContentValues();ready.put("state","complete");ready.putNull("problem");
                require(db.update("member",ready,"ordinal=? AND witness=? AND raw_sha=? AND pages=? AND next_page=? AND state='building'",
                    args(ordinal,selected.witness(),sha,pages,pages))==1,"Archive member verification receipt changed");
                advanceOrdinal(ordinal);db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
    }
    private void attempt(NexusZipBrowser archive,long ordinal,ZipEntry entry,NexusZipPathSearch.Guard guard,CancellationSignal stop)throws Exception{
        active(stop);NexusArchiveMemberText.Selection selected=NexusArchiveMemberText.selection(ordinal,entry);
        if(selected==null){
            if(NexusArchiveMemberText.kind(entry.getName())==null){skip(ordinal,stop);return;}
            defer(ordinal,entry.getName(),Math.max(0,entry.getSize()),"","Unqualified member extent",stop);return;
        }
        try{indexMember(archive,selected,guard,stop);}
        catch(StorageUnavailable|android.database.sqlite.SQLiteFullException pressure){throw pressure;}
        catch(Exception unavailable){
            active(stop);guard.verify();
            // Invalid encoding, unsupported compression or a temporary
            // member failure is not evidence of absent text. Retain the
            // failure independently, continue unrelated entries, retry later.
            defer(ordinal,selected.path(),selected.bytes(),selected.witness(),unavailable.getClass().getSimpleName(),stop);
        }
    }
    /** Bounded chunk of directory work, never a total inventory limit.
     * A per-archive lease prevents duplicate concurrent member reads; no
     * other archive or Download lane is serialized. */
    Coverage advance(NexusZipBrowser archive,NexusZipPathSearch.Guard guard,CancellationSignal stop,boolean retry)throws Exception{
        active(stop);guard.verify();require(archive.files()==files,"Archive directory extent changed");
        try(RandomAccessFile handle=new RandomAccessFile(lock,"rw")){
            FileLock lease;
            try{lease=handle.getChannel().tryLock();}catch(OverlappingFileLockException busy){return coverage(true);}
            if(lease==null)return coverage(true);
            try(lease){
                long ordinal=next();
                if(ordinal<=files){
                    int amount=(int)Math.min(ENTRY_WINDOW,files-ordinal+1L);
                    List<ZipEntry> entries=archive.files(ordinal-1,amount);
                    require(entries.size()==amount,"Incomplete archive roster page");
                    long began=android.os.SystemClock.elapsedRealtime();
                    for(ZipEntry entry:entries){
                        active(stop);attempt(archive,ordinal,entry,guard,stop);ordinal++;
                        // A work chunk may end between complete members,
                        // never repeatedly abort an unusually large member.
                        if(android.os.SystemClock.elapsedRealtime()-began>=1500L)break;
                    }
                }else if(retry){
                    List<Long> deferred=new ArrayList<>();
                    try(Cursor row=db.rawQuery("SELECT ordinal FROM member WHERE state='deferred' AND retry_at<=? ORDER BY retry_at,ordinal LIMIT 4",
                        args(System.currentTimeMillis()))){while(row.moveToNext())deferred.add(row.getLong(0));}
                    for(long item:deferred){
                        active(stop);List<ZipEntry> entry=archive.files(item-1,1);
                        require(entry.size()==1,"Deferred archive member disappeared");
                        attempt(archive,item,entry.get(0),guard,stop);
                    }
                }
                active(stop);guard.verify();file.setLastModified(System.currentTimeMillis());return coverage(false);
            }
        }
    }
    List<Hit> find(NexusZipBrowser archive,String query,Position after,int limit,NexusZipPathSearch.Guard guard,
                   CancellationSignal stop)throws Exception{
        if(limit<1||!NexusArchiveMemberText.canFind(query))throw new IOException("Invalid archive text query");
        active(stop);guard.verify();String term=queryTerms(query);
        ArrayList<Hit> result=new ArrayList<>();
        long ordinal=after.ordinal();int page=after.page();long observed=-1L;NexusArchiveMemberText.Selection live=null;
        String sql="SELECT p.ordinal,p.page,p.body,p.head,p.body_sha,p.head_sha,m.witness,m.path,m.bytes,m.raw_sha,m.pages "+
            "FROM archive_terms JOIN text_page p ON p.id=archive_terms.docid JOIN member m ON m.ordinal=p.ordinal "+
            "WHERE archive_terms MATCH ? AND m.state='complete' AND (p.ordinal>? OR (p.ordinal=? AND p.page>?)) "+
            "ORDER BY p.ordinal,p.page LIMIT ?";
        while(result.size()<limit){
            active(stop);int candidates=0;
            try(Cursor row=db.rawQuery(sql,args(term,ordinal,ordinal,page,CANDIDATE_WINDOW),stop)){
                while(row.moveToNext()&&result.size()<limit){
                    active(stop);candidates++;ordinal=row.getLong(0);page=row.getInt(1);
                    String body=row.getString(2),head=row.getString(3),witness=row.getString(6),sha=row.getString(9);
                    require(page>=0&&page<row.getInt(10)&&NexusArchiveMemberText.witness(witness)&&NexusArchiveMemberText.witness(sha)&&
                        NexusOriginalStore.sourceKey(body).equals(row.getString(4))&&NexusOriginalStore.sourceKey(head).equals(row.getString(5)),
                        "Archive text index page changed");
                    NexusArchiveMemberText.Hit match=NexusArchiveMemberText.indexPage(page,body,head,query,stop);
                    if(match==null)continue;
                    if(observed!=ordinal){live=archive.textMember(ordinal);observed=ordinal;}
                    require(live!=null&&witness.equals(live.witness())&&row.getString(7).equals(live.path())&&row.getLong(8)==live.bytes(),
                        "Indexed archive member changed");
                    result.add(new Hit(new Position(ordinal,page),live.path(),live.bytes(),witness,sha,match));
                }
            }
            if(candidates<CANDIDATE_WINDOW)break;
        }
        active(stop);guard.verify();file.setLastModified(System.currentTimeMillis());return result;
    }
}
