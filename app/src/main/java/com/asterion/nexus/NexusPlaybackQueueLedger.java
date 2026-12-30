package com.asterion.nexus;

import android.content.Context;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import java.io.*;
import java.util.*;

/** A private append-only metadata ledger. Published prefixes are immutable;
 * each new exact directory page and its continuation commit together.
 * A queue's total roster is not a resident Java list or a fixed-size JSON
 * file. No media bytes, account secrets or additional actions are stored. */
final class NexusPlaybackQueueLedger {
    private static final int WINDOW=32, BUILD_BATCH=128;
    private static final long EXPIRED=14L*24L*60L*60L*1000L;
    private static final String ROWS="SELECT n,uri,mime,name,identity,witness FROM items";
    private NexusPlaybackQueueLedger(){}
    private static void active() throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Playback queue cancelled");
    }
    private static void require(boolean ok,String problem) throws IOException{
        if(!ok)throw new IOException(problem);
    }
    private static File root(Context c) throws IOException{
        File dir=new File(c.getNoBackupFilesDir(),"nexus-playback-queues").getCanonicalFile();
        require(dir.isDirectory()||dir.mkdirs()||dir.isDirectory(),"Playback queue directory unavailable");
        return dir;
    }
    private static File file(Context c,String token) throws IOException{
        require(token!=null&&token.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),"Invalid playback queue token");
        return new File(root(c),token+".sqlite");
    }
    private static SQLiteDatabase open(File f,boolean writable){
        return SQLiteDatabase.openDatabase(f.getPath(),null,(writable?SQLiteDatabase.OPEN_READWRITE:SQLiteDatabase.OPEN_READONLY)
            |SQLiteDatabase.NO_LOCALIZED_COLLATORS);
    }
    private static void constraints(SQLiteDatabase db){
        db.execSQL("CREATE TABLE receipt(k INTEGER PRIMARY KEY CHECK(k=1),schema INTEGER NOT NULL,anchor INTEGER NOT NULL,count INTEGER NOT NULL,cursor TEXT)");
        db.execSQL("CREATE TABLE items(n INTEGER PRIMARY KEY,uri TEXT NOT NULL,mime TEXT NOT NULL,name TEXT NOT NULL,identity TEXT NOT NULL,witness TEXT NOT NULL,path TEXT NOT NULL)");
        db.execSQL("CREATE INDEX item_path ON items(path)");
        db.execSQL("CREATE INDEX item_identity ON items(uri,identity,n)");
    }
    private record State(int anchor,int count,String cursor){}
    private static State state(SQLiteDatabase db)throws IOException{
        try(Cursor c=db.rawQuery("SELECT schema,anchor,count,cursor FROM receipt WHERE k=1",null)){
            require(c.moveToFirst()&&c.getInt(0)==1,"Playback queue receipt unavailable");
            long anchor=c.getLong(1),count=c.getLong(2);
            require(count>0&&count<=Integer.MAX_VALUE&&anchor>=0&&anchor<count,"Invalid playback queue roster");
            return new State((int)anchor,(int)count,c.isNull(3)?null:c.getString(3));
        }
    }
    private static NexusFileOpen.PlaybackItem row(Cursor c,int expected)throws IOException{
        require(c.getLong(0)==expected,"Playback queue position changed");
        NexusFileOpen.PlaybackItem item=new NexusFileOpen.PlaybackItem(Uri.parse(c.getString(1)),c.getString(2),c.getString(3),c.getString(4));
        require(NexusPlaybackQueueStore.valid(item)&&NexusQueueParcel.witness(item).equals(c.getString(5)),"Playback queue item witness differs");
        return item;
    }
    private static NexusFileOpen.PlaybackItem get(SQLiteDatabase db,int n)throws IOException{
        try(Cursor c=db.rawQuery(ROWS+" WHERE n=?",new String[]{Integer.toString(n)})){
            require(c.moveToFirst(),"Missing playback queue position");return row(c,n);
        }
    }
    private static String path(NexusFileOpen.PlaybackItem item){
        return NexusCloudPlaybackCursor.pathKey(item.uri());
    }
    private static void room(File directory,long estimate)throws IOException{
        // Account for row/index/transaction overhead using actual available
        // phone storage. The batch size bounds transaction cost, not roster.
        require(Math.multiplyExact(estimate,8L)<=NexusPhoneBudget.INSTANCE.spendable(directory),
            "Not enough private metadata space for the complete playback queue");
    }
    private static void insert(SQLiteStatement statement,int n,NexusFileOpen.PlaybackItem item)throws IOException{
        active();require(NexusPlaybackQueueStore.valid(item),"Invalid playback queue item");
        statement.clearBindings();statement.bindLong(1,n);statement.bindString(2,item.uri().toString());
        statement.bindString(3,item.mime());statement.bindString(4,item.name());statement.bindString(5,item.identity());
        statement.bindString(6,NexusQueueParcel.witness(item));statement.bindString(7,path(item));
        statement.executeInsert();
    }
    private static SQLiteStatement writer(SQLiteDatabase db){
        return db.compileStatement("INSERT INTO items(n,uri,mime,name,identity,witness,path) VALUES(?,?,?,?,?,?,?)");
    }
    static boolean exists(Context c,String token){try{return file(c,token).isFile();}catch(Exception invalid){return false;}}
    static void touch(Context c,String token){
        try{File f=file(c,token);if(f.isFile())f.setLastModified(System.currentTimeMillis());}catch(Exception ignored){}
    }
    private static void expire(File dir){
        File[] entries=dir.listFiles();if(entries==null)return;
        long cutoff=System.currentTimeMillis()-EXPIRED;
        for(File f:entries)if(f.isFile()&&f.lastModified()<cutoff&&
            f.getName().matches("[0-9a-f-]{36}\\.(sqlite|building|json)"))f.delete();
    }
    static String write(Context c,List<NexusFileOpen.PlaybackItem> items,int anchor,NexusCloudPlaybackCursor continuation)throws Exception{
        int count=items.size();
        require(anchor>=0&&anchor<count,"Invalid playback selection");
        File dir=root(c);expire(dir);String token=UUID.randomUUID().toString();
        File target=file(c,token),part=new File(dir,token+".building");
        require(!target.exists()&&part.createNewFile(),"Playback metadata staging unavailable");
        try{
            room(dir,65536L);
            try(SQLiteDatabase db=open(part,true)){
                db.disableWriteAheadLogging();
                try(Cursor mode=db.rawQuery("PRAGMA journal_mode=DELETE",null)){
                    require(mode.moveToFirst()&&"delete".equalsIgnoreCase(mode.getString(0)),"Playback queue journal mode unavailable");
                }
                db.execSQL("PRAGMA synchronous=FULL");
                constraints(db);
                try(SQLiteStatement statement=writer(db)){
                    for(int from=0;from<count;){
                        active();int to=(int)Math.min((long)count,(long)from+BUILD_BATCH);
                        List<NexusFileOpen.PlaybackItem> pending=new ArrayList<>(to-from);long bytes=0L;
                        for(int i=from;i<to;i++){var item=items.get(i);bytes=Math.addExact(bytes,NexusQueueParcel.estimate(item));pending.add(item);}
                        room(dir,bytes);
                        db.beginTransaction();
                        try{
                            for(int i=from;i<to;i++)insert(statement,i,pending.get(i-from));
                            db.setTransactionSuccessful();
                        }finally{db.endTransaction();}
                        from=to;
                    }
                }
                db.beginTransaction();
                try{
                    active();require(items.size()==count,"Playback selection changed");
                    require(get(db,anchor).equals(items.get(anchor)),"Playback anchor changed");
                    ContentValues value=new ContentValues();
                    value.put("k",1);value.put("schema",1);value.put("anchor",anchor);value.put("count",count);
                    if(continuation==null)value.putNull("cursor");else value.put("cursor",continuation.encode());
                    db.insertOrThrow("receipt",null,value);
                    db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }
            active();
            // Nothing can reopen a partial queue. A completed private
            // database is published as one same-directory rename.
            require(part.renameTo(target),"Could not publish playback queue");
            java.io.FileDescriptor directory=android.system.Os.open(dir.getPath(),android.system.OsConstants.O_RDONLY,0);
            try{android.system.Os.fsync(directory);}finally{android.system.Os.close(directory);}
            return token;
        }finally{part.delete();new File(part.getPath()+"-journal").delete();}
    }
    static NexusPlaybackQueueStore.Snapshot read(Context c,String token)throws Exception{
        File f=file(c,token);
        require(f.isFile(),"Playback queue not found");
        try(SQLiteDatabase db=open(f,false)){
            State s=state(db);
            get(db,s.anchor);get(db,s.count-1);
            f.setLastModified(System.currentTimeMillis());
            return snapshot(f,s,s.anchor,token);
        }
    }
    private static NexusPlaybackQueueStore.Snapshot snapshot(File f,State s,int anchor,String token){
        NexusCloudPlaybackCursor continuation=s.cursor==null?null:NexusCloudPlaybackCursor.decode(s.cursor);
        return new NexusPlaybackQueueStore.Snapshot(new Rows(f,s.count),anchor,continuation,token);
    }
    static boolean isPaged(List<NexusFileOpen.PlaybackItem> rows){return rows instanceof Rows;}
    static int find(List<NexusFileOpen.PlaybackItem> rows,String uri,String identity){
        if(rows instanceof Rows p)return p.find(uri,identity);
        for(int i=0;i<rows.size();i++)if(uri.equals(rows.get(i).uri().toString())&&identity.equals(rows.get(i).identity()))return i;
        return -1;
    }
    /** Append a page only to the exact frontier which requested it. If a
     * second player already advanced it, return that existing prefix instead
     * of repeating or changing any prior row. The cursor commits even when a
     * provider page contains no applicable playable items. */
    static NexusPlaybackQueueStore.Snapshot append(Context c,String token,int count,NexusCloudPlaybackCursor expected,
            NexusCloudPlaybackCursor.Page page)throws Exception{
        File f=file(c,token);require(f.isFile()&&expected!=null,"Playback continuation unavailable");
        String frontier=expected.encode();
        try(SQLiteDatabase db=open(f,true)){
            db.execSQL("PRAGMA synchronous=FULL");
            db.beginTransaction();
            try{
                active();State old=state(db);
                require(old.count>=count,"Playback queue prefix was shortened");
                if(old.count!=count||!Objects.equals(old.cursor,frontier)){
                    db.setTransactionSuccessful();return snapshot(f,old,old.anchor,token);
                }
                List<NexusFileOpen.PlaybackItem> rows=page.getItems();
                int total=Math.addExact(old.count,rows.size());long bytes=0L;
                for(var item:rows)bytes=Math.addExact(bytes,NexusQueueParcel.estimate(item));
                room(f.getParentFile(),Math.addExact(bytes,65536L));
                try(SQLiteStatement statement=writer(db)){
                    for(int i=0;i<rows.size();i++){
                        active();var item=rows.get(i);
                        try(Cursor prior=db.rawQuery("SELECT 1 FROM items WHERE path=? LIMIT 1",new String[]{path(item)})){
                            require(!prior.moveToFirst(),"Folder changed; reopen to preserve playback order");
                        }
                        insert(statement,old.count+i,item);
                    }
                }
                NexusCloudPlaybackCursor next=page.getNext();
                String tail=next==null?null:next.encode();
                require(!Objects.equals(frontier,tail),"Playback continuation did not advance");
                ContentValues update=new ContentValues();update.put("count",total);
                if(tail==null)update.putNull("cursor");else update.put("cursor",tail);
                require(db.update("receipt",update,"k=1",null)==1,"Playback continuation receipt missing");
                active();db.setTransactionSuccessful();
                f.setLastModified(System.currentTimeMillis());
                return snapshot(f,new State(old.anchor,total,tail),old.anchor,token);
            }finally{db.endTransaction();}
        }
    }
    /** Each view freezes its exact prefix length. Subsequent atomic appends
     * cannot change an item already exposed to playback or saved history. */
    private static final class Rows extends AbstractList<NexusFileOpen.PlaybackItem> implements RandomAccess{
        private final File file;private final int count;
        private int from=-1;private List<NexusFileOpen.PlaybackItem> cache=List.of();
        Rows(File file,int count){this.file=file;this.count=count;}
        @Override public int size(){return count;}
        @Override public synchronized NexusFileOpen.PlaybackItem get(int n){
            Objects.checkIndex(n,count);
            if(n>=from&&from>=0&&n-from<cache.size())return cache.get(n-from);
            int start=n-n%WINDOW,until=(int)Math.min((long)count,(long)start+WINDOW);
            try(SQLiteDatabase db=open(file,false);Cursor c=db.rawQuery(ROWS+" WHERE n>=? AND n<? ORDER BY n",
                    new String[]{Integer.toString(start),Integer.toString(until)})){
                ArrayList<NexusFileOpen.PlaybackItem> loaded=new ArrayList<>(until-start);
                while(c.moveToNext())loaded.add(row(c,start+loaded.size()));
                require(loaded.size()==until-start,"Incomplete playback queue prefix");
                from=start;cache=List.copyOf(loaded);return cache.get(n-from);
            }catch(Exception broken){throw new IllegalStateException("Playback queue metadata unavailable",broken);}
        }
        int find(String uri,String identity){
            try(SQLiteDatabase db=open(file,false);Cursor c=db.rawQuery("SELECT n FROM items WHERE uri=? AND identity=? AND n<? ORDER BY n LIMIT 1",
                    new String[]{uri,identity,Integer.toString(count)})){
                return c.moveToFirst()?c.getInt(0):-1;
            }catch(Exception broken){return -1;}
        }
    }
}
