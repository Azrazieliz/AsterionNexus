package com.openlocal.office.core;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Persistent, read-only metadata index for a user-authorized SAF tree.
 * No file contents are opened. Never traverses storage during a search.
 * A resumable breadth-first scan runs once per tree (or by explicit refresh).
 */
public final class FgSearchIndex extends SQLiteOpenHelper {
    public interface Listener {
        void onResult(String json);
        void onProgress(String json);
    }
    private static final int PAGE=96;
    private static final int BATCH=128;
    private final Context app;
    private final Listener listener;
    private final ExecutorService scanner=Executors.newSingleThreadExecutor();
    private final ExecutorService queries=Executors.newSingleThreadExecutor();
    // Scanner and search may run at the same time. A CancellationSignal
    // has one listener, so neither may replace the other's cancellation.
    private final android.os.CancellationSignal scannerSignal=new android.os.CancellationSignal();
    private final android.os.CancellationSignal querySignal=new android.os.CancellationSignal();
    private final Set<String> scheduled=ConcurrentHashMap.newKeySet();
    private final Set<String> complete=ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String,Long> retryAfter=new ConcurrentHashMap<>();
    private volatile long lastProgressMs=0;
    private volatile boolean closed=false;
    private static final ConcurrentHashMap<String,java.util.concurrent.locks.ReentrantLock> ROOT_LEASES=new ConcurrentHashMap<>();
    private final java.util.function.Function<Uri,String> connection;

    private String grant(Uri tree){
        if(tree==null||closed)return null;
        try{
            String epoch=connection==null?"standalone-saf":connection.apply(tree);
            if(epoch==null||epoch.isEmpty())return null;
            for(android.content.UriPermission p:app.getContentResolver().getPersistedUriPermissions()){
                if(p.isReadPermission()&&p.getUri().equals(tree))
                    return FgSearchGrant.key(tree.toString(),p.getPersistedTime(),epoch);
            }
        }catch(RuntimeException unavailable){return null;}
        return null;
    }
    private void requireAuthorized(Uri tree,String captured)throws java.io.IOException{
        if(closed||Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Search stopped");
        if(captured==null||!captured.equals(grant(tree)))throw new java.io.IOException("Folder connection changed");
    }

    public FgSearchIndex(Context app,Listener listener){this(app,listener,null);}
    public FgSearchIndex(Context app,Listener listener,java.util.function.Function<Uri,String> connection){
        super(app.getApplicationContext(),"rounder-search-v1.db",null,2);
        this.app=app.getApplicationContext();
        this.listener=listener;
        this.connection=connection;
        setWriteAheadLoggingEnabled(true);
    }
    @Override public void onConfigure(SQLiteDatabase db){
        super.onConfigure(db);
        if(android.os.Build.VERSION.SDK_INT>=30)db.setCustomScalarFunction("nexus_fold_name",FgFilenameSearch::fold);
    }
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE roots (root TEXT PRIMARY KEY, active INTEGER NOT NULL DEFAULT 0, building INTEGER NOT NULL DEFAULT 0, seen INTEGER NOT NULL DEFAULT 0, error TEXT)");
        FgSearchFolderStage.addAtomicMarker(db);
        db.execSQL("CREATE TABLE files (root TEXT NOT NULL, generation INTEGER NOT NULL, doc TEXT NOT NULL, name TEXT NOT NULL, lookup TEXT NOT NULL, mime TEXT, kind TEXT NOT NULL, folder INTEGER NOT NULL, size INTEGER, modified INTEGER, parent_path TEXT NOT NULL, PRIMARY KEY(root,generation,doc))");
        db.execSQL("CREATE INDEX files_name ON files(root,generation,lookup)");
        db.execSQL("CREATE INDEX files_kind ON files(root,generation,kind,lookup)");
        db.execSQL("CREATE TABLE pending (root TEXT NOT NULL, generation INTEGER NOT NULL, doc TEXT NOT NULL, path TEXT NOT NULL, PRIMARY KEY(root,generation,doc))");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion){
        if(oldVersion!=1||newVersion!=2)throw new IllegalStateException("Search index migration required");
        FgSearchFolderStage.addAtomicMarker(db);
    }
    private static final class State {
        int active,building,legacyBuild;
        long seen;
        String error="";
    }
    private static State state(SQLiteDatabase db,String root){
        State value=new State();
        try(Cursor c=db.rawQuery("SELECT active,building,seen,error,folder_atomic FROM roots WHERE root=?",new String[]{root})){
            if(c.moveToFirst()){
                value.active=c.getInt(0);value.building=c.getInt(1);
                value.seen=c.getLong(2);value.error=c.isNull(3)?"":c.getString(3);
                if(value.building>0 && c.getInt(4)==0){
                    value.legacyBuild=value.building;
                    value.building=0; // no query or contains() may see old partial rows
                    value.seen=0;
                }
            }
        }
        return value;
    }
    private static void execute(SQLiteDatabase db,String sql,Object[] bindings){
        db.execSQL(sql,bindings);
    }
    private static final class Folder {
        final String id,path;
        Folder(String id,String path){this.id=id;this.path=path;}
    }
    private static Folder next(SQLiteDatabase db,String root,int generation){
        try(Cursor c=db.rawQuery("SELECT doc,path FROM pending WHERE root=? AND generation=? LIMIT 1",
                new String[]{root,Integer.toString(generation)})){
            return c.moveToFirst()?new Folder(c.getString(0),c.getString(1)):null;
        }
    }
    public void ensure(Uri tree,boolean force){
        ensure(tree,force,grant(tree));
    }
    private void ensure(Uri tree,boolean force,String root){
        if(tree==null||closed||root==null)return;
        if(!force && complete.contains(root))return;
        if(!force && System.currentTimeMillis()<retryAfter.getOrDefault(root,0L))return;
        if(!scheduled.add(root))return;
        if(force)complete.remove(root);
        scanner.execute(()->{
            java.util.concurrent.locks.ReentrantLock lease=ROOT_LEASES.computeIfAbsent(tree.toString(),k->new java.util.concurrent.locks.ReentrantLock());
            boolean acquired=false;
            try{lease.lockInterruptibly();acquired=true;requireAuthorized(tree,root);build(tree,force,root);}
            catch(Exception error){
                if(closed||Thread.currentThread().isInterrupted())return;
                retryAfter.put(root,System.currentTimeMillis()+60000L);
                android.util.Log.e("FG_SEARCH","Persistent index paused",error);
                try{
                    execute(getWritableDatabase(),
                        "UPDATE roots SET error=? WHERE root=?",
                        new Object[]{String.valueOf(error.getMessage()),root});
                    progress(tree,root);
                }catch(Exception ignored){}
            }finally{if(acquired)lease.unlock();scheduled.remove(root);}
        });
    }
    private void build(Uri tree,boolean force,String root) throws Exception {
        final SQLiteDatabase db=getWritableDatabase();
        State s=state(db,root);
        int generation=s.building;
        if(force || s.legacyBuild>0 || (s.active==0 && generation==0)){
            generation=Math.addExact(Math.max(s.active,Math.max(s.legacyBuild,s.building)),1);
            db.beginTransactionNonExclusive();
            try{
                execute(db,"INSERT OR REPLACE INTO roots(root,active,building,seen,error,folder_atomic) VALUES(?,?,?,?,NULL,1)",
                    new Object[]{root,s.active,generation,0});
                execute(db,"DELETE FROM pending WHERE root=?",new Object[]{root});
                execute(db,"DELETE FROM files WHERE root=? AND generation<>?",new Object[]{root,s.active});
                execute(db,"INSERT INTO pending(root,generation,doc,path) VALUES(?,?,?,?)",
                    new Object[]{root,generation,DocumentsContract.getTreeDocumentId(tree),""});
                requireAuthorized(tree,root);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }else if(generation==0){
            complete.add(root);
            return;
        }
        progress(tree,root);
        Folder folder;
        while((folder=next(db,root,generation))!=null){
            requireAuthorized(tree,root);
            boolean success=false;
            Exception last=null;
            for(int attempt=0;attempt<3&&!success;attempt++){
                try{
                    requireAuthorized(tree,root);
                    db.beginTransactionNonExclusive();
                    try{
                        FgSearchFolderStage.restart(db,root,generation);
                        db.setTransactionSuccessful();
                    }finally{db.endTransaction();}
                    visit(tree,root,generation,folder,db);
                    success=true;
                }catch(Exception error){
                    requireAuthorized(tree,root);
                    last=error;
                    if(attempt<2)Thread.sleep((attempt+1)*1200L);
                }
            }
            if(!success)throw last==null?new java.io.IOException("Unable to index directory"):last;
            requireAuthorized(tree,root);
            db.beginTransactionNonExclusive();
            try{
                FgSearchFolderStage.publish(db,root,generation,folder.id);
                requireAuthorized(tree,root);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            progress(tree,root);
        }
        requireAuthorized(tree,root);
        db.beginTransactionNonExclusive();
        try{
            FgSearchFolderStage.active(db,root,generation);
            execute(db,"UPDATE roots SET active=?,building=0,error=NULL WHERE root=?",
                new Object[]{generation,root});
            execute(db,"DELETE FROM files WHERE root=? AND generation<>?",
                new Object[]{root,generation});
            // Only after a complete replacement is available, retire stale
            // derived rows for this exact tree. Never touch the provider.
            for(String table:new String[]{"files","pending","roots"})
                db.delete(table,"root=? OR (root GLOB ? AND root<>?)",
                    new String[]{tree.toString(),FgSearchGrant.prefix(tree.toString())+"*",root});
            requireAuthorized(tree,root);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        complete.add(root);
        retryAfter.remove(root);
        progress(tree,root);
        android.util.Log.i("FG_SEARCH","Index complete root="+tree.getAuthority());
    }
    private static final String[] COLUMNS={
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };
    private static final class Entry {
        String id,name,mime,kind,path;
        boolean folder;
        long size,modified;
    }
    private void visit(Uri tree,String root,int generation,Folder folder,SQLiteDatabase db)
            throws Exception {
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,folder.id);
        ArrayList<Entry> batch=new ArrayList<>(BATCH);
        final String treeId=DocumentsContract.getTreeDocumentId(tree);
        long inspected=0;
        try(Cursor cursor=app.getContentResolver().query(children,COLUMNS,null,null,null,scannerSignal)){
            if(cursor==null)throw new java.io.IOException("Provider returned no cursor");
            final int id=cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            final int name=cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            final int mime=cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            final int size=cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
            final int modified=cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
            if(id<0||name<0||mime<0)throw new java.io.IOException("Provider omitted required metadata");
            while(cursor.moveToNext()){
                if((inspected++%BATCH)==0)requireAuthorized(tree,root);
                if(cursor.isNull(id)||cursor.isNull(name)||cursor.isNull(mime))
                    throw new java.io.IOException("Missing document identity in folder");
                Entry e=new Entry();
                e.id=cursor.getString(id);e.name=cursor.getString(name);
                if(e.id==null||e.id.isEmpty()||e.name==null||e.name.isEmpty())
                    throw new java.io.IOException("Invalid document identity in folder");
                e.mime=cursor.getString(mime);
                e.folder=DocumentsContract.Document.MIME_TYPE_DIR.equals(e.mime);
                if(treeId.equals(e.id)){
                    if(e.folder)continue; // a provider back-edge, never a new descendant
                    throw new java.io.IOException("A folder and file share the root identity");
                }
                e.kind=e.folder?"folder":kind(e.name);
                e.path=folder.path;
                e.size=size<0||cursor.isNull(size)?-1:cursor.getLong(size);
                e.modified=modified<0||cursor.isNull(modified)?0:cursor.getLong(modified);
                batch.add(e);
                if(batch.size()>=BATCH){
                    save(tree,db,root,generation,batch);batch.clear();
                    progress(tree,root,inspected);
                }
            }
            Bundle extras=cursor.getExtras();
            if(extras!=null&&(extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)||
                extras.getString(DocumentsContract.EXTRA_ERROR)!=null||
                extras.getInt(android.content.ContentResolver.EXTRA_TOTAL_COUNT,-1)>inspected))
                throw new java.io.IOException("Provider directory listing incomplete");
        }
        if(!batch.isEmpty())save(tree,db,root,generation,batch);
    }
    private void save(Uri tree,SQLiteDatabase db,String root,int generation,ArrayList<Entry> batch)throws java.io.IOException{
        requireAuthorized(tree,root);
        db.beginTransactionNonExclusive();
        try{
            FgSearchFolderStage.active(db,root,generation);
            SQLiteStatement insert=db.compileStatement(FgSearchFolderStage.APPEND);
            try{
                for(Entry e:batch){
                    insert.clearBindings();
                    insert.bindString(1,root);insert.bindLong(2,-generation);
                    insert.bindString(3,e.id);insert.bindString(4,e.name);
                    insert.bindString(5,e.name.toLowerCase(Locale.ROOT));
                    insert.bindString(6,e.mime);insert.bindString(7,e.kind);
                    insert.bindLong(8,e.folder?1:0);
                    insert.bindLong(9,e.size);insert.bindLong(10,e.modified);
                    insert.bindString(11,e.path);
                    insert.bindString(12,root);insert.bindLong(13,generation);insert.bindString(14,e.id);
                    if(insert.executeInsert()==-1L){
                        // Multiple paths may reach the same document. Never
                        // replace the first path, reschedule a visited parent,
                        // or silently accept two incompatible observations.
                        try(Cursor c=db.rawQuery("SELECT 1 FROM files WHERE root=? AND generation IN (?,?) AND doc=? "+
                                "AND name=? AND mime=? AND folder=? AND size=? AND modified=?",
                                new String[]{root,Integer.toString(generation),Integer.toString(-generation),e.id,
                                    e.name,e.mime,e.folder?"1":"0",Long.toString(e.size),Long.toString(e.modified)})){
                            if(!c.moveToFirst())throw new java.io.IOException("Conflicting document identities in folder");
                        }
                    }
                }
            }finally{insert.close();}
            requireAuthorized(tree,root);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    private static String kind(String name){
        String n=name.toLowerCase(Locale.ROOT);
        if(n.matches(".*\\.(cbz|cbr)$"))return "comic";
        if(n.matches(".*\\.(zip|7z|rar|tar|gz)$"))return "archive";
        if(n.endsWith(".epub"))return "book";
        if(n.endsWith(".pdf"))return "pdf";
        if(n.matches(".*\\.(png|jpe?g|webp|avif|gif|bmp)$"))return "image";
        if(n.matches(".*\\.(mp4|webm|mkv|mov|avi)$"))return "video";
        if(n.matches(".*\\.(mp3|m4a|flac|wav|ogg|opus)$"))return "audio";
        if(n.matches(".*\\.(glb|gltf|fbx|obj|vrm|blend|pmx|pmd)$"))return "model";
        if(n.matches(".*\\.(docx?|xlsx?|csv|txt|md|rtf|odt|ods|sdocx|pptx?)$"))return "document";
        return "file";
    }
    public void search(Uri tree,String phrase,String filter,int offset,int request){
        search(tree,phrase,filter,offset,request,"Relevance","",null,null);
    }
    public void search(Uri tree,String phrase,String filter,int offset,int request,String order,String literalName,Long minimum,Long maximum){
        if(!order.equals("Relevance")&&(!FgDirectoryOrder.ORDERS.contains(order)||order.equals("Folder order")))
            throw new IllegalArgumentException("Unsupported device search order");
        if(literalName==null||literalName.length()>256||literalName.indexOf(0)>=0||minimum!=null&&minimum<0||maximum!=null&&maximum<0||
            minimum!=null&&maximum!=null&&minimum>maximum)throw new IllegalArgumentException("Invalid device search filter");
        if(tree==null||closed)return;
        final String root=grant(tree);
        ensure(tree,false,root);
        queries.execute(()->{
            try {
                requireAuthorized(tree,root);
                SQLiteDatabase db=getReadableDatabase();
                State state=state(db,root);
                int gen=state.active>0?state.active:state.building;
                JSONObject reply=new JSONObject();
                reply.put("token",request).put("root",tree.toString()).put("offset",Math.max(0,offset))
                    .put("indexed",state.seen).put("building",state.error.isEmpty()&&(state.building!=0||(state.legacyBuild!=0||gen==0)&&scheduled.contains(root)))
                    .put("generation",gen).put("active_generation",state.active)
                    .put("error",state.error);
                JSONArray rows=new JSONArray();
                boolean more=false;
                if(gen!=0 && phrase!=null && !phrase.trim().isEmpty()){
                    FgFilenameSearch.Field column=android.os.Build.VERSION.SDK_INT>=30?
                        FgFilenameSearch.Field.DOCUMENT:FgFilenameSearch.Field.LEGACY_DOCUMENT;
                    String sql="SELECT doc,name,mime,kind,folder,size,modified,parent_path FROM files WHERE root=? AND generation=?";
                    ArrayList<String> args=new ArrayList<>();
                    args.add(root);args.add(Integer.toString(gen));
                    sql+=" AND "+column.match(phrase,args);
                    if(filter!=null&&!filter.equals("all")&&!filter.isEmpty()){
                        sql+=" AND kind=?";args.add(filter);
                    }
                    if(!literalName.isEmpty())sql+=" AND "+column.literal(literalName,args);
                    if(minimum!=null){sql+=" AND (folder=1 OR size>=CAST(? AS INTEGER))";args.add(minimum.toString());}
                    if(maximum!=null){sql+=" AND (folder=1 OR (size>=0 AND size<=CAST(? AS INTEGER)))";args.add(maximum.toString());}
                    sql+=" ORDER BY "+(order.equals("Relevance")?column.relevance(phrase,args)+"lookup,doc":FgDirectoryOrder.orderBy(order).replace("path","doc"))+" LIMIT ? OFFSET ?";
                    args.add(Integer.toString(PAGE+1));
                    args.add(Integer.toString(Math.max(0,offset)));
                    try(Cursor c=db.rawQuery(sql,args.toArray(new String[0]),querySignal)){
                        int count=0;
                        while(c.moveToNext()){
                            if(Thread.currentThread().isInterrupted()||closed)throw new java.io.InterruptedIOException("Search stopped");
                            if(++count>PAGE){more=true;break;}
                            String doc=c.getString(0),name=c.getString(1);
                            String path=c.getString(7);
                            int dot=name.lastIndexOf('.');
                            JSONObject item=new JSONObject();
                            item.put("id",doc).put("name",name)
                                .put("title",dot>0?name.substring(0,dot):name)
                                .put("mime",c.getString(2)).put("category",c.getString(3))
                                .put("folder",c.getInt(4)!=0)
                                .put("size",c.isNull(5)?-1:c.getLong(5)).put("modified",c.isNull(6)?0:c.getLong(6))
                                .put("searchPath",path).put("indexedSearch",true)
                                .put("uri",DocumentsContract.buildDocumentUriUsingTree(tree,doc).toString());
                            rows.put(item);
                        }
                    }
                }
                requireAuthorized(tree,root);
                State latest=state(db,root);
                // A first scan publishes whole directories into one scratch
                // generation. A cursor window can therefore change underneath
                // the query *without* the generation number advancing.
                if((latest.active>0?latest.active:latest.building)!=gen||
                        (state.active==0&&latest.seen!=state.seen)){
                    reply.put("catalogueChanged",true)
                        .put("building",latest.building!=0&&latest.error.isEmpty())
                        .put("error","Folder index changed; refresh results");
                    rows=new JSONArray();more=false;
                }
                reply.put("items",rows).put("hasMore",more);
                String json=reply.toString();
                requireAuthorized(tree,root);
                if(listener!=null&&!closed)listener.onResult(json);
            }catch(Exception error){
                android.util.Log.e("FG_SEARCH","Query failed",error);
                try{if(listener!=null&&!closed)listener.onResult(new JSONObject().put("token",request).put("root",tree.toString())
                    .put("items",new JSONArray()).put("error",
                        String.valueOf(error.getMessage())).toString());}
                catch(Exception ignored){}
            }
        });
    }
    public boolean contains(Uri tree,String id){
        String root=grant(tree);
        if(root==null||id==null||id.isBlank())return false;
        try{
            SQLiteDatabase db=getReadableDatabase();
            State s=state(db,root);
            int gen=s.active>0?s.active:s.building;
            if(gen==0)return false;
            try(Cursor c=db.rawQuery("SELECT 1 FROM files WHERE root=? AND generation=? AND doc=? LIMIT 1",
                    new String[]{root,Integer.toString(gen),id})){
                if(!c.moveToFirst())return false;
                requireAuthorized(tree,root);
                State now=state(db,root);
                return (now.active>0?now.active:now.building)==gen;
            }
        }catch(Exception error){return false;}
    }
    @Override public synchronized void close(){
        closed=true;
        scannerSignal.cancel();
        querySignal.cancel();
        scanner.shutdownNow();
        queries.shutdownNow();
        super.close();
    }
    private void progress(Uri tree,String root){progress(tree,root,0);}
    private void progress(Uri tree,String root,long inspected){
        long now=android.os.SystemClock.elapsedRealtime();
        if(now-lastProgressMs<1300L&&!complete.contains(root)&&!retryAfter.containsKey(root))return;
        lastProgressMs=now;
        try{
            State s=state(getReadableDatabase(),root);
            requireAuthorized(tree,root);
            if(listener!=null&&!closed)listener.onProgress(new JSONObject().put("root",tree.toString())
                .put("indexed",s.seen).put("inspected_in_folder",inspected).put("building",s.error.isEmpty()&&s.building!=0)
                .put("generation",s.active>0?s.active:s.building).put("active_generation",s.active)
                .put("error",s.error).toString());
        }catch(Exception ignored){}
    }
}
