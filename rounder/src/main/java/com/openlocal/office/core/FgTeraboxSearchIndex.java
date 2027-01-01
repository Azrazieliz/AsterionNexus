package com.openlocal.office.core;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.os.SystemClock;
import android.os.CancellationSignal;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** A persistent filename/metadata index for an authenticated TeraBox account.
 * The web-cookie is owned exclusively by FgTeraboxClient. Search never contacts
 * TeraBox: a background paged scan builds an incremental, resumable local index.
 * Never downloads source media, stores credentials, or deletes cloud files.
 */
public final class FgTeraboxSearchIndex extends SQLiteOpenHelper {
    public interface Listener {
        void onSearch(String response);
        void onProgress(String response);
    }
    private static final int LIMIT=96;
    private static final long REFRESH_MS=24L*60*60*1000L;
    private static final long DIRECTORY_PROBE_INTERVAL_MS=5L*60*1000L;
    private static final long DELTA_REFRESH_MS=60L*60*1000L;
    private static final long DELTA_PROBE_INTERVAL_MS=30_000L;
    private static final ConcurrentHashMap<String,java.util.concurrent.locks.ReentrantLock> SCAN_LOCKS=new ConcurrentHashMap<>();
    private final FgTeraboxClient cloud;
    private final Context context;
    private final String boundScope;
    private volatile boolean closed=false;
    private final Listener listener;
    private final ScheduledExecutorService scanner=Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService queries=Executors.newSingleThreadExecutor();
    // One listener owns one interactive search stream. Keep only the newest
    // requested page/query and cancel obsolete native SQLite work.
    private Future<?> pendingQuery;
    private CancellationSignal pendingQueryCancellation;
    private final Set<String> running=ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String,Long> retryAfter=new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String,ScheduledFuture<?>> scheduledRetries=new ConcurrentHashMap<>();
    private volatile long lastProgressMs=0;

    public FgTeraboxSearchIndex(Context context,FgTeraboxClient cloud,Listener listener) {
        this(context,cloud,null,listener);
    }
    public FgTeraboxSearchIndex(Context context,FgTeraboxClient cloud,String scope,Listener listener) {
        super(context.getApplicationContext(),"rounder-terabox-search-v1.db",null,23);
        this.cloud=cloud;
        this.context=context.getApplicationContext();
        this.boundScope=scope;
        this.listener=listener;
        setWriteAheadLoggingEnabled(true);
    }
    @Override public void onConfigure(SQLiteDatabase db){
        super.onConfigure(db);
        if(android.os.Build.VERSION.SDK_INT>=30)db.setCustomScalarFunction("nexus_fold_name",FgFilenameSearch::fold);
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE accounts (scope TEXT PRIMARY KEY, active INTEGER NOT NULL DEFAULT 0, building INTEGER NOT NULL DEFAULT 0, indexed INTEGER NOT NULL DEFAULT 0, error TEXT, completed_at INTEGER NOT NULL DEFAULT 0, intake_revision INTEGER NOT NULL DEFAULT 0, scan_retry_at INTEGER NOT NULL DEFAULT 0, next_probe_at INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE objects (scope TEXT NOT NULL, generation INTEGER NOT NULL, path TEXT NOT NULL, name TEXT NOT NULL, needle TEXT NOT NULL, kind TEXT NOT NULL, folder INTEGER NOT NULL, size INTEGER, modified INTEGER, parent TEXT NOT NULL, checksum TEXT, listing_page INTEGER NOT NULL DEFAULT 1, preview_missing INTEGER NOT NULL DEFAULT 0, fs_id INTEGER NOT NULL DEFAULT 0, intake_revision INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(scope,generation,path))");
        db.execSQL("CREATE INDEX objects_lookup ON objects(scope,generation,needle)");
        db.execSQL("CREATE INDEX objects_type ON objects(scope,generation,kind)");
        db.execSQL("CREATE INDEX objects_home_recency ON objects(scope,generation,kind,modified DESC,path)");
        db.execSQL("CREATE INDEX objects_provider_identity ON objects(scope,generation,fs_id,path)");
        db.execSQL("CREATE INDEX objects_exact ON objects(scope,generation,checksum,size,fs_id,path)");
        db.execSQL("CREATE INDEX objects_candidates ON objects(scope,generation,needle,size)");
        db.execSQL("CREATE TABLE pending (scope TEXT NOT NULL, generation INTEGER NOT NULL, path TEXT NOT NULL, page INTEGER NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, retry_at INTEGER NOT NULL DEFAULT 0, error TEXT, epoch INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(scope,generation,path))");
        db.execSQL("CREATE INDEX pending_due ON pending(scope,generation,retry_at,path)");
        db.execSQL("CREATE INDEX pending_failed ON pending(scope,generation,retry_at,path) WHERE attempts>0");
        db.execSQL("CREATE INDEX objects_artwork_delta ON objects(scope,generation,kind,intake_revision,path)");
        db.execSQL("CREATE INDEX objects_preview ON objects(scope,generation,kind,preview_missing)");
        db.execSQL("CREATE TABLE preview_marks (scope TEXT NOT NULL, path TEXT NOT NULL, marked INTEGER NOT NULL DEFAULT 1, PRIMARY KEY(scope,path))");
        createIncrementalTables(db);
        createRemovalTable(db);
        createReconciliationTables(db);
        createPreviewDeltaIndex(db);
        createCorpusDeltaIndexes(db);
        createDirectoryViews(db);
        createIncomingCatalogue(db);
        FgModelPreviewDependencies.create(db);
        createListingOrder(db);
    }
    /** Native normal-listing offsets, distinct from newest-first delta observations.
     * Unknown historic offsets stay unknown until a complete ordinary directory pass. */
    private static void createListingOrder(SQLiteDatabase db){
        db.execSQL("ALTER TABLE objects ADD COLUMN listing_rank INTEGER NOT NULL DEFAULT -1");
        db.execSQL("ALTER TABLE scan_seen ADD COLUMN listing_rank INTEGER NOT NULL DEFAULT -1");
        db.execSQL("ALTER TABLE scan_seen ADD COLUMN rank_revision INTEGER NOT NULL DEFAULT -1");
        db.execSQL("CREATE INDEX objects_listing_rank ON objects(scope,generation,parent,(CASE WHEN listing_rank>=0 THEN listing_rank ELSE 9223372036854775807 END),path)");
        db.execSQL("CREATE INDEX objects_missing_listing_rank ON objects(scope,generation,parent,path) WHERE listing_rank<0");
        db.execSQL("CREATE TRIGGER directory_view_listing_rank AFTER UPDATE OF listing_rank ON objects WHEN NEW.listing_rank<>OLD.listing_rank BEGIN "+
            "INSERT OR IGNORE INTO directory_revisions VALUES(NEW.scope,NEW.generation,NEW.parent,0); "+
            "UPDATE directory_revisions SET revision=revision+1 WHERE scope=NEW.scope AND generation=NEW.generation AND parent=NEW.parent; END");
    }
    private static void createDirectoryViews(SQLiteDatabase db){
        db.execSQL("CREATE TABLE directory_revisions(scope TEXT NOT NULL,generation INTEGER NOT NULL,parent TEXT NOT NULL,revision INTEGER NOT NULL,PRIMARY KEY(scope,generation,parent))");
        db.execSQL("INSERT INTO directory_revisions SELECT scope,generation,parent,1 FROM objects GROUP BY scope,generation,parent");
        for(String event:new String[]{"INSERT","DELETE"}){
            String row=event.equals("INSERT")?"NEW":"OLD";
            db.execSQL("CREATE TRIGGER directory_view_"+event.toLowerCase(java.util.Locale.ROOT)+" AFTER "+event+" ON objects BEGIN "+
                "INSERT OR IGNORE INTO directory_revisions VALUES("+row+".scope,"+row+".generation,"+row+".parent,0); "+
                "UPDATE directory_revisions SET revision=revision+1 WHERE scope="+row+".scope AND generation="+row+".generation AND parent="+row+".parent; END");
        }
        db.execSQL("CREATE TRIGGER directory_view_update AFTER UPDATE OF scope,generation,path,name,folder,kind,size,modified,parent,fs_id ON objects BEGIN "+
            "INSERT OR IGNORE INTO directory_revisions VALUES(OLD.scope,OLD.generation,OLD.parent,0); "+
            "INSERT OR IGNORE INTO directory_revisions VALUES(NEW.scope,NEW.generation,NEW.parent,0); "+
            "UPDATE directory_revisions SET revision=revision+1 WHERE (scope=OLD.scope AND generation=OLD.generation AND parent=OLD.parent) OR (scope=NEW.scope AND generation=NEW.generation AND parent=NEW.parent); END");
        db.execSQL("CREATE INDEX objects_directory_name ON objects(scope,generation,parent,folder DESC,name COLLATE NOCASE,path)");
        db.execSQL("CREATE INDEX objects_directory_size ON objects(scope,generation,parent,folder DESC,size,path)");
        db.execSQL("CREATE INDEX objects_directory_date ON objects(scope,generation,parent,folder DESC,modified,path)");
    }
    private static void createCorpusDeltaIndexes(SQLiteDatabase db){
        db.execSQL("CREATE INDEX IF NOT EXISTS objects_corpus_delta ON objects(scope,generation,intake_revision,path) WHERE folder=0");
        db.execSQL("CREATE INDEX IF NOT EXISTS removed_corpus_delta ON removed_objects(scope,generation,removal_revision,path)");
        db.execSQL("CREATE INDEX IF NOT EXISTS removed_duplicate_identity ON removed_objects(scope,path,fs_id,size,modified,checksum)");
        db.execSQL("CREATE TABLE catalogue_identity(id TEXT PRIMARY KEY)");
        db.execSQL("INSERT INTO catalogue_identity VALUES(?)",new Object[]{java.util.UUID.randomUUID().toString()});
    }
    public String corpusCatalogueIdentity(){
        try(Cursor row=getReadableDatabase().rawQuery("SELECT id FROM catalogue_identity",null)){
            if(!row.moveToFirst())throw new IllegalStateException("Catalogue identity missing");
            return row.getString(0);
        }
    }
    private static void createPreviewDeltaIndex(SQLiteDatabase db){
        db.execSQL("CREATE INDEX IF NOT EXISTS objects_preview_delta ON objects(scope,generation,intake_revision,path) WHERE folder=0 AND size>0 AND kind IN ('image','video','audio','book','comic','pdf','archive','document')");
    }
    private static void createReconciliationTables(SQLiteDatabase db){
        db.execSQL("CREATE INDEX IF NOT EXISTS objects_parent ON objects(scope,generation,parent,path)");
        db.execSQL("CREATE TABLE suspect_locations(scope TEXT NOT NULL,generation INTEGER NOT NULL,path TEXT NOT NULL,parent TEXT NOT NULL,source_revision INTEGER NOT NULL,first_missing_at INTEGER NOT NULL,retry_at INTEGER NOT NULL,attempts INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,generation,path))");
        db.execSQL("CREATE INDEX suspect_due ON suspect_locations(scope,generation,retry_at,path)");
    }
    private static void createRemovalTable(SQLiteDatabase db){
        db.execSQL("CREATE TABLE removed_objects(scope TEXT NOT NULL,generation INTEGER NOT NULL,path TEXT NOT NULL,name TEXT NOT NULL,parent TEXT NOT NULL,kind TEXT NOT NULL,size INTEGER,modified INTEGER,fs_id INTEGER NOT NULL,checksum TEXT,source_revision INTEGER NOT NULL,removal_revision INTEGER NOT NULL,marked INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,generation,path,removal_revision))");
        db.execSQL("CREATE INDEX removed_artwork_delta ON removed_objects(scope,generation,kind,removal_revision,path)");
        db.execSQL("CREATE TABLE catalogue_removals(scope TEXT PRIMARY KEY,removed INTEGER NOT NULL DEFAULT 0)");
    }
    /** A positive newest-first probe has its own persistent checkpoint.
     * It never changes the active catalogue generation, clears objects or
     * treats a page it did not enumerate as evidence of deletion. */
    private static void createIncomingCatalogue(SQLiteDatabase db){
        db.execSQL("ALTER TABLE directory_checks ADD COLUMN delta_at INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE directory_checks ADD COLUMN delta_watermark INTEGER NOT NULL DEFAULT -1");
        db.execSQL("UPDATE directory_checks SET delta_at=checked_at WHERE checked_at>0");
        db.execSQL("CREATE INDEX directory_delta_due ON directory_checks(scope,delta_at,path) WHERE checked_at>0");
        db.execSQL("CREATE TABLE incoming_catalogue(scope TEXT NOT NULL,generation INTEGER NOT NULL,path TEXT NOT NULL,floor INTEGER NOT NULL,page INTEGER NOT NULL,first_signature TEXT NOT NULL DEFAULT '',last_modified INTEGER NOT NULL DEFAULT 0,observed_high INTEGER NOT NULL DEFAULT 0,saw_file INTEGER NOT NULL DEFAULT 0,baseline_revision INTEGER NOT NULL DEFAULT 0,unchanged_pages INTEGER NOT NULL DEFAULT 0,epoch INTEGER NOT NULL,retry_at INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,path))");
        db.execSQL("CREATE INDEX incoming_catalogue_due ON incoming_catalogue(scope,retry_at,path)");
    }
    private static void createIncrementalTables(SQLiteDatabase db){
        db.execSQL("CREATE TABLE directory_checks(scope TEXT NOT NULL,path TEXT NOT NULL,checked_at INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,path))");
        db.execSQL("CREATE INDEX directory_due ON directory_checks(scope,checked_at,path)");
        db.execSQL("CREATE TABLE scan_seen(scope TEXT NOT NULL,generation INTEGER NOT NULL,parent TEXT NOT NULL,path TEXT NOT NULL,page INTEGER NOT NULL,PRIMARY KEY(scope,generation,parent,path))");
        db.execSQL("CREATE TABLE catalogue_metrics(scope TEXT PRIMARY KEY,inserted INTEGER NOT NULL DEFAULT 0,updated INTEGER NOT NULL DEFAULT 0,unchanged INTEGER NOT NULL DEFAULT 0,deferred INTEGER NOT NULL DEFAULT 0)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion){
        if(oldVersion<2){
            db.execSQL("ALTER TABLE objects ADD COLUMN checksum TEXT");
            db.execSQL("ALTER TABLE objects ADD COLUMN listing_page INTEGER NOT NULL DEFAULT 1");
            db.execSQL("CREATE INDEX objects_exact ON objects(scope,generation,checksum,size)");
            db.execSQL("CREATE INDEX objects_candidates ON objects(scope,generation,needle,size)");
        }
        if(oldVersion<3){
            db.execSQL("ALTER TABLE objects ADD COLUMN preview_missing INTEGER NOT NULL DEFAULT 0");
            db.execSQL("CREATE INDEX objects_preview ON objects(scope,generation,kind,preview_missing)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preview_marks (scope TEXT NOT NULL, path TEXT NOT NULL, marked INTEGER NOT NULL DEFAULT 1, PRIMARY KEY(scope,path))");
            // Retain last-observed metadata; later directory checks fill missing fields.
        }
        // Keep the existing searchable generation during the first refresh.
        if(oldVersion<4)db.execSQL("ALTER TABLE accounts ADD COLUMN completed_at INTEGER NOT NULL DEFAULT 0");
        if(oldVersion<5){
            db.execSQL("ALTER TABLE objects ADD COLUMN fs_id INTEGER NOT NULL DEFAULT 0");
            // Missing historical provider IDs remain unknown until observed.
        }
        // Additive index: preserve every existing catalogue row and generation.
        if(oldVersion<6)db.execSQL("CREATE INDEX IF NOT EXISTS objects_home_recency ON objects(scope,generation,kind,modified DESC,path)");
        // Identity lookup is an additive query index, not a second catalogue.
        if(oldVersion<7)db.execSQL("CREATE INDEX IF NOT EXISTS objects_provider_identity ON objects(scope,generation,fs_id,path)");
        if(oldVersion<8){
            db.execSQL("ALTER TABLE pending ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE pending ADD COLUMN retry_at INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE pending ADD COLUMN error TEXT");
            db.execSQL("CREATE INDEX IF NOT EXISTS pending_due ON pending(scope,generation,retry_at,path)");
        }
        if(oldVersion<9){
            db.execSQL("ALTER TABLE accounts ADD COLUMN intake_revision INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE accounts ADD COLUMN scan_retry_at INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE objects ADD COLUMN intake_revision INTEGER NOT NULL DEFAULT 0");
            db.execSQL("CREATE INDEX IF NOT EXISTS pending_failed ON pending(scope,generation,retry_at,path) WHERE attempts>0");
            db.execSQL("CREATE INDEX IF NOT EXISTS objects_artwork_delta ON objects(scope,generation,kind,intake_revision,path)");
        }
        if(oldVersion<10){
            db.execSQL("ALTER TABLE accounts ADD COLUMN next_probe_at INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE pending ADD COLUMN epoch INTEGER NOT NULL DEFAULT 0");
            createIncrementalTables(db);
            // Preserve in-flight page evidence before merging previous rows.
            db.execSQL("INSERT OR IGNORE INTO scan_seen(scope,generation,parent,path,page) "+
                "SELECT o.scope,o.generation,o.parent,o.path,o.listing_page FROM objects o JOIN pending p "+
                "ON p.scope=o.scope AND p.generation=o.generation AND p.path=o.parent "+
                "WHERE o.listing_page>0 AND o.listing_page<p.page");
            // Merge unseen rows from a previous complete snapshot into the
            // interrupted refresh. The latter's fresh observations win.
            db.execSQL("UPDATE accounts SET intake_revision=intake_revision+1 WHERE active>0 AND building>0 AND active<>building");
            db.execSQL("INSERT OR IGNORE INTO objects(scope,generation,path,name,needle,kind,folder,size,modified,parent,checksum,listing_page,preview_missing,fs_id,intake_revision) "+
                "SELECT o.scope,a.building,o.path,o.name,o.needle,o.kind,o.folder,o.size,o.modified,o.parent,o.checksum,o.listing_page,o.preview_missing,o.fs_id,a.intake_revision "+
                "FROM objects o JOIN accounts a ON a.scope=o.scope AND a.active=o.generation "+
                "WHERE a.active>0 AND a.building>0 AND a.active<>a.building "+
                "AND NOT EXISTS(SELECT 1 FROM objects n WHERE n.scope=o.scope AND n.generation=a.building AND n.path=o.path) "+
                "AND (o.fs_id<=0 OR NOT EXISTS(SELECT 1 FROM objects n WHERE n.scope=o.scope AND n.generation=a.building AND n.fs_id=o.fs_id))");
            db.execSQL("UPDATE accounts SET active=building WHERE building>0");
            // Superseded snapshots are historical evidence, not live rows.
            db.execSQL("UPDATE accounts SET indexed=(SELECT COUNT(*) FROM objects o WHERE o.scope=accounts.scope AND o.generation=accounts.active)");
            db.execSQL("INSERT OR IGNORE INTO directory_checks(scope,path,checked_at) SELECT scope,'/',completed_at FROM accounts WHERE active>0");
            db.execSQL("INSERT OR IGNORE INTO directory_checks(scope,path,checked_at) "+
                "SELECT o.scope,o.path,a.completed_at FROM objects o JOIN accounts a ON a.scope=o.scope AND a.active=o.generation WHERE o.folder=1");
            db.execSQL("UPDATE accounts SET next_probe_at=? WHERE active>0",new Object[]{System.currentTimeMillis()+DIRECTORY_PROBE_INTERVAL_MS});
        }
        if(oldVersion<11)createRemovalTable(db);
        if(oldVersion<12)createReconciliationTables(db);
        if(oldVersion<13)createPreviewDeltaIndex(db);
        if(oldVersion<14)createCorpusDeltaIndexes(db);
        if(oldVersion<15)createDirectoryViews(db);
        if(oldVersion<16)createIncomingCatalogue(db);
        if(oldVersion<17)FgModelPreviewDependencies.create(db);
        if(oldVersion<19)FgModelPreviewDependencies.upgrade(db);
        if(oldVersion<20){
            // Preserve the entire catalogue and existing exact lookup prefix.
            // The extended tail permits true checksum-cohort keyset pages.
            db.execSQL("DROP INDEX IF EXISTS objects_exact");
            db.execSQL("CREATE INDEX objects_exact ON objects(scope,generation,checksum,size,fs_id,path)");
        }
        if(oldVersion<21)db.execSQL("CREATE INDEX IF NOT EXISTS removed_duplicate_identity ON removed_objects(scope,path,fs_id,size,modified,checksum)");
        if(oldVersion<22){
            // Correct existing filename-recognized animation rows without
            // changing file identities, revisions, ratings or reindexing.
            db.execSQL("UPDATE objects SET kind='image' WHERE folder=0 AND kind<>'image' AND "+
                "(lower(name) LIKE '%.apng' OR lower(name) LIKE '%.ugoira.zip' OR lower(name) LIKE '%.ugoira')");
        }
        if(oldVersion<23){
            createListingOrder(db);
            // Old in-flight page records have no within-page positions. Restart
            // only those unfinished directories, never their committed originals.
            db.execSQL("UPDATE pending SET page=1,epoch=epoch+1 WHERE page>1");
            db.execSQL("DELETE FROM scan_seen");
        }
    }
    private static final class State {
        int active,building;
        long indexed,completedAt,intakeRevision,scanRetryAt;
        String error="";
    }
    private static State state(SQLiteDatabase db,String scope) {
        State s=new State();
        try(Cursor c=db.rawQuery("SELECT active,building,indexed,error,completed_at,intake_revision,scan_retry_at FROM accounts WHERE scope=?",
                new String[]{scope})){
            if(c.moveToFirst()){
                s.active=c.getInt(0);s.building=c.getInt(1);
                s.indexed=c.getLong(2);s.error=c.isNull(3)?"":c.getString(3);s.completedAt=c.getLong(4);
                s.intakeRevision=c.getLong(5);s.scanRetryAt=c.getLong(6);
            }
        }
        return s;
    }
    /** Account-local monotonic intake revision. Commit it with the metadata
     * mutation, not with network request dispatch. Never infer sequence from
     * filename ordering or a wall clock that can move backwards. */
    private static long advanceRevision(SQLiteDatabase db,String scope){
        db.execSQL("UPDATE accounts SET intake_revision=intake_revision+1 WHERE scope=?",new Object[]{scope});
        return android.database.DatabaseUtils.longForQuery(db,"SELECT intake_revision FROM accounts WHERE scope=?",new String[]{scope});
    }
    private static void metrics(SQLiteDatabase db,String scope,long inserted,long updated,long unchanged,long deferred){
        db.execSQL("INSERT OR IGNORE INTO catalogue_metrics(scope) VALUES(?)",new Object[]{scope});
        db.execSQL("UPDATE catalogue_metrics SET inserted=inserted+?,updated=updated+?,unchanged=unchanged+?,deferred=deferred+? WHERE scope=?",
            new Object[]{inserted,updated,unchanged,deferred,scope});
    }
    /** Restart only a changed directory's pending page cursor. */
    private static void invalidateDirectory(SQLiteDatabase db,String scope,int generation,String path){
        if(generation<=0)return;
        long baseline=android.database.DatabaseUtils.longForQuery(db,
            "SELECT COUNT(*) FROM directory_checks WHERE scope=? AND path=? AND checked_at>0",new String[]{scope,path});
        long pending=android.database.DatabaseUtils.longForQuery(db,
            "SELECT COUNT(*) FROM pending WHERE scope=? AND generation=? AND path=?",new String[]{scope,Integer.toString(generation),path});
        db.delete("incoming_catalogue","scope=? AND path=?",new String[]{scope,path});
        if(baseline>0&&pending==0){
            // Exact verified local mutations already updated the rows. A
            // million-file parent must not be enumerated again for each edit.
            db.execSQL("UPDATE directory_checks SET delta_at=0 WHERE scope=? AND path=?",new Object[]{scope,path});
            db.execSQL("UPDATE accounts SET next_probe_at=0 WHERE scope=?",new Object[]{scope});
            return;
        }
        // Only an unfinished initial or explicitly requested integrity pass
        // needs its offset reset when the underlying directory changed.
        db.execSQL("INSERT OR IGNORE INTO pending(scope,generation,path,page) VALUES(?,?,?,1)",new Object[]{scope,generation,path});
        db.execSQL("UPDATE pending SET page=1,epoch=epoch+1,retry_at=0,attempts=0,error=NULL WHERE scope=? AND generation=? AND path=?",new Object[]{scope,generation,path});
        db.execSQL("DELETE FROM scan_seen WHERE scope=? AND generation=? AND parent=?",new Object[]{scope,generation,path});
        db.execSQL("INSERT OR IGNORE INTO directory_checks(scope,path,checked_at) VALUES(?,?,0)",new Object[]{scope,path});
        db.execSQL("UPDATE accounts SET building=? WHERE scope=?",new Object[]{generation,scope});
    }
    private static String parentPath(String path){
        int slash=path.lastIndexOf('/');
        return slash<=0?"/":path.substring(0,slash);
    }
    private static String deferredPageMessage(SQLiteDatabase db,String scope,int generation){
        String[] args={scope,Integer.toString(generation)};
        long count=android.database.DatabaseUtils.longForQuery(db,
            "SELECT COUNT(*) FROM pending WHERE scope=? AND generation=? AND attempts>0",args);
        if(count==0)return "";
        String reason="";
        try(Cursor row=db.rawQuery("SELECT error FROM pending WHERE scope=? AND generation=? AND attempts>0 ORDER BY retry_at,path LIMIT 1",args)){
            if(row.moveToFirst()&&!row.isNull(0))reason=row.getString(0);
        }
        return count+" folder page(s) awaiting retry"+(reason.isEmpty()?"":" · "+reason);
    }
    private static final class Task {
        final String path;
        final int page,attempts;
        final long epoch;
        Task(String path,int page,int attempts,long epoch){this.path=path;this.page=page;this.attempts=attempts;this.epoch=epoch;}
    }
    private static Task next(SQLiteDatabase db,String scope,int generation){
        try(Cursor c=db.rawQuery("SELECT path,page,attempts,epoch FROM pending WHERE scope=? AND generation=? AND retry_at<=? ORDER BY attempts,path LIMIT 1",
                new String[]{scope,Integer.toString(generation),Long.toString(System.currentTimeMillis())})){
            return c.moveToFirst()?new Task(c.getString(0),c.getInt(1),c.getInt(2),c.getLong(3)):null;
        }
    }
    private static final class PendingStatus {
        long count,blocked,nextRetry;
        String reason="";
    }
    private static PendingStatus pendingStatus(SQLiteDatabase db,String scope,int generation){
        PendingStatus result=new PendingStatus();
        if(generation<=0)return result;
        String[] args={scope,Integer.toString(generation)};
        try(Cursor c=db.rawQuery("SELECT COUNT(*),COALESCE(SUM(CASE WHEN attempts>0 THEN 1 ELSE 0 END),0),COALESCE(MIN(retry_at),0) FROM pending WHERE scope=? AND generation=?",args)){
            if(c.moveToFirst()){
                result.count=c.getLong(0);result.blocked=c.getLong(1);result.nextRetry=c.getLong(2);
            }
        }
        try(Cursor c=db.rawQuery("SELECT error FROM pending WHERE scope=? AND generation=? AND attempts>0 AND error IS NOT NULL ORDER BY retry_at,path LIMIT 1",args)){
            if(c.moveToFirst())result.reason=c.getString(0);
        }
        return result;
    }
    private static String pendingMessage(PendingStatus pending){
        if(pending.blocked==0)return "";
        return pending.blocked+" folder page(s) awaiting retry"+
            (pending.reason.isEmpty()?"":" · "+pending.reason);
    }
    private static boolean taskCurrent(SQLiteDatabase db,String scope,int generation,Task task){
        try(Cursor c=db.rawQuery("SELECT 1 FROM pending p JOIN accounts a ON a.scope=p.scope AND a.building=p.generation WHERE p.scope=? AND p.generation=? AND p.path=? AND p.page=? AND p.attempts=? AND p.epoch=? LIMIT 1",
                new String[]{scope,Integer.toString(generation),task.path,Integer.toString(task.page),Integer.toString(task.attempts),Long.toString(task.epoch)})){
            return c.moveToFirst();
        }
    }
    private static final class IncompleteListing extends java.io.IOException {
        IncompleteListing(){super("Directory listing contains incomplete or inconsistent entries");}
    }
    private static final class PaginationChanged extends java.io.IOException {
        PaginationChanged(){super("Directory pagination changed; restart this folder enumeration");}
    }
    private Exception classifyDirectoryFailure(String scope,FgTeraboxClient scoped,Task task,
            Exception failure,java.util.function.BooleanSupplier keepGoing,long deadline)throws Exception{
        return FgDirectoryFailure.classify(task.path,failure,()->{
            if(closed||Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean()||
                    SystemClock.elapsedRealtime()>=deadline)
                throw new java.io.InterruptedIOException("Catalogue check interrupted");
            scoped.requireScope(scope);
            if(!scope.equals(connectedScope()))throw new java.io.IOException("Cloud account changed");
            scoped.checkSavedBrowseRoot(scope); // Live, session-fenced; no thumbnail or identity enrollment.
            scoped.requireScope(scope);
            if(closed||Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean()||
                    SystemClock.elapsedRealtime()>=deadline||!scope.equals(connectedScope()))
                throw new java.io.InterruptedIOException("Catalogue check interrupted");
        });
    }
    private static boolean folderFailure(Exception error){
        return error instanceof FgDirectoryFailure.UnavailablePage||
            error instanceof IncompleteListing || error instanceof PaginationChanged ||
            error instanceof FgTeraboxClient.DirectoryChanged ||
            (error instanceof FgTeraboxClient.MetadataFailure&&
                "directory listing".equals(((FgTeraboxClient.MetadataFailure)error).operation)&&
                !((FgTeraboxClient.MetadataFailure)error).sessionExpired);
    }
    private void deferPage(SQLiteDatabase db,String scope,int generation,Task task,Exception error){
        long now=System.currentTimeMillis();
        long delay=Math.min(15L*60*1000L,30_000L*(1L<<Math.min(5,task.attempts)));
        db.beginTransactionNonExclusive();
        try{
            if(taskCurrent(db,scope,generation,task)){
                if(error instanceof PaginationChanged||error instanceof FgTeraboxClient.DirectoryChanged){
                    // Page offsets changed. Clear only this pass's seen
                    // evidence, not committed rows or child tasks.
                    db.execSQL("DELETE FROM scan_seen WHERE scope=? AND generation=? AND parent=?",
                        new Object[]{scope,generation,task.path});
                    db.execSQL("UPDATE pending SET page=1,attempts=?,retry_at=?,error=?,epoch=epoch+1 WHERE scope=? AND generation=? AND path=?",
                        new Object[]{Math.min(30,task.attempts+1),now+delay,safeCatalogFailure(error),scope,generation,task.path});
                }else db.execSQL("UPDATE pending SET attempts=?,retry_at=?,error=? WHERE scope=? AND generation=? AND path=? AND page=?",
                    new Object[]{Math.min(30,task.attempts+1),now+delay,safeCatalogFailure(error),scope,generation,task.path,task.page});
                db.execSQL("UPDATE accounts SET error=? WHERE scope=? AND building=?",
                    new Object[]{deferredPageMessage(db,scope,generation),scope,generation});
                metrics(db,scope,0,0,0,1);
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    private String connectedScope(){
        if(closed||!cloud.configured())return "";
        String scope=cloud.metadataScope();
        return scope==null||(boundScope!=null&&!scope.equals(boundScope))?"":scope;
    }
    private synchronized void scheduleRateRetry(String scope,long deadline){
        if(closed||!scope.equals(connectedScope()))return;
        ScheduledFuture<?> existing=scheduledRetries.get(scope);
        if(existing!=null&&!existing.isDone()&&!existing.isCancelled())return;
        long delay=Math.max(1_000L,deadline-System.currentTimeMillis());
        try{
            ScheduledFuture<?> task=scanner.schedule(()->{
                scheduledRetries.remove(scope);
                ensure(false);
            },delay,TimeUnit.MILLISECONDS);
            scheduledRetries.put(scope,task);
        }catch(java.util.concurrent.RejectedExecutionException closedScanner){/* View closed. */}
    }
    public synchronized void ensure(boolean force){
        if(closed)return;
        String scope=connectedScope();
        if(scope.isEmpty())return;
        // A refresh command cannot override a provider-imposed deadline.
        long blockedUntil=retryAfter.getOrDefault(scope,0L);
        if(System.currentTimeMillis()<blockedUntil){scheduleRateRetry(scope,blockedUntil);return;}
        if(!running.add(scope))return;
        ScheduledFuture<?> prior=scheduledRetries.remove(scope);
        if(prior!=null)prior.cancel(false);
        scanner.execute(()->{
            java.util.concurrent.locks.ReentrantLock lease=SCAN_LOCKS.computeIfAbsent(scope,k->new java.util.concurrent.locks.ReentrantLock());
            boolean acquired=false;
            long rateRetry=0L;
            try{
                lease.lockInterruptibly();acquired=true;
                if(!closed){
                    boolean done=scan(scope,force,()->true,24,SystemClock.elapsedRealtime()+12_000L);
                    State snapshot=state(getReadableDatabase(),scope);
                    if(!done&&snapshot.building>0){
                        PendingStatus pending=pendingStatus(getReadableDatabase(),scope,snapshot.building);
                        if(pending.count>0)rateRetry=Math.max(Math.max(System.currentTimeMillis()+1000L,pending.nextRetry),snapshot.scanRetryAt);
                    }else if(snapshot.building==0){
                        long deltaAt=deltaWake(getReadableDatabase(),scope,System.currentTimeMillis());
                        if(deltaAt>0)rateRetry=Math.max(System.currentTimeMillis()+1000L,Math.max(rateRetry,deltaAt));
                        if(snapshot.active>0&&missingRankParent(getReadableDatabase(),scope,snapshot.active)!=null)
                            rateRetry=System.currentTimeMillis()+1000L;
                    }
                }
            }
            catch(Exception e){
                if(closed)return;
                android.util.Log.w("FG_CLOUD_SEARCH","Index interrupted: "+e.getClass().getSimpleName());
                if(e instanceof FgProviderRateGate.RateLimitedException)
                    rateRetry=((FgProviderRateGate.RateLimitedException)e).retryAtMs;
                if(rateRetry<=0)rateRetry=System.currentTimeMillis()+60_000L;
                retryAfter.put(scope,rateRetry);
                try{
                    SQLiteDatabase db=getWritableDatabase();
                    String problem=safeCatalogFailure(e);
                    // A failure before the first scan transaction must also
                    // have a durable error state, not look like an empty library.
                    db.execSQL("INSERT OR IGNORE INTO accounts(scope,error) VALUES(?,?)",
                        new Object[]{scope,problem});
                    db.execSQL("UPDATE accounts SET error=? WHERE scope=?",
                        new Object[]{problem,scope});
                    progress(scope,true);
                }catch(Exception ignored){}
            }finally{
                if(acquired)lease.unlock();
                running.remove(scope);
                if(rateRetry>0)scheduleRateRetry(scope,rateRetry);
                else if(!closed&&listener!=null&&scope.equals(connectedScope())){
                    // An open search view continues bounded due-directory
                    // checks without requiring repeated manual searches.
                    scheduleRateRetry(scope,System.currentTimeMillis()+DIRECTORY_PROBE_INTERVAL_MS);
                }
            }
        });
    }
    private static String missingRankParent(SQLiteDatabase db,String scope,int generation){
        try(Cursor c=db.rawQuery("SELECT o.parent FROM objects o WHERE o.scope=? AND o.generation=? AND o.listing_rank<0 "+
            "AND NOT EXISTS(SELECT 1 FROM pending p WHERE p.scope=o.scope AND p.generation=o.generation AND p.path=o.parent) "+
            "AND NOT EXISTS(SELECT 1 FROM suspect_locations u WHERE u.scope=o.scope AND u.generation=o.generation AND u.path=o.path) "+
            "ORDER BY o.parent,o.path LIMIT 1",new String[]{scope,Integer.toString(generation)})){
            return c.moveToFirst()?c.getString(0):null;
        }
    }
    private void scan(String scope,boolean force)throws Exception {
        scan(scope,force,()->true);
    }
    private void scan(String scope,boolean force,java.util.function.BooleanSupplier keepGoing)throws Exception {
        scan(scope,force,keepGoing,Integer.MAX_VALUE,Long.MAX_VALUE);
    }
    /** Only the automation caller uses a bounded slice. Interactive browsing
     * and the existing full scan retain their original semantics. */
    private boolean scan(String scope,boolean force,java.util.function.BooleanSupplier keepGoing,
            int pageBudget,long deadline)throws Exception {
        return scan(scope,force,keepGoing,pageBudget,deadline,()->{});
    }
    private boolean scan(String scope,boolean force,java.util.function.BooleanSupplier keepGoing,
            int pageBudget,long deadline,Runnable pageAccepted)throws Exception {
        if(closed)return false;
        SQLiteDatabase db=getWritableDatabase();
        FgTeraboxClient scoped=FgTeraboxClient.forScope(context,scope);
        // Every query and write is scoped. Preserve sibling account indexes.
        State s=state(db,scope);
        long now=System.currentTimeMillis();
        if(s.scanRetryAt>now){progress(scope,true);return false;}
        if(s.active>0){
            verifySuspectLocations(db,scoped,scope,s.active,keepGoing,deadline);
            s=state(db,scope);
        }
        // A bounded ordinary metadata pass supplies absent historic ranks.
        // Verified entries/proofs and the current active generation remain live.
        int priorPages=0;
        if(s.active>0&&s.completedAt>0){
            String missingParent=missingRankParent(db,scope,s.active);
            long deltaDue=deltaWake(db,scope,now);
            // Rank migration may span many directories. Preserve the existing
            // independent newest-first continuation, including during a large
            // normal-rank pass. Charge real requests to this slice's budget.
            if((s.building>0||missingParent!=null)&&pageBudget>=3&&
                    (force||deltaDue>0&&deltaDue<=now)){
                final int[] accepted={0};
                scanIncomingCatalogue(db,scoped,scope,s,force,keepGoing,Math.min(3,pageBudget-1),deadline,
                    ()->{accepted[0]++;pageAccepted.run();});
                priorPages=accepted[0];
                force=false;
                s=state(db,scope);
                missingParent=missingRankParent(db,scope,s.active);
            }
            if(missingParent!=null){
                db.beginTransactionNonExclusive();
                try{
                    State latest=state(db,scope);
                    if(latest.active==s.active){
                        db.execSQL("INSERT OR IGNORE INTO pending(scope,generation,path,page) VALUES(?,?,?,1)",new Object[]{scope,s.active,missingParent});
                        db.execSQL("UPDATE accounts SET building=? WHERE scope=?",new Object[]{s.active,scope});
                    }
                    db.setTransactionSuccessful();
                }finally{db.endTransaction();}
                s=state(db,scope);
            }
        }
        int generation=s.building;
        if(generation==0){
            if(s.active>0&&s.completedAt>0){
                return scanIncomingCatalogue(db,scoped,scope,s,force,keepGoing,pageBudget,deadline,pageAccepted);
            }
            String directory="/";
            if(directory==null){progress(scope,true);return true;}
            generation=s.active>0?s.active:1;
            db.beginTransactionNonExclusive();
            try{
                State latest=state(db,scope);
                if(latest.building>0||latest.active!=s.active){db.setTransactionSuccessful();return false;}
                db.execSQL("INSERT OR IGNORE INTO accounts(scope) VALUES(?)",new Object[]{scope});
                db.execSQL("UPDATE accounts SET active=?,building=?,error=NULL,scan_retry_at=0,next_probe_at=? WHERE scope=?",
                    new Object[]{generation,generation,now+DIRECTORY_PROBE_INTERVAL_MS,scope});
                db.execSQL("INSERT OR IGNORE INTO pending(scope,generation,path,page) VALUES(?,?,?,1)",
                    new Object[]{scope,generation,directory});
                db.execSQL("INSERT OR IGNORE INTO directory_checks(scope,path,checked_at) VALUES(?,?,0)",
                    new Object[]{scope,directory});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
        progress(scope,true);
        int processedPages=priorPages,consecutiveFailures=0;
        Task task;
        while((task=next(db,scope,generation))!=null) {
            if(processedPages>=pageBudget||SystemClock.elapsedRealtime()>=deadline)return false;
            if(Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean())
                throw new java.io.InterruptedIOException("Catalogue preparation interrupted");
            if(!scope.equals(connectedScope()))
                throw new java.io.IOException("TeraBox account disconnected or changed");
            // An unrecognized provider directory error (including code 1)
            // is not proof of absence. Retain the exact page and defer only
            // that task; authentication, transport and rate-limit failures
            // still stop the entire current scan.
            try{
                // The display cache is useful for browsing but cannot
                // certify a recursive enumeration of current provider data.
                // Already committed scanner pages need no repeat request.
                final Task receivedTask=task;
                final int receivedGeneration=generation;
                scoped.refreshDirectoryPageForIndex(task.path,task.page,rows->{
                    if(Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean())
                        throw new java.io.InterruptedIOException("Catalogue preparation interrupted");
                    scoped.requireScope(scope);
                    if(!scope.equals(connectedScope()))throw new java.io.IOException("Cloud account changed");
                    if(rows==null)throw new IncompleteListing();
                    writePage(db,scope,receivedGeneration,receivedTask,rows);
                });
                pageAccepted.run(); // positively observed live, checked metadata
                consecutiveFailures=0;
            }catch(Exception failure){
                if(Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean())throw failure;
                Exception classified=classifyDirectoryFailure(scope,scoped,task,failure,keepGoing,deadline);
                if(!folderFailure(classified))throw classified;
                scoped.requireScope(scope);
                deferPage(db,scope,generation,task,classified);
                // Avoid hammering the provider if an apparently folder-local
                // error is in fact an account-wide outage.
                if(++consecutiveFailures>=4){
                    db.execSQL("UPDATE accounts SET scan_retry_at=? WHERE scope=? AND building=?",
                        new Object[]{System.currentTimeMillis()+60_000L,scope,generation});
                    progress(scope,true);return false;
                }
            }
            processedPages++;
            progress(scope,false);
        }
        if(Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean())
            throw new java.io.InterruptedIOException("Catalogue preparation interrupted");
        db.beginTransactionNonExclusive();
        try{
            State latest=state(db,scope);
            PendingStatus pending=pendingStatus(db,scope,generation);
            if(latest.building!=generation||pending.count>0){
                // No eligible task is not equivalent to no pending task.
                // Keep the previous complete generation and every committed
                // page until the deferred queue really reaches zero.
                if(latest.building==generation)
                    db.execSQL("UPDATE accounts SET error=? WHERE scope=? AND building=?",
                        new Object[]{pendingMessage(pending),scope,generation});
                db.setTransactionSuccessful();
                return false;
            }
            scoped.requireScope(scope);
            // A targeted directory check does not renew global freshness.
            db.execSQL("UPDATE accounts SET building=0,error=NULL,completed_at=CASE WHEN completed_at=0 THEN ? ELSE completed_at END,scan_retry_at=0 WHERE scope=? AND building=?",
                new Object[]{System.currentTimeMillis(),scope,generation});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        retryAfter.remove(scope);
        // Finalization can be the only state change in the last page. Wake
        // the retained Core cursor even if no object bytes/metadata changed.
        notifyCatalogueChanged();
        progress(scope,true);
        android.util.Log.i("FG_CLOUD_SEARCH","Pending directory metadata checks complete");
        return true;
    }
    private static final class Incoming {
        final String path,first; final int generation,page,unchangedPages; final long floor,last,high,baselineRevision,epoch,retryAt; final boolean sawFile;
        Incoming(Cursor c){path=c.getString(0);generation=c.getInt(1);floor=c.getLong(2);page=c.getInt(3);
            first=c.getString(4);last=c.getLong(5);high=c.getLong(6);sawFile=c.getInt(7)!=0;
            baselineRevision=c.getLong(8);unchangedPages=c.getInt(9);epoch=c.getLong(10);retryAt=c.getLong(11);}
    }
    private static final String INCOMING_COLUMNS="path,generation,floor,page,first_signature,last_modified,observed_high,saw_file,baseline_revision,unchanged_pages,epoch,retry_at";
    private static Incoming incoming(SQLiteDatabase db,String scope){
        try(Cursor c=db.rawQuery("SELECT "+INCOMING_COLUMNS+" FROM incoming_catalogue WHERE scope=? ORDER BY retry_at,path LIMIT 1",new String[]{scope})){
            return c.moveToFirst()?new Incoming(c):null;
        }
    }
    private static Incoming incomingAt(SQLiteDatabase db,String scope,String path){
        try(Cursor c=db.rawQuery("SELECT "+INCOMING_COLUMNS+" FROM incoming_catalogue WHERE scope=? AND path=?",new String[]{scope,path})){
            return c.moveToFirst()?new Incoming(c):null;
        }
    }
    private static String nextDeltaDirectory(SQLiteDatabase db,String scope,long now){
        try(Cursor c=db.rawQuery("SELECT d.path FROM directory_checks d WHERE d.scope=? AND d.checked_at>0 AND d.delta_at<=? "+
                "AND NOT EXISTS(SELECT 1 FROM incoming_catalogue i WHERE i.scope=d.scope AND i.path=d.path) ORDER BY d.delta_at,d.path LIMIT 1",
                new String[]{scope,Long.toString(now-DELTA_REFRESH_MS)})){return c.moveToFirst()?c.getString(0):null;}
    }
    private static long deltaWake(SQLiteDatabase db,String scope,long now){
        Incoming pending=incoming(db,scope);
        long wake=pending==null?Long.MAX_VALUE:Math.max(now,pending.retryAt);
        if(nextDeltaDirectory(db,scope,now)!=null){
            long next=android.database.DatabaseUtils.longForQuery(db,"SELECT COALESCE(MAX(next_probe_at),0) FROM accounts WHERE scope=?",new String[]{scope});
            wake=Math.min(wake,Math.max(now,next));
        }
        return wake==Long.MAX_VALUE?0L:wake;
    }
    private static long latestChildTime(SQLiteDatabase db,String scope,int generation,String parent){
        // Use the indexed file-time edge. A folder metadata timestamp
        // is not a watermark for its newly arriving images.
        long files=android.database.DatabaseUtils.longForQuery(db,
            "SELECT COALESCE(MAX(modified),0) FROM objects WHERE scope=? AND generation=? AND parent=? AND folder=0",
            new String[]{scope,Integer.toString(generation),parent});
        if(files>0)return files;
        return android.database.DatabaseUtils.longForQuery(db,
            "SELECT COALESCE(MAX(modified),0) FROM objects WHERE scope=? AND generation=? AND parent=? AND folder=1",
            new String[]{scope,Integer.toString(generation),parent});
    }
    private static String incomingSignature(JSONArray rows)throws Exception{
        java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            JSONArray identity=new JSONArray().put(row.optString("path")).put(row.optString("fs_id"))
                .put(row.optString("server_mtime")).put(row.optString("size")).put(row.optString("isdir"));
            digest.update(identity.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            digest.update((byte)0);
        }
        StringBuilder text=new StringBuilder();for(byte b:digest.digest())text.append(String.format(Locale.ROOT,"%02x",b&255));
        return text.toString();
    }
    /** Ordinary refresh uses TeraBox's newest-first order and visits only
     * through the retained modification-time frontier (including ties).
     * If order/time evidence is missing, continue the same bounded positive
     * cursor instead of silently treating the rest as absent. Explicit
     * complete-directory integrity checks remain a separate operation. */
    private boolean scanIncomingCatalogue(SQLiteDatabase db,FgTeraboxClient scoped,String scope,State state,
            boolean force,java.util.function.BooleanSupplier keepGoing,int pageBudget,long deadline,Runnable pageAccepted)throws Exception{
        if(!keepGoing.getAsBoolean()||Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Catalogue delta interrupted");
        long now=System.currentTimeMillis();
        Incoming task=incoming(db,scope);
        while(task!=null&&(task.generation!=state.active||
                android.database.DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM directory_checks WHERE scope=? AND path=? AND checked_at>0",new String[]{scope,task.path})==0L)){
            db.delete("incoming_catalogue","scope=? AND path=?",new String[]{scope,task.path});task=incoming(db,scope);
        }
        if(force){
            db.execSQL("UPDATE directory_checks SET delta_at=? WHERE scope=? AND path='/' AND checked_at>0",new Object[]{-now,scope});
            db.execSQL("UPDATE accounts SET next_probe_at=0 WHERE scope=?",new Object[]{scope});
        }
        if(task==null||task.retryAt>now){
            long probeAt=android.database.DatabaseUtils.longForQuery(db,"SELECT next_probe_at FROM accounts WHERE scope=?",new String[]{scope});
            if(now>=probeAt){
                String folder=nextDeltaDirectory(db,scope,now);
                if(folder!=null){
                    long floor=android.database.DatabaseUtils.longForQuery(db,
                        "SELECT delta_watermark FROM directory_checks WHERE scope=? AND path=?",new String[]{scope,folder});
                    if(floor<0){
                        long checked=android.database.DatabaseUtils.longForQuery(db,
                            "SELECT checked_at FROM directory_checks WHERE scope=? AND path=?",new String[]{scope,folder});
                        floor=Math.min(checked,latestChildTime(db,scope,state.active,folder));
                    }
                    long epoch=scoped.directoryObservationEpoch(scope,folder);
                    db.beginTransactionNonExclusive();
                    try{
                        db.execSQL("INSERT OR IGNORE INTO incoming_catalogue(scope,generation,path,floor,page,baseline_revision,epoch) VALUES(?,?,?,?,1,?,?)",
                            new Object[]{scope,state.active,folder,floor,state.intakeRevision,epoch});
                        db.execSQL("UPDATE accounts SET next_probe_at=? WHERE scope=?",new Object[]{now+DELTA_PROBE_INTERVAL_MS,scope});
                        db.setTransactionSuccessful();
                    }finally{db.endTransaction();}
                    task=incomingAt(db,scope,folder);
                }
            }
        }
        if(task==null)return true;
        if(task.retryAt>now)return false;
        final String target=task.path;
        int pages=0;
        try{
            // A new insertion can shift time-ordered offsets while the
            // process was closed. Check the first boundary, then resume
            // only this delta pass; previously indexed objects stay intact.
            if(task.page>1){
                if(SystemClock.elapsedRealtime()>=deadline)return false;
                JSONArray first=scoped.listIncomingCataloguePage(task.path,1);
                pageAccepted.run();pages++;
                if(!incomingSignature(first).equals(task.first)||scoped.directoryObservationEpoch(scope,task.path)!=task.epoch){
                    db.execSQL("UPDATE incoming_catalogue SET page=1,first_signature='',last_modified=0,observed_high=0,saw_file=0,unchanged_pages=0,epoch=?,retry_at=0 WHERE scope=? AND path=?",
                        new Object[]{scoped.directoryObservationEpoch(scope,task.path),scope,target});
                    task=incomingAt(db,scope,target);
                }
            }
            while(task!=null&&pages<pageBudget&&SystemClock.elapsedRealtime()<deadline){
                if(Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean())throw new java.io.InterruptedIOException("Catalogue delta interrupted");
                long epoch=scoped.directoryObservationEpoch(scope,task.path);
                if(epoch!=task.epoch){
                    db.execSQL("UPDATE incoming_catalogue SET page=1,first_signature='',last_modified=0,observed_high=0,saw_file=0,unchanged_pages=0,epoch=?,retry_at=0 WHERE scope=? AND path=?",new Object[]{epoch,scope,target});
                    task=incomingAt(db,scope,target);continue;
                }
                JSONArray rows=scoped.listIncomingCataloguePage(task.path,task.page);
                pageAccepted.run();pages++;
                if(scoped.directoryObservationEpoch(scope,task.path)!=epoch)throw new FgTeraboxClient.DirectoryChanged();
                long floor=task.floor,last=task.last,high=task.high;
                boolean sawFile=task.sawFile;
                String first=task.page==1?incomingSignature(rows):task.first;
                for(int i=0;i<rows.length();i++){
                    JSONObject row=rows.getJSONObject(i);
                    long modified=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row,"server_mtime",0));
                    if(modified<=0||(last>0&&modified>last))floor=0; // Do not assume invalid ordering or timestamps.
                    boolean file=FgCloudRevision.number(row,"isdir",-1)==0;
                    if(file&&!sawFile){sawFile=true;high=0;}
                    if(file||!sawFile)high=Math.max(high,modified);
                    last=modified;
                }
                // Every incoming row was just ingested by exact path. Its
                // retained revision reveals whether this is truly new
                // metadata even when the provider omits modification times.
                boolean changed=false;
                for(int i=0;i<rows.length()&&!changed;i++){
                    String path=rows.getJSONObject(i).getString("path");
                    try(Cursor entry=db.rawQuery("SELECT intake_revision FROM objects WHERE scope=? AND generation=? AND path=?",
                            new String[]{scope,Integer.toString(task.generation),path})){
                        changed=!entry.moveToFirst()||entry.getLong(0)>task.baselineRevision;
                    }
                }
                int unchanged=changed?0:Math.min(2,task.unchangedPages+1);
                // No provider change-feed or snapshot token is assumed.
                // With unreliable dates, two positively matching pages are
                // an overlap boundary for the newest-items probe, not proof
                // of a complete enumeration or of any external deletion.
                boolean done=rows.length()<FgTeraboxClient.pageSize()||
                    (floor>0&&sawFile&&last>0&&last<floor&&!changed)||
                    (floor==0&&unchanged>=2);
                if(done&&task.page>1){
                    // Before advancing the watermark, establish that the
                    // newest boundary did not shift during the last slice.
                    JSONArray newest=scoped.listIncomingCataloguePage(task.path,1);
                    pageAccepted.run();pages++;
                    if(!incomingSignature(newest).equals(first)||scoped.directoryObservationEpoch(scope,task.path)!=epoch){
                        db.execSQL("UPDATE incoming_catalogue SET page=1,first_signature='',last_modified=0,observed_high=0,saw_file=0,unchanged_pages=0,floor=?,epoch=?,retry_at=0 WHERE scope=? AND path=?",
                            new Object[]{floor,scoped.directoryObservationEpoch(scope,task.path),scope,target});
                        return false;
                    }
                }
                db.beginTransactionNonExclusive();
                try{
                    Incoming live=incomingAt(db,scope,target);
                    if(live==null||live.generation!=task.generation||live.page!=task.page||live.epoch!=task.epoch||
                            live.floor!=task.floor||!live.first.equals(task.first)){
                        db.setTransactionSuccessful();return false;
                    }
                    if(done){
                        db.execSQL("UPDATE directory_checks SET delta_at=?,delta_watermark=MAX(delta_watermark,?) WHERE scope=? AND path=?",new Object[]{System.currentTimeMillis(),high,scope,task.path});
                        db.delete("incoming_catalogue","scope=? AND path=?",new String[]{scope,target});
                    }else{
                        db.execSQL("UPDATE incoming_catalogue SET page=?,floor=?,last_modified=?,observed_high=?,saw_file=?,unchanged_pages=?,first_signature=?,retry_at=0 WHERE scope=? AND path=?",
                            new Object[]{Math.addExact(task.page,1),floor,last,high,sawFile?1:0,unchanged,first,scope,target});
                    }
                    db.setTransactionSuccessful();
                }finally{db.endTransaction();}
                if(done)return true;
                task=incomingAt(db,scope,target);
            }
            return task==null;
        }catch(Exception failure){
            if(Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean())throw failure;
            long retry=failure instanceof FgProviderRateGate.RateLimitedException?
                ((FgProviderRateGate.RateLimitedException)failure).retryAtMs:System.currentTimeMillis()+60_000L;
            db.execSQL("UPDATE incoming_catalogue SET retry_at=? WHERE scope=? AND path=?",new Object[]{retry,scope,target});
            Exception classified=classifyDirectoryFailure(scope,scoped,new Task(target,1,0,0),failure,keepGoing,deadline);
            if(folderFailure(classified))return false;
            throw classified;
        }
    }
    /** Schedule new/changed item reconciliation of this already indexed
     * folder. Opening it does not call this; explicit refresh or mutation
     * may request it without erasing any existing catalogue rows. */
    public void queueIncrementalDirectoryRefresh(String directory)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(retainedDirectoryPage(directory,"",1,0)==null)return;
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransactionNonExclusive();
        try{
            db.execSQL("UPDATE directory_checks SET delta_at=? WHERE scope=? AND path=? AND checked_at>0",new Object[]{-System.currentTimeMillis(),scope,directory});
            db.execSQL("UPDATE accounts SET next_probe_at=0 WHERE scope=?",new Object[]{scope});
            cloud.requireScope(scope);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    private void notifyCatalogueChanged(){
        // ContentObserver lives only in Nexus's main process. A document
        // provider can commit with that process dead. A data-free explicit
        // broadcast starts the private receiver; no provider identity, URI,
        // credential, consent or changed-row payload crosses the boundary.
        if(!context.getPackageName().equals(android.app.Application.getProcessName())){
            try{
                context.sendBroadcast(new android.content.Intent(context.getPackageName()+".CATALOGUE_COMMITTED")
                    .setClassName(context.getPackageName(),"com.azrael.pixivdumpsync.CatalogueCommitReceiver"));
            }catch(RuntimeException unavailable){
                android.util.Log.d("FG_CLOUD_SEARCH","Private catalogue wake deferred");
            }
        }
        try{context.getContentResolver().notifyChange(
            android.net.Uri.parse("content://"+context.getPackageName()+".download-events/library-index"),null);}
        catch(Exception unavailable){android.util.Log.d("FG_CLOUD_SEARCH","Catalogue notification deferred");}
    }
    private static void stageListingRank(SQLiteDatabase db,String scope,int generation,String parent,String path,int page,long rank){
        // The ordering witness belongs to this exact currently indexed object
        // revision. A concurrent positive changed-object observation cannot
        // silently transfer an older offset to new bytes or identity.
        db.execSQL("INSERT OR REPLACE INTO scan_seen(scope,generation,parent,path,page,listing_rank,rank_revision) "+
            "SELECT scope,generation,parent,path,?,?,intake_revision FROM objects WHERE scope=? AND generation=? AND parent=? AND path=?",
            new Object[]{page,rank,scope,generation,parent,path});
    }
    private void writePage(SQLiteDatabase db,String scope,int generation,Task task,JSONArray rows)
            throws Exception {
        boolean revisionChanged=false;
        db.beginTransactionNonExclusive();
        try{
            // A local rename/delete or another committed page may have
            // superseded this task while its network request was running.
            if(!taskCurrent(db,scope,generation,task)){db.setTransactionSuccessful();return;}
            if(rows.length()>FgTeraboxClient.pageSize())throw new IncompleteListing();
            Set<String> pagePaths=new java.util.HashSet<>();
            long revision=-1;
            SQLiteStatement put=db.compileStatement(
                "INSERT OR REPLACE INTO objects(scope,generation,path,name,needle,kind,folder,size,modified,parent,checksum,listing_page,preview_missing,fs_id,intake_revision) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
            SQLiteStatement queue=db.compileStatement(
                "INSERT OR IGNORE INTO pending(scope,generation,path,page) VALUES(?,?,?,1)");
            int inserted=0,changed=0,unchanged=0;
            boolean suspectChanged=false;
            try{
                for(int i=0;i<rows.length();i++){
                    JSONObject raw=rows.optJSONObject(i);
                    if(raw==null)throw new IncompleteListing();
                    JSONObject row;
                    try{row=FgTeraboxClient.mapEntry(raw);}
                    catch(Exception malformed){throw new IncompleteListing();}
                    String path=row.optString("path","");
                    String name=row.optString("name","");
                    if(!path.startsWith("/")||name.isBlank()||!pagePaths.add(path))throw new IncompleteListing();
                    boolean folder=row.optBoolean("folder",false);
                    // Reject malformed descendants to prevent cross-tree recursion.
                    String parent=task.path.equals("/")?"/":task.path;
                    String prefix=parent.equals("/")?"/":parent+"/";
                    if(!path.startsWith(prefix)||path.equals(parent)||
                        path.substring(prefix.length()).isEmpty()||
                        path.substring(prefix.length()).contains("/")||
                        path.endsWith("/.")||path.endsWith("/..")||path.indexOf('\\')>=0||
                        !path.substring(prefix.length()).equals(name)||
                        path.chars().anyMatch(Character::isISOControl)||
                        (!folder&&row.optLong("size",-1)<0))throw new IncompleteListing();
                    // Compare page positions only within this directory pass.
                    try(Cursor prior=db.rawQuery("SELECT page FROM scan_seen WHERE scope=? AND generation=? AND parent=? AND path=?",
                            new String[]{scope,Integer.toString(generation),parent,path})){
                        if(prior.moveToFirst()&&prior.getInt(0)!=task.page)throw new PaginationChanged();
                    }
                    long listingRank=Math.addExact(Math.multiplyExact((long)task.page-1L,(long)FgTeraboxClient.pageSize()),i);
                    if(db.delete("suspect_locations","scope=? AND generation=? AND path=?",
                        new String[]{scope,Integer.toString(generation),path})>0)suspectChanged=true;
                    String kind=folder?"folder":category(name);
                    String digest=raw.optString("md5","").toLowerCase(Locale.ROOT);
                    if(!digest.matches("[0-9a-f]{32}"))digest="";
                    long remoteId=raw.isNull("fs_id")?0L:FgCloudRevision.number(raw,"fs_id",-1L);
                    if(remoteId<0L)throw new IncompleteListing();
                    long size=row.optLong("size",-1),modified=row.optLong("modified",0);
                    int previewMissing=FgTeraboxClient.previewUnavailable(raw)?1:0;
                    boolean exists=false,same=false,replacedFolder=false;
                    try(Cursor prior=db.rawQuery("SELECT name,kind,folder,size,modified,parent,COALESCE(checksum,''),fs_id,listing_page,preview_missing FROM objects WHERE scope=? AND generation=? AND path=?",
                            new String[]{scope,Integer.toString(generation),path})){
                        if(prior.moveToFirst()){
                            exists=true;
                            replacedFolder=folder&&(prior.getInt(2)!=1||(remoteId>0&&prior.getLong(7)>0&&remoteId!=prior.getLong(7)));
                            if(size==prior.getLong(3)&&modified==prior.getLong(4)&&modified>0&&
                                (remoteId==0||remoteId==prior.getLong(7))){
                                if(remoteId==0)remoteId=prior.getLong(7);
                                if(digest.isEmpty())digest=prior.getString(6);
                            }
                            same=name.equals(prior.getString(0))&&kind.equals(prior.getString(1))&&
                                (folder?1:0)==prior.getInt(2)&&size==prior.getLong(3)&&modified==prior.getLong(4)&&
                                parent.equals(prior.getString(5))&&digest.equals(prior.getString(6))&&remoteId==prior.getLong(7);
                            if(same&&(task.page!=prior.getInt(8)||previewMissing!=prior.getInt(9)))
                                db.execSQL("UPDATE objects SET listing_page=?,preview_missing=? WHERE scope=? AND generation=? AND path=?",
                                    new Object[]{task.page,previewMissing,scope,generation,path});
                        }
                    }
                    if(folder){
                        long known=android.database.DatabaseUtils.longForQuery(db,
                            "SELECT COUNT(*) FROM directory_checks WHERE scope=? AND path=? AND checked_at>0",new String[]{scope,path});
                        if(!exists||replacedFolder||known==0){
                            queue.clearBindings();queue.bindString(1,scope);
                            queue.bindLong(2,generation);queue.bindString(3,path);queue.executeInsert();
                            db.execSQL("INSERT OR IGNORE INTO directory_checks(scope,path,checked_at) VALUES(?,?,0)",new Object[]{scope,path});
                            if(replacedFolder){
                                db.execSQL("UPDATE directory_checks SET checked_at=0,delta_at=0,delta_watermark=-1 WHERE scope=? AND path=?",new Object[]{scope,path});
                                invalidateDirectory(db,scope,generation,path);
                            }
                        }else if(!same){
                            db.execSQL("UPDATE directory_checks SET delta_at=0 WHERE scope=? AND path=?",new Object[]{scope,path});
                            db.execSQL("UPDATE accounts SET next_probe_at=0 WHERE scope=?",new Object[]{scope});
                        }
                    }
                    if(same){
                        stageListingRank(db,scope,generation,parent,path,task.page,listingRank);
                        unchanged++;continue;
                    }
                    if(revision<0)revision=advanceRevision(db,scope);
                    put.clearBindings();
                    put.bindString(1,scope);
                    put.bindLong(2,generation);
                    put.bindString(3,path);
                    put.bindString(4,name);
                    put.bindString(5,name.toLowerCase(Locale.ROOT));
                    put.bindString(6,kind);
                    put.bindLong(7,folder?1:0);
                    put.bindLong(8,size);
                    put.bindLong(9,modified);
                    put.bindString(10,parent);
                    if(digest.isEmpty())put.bindNull(11);else put.bindString(11,digest);
                    put.bindLong(12,task.page);
                    put.bindLong(13,previewMissing);
                    put.bindLong(14,remoteId);
                    put.bindLong(15,revision);
                    put.executeInsert();
                    stageListingRank(db,scope,generation,parent,path,task.page,listingRank);
                    if(exists)changed++;else inserted++;
                }
            }finally{put.close();queue.close();}
            if(rows.length()<FgTeraboxClient.pageSize()){
                // A complete directory pass nominates absent children for
                // independent verification. Never retire on a listing miss.
                long checkedAt=System.currentTimeMillis();
                db.execSQL("INSERT OR IGNORE INTO suspect_locations(scope,generation,path,parent,source_revision,first_missing_at,retry_at) "+
                    "SELECT o.scope,o.generation,o.path,o.parent,o.intake_revision,?,? FROM objects o "+
                    "WHERE o.scope=? AND o.generation=? AND o.parent=? AND NOT EXISTS("+
                    "SELECT 1 FROM scan_seen s WHERE s.scope=o.scope AND s.generation=o.generation AND s.parent=o.parent AND s.path=o.path)",
                    new Object[]{checkedAt,checkedAt+60_000L,scope,generation,task.path});
                if(android.database.DatabaseUtils.longForQuery(db,"SELECT changes()",null)>0)suspectChanged=true;
                // Publish this directory's entire observed order together. Missing
                // objects remain retained pending independent absence verification,
                // but cannot occupy an ordinal witnessed for a different object.
                db.execSQL("UPDATE objects SET listing_rank=COALESCE((SELECT s.listing_rank FROM scan_seen s "+
                    "WHERE s.scope=objects.scope AND s.generation=objects.generation AND s.parent=objects.parent AND s.path=objects.path AND s.rank_revision=objects.intake_revision),-1) "+
                    "WHERE scope=? AND generation=? AND parent=? AND listing_rank<>COALESCE((SELECT s.listing_rank FROM scan_seen s "+
                    "WHERE s.scope=objects.scope AND s.generation=objects.generation AND s.parent=objects.parent AND s.path=objects.path AND s.rank_revision=objects.intake_revision),-1)",
                    new Object[]{scope,generation,task.path});
                if(android.database.DatabaseUtils.longForQuery(db,"SELECT changes()",null)>0&&revision<0)
                    revision=advanceRevision(db,scope);
                db.execSQL("DELETE FROM pending WHERE scope=? AND generation=? AND path=?",
                    new Object[]{scope,generation,task.path});
                db.execSQL("INSERT OR REPLACE INTO directory_checks(scope,path,checked_at,delta_at,delta_watermark) VALUES(?,?,?,?,?)",
                    new Object[]{scope,task.path,checkedAt,checkedAt,latestChildTime(db,scope,generation,task.path)});
                db.execSQL("DELETE FROM scan_seen WHERE scope=? AND generation=? AND parent=?",
                    new Object[]{scope,generation,task.path});
            }else{
                if(task.page==Integer.MAX_VALUE)throw new IncompleteListing();
                db.execSQL("UPDATE pending SET page=?,attempts=0,retry_at=0,error=NULL WHERE scope=? AND generation=? AND path=?",
                    new Object[]{Math.incrementExact(task.page),scope,generation,task.path});
            }
            db.execSQL("UPDATE accounts SET indexed=indexed+?,error=? WHERE scope=? AND building=?",
                new Object[]{inserted,deferredPageMessage(db,scope,generation),scope,generation});
            metrics(db,scope,inserted,changed,unchanged,0);
            db.setTransactionSuccessful();
            revisionChanged=revision>=0||suspectChanged;
        }finally{db.endTransaction();}
        if(revisionChanged)notifyCatalogueChanged();
    }
    /** Complete the existing resumable metadata scan under its usual account
     * lease. Only directory listing metadata is fetched; never open media. */
    public int prepareArtworkCatalog(java.util.function.BooleanSupplier keepGoing)throws Exception {
        String scope=connectedScope();
        if(scope.isEmpty())throw new java.io.IOException("Connected catalogue account required");
        java.util.concurrent.locks.ReentrantLock lease=SCAN_LOCKS.computeIfAbsent(scope,k->new java.util.concurrent.locks.ReentrantLock());
        while(!lease.tryLock(200,java.util.concurrent.TimeUnit.MILLISECONDS)){
            if(Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean())
                throw new java.io.InterruptedIOException("Catalogue preparation interrupted");
        }
        try{
            if(!keepGoing.getAsBoolean())throw new java.io.InterruptedIOException("Catalogue preparation interrupted");
            cloud.requireScope(scope);
            boolean finished=scan(scope,false,keepGoing,Integer.MAX_VALUE,Long.MAX_VALUE);
            cloud.requireScope(scope);
            State snapshot=state(getReadableDatabase(),scope);
            if(!finished||snapshot.building!=0||snapshot.active<=0)
                throw new java.io.IOException("Complete catalogue metadata unavailable; retained pages will resume");
            return snapshot.active;
        }finally{lease.unlock();}
    }
    /** Metadata already committed by a scanner can be consumed without
     * waiting for every directory in the account. A partial slice must never
     * authorize reconciliation of absent rows. */
    public static final class ArtworkCatalogSlice {
        public final int generation;
        public final boolean complete;
        public final String reason;
        public final long revision;
        public final boolean continuationReady;
        /** Explicit provider session refusal, not a local account-directory failure. */
        public final boolean sessionRequired;
        /** At least one successful live page; a retained complete index alone is not proof. */
        public final boolean sessionVerified;
        /** Epoch deadline for deferred work. Zero means no timed continuation. */
        public final long retryAtMs;
        ArtworkCatalogSlice(int generation,boolean complete,String reason,long revision,boolean continuationReady,long retryAtMs,boolean sessionRequired,boolean sessionVerified){
            this.generation=generation;this.complete=complete;this.reason=reason;this.revision=revision;
            this.continuationReady=continuationReady;this.retryAtMs=retryAtMs;this.sessionRequired=sessionRequired;
            this.sessionVerified=sessionVerified;
        }
    }
    static long catalogueRetryNotBefore(boolean complete,boolean needsSession,long pendingCount,
            long pageRetryAt,long accountRetryAt,long providerRetryAt){
        if(complete||needsSession)return 0L;
        if(pendingCount<=0)return providerRetryAt;
        return Math.max(Math.max(pageRetryAt,accountRetryAt),providerRetryAt);
    }
    /** A positively verified account root can clear only the old login
     * warning. The generation, next page, per-folder backoff, quota and
     * pending operations are deliberately untouched. */
    public void clearVerifiedBrowseLoginWarning()throws Exception{
        if(boundScope==null||boundScope.isEmpty())return;
        cloud.requireScope(boundScope);
        android.content.ContentValues clear=new android.content.ContentValues();
        clear.putNull("error");
        getWritableDatabase().update("accounts",clear,"scope=? AND error IN (?,?,?)",
            new String[]{boundScope,
                new FgTeraboxClient.MetadataFailure("directory listing",-6).getMessage(),
                new FgTeraboxClient.MetadataFailure("directory listing",-9).getMessage(),
                new FgTeraboxClient.MetadataFailure("directory listing",2).getMessage()});
    }
    private static String safeCatalogFailure(Exception error){
        if(error instanceof FgDirectoryFailure.UnavailablePage||error instanceof FgTeraboxClient.MetadataFailure||
                error instanceof FgProviderRateGate.RateLimitedException||
                error instanceof IncompleteListing||error instanceof PaginationChanged||error instanceof FgTeraboxClient.DirectoryChanged)
            return error.getMessage();
        if(error instanceof java.net.UnknownHostException)return "TeraBox hostname resolution failed";
        if(error instanceof java.net.SocketTimeoutException)return "TeraBox metadata request timed out";
        return "Metadata intake interrupted by "+error.getClass().getSimpleName();
    }
    public ArtworkCatalogSlice prepareArtworkCatalogSlice(java.util.function.BooleanSupplier keepGoing)throws Exception{
        return prepareArtworkCatalogSlice(false,keepGoing);
    }
    public ArtworkCatalogSlice prepareArtworkCatalogSlice(boolean verifyRestoredSession,
            java.util.function.BooleanSupplier keepGoing)throws Exception{
        String scope=connectedScope();
        if(scope.isEmpty())throw new java.io.IOException("Connected catalogue account required");
        if(Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean())
            throw new java.io.InterruptedIOException("Catalogue preparation interrupted");
        java.util.concurrent.locks.ReentrantLock lease=SCAN_LOCKS.computeIfAbsent(scope,k->new java.util.concurrent.locks.ReentrantLock());
        boolean acquired=lease.tryLock(200,TimeUnit.MILLISECONDS);
        boolean needsSession=false;
        boolean[] confirmedPage={false};
        long providerRetryAt=0L;
        String reason="Cloud catalogue scan is still in progress";
        try{
            cloud.requireScope(scope);
            if(acquired){
                try{
                    // Avoid blocking automatic recognition on the complete
                    // account scan. The provider cursor persists at each page.
                    if(verifyRestoredSession){cloud.checkSavedBrowseRoot(scope);confirmedPage[0]=true;}
                    scan(scope,false,keepGoing,24,SystemClock.elapsedRealtime()+12_000L,()->confirmedPage[0]=true);
                }catch(Exception error){
                    if(Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean()||
                            error instanceof InterruptedException)throw error;
                    cloud.requireScope(scope);
                    if(error instanceof FgProviderRateGate.RateLimitedException)
                        providerRetryAt=((FgProviderRateGate.RateLimitedException)error).retryAtMs;
                    if(error instanceof FgTeraboxClient.MetadataFailure){
                        FgTeraboxClient.MetadataFailure denied=(FgTeraboxClient.MetadataFailure)error;
                        needsSession=denied.sessionExpired&&"directory listing".equals(denied.operation);
                    }
                    reason=safeCatalogFailure(error);
                    SQLiteDatabase db=getWritableDatabase();
                    db.execSQL("INSERT OR IGNORE INTO accounts(scope,error) VALUES(?,?)",new Object[]{scope,reason});
                    db.execSQL("UPDATE accounts SET error=? WHERE scope=?",new Object[]{reason,scope});
                    // No failed page is advanced; all committed pages survive.
                }
            }
            cloud.requireScope(scope);
            if(Thread.currentThread().isInterrupted()||!keepGoing.getAsBoolean())
                throw new java.io.InterruptedIOException("Catalogue preparation interrupted");
            State current=state(getReadableDatabase(),scope);
            PreviewFrontier frontier=artworkIntakeFrontier(current);
            boolean complete=frontier.complete;
            if(!complete&&!current.error.isEmpty())reason=current.error;
            PendingStatus pending=pendingStatus(getReadableDatabase(),scope,current.building);
            long now=System.currentTimeMillis();
            long retryAt=catalogueRetryNotBefore(complete,needsSession,pending.count,
                pending.nextRetry,current.scanRetryAt,providerRetryAt);
            long deltaAt=current.building==0?deltaWake(getReadableDatabase(),scope,now):0L;
            if(deltaAt>0)retryAt=Math.max(retryAt,deltaAt);
            boolean continuationReady=!needsSession&&acquired&&(pending.count>0||deltaAt>0)&&retryAt<=now;
            return new ArtworkCatalogSlice(frontier.generation,complete,complete?"":reason,frontier.revision,
                continuationReady,retryAt>now?retryAt:0L,needsSession,confirmedPage[0]&&!needsSession);
        }finally{if(acquired)lease.unlock();}
    }
    /** Read a single actual retained catalogue revision. This does not call
     * ensure(), list a remote directory or request original bytes. The
     * consumer copies metadata under one database read transaction; a
     * changing live catalogue cannot silently mix generations. */
    public interface CorpusCatalogueConsumer {
        void copy(int generation,long revision,long completedAt,Cursor rows)throws Exception;
    }
    public boolean copyCorpusCatalogue(CorpusCatalogueConsumer consumer)throws Exception{
        String scope=connectedScope();
        if(scope.isEmpty())return false;
        cloud.requireScope(scope);
        SQLiteDatabase db=getReadableDatabase();
        if(android.os.Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly();
        else db.beginTransactionNonExclusive();
        try{
            State s=state(db,scope);
            if(s.active<=0||s.building!=0||s.completedAt<=0||!s.error.isEmpty())return false;
            String[] args={scope,Integer.toString(s.active)};
            // Historical index versions sometimes lack provider IDs.
            // Those cannot be turned into native evidence identities.
            try(Cursor invalid=db.rawQuery("SELECT 1 FROM objects WHERE scope=? AND generation=? AND folder=0 AND (fs_id<=0 OR size IS NULL OR size<0) LIMIT 1",args)){
                if(invalid.moveToFirst())return false;
            }
            try(Cursor repeated=db.rawQuery("SELECT fs_id FROM objects WHERE scope=? AND generation=? AND folder=0 GROUP BY fs_id HAVING COUNT(*)>1 LIMIT 1",args)){
                if(repeated.moveToFirst())return false;
            }
            try(Cursor rows=db.rawQuery("SELECT path,name,size,modified,fs_id,checksum FROM objects WHERE scope=? AND generation=? AND folder=0 ORDER BY path COLLATE BINARY",args)){
                consumer.copy(s.active,s.intakeRevision,s.completedAt,rows);
            }
            cloud.requireScope(scope);
            db.setTransactionSuccessful();
            return true;
        }finally{db.endTransaction();}
    }

    /** Stable keyset page from a complete retained generation. The
     * ordered consumer checks each row and stores unique asset/path
     * identities across the complete pending snapshot; no eager duplicate
     * census of millions of yet-unconsumed rows. An advancing revision may
     * continue only if its retained change/removal journal positively shows
     * the already committed path prefix was not touched. */
    public boolean copyCorpusCataloguePage(String expectedIdentity,int expectedGeneration,long expectedRevision,
            String after,int limit,CorpusCatalogueConsumer consumer)throws Exception{
        if(after==null||limit<=0)throw new IllegalArgumentException("Catalogue page admission required");
        String scope=connectedScope();
        if(scope.isEmpty())return false;
        cloud.requireScope(scope);
        SQLiteDatabase db=getReadableDatabase();
        if(android.os.Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly();
        else db.beginTransactionNonExclusive();
        try{
            State s=state(db,scope);
            if(!expectedIdentity.equals(corpusCatalogueIdentity())||s.active<=0||s.building!=0||
                    s.completedAt<=0||!s.error.isEmpty())return false;
            if(expectedGeneration>0){
                if(s.active!=expectedGeneration||expectedRevision<0||s.intakeRevision<expectedRevision)return false;
                if(s.intakeRevision>expectedRevision&&!after.isEmpty()){
                    String[] prefix={scope,Integer.toString(s.active),Long.toString(expectedRevision),
                        Long.toString(s.intakeRevision),after};
                    try(Cursor changed=db.rawQuery("SELECT 1 FROM objects WHERE scope=? AND generation=? AND folder=0 AND intake_revision>? AND intake_revision<=? AND path COLLATE BINARY<=? LIMIT 1",prefix)){
                        if(changed.moveToFirst())return false;
                    }
                    try(Cursor removed=db.rawQuery("SELECT 1 FROM removed_objects WHERE scope=? AND generation=? AND kind<>'folder' AND removal_revision>? AND removal_revision<=? AND path COLLATE BINARY<=? LIMIT 1",prefix)){
                        if(removed.moveToFirst())return false;
                    }
                    // The retained prefix is still exactly a prefix of the
                    // newer complete generation and all suffix rows will be
                    // read from that current revision in this transaction.
                }
            }else if(!after.isEmpty())throw new IllegalArgumentException("Unpinned catalogue continuation");
            try(Cursor rows=db.rawQuery("SELECT path,name,size,modified,fs_id,checksum FROM objects WHERE scope=? AND generation=? AND folder=0 AND path COLLATE BINARY>? ORDER BY path COLLATE BINARY LIMIT ?",
                    new String[]{scope,Integer.toString(s.active),after,Integer.toString(limit)})){
                consumer.copy(s.active,s.intakeRevision,s.completedAt,rows);
            }
            cloud.requireScope(scope);
            db.setTransactionSuccessful();return true;
        }finally{db.endTransaction();}
    }

    /** Read actual all-modality additions/updates and archived removals from
     * the same complete catalogue transaction. A generation or database
     * identity change requires a new local metadata baseline. */
    public interface CorpusCatalogueDeltaConsumer {
        void copy(int generation,long revision,long completedAt,long population,Cursor changed,Cursor removed)throws Exception;
    }
    public boolean copyCorpusCatalogueDelta(String baseIdentity,int baseGeneration,long baseRevision,CorpusCatalogueDeltaConsumer consumer)throws Exception{
        String scope=connectedScope();
        if(scope.isEmpty())return false;
        cloud.requireScope(scope);
        SQLiteDatabase db=getReadableDatabase();
        if(android.os.Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly();
        else db.beginTransactionNonExclusive();
        try{
            State s=state(db,scope);
            if(!baseIdentity.equals(corpusCatalogueIdentity())||baseGeneration<=0||s.active!=baseGeneration||s.building!=0||s.completedAt<=0||!s.error.isEmpty()||
                baseRevision<0||baseRevision>s.intakeRevision)return false;
            String[] args={scope,Integer.toString(s.active)};
            try(Cursor invalid=db.rawQuery("SELECT 1 FROM objects WHERE scope=? AND generation=? AND folder=0 AND (fs_id<=0 OR size IS NULL OR size<0) LIMIT 1",args)){
                if(invalid.moveToFirst())return false;
            }
            try(Cursor repeated=db.rawQuery("SELECT fs_id FROM objects WHERE scope=? AND generation=? AND folder=0 GROUP BY fs_id HAVING COUNT(*)>1 LIMIT 1",args)){
                if(repeated.moveToFirst())return false;
            }
            long count=android.database.DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM objects WHERE scope=? AND generation=? AND folder=0",args);
            String[] delta={scope,Integer.toString(s.active),Long.toString(baseRevision),Long.toString(s.intakeRevision)};
            try(Cursor changed=db.rawQuery("SELECT path,name,size,modified,fs_id,checksum FROM objects WHERE scope=? AND generation=? AND folder=0 AND intake_revision>? AND intake_revision<=? ORDER BY path COLLATE BINARY",delta);
                Cursor removed=db.rawQuery("SELECT DISTINCT path FROM removed_objects WHERE scope=? AND generation=? AND removal_revision>? AND removal_revision<=? AND kind<>'folder' ORDER BY path COLLATE BINARY",delta)){
                consumer.copy(s.active,s.intakeRevision,s.completedAt,count,changed,removed);
            }
            cloud.requireScope(scope);
            db.setTransactionSuccessful();
            return true;
        }finally{db.endTransaction();}
    }

    /** Metadata-only advance detection: no provider traversal or byte read. */
    public boolean hasCorpusCatalogueAdvance(String identity,int generation,long revision)throws java.io.IOException{
        String scope=connectedScope();
        if(scope.isEmpty())return false;
        cloud.requireScope(scope);
        SQLiteDatabase db=getReadableDatabase();
        if(android.os.Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly();
        else db.beginTransactionNonExclusive();
        try{
            State s=state(db,scope);
            boolean advanced=identity.equals(corpusCatalogueIdentity())&&generation>0&&s.active==generation&&
                s.building==0&&s.completedAt>0&&s.error.isEmpty()&&revision>=0&&s.intakeRevision>revision;
            cloud.requireScope(scope);
            db.setTransactionSuccessful();
            return advanced;
        }finally{db.endTransaction();}
    }

    public boolean artworkCatalogComplete(int generation)throws java.io.IOException{
        return artworkCatalogComplete(generation,-1L);
    }
    public boolean artworkCatalogComplete(int generation,long revision)throws java.io.IOException{
        String scope=connectedScope();
        if(scope.isEmpty())return false;
        cloud.requireScope(scope);
        State s=state(getReadableDatabase(),scope);
        return generation>0&&s.active==generation&&s.building==0&&s.completedAt>0&&
            s.error.isEmpty()&&(revision<0||s.intakeRevision==revision);
    }
    /** The absence reconciliation must not race a live catalogue mutation.
     * Hold the existing SQLite writer lease only for the short Core commit;
     * never hold it over provider I/O or image processing. */
    public boolean finalizeArtworkCatalog(int generation,long revision,Runnable commit)throws java.io.IOException{
        String scope=connectedScope();if(scope.isEmpty())return false;
        cloud.requireScope(scope);
        SQLiteDatabase db=getWritableDatabase();db.beginTransactionNonExclusive();
        try{
            State s=state(db,scope);
            if(generation<=0||s.active!=generation||s.building!=0||s.completedAt<=0||
                !s.error.isEmpty()||s.intakeRevision!=revision)return false;
            cloud.requireScope(scope);
            commit.run();
            db.setTransactionSuccessful();
            return true;
        }finally{db.endTransaction();}
    }
    private boolean readableArtworkGeneration(String scope,int generation,boolean partial){
        State s=state(getReadableDatabase(),scope);
        return generation>0&&(s.active==generation||(partial&&s.building==generation));
    }
    public static final class ArtworkMetadata {
        public final String path,name,parent,checksum;
        public final long size,modified,fsId,revision;
        public final boolean removed;
        ArtworkMetadata(Cursor row){
            path=row.getString(0);name=row.getString(1);parent=row.getString(2);
            size=row.getLong(3);modified=row.getLong(4);fsId=row.getLong(5);
            checksum=row.isNull(6)?"":row.getString(6);revision=row.getLong(7);
            removed=row.getColumnCount()>8&&row.getInt(8)!=0;
        }
    }
    /** Full-catalogue keyset page, independent of the visible search-page cap.
     * A generation change requires a fresh cursor; partial snapshots cannot
     * masquerade as an empty completed library. */
    public java.util.List<ArtworkMetadata> artworkMetadataPage(int generation,String afterPath,int limit)throws java.io.IOException {
        return artworkMetadataPage(generation,afterPath,limit,false);
    }
    public java.util.List<ArtworkMetadata> artworkMetadataPage(int generation,String afterPath,int limit,boolean partial)throws java.io.IOException {
        String scope=connectedScope();
        if(scope.isEmpty())throw new java.io.IOException("Catalogue account unavailable");
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,partial))
            throw new java.io.IOException("Catalogue snapshot changed; retry metadata preparation");
        ArrayList<ArtworkMetadata> result=new ArrayList<>();
        try(Cursor rows=getReadableDatabase().rawQuery(
                "SELECT path,name,parent,size,modified,fs_id,checksum,intake_revision FROM objects WHERE scope=? AND generation=? AND kind='image' AND folder=0 AND size>0 AND path>? ORDER BY path COLLATE BINARY LIMIT ?",
                new String[]{scope,Integer.toString(generation),afterPath==null?"":afterPath,Integer.toString(Math.max(1,Math.min(256,limit)))})){
            while(rows.moveToNext())result.add(new ArtworkMetadata(rows));
        }
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,partial))
            throw new java.io.IOException("Catalogue snapshot changed; retry metadata preparation");
        return result;
    }
    /** Growing catalogues are ordered by committed mutation revision first.
     * A later page may contain a name that sorts before all earlier paths. */
    public java.util.List<ArtworkMetadata> artworkMetadataDeltaPage(int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();
        if(scope.isEmpty())throw new java.io.IOException("Catalogue account unavailable");
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))
            throw new java.io.IOException("Catalogue snapshot changed; retry metadata preparation");
        ArrayList<ArtworkMetadata> result=new ArrayList<>();
        String seq=Long.toString(afterRevision);
        try(Cursor rows=getReadableDatabase().rawQuery(
                "SELECT path,name,parent,size,modified,fs_id,checksum,intake_revision FROM objects "+
                "WHERE scope=? AND generation=? AND kind='image' AND folder=0 AND size>0 "+
                "AND (intake_revision>? OR (intake_revision=? AND path>?)) "+
                "ORDER BY intake_revision,path COLLATE BINARY LIMIT ?",
                new String[]{scope,Integer.toString(generation),seq,seq,afterPath==null?"":afterPath,
                    Integer.toString(Math.max(1,Math.min(256,limit)))})){
            while(rows.moveToNext())result.add(new ArtworkMetadata(rows));
        }
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))
            throw new java.io.IOException("Catalogue snapshot changed; retry metadata preparation");
        return result;
    }

    /** Revision-ordered upserts and confirmed removals. A missing listing
     * entry never produces a removal event. This is the Core intake contract
     * for the stable account catalogue, not a second media index. */
    public java.util.List<ArtworkMetadata> artworkMetadataChangesPage(int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();
        if(scope.isEmpty())throw new java.io.IOException("Catalogue account unavailable");
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))
            throw new java.io.IOException("Catalogue identity changed; retry metadata preparation");
        ArrayList<ArtworkMetadata> result=new ArrayList<>();
        String seq=Long.toString(afterRevision),path=afterPath==null?"":afterPath,gen=Integer.toString(generation);
        try(Cursor rows=getReadableDatabase().rawQuery(
            "SELECT path,name,parent,size,modified,fs_id,checksum,intake_revision,0 AS removed FROM objects "+
            "WHERE scope=? AND generation=? AND kind='image' AND folder=0 AND size>0 "+
            "AND intake_revision>=? AND (intake_revision>? OR (intake_revision=? AND path>?)) "+
            "UNION ALL SELECT path,name,parent,size,modified,fs_id,checksum,removal_revision AS intake_revision,1 AS removed FROM removed_objects "+
            "WHERE scope=? AND generation=? AND kind='image' AND size>0 "+
            "AND removal_revision>=? AND (removal_revision>? OR (removal_revision=? AND path>?)) "+
            "ORDER BY intake_revision,path COLLATE BINARY LIMIT ?",
            new String[]{scope,gen,seq,seq,seq,path,scope,gen,seq,seq,seq,path,Integer.toString(Math.max(1,Math.min(256,limit)))})){
            while(rows.moveToNext())result.add(new ArtworkMetadata(rows));
        }
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))
            throw new java.io.IOException("Catalogue identity changed; retry metadata preparation");
        return result;
    }

    private static String category(String name) {
        String n=name.toLowerCase(Locale.ROOT);
        if(n.endsWith(".apng")||n.endsWith(".ugoira.zip")||n.endsWith(".ugoira"))return "image";
        if(n.matches(".*\\.(cbz|cbr)$"))return "comic";
        if(n.matches(".*\\.(zip|7z|rar|tar|gz)$"))return "archive";
        if(n.endsWith(".epub"))return "book";
        if(n.endsWith(".pdf"))return "pdf";
        if(n.matches(".*\\.(png|jpe?g|webp|avif|gif|bmp|tiff?|heif|heic)$"))return "image";
        if(n.matches(".*\\.(mp4|webm|mkv|mov|avi)$"))return "video";
        if(n.matches(".*\\.(mp3|m4a|flac|wav|ogg|opus)$"))return "audio";
        if(n.matches(".*\\.(glb|gltf|fbx|obj|vrm|blend|pmx|pmd)$"))return "model";
        if(n.matches(".*\\.(docx?|xlsx?|csv|txt|md|rtf|odt|ods|sdocx|pptx?)$"))return "document";
        return "file";
    }
    private void cancelPendingQuery(){
        if(pendingQueryCancellation!=null)pendingQueryCancellation.cancel();
        if(pendingQuery!=null)pendingQuery.cancel(false);
        pendingQueryCancellation=null;
        pendingQuery=null;
    }
    public synchronized void search(String text,String category,int offset,int request) {
        search(text,category,offset,request,"Relevance","",null,null);
    }
    public synchronized void search(String text,String category,int offset,int request,String order,String filename,Long minimum,Long maximum) {
        if(!"Relevance".equals(order))FgDirectoryOrder.orderBy(order);
        if(filename==null||filename.length()>256||filename.indexOf('\0')>=0||
            minimum!=null&&minimum<0||maximum!=null&&maximum<0||minimum!=null&&maximum!=null&&minimum>maximum)
            throw new IllegalArgumentException("Invalid search filter");
        if(closed)return;
        cancelPendingQuery();
        final CancellationSignal cancellation=new CancellationSignal();
        pendingQueryCancellation=cancellation;
        ensure(false);
        String scope=connectedScope();
        pendingQuery=queries.submit(()->{
            if(closed||cancellation.isCanceled())return;
            try{
                cancellation.throwIfCanceled();
                if(boundScope!=null)cloud.requireScope(boundScope);
                State s=state(getReadableDatabase(),scope);
                int gen=s.active>0?s.active:s.building;
                // The initial scanner may have been queued but not yet
                // created its first generation. Zero rows is not completion.
                boolean indexing=s.building!=0||(gen<=0&&!scope.isEmpty()&&running.contains(scope));
                JSONObject reply=new JSONObject()
                    .put("token",request).put("scope",scope)
                    .put("building",indexing).put("indexed",s.indexed).put("generation",gen)
                    .put("active_generation",s.active).put("intake_revision",s.intakeRevision)
                    .put("error",s.error).put("offset",Math.max(0,offset));
                PendingStatus pending=pendingStatus(getReadableDatabase(),scope,s.building);
                searchCoverage(reply,scope,s,pending);
                JSONArray results=new JSONArray();
                boolean more=false;
                boolean affected="affected".equals(category);
                if(!scope.isEmpty()&&gen>0&&text!=null&&
                   (!text.trim().isEmpty()||affected||"books".equals(category)||"video".equals(category)||"assets".equals(category)||"image".equals(category))){
                    ArrayList<String> params=new ArrayList<>();
                    String sql="SELECT o.path,o.name,o.kind,o.folder,o.size,o.modified,o.parent,o.listing_page,o.preview_missing,COALESCE(mark.marked,0),o.fs_id,o.checksum FROM objects o LEFT JOIN preview_marks mark ON mark.scope=o.scope AND mark.path=o.path WHERE o.scope=? AND o.generation=?";
                    params.add(scope);params.add(Integer.toString(gen));
                    FgFilenameSearch.Field column=android.os.Build.VERSION.SDK_INT>=30?
                        FgFilenameSearch.Field.CLOUD:FgFilenameSearch.Field.LEGACY_CLOUD;
                    sql+=" AND "+column.match(text,params);
                    if(affected){
                        sql+=" AND o.kind='image' AND (o.preview_missing=1 OR COALESCE(mark.marked,0)=1)";
                    }else if("books".equals(category)){
                        sql+=" AND o.folder=0 AND (o.kind IN ('book','pdf','comic') OR lower(o.name) LIKE '%.docx' OR lower(o.name) LIKE '%.txt')";
                    }else if("assets".equals(category)){
                        sql+=" AND o.folder=0 AND o.kind NOT IN ('image','video','book','pdf','comic') AND lower(o.name) NOT LIKE '%.docx' AND lower(o.name) NOT LIKE '%.txt'";
                    }else if(category!=null&&category.startsWith("nexus_")){
                        String kind=category.substring(6);
                        if("video".equals(kind)){
                            sql+=" AND "+FgTeraboxVideoFormats.retainedSearchFilter(params);
                        }else if("image".equals(kind)||"audio".equals(kind)){
                            sql+=" AND (o.kind=? OR o.folder=1)";
                            params.add(kind);
                        }
                    }else if(category!=null&&!category.isEmpty()&&!category.equals("all")){
                        sql+=" AND o.kind=?";params.add(category);
                    }
                    if(!filename.isEmpty())sql+=" AND "+column.literal(filename,params);
                    if(minimum!=null){sql+=" AND (o.folder=1 OR o.size>=?)";params.add(Long.toString(minimum));}
                    if(maximum!=null){sql+=" AND (o.folder=1 OR o.size>=0 AND o.size<=?)";params.add(Long.toString(maximum));}
                    if("Relevance".equals(order)){
                        sql+=" ORDER BY "+column.relevance(text,params)+"o.needle,o.path";
                    }else sql+=" ORDER BY "+FgDirectoryOrder.cloudOrderBy(order,true);
                    sql+=" LIMIT ? OFFSET ?";
                    params.add(Integer.toString(LIMIT+1));
                    params.add(Integer.toString(Math.max(0,offset)));
                    try(Cursor cursor=getReadableDatabase().rawQuery(sql,params.toArray(new String[0]),cancellation)){
                        int added=0;
                        while(cursor.moveToNext()){
                            cancellation.throwIfCanceled();
                            if(++added>LIMIT){more=true;break;}
                            String path=cursor.getString(0),name=cursor.getString(1);
                            JSONObject item=new JSONObject()
                                .put("id",path).put("path",path)
                                .put("name",name).put("title",name)
                                .put("folder",cursor.getInt(3)!=0)
                                .put("size",cursor.isNull(4)?-1:cursor.getLong(4))
                                .put("modified",cursor.getLong(5))
                                .put("fs_id",Long.toString(cursor.getLong(10)))
                                .put("md5",FgCloudRevision.checksum(cursor.getString(11)))
                                .put("searchPath",cursor.getString(6)).put("listingPage",cursor.getInt(7))
                                .put("terabox",true).put("indexedSearch",true)
                                .put("uri","fgterabox://file/"+Uri.encode(path));
                            if("image".equals(cursor.getString(2))){
                                boolean missing=cursor.getInt(8)!=0;
                                boolean manual=cursor.getInt(9)!=0;
                                item.put("cover",coverUrl(path,cursor.getInt(7)))
                                    .put("remoteCover",true)
                                    .put("previewUnavailable",missing)
                                    .put("previewManuallyMarked",manual);
                            }
                            if("video".equals(cursor.getString(2))){
                                item.put("cover",coverUrl(path,cursor.getInt(7)))
                                    .put("remoteCover",true);
                            }
                            results.put(item);
                        }
                    }
                }
                cancellation.throwIfCanceled();
                State after=state(getReadableDatabase(),scope);
                if(boundScope!=null)cloud.requireScope(boundScope);
                if(!scope.equals(connectedScope()))throw new java.io.IOException("Search account changed");
                if(gen!=(after.active>0?after.active:after.building)||s.intakeRevision!=after.intakeRevision){
                    // The offset belongs to a different frontier. Never relabel
                    // this page as that frontier or splice it onto older rows.
                    reply.put("catalogue_changed",true).put("items",new JSONArray()).put("error","Catalogue changed; refresh results");
                }else reply.put("items",results).put("hasMore",more);
                if(listener!=null&&!closed&&!cancellation.isCanceled())listener.onSearch(reply.toString());
            }catch(Exception e){
                if(closed||cancellation.isCanceled())return;
                android.util.Log.w("FG_CLOUD_SEARCH","Query rejected: "+e.getClass().getSimpleName());
                try{if(listener!=null)listener.onSearch(new JSONObject().put("token",request)
                    .put("scope",boundScope==null?scope:boundScope).put("items",new JSONArray())
                    .put("offset",Math.max(0,offset))
                    .put("error","Index query unavailable. Retry this page.").toString());}
                catch(Exception ignored){}
            }
        });
    }
    private JSONObject searchCoverage(JSONObject message,String scope,State state,PendingStatus pending)throws Exception{
        // A targeted directory check never renews the whole catalogue.
        long rootChecked=android.database.DatabaseUtils.longForQuery(getReadableDatabase(),
            "SELECT COALESCE(MAX(checked_at),0) FROM directory_checks WHERE scope=? AND path='/'",new String[]{scope});
        return message.put("pending_pages",pending.count).put("blocked_pages",pending.blocked)
            .put("baseline_at_ms",state.completedAt).put("root_checked_at_ms",rootChecked)
            .put("retry_at_ms",Math.max(Math.max(pending.nextRetry,state.scanRetryAt),retryAfter.getOrDefault(scope,0L)));
    }
    private void progress(String scope,boolean force) {
        long now=SystemClock.elapsedRealtime();
        if(!force&&now-lastProgressMs<1500L)return;
        lastProgressMs=now;
        try{
            State s=state(getReadableDatabase(),scope);
            if(listener==null)return;
            PendingStatus pending=pendingStatus(getReadableDatabase(),scope,s.building);
            listener.onProgress(searchCoverage(new JSONObject().put("scope",scope),scope,s,pending)
                .put("indexed",s.indexed).put("building",s.building!=0)
                .put("active_generation",s.active).put("intake_revision",s.intakeRevision)
                .put("locations_awaiting_verification",android.database.DatabaseUtils.longForQuery(getReadableDatabase(),
                    "SELECT COUNT(*) FROM suspect_locations WHERE scope=? AND generation=?",
                    new String[]{scope,Integer.toString(s.active)}))
                .put("generation",s.active>0?s.active:s.building).put("error",s.error).toString());
        }catch(Exception ignored){}
    }

    /** Constructs only an existing authenticated native thumbnail proxy URL. */
    public static String coverUrl(String path,int page){
        String encoded=android.util.Base64.encodeToString(
            path.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|
            android.util.Base64.NO_PADDING);
        return "https://fg-assets.invalid/tb-cover/"+encoded+"."+Math.max(1,page);
    }
    public JSONObject folderPreviews(JSONArray folders)throws Exception {
        JSONObject result=new JSONObject();
        if(folders==null||folders.length()>24)return result;
        String scope=connectedScope();
        State state=state(getReadableDatabase(),scope);
        int gen=state.active>0?state.active:state.building;
        if(gen==0)return result;
        for(int i=0;i<folders.length();i++){
            String folder=folders.optString(i,"");
            if(!folder.startsWith("/")||folder.length()>512)continue;
            JSONArray covers=new JSONArray();
            try(Cursor rows=getReadableDatabase().rawQuery(
                "SELECT path,listing_page FROM objects WHERE scope=? AND generation=? AND folder=0 AND kind='image' AND path LIKE ? ESCAPE '\\' ORDER BY modified DESC LIMIT 3",
                new String[]{scope,Integer.toString(gen),
                    (folder.endsWith("/")?folder:folder+"/").replace("\\","\\\\")
                        .replace("%","\\%").replace("_","\\_")+"%"})){
                while(rows.moveToNext())covers.put(coverUrl(rows.getString(0),rows.getInt(1)));
            }
            result.put(folder,covers);
        }
        return result;
    }

    /** Admit positive, fresh provider observations only. Cached listings
     * must never call this method. A listing is not proof of recursive coverage
     * or of deletion. Scanner tasks remain the sole authority on completion. */
    public int ingestIncoming(String directory,int page,JSONArray listing)throws Exception{
        return ingestIncoming(directory,page,listing,null,false);
    }
    private int ingestIncoming(String directory,int page,JSONArray listing,String expectedScope,boolean receiptOnly)throws Exception{
        String scope=connectedScope();
        if(expectedScope!=null&&!expectedScope.equals(scope))throw new java.io.IOException("Cloud account changed");
        if(scope.isEmpty()||listing==null)return 0;
        if(directory==null||!directory.startsWith("/")||listing.length()>FgTeraboxClient.pageSize())
            throw new IncompleteListing();
        cloud.requireScope(scope);
        SQLiteDatabase db=getWritableDatabase();
        int inserted=0,changed=0,unchanged=0;
        boolean suspectChanged=false,rankRefresh=false;
        db.beginTransactionNonExclusive();
        try{
            State latest=state(db,scope);
            int gen=latest.active>0?latest.active:latest.building;
            if(gen<=0){
                gen=1;
                db.execSQL("INSERT OR IGNORE INTO accounts(scope) VALUES(?)",new Object[]{scope});
                db.execSQL("UPDATE accounts SET active=?,building=?,next_probe_at=? WHERE scope=?",
                    new Object[]{gen,gen,System.currentTimeMillis()+DIRECTORY_PROBE_INTERVAL_MS,scope});
                db.execSQL("INSERT OR IGNORE INTO pending(scope,generation,path,page) VALUES(?,?,?,1)",new Object[]{scope,gen,"/"});
                db.execSQL("INSERT OR IGNORE INTO directory_checks(scope,path,checked_at) VALUES(?,?,0)",new Object[]{scope,"/"});
            }
            // A recursive scan of THIS directory already owns its page
            // ordering. Positive observations may still update metadata, but
            // never advance or mark that cursor as complete.
            long revision=-1L;
            Set<String> seen=new java.util.HashSet<>();
            SQLiteStatement put=db.compileStatement(
                "INSERT OR REPLACE INTO objects(scope,generation,path,name,needle,kind,folder,size,modified,parent,checksum,listing_page,preview_missing,fs_id,intake_revision) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
            try{
                for(int n=0;n<listing.length();n++){
                    JSONObject raw=listing.optJSONObject(n);
                    if(raw==null)throw new IncompleteListing();
                    JSONObject row;
                    try{row=FgTeraboxClient.mapEntry(raw);}
                    catch(Exception malformed){throw new IncompleteListing();}
                    String path=row.optString("path",""),name=row.optString("name","");
                    String prefix="/".equals(directory)?"/":directory+"/";
                    boolean folder=row.optBoolean("folder",false);
                    long size=row.optLong("size",-1),modified=row.optLong("modified",0);
                    if(!path.startsWith(prefix)||path.equals(directory)||name.isBlank()||
                        !path.substring(prefix.length()).equals(name)||name.contains("/")||
                        ".".equals(name)||"..".equals(name)||path.indexOf('\\')>=0||
                        path.chars().anyMatch(Character::isISOControl)||(!folder&&size<0)||!seen.add(path))
                        throw new IncompleteListing();
                    if(db.delete("suspect_locations","scope=? AND generation=? AND path=?",
                        new String[]{scope,Integer.toString(gen),path})>0)suspectChanged=true;
                    String kind=folder?"folder":category(name);
                    String digest=raw.optString("md5","").toLowerCase(Locale.ROOT);
                    if(!digest.matches("[0-9a-f]{32}"))digest="";
                    long remoteId=raw.isNull("fs_id")?0L:FgCloudRevision.number(raw,"fs_id",-1L);
                    if(remoteId<0L)throw new IncompleteListing();
                    boolean previewKnown=!receiptOnly||raw.has("nexus_preview_unavailable");
                    int missing=receiptOnly?(raw.optBoolean("nexus_preview_unavailable",false)?1:0):(FgTeraboxClient.previewUnavailable(raw)?1:0);
                    boolean exists=false,same=false,replacedFolder=false;
                    int listingPage=page>0?page:0;
                    try(Cursor old=db.rawQuery("SELECT name,kind,folder,size,modified,parent,COALESCE(checksum,''),fs_id,listing_page,preview_missing,listing_rank FROM objects WHERE scope=? AND generation=? AND path=?",
                        new String[]{scope,Integer.toString(gen),path})){
                        if(old.moveToFirst()){
                            exists=true;
                            replacedFolder=folder&&(old.getInt(2)!=1||(remoteId>0&&old.getLong(7)>0&&remoteId!=old.getLong(7)));
                            if(size==old.getLong(3)&&modified==old.getLong(4)&&modified>0&&
                                (remoteId==0||remoteId==old.getLong(7))){
                                if(remoteId==0)remoteId=old.getLong(7);
                                if(digest.isEmpty())digest=old.getString(6);
                            }
                            if(page<=0)listingPage=old.getInt(8);
                            else if(old.getLong(10)!=Math.addExact(Math.multiplyExact((long)page-1L,(long)FgTeraboxClient.pageSize()),n))
                                rankRefresh=true;
                            if(!previewKnown)missing=old.getInt(9);
                            same=name.equals(old.getString(0))&&kind.equals(old.getString(1))&&
                                (folder?1:0)==old.getInt(2)&&size==old.getLong(3)&&modified==old.getLong(4)&&
                                directory.equals(old.getString(5))&&digest.equals(old.getString(6))&&remoteId==old.getLong(7);
                            if(same&&(listingPage!=old.getInt(8)||missing!=old.getInt(9)))
                                db.execSQL("UPDATE objects SET listing_page=?,preview_missing=? WHERE scope=? AND generation=? AND path=?",
                                    new Object[]{listingPage,missing,scope,gen,path});
                        }
                    }
                    if(folder){
                        long known=android.database.DatabaseUtils.longForQuery(db,
                            "SELECT COUNT(*) FROM directory_checks WHERE scope=? AND path=? AND checked_at>0",new String[]{scope,path});
                        if(!exists||replacedFolder||known==0){
                            db.execSQL("INSERT OR IGNORE INTO pending(scope,generation,path,page) VALUES(?,?,?,1)",
                                new Object[]{scope,gen,path});
                            db.execSQL("INSERT OR IGNORE INTO directory_checks(scope,path,checked_at) VALUES(?,?,0)",new Object[]{scope,path});
                            db.execSQL("UPDATE accounts SET building=? WHERE scope=?",new Object[]{gen,scope});
                            if(replacedFolder){
                                db.execSQL("UPDATE directory_checks SET checked_at=0,delta_at=0,delta_watermark=-1 WHERE scope=? AND path=?",new Object[]{scope,path});
                                invalidateDirectory(db,scope,gen,path);
                            }
                        }else if(!same){
                            db.execSQL("UPDATE directory_checks SET delta_at=0 WHERE scope=? AND path=?",new Object[]{scope,path});
                            db.execSQL("UPDATE accounts SET next_probe_at=0 WHERE scope=?",new Object[]{scope});
                        }
                    }
                    if(same){unchanged++;continue;}
                    if(revision<0)revision=advanceRevision(db,scope);
                    put.clearBindings();
                    put.bindString(1,scope);put.bindLong(2,gen);put.bindString(3,path);
                    put.bindString(4,name);put.bindString(5,name.toLowerCase(Locale.ROOT));put.bindString(6,kind);
                    put.bindLong(7,folder?1:0);put.bindLong(8,size);put.bindLong(9,modified);put.bindString(10,directory);
                    if(digest.isEmpty())put.bindNull(11);else put.bindString(11,digest);
                    put.bindLong(12,listingPage);put.bindLong(13,missing);put.bindLong(14,remoteId);put.bindLong(15,revision);
                    put.executeInsert();
                    if(exists)changed++;else inserted++;
                }
            }finally{put.close();}
            if(rankRefresh){
                db.execSQL("INSERT OR IGNORE INTO pending(scope,generation,path,page) VALUES(?,?,?,1)",new Object[]{scope,gen,directory});
                db.execSQL("UPDATE accounts SET building=? WHERE scope=?",new Object[]{gen,scope});
            }
            db.execSQL("UPDATE accounts SET indexed=indexed+? WHERE scope=?",new Object[]{inserted,scope});
            metrics(db,scope,inserted,changed,unchanged,0);
            cloud.requireScope(scope);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        if(inserted+changed>0||suspectChanged||rankRefresh)notifyCatalogueChanged();
        return inserted+changed;
    }
    /** Verified upload readback is a positive observation, not a recursive scan. */
    public void noteVerifiedFile(String expectedScope,String path,long size,long fsId,String md5,long modifiedSeconds,Boolean previewUnavailable)throws Exception{
        if(expectedScope==null||!expectedScope.equals(connectedScope()))throw new java.io.IOException("Cloud account changed");
        if(path==null||!path.startsWith("/")||path.endsWith("/")||size<=0||fsId<=0)throw new java.io.IOException("Invalid verified file identity");
        int slash=path.lastIndexOf('/');
        String directory=slash==0?"/":path.substring(0,slash);
        String name=path.substring(slash+1);
        if(modifiedSeconds>0){
            JSONObject row=new JSONObject().put("path",path).put("server_filename",name).put("isdir",0)
                .put("size",size).put("fs_id",fsId).put("md5",md5==null?"":md5).put("server_mtime",modifiedSeconds);
            if(previewUnavailable!=null)row.put("nexus_preview_unavailable",previewUnavailable.booleanValue());
            ingestIncoming(directory,-1,new JSONArray().put(row),expectedScope,true);
            return;
        }
        // Missing provider mtime is not a content revision. Schedule only the affected parent.
        cloud.requireScope(expectedScope);
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransactionNonExclusive();
        try{
            State latest=state(db,expectedScope);
            int gen=latest.active>0?latest.active:latest.building;
            if(gen<=0){
                gen=1;
                db.execSQL("INSERT OR IGNORE INTO accounts(scope) VALUES(?)",new Object[]{expectedScope});
                db.execSQL("UPDATE accounts SET active=?,building=?,next_probe_at=? WHERE scope=?",new Object[]{gen,gen,System.currentTimeMillis()+DIRECTORY_PROBE_INTERVAL_MS,expectedScope});
                db.execSQL("INSERT OR IGNORE INTO pending(scope,generation,path,page) VALUES(?,?,?,1)",new Object[]{expectedScope,gen,"/"});
            }
            invalidateDirectory(db,expectedScope,gen,directory);
            cloud.requireScope(expectedScope);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        notifyCatalogueChanged();
    }
    /** One private indexed lookup per page, never one SQLite query per image. */
    public java.util.Set<String> markedForPage(JSONArray page){
        java.util.Set<String> marked=new java.util.HashSet<>();
        String scope=connectedScope();
        if(scope.isEmpty()||page==null||page.length()==0)return marked;
        java.util.ArrayList<String> args=new java.util.ArrayList<>();
        args.add(scope);
        StringBuilder sql=new StringBuilder(
            "SELECT path FROM preview_marks WHERE scope=? AND path IN (");
        for(int i=0;i<page.length()&&i<100;i++){
            JSONObject row=page.optJSONObject(i);
            String path=row==null?"":row.optString("path","");
            if(!path.startsWith("/")||!FgTeraboxClient.image(path))continue;
            if(args.size()>1)sql.append(',');
            sql.append('?');args.add(path);
        }
        if(args.size()==1)return marked;
        sql.append(')');
        try(Cursor rows=getReadableDatabase().rawQuery(
                sql.toString(),args.toArray(new String[0]))){
            while(rows.moveToNext())marked.add(rows.getString(0));
        }
        return marked;
    }
    /** Fast indexed check for missing or manually reviewed provider previews. */
    public boolean isPreviewAffected(String path){
        String scope=connectedScope();
        if(scope.isEmpty()||path==null||!path.startsWith("/")||
           !FgTeraboxClient.image(path))return false;
        try{
            SQLiteDatabase db=getReadableDatabase();
            try(Cursor manual=db.rawQuery(
                    "SELECT 1 FROM preview_marks WHERE scope=? AND path=? LIMIT 1",
                    new String[]{scope,path})){
                if(manual.moveToFirst())return true;
            }
            State state=state(db,scope);
            int generation=state.active>0?state.active:state.building;
            if(generation==0)return false;
            try(Cursor automatic=db.rawQuery(
                    "SELECT preview_missing FROM objects WHERE scope=? AND generation=? AND path=? LIMIT 1",
                    new String[]{scope,Integer.toString(generation),path})){
                return automatic.moveToFirst()&&automatic.getInt(0)!=0;
            }
        }catch(Exception failure){
            android.util.Log.w("FG_PREVIEW_FILTER","Preview flag lookup unavailable");
            return false;
        }
    }

    /** Keep user-reviewed placeholder flags private and scoped to this account. */
    public void markPreview(String path,boolean affected)throws Exception{
        String scope=connectedScope();
        if(scope.isEmpty()||path==null||path.length()>8192||
           !path.startsWith("/")||path.contains("\\")||
           path.contains("/../")||path.endsWith("/..")||
           !FgTeraboxClient.image(path))
            throw new java.io.IOException("Invalid preview flag target");
        SQLiteDatabase db=getWritableDatabase();
        if(affected)db.execSQL(
            "INSERT OR REPLACE INTO preview_marks(scope,path,marked) VALUES(?,?,1)",
            new Object[]{scope,path});
        else db.execSQL(
            "DELETE FROM preview_marks WHERE scope=? AND path=?",
            new Object[]{scope,path});
    }
    /** Read the retained provider missing/filtered-preview flag and the
     * owner's explicit placeholder mark without creating or scanning an index.
     * This concerns the provider's derived thumbnail only; original access
     * remains subject to the existing provider account and permissions. */
    public static boolean cachedPreviewAffected(Context context,FgTeraboxClient client,String path)throws java.io.IOException{
        String scope=client.metadataScope();client.requireScope(scope);
        if(path==null||!path.startsWith("/")||!FgTeraboxClient.image(path))return false;
        java.io.File file=context.getDatabasePath("rounder-terabox-search-v1.db");
        if(!file.isFile())return false;
        boolean affected=false;
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY)){
            try(Cursor c=db.rawQuery("SELECT 1 FROM preview_marks WHERE scope=? AND path=? UNION ALL "+
                "SELECT 1 FROM objects o JOIN accounts a ON a.scope=o.scope WHERE o.scope=? AND o.path=? "+
                "AND o.generation=CASE WHEN a.active>0 THEN a.active ELSE a.building END AND o.preview_missing<>0 LIMIT 1",
                new String[]{scope,path,scope,path})){affected=c.moveToFirst();}
        }catch(android.database.SQLException unavailable){return false;}
        client.requireScope(scope);return affected;
    }

    /** Read only an already observed, exact account-scoped metadata revision.
     * This never starts a scan, opens an original, or makes a network request.
     * Missing or pre-v5 data must not become a permanent revision key. */
    public static final class PreviewMetadata {
        public final long size,modified;
        public final String objectId,parent,checksum;
        public final int page;
        PreviewMetadata(Cursor row){
            size=row.getLong(0);modified=row.getLong(1);
            objectId=Long.toString(row.getLong(2));parent=row.getString(3);page=row.getInt(4);checksum=FgCloudRevision.checksum(row.getString(5));
        }
    }
    public static PreviewMetadata cachedPreviewMetadata(Context context,FgTeraboxClient client,String path,long expectedSize)throws java.io.IOException{
        String scope=client.metadataScope();client.requireScope(scope);
        PreviewMetadata result=cachedPreviewMetadata(context,scope,path,expectedSize);
        client.requireScope(scope);return result;
    }
    /** Retained metadata is available offline to the current account owner. */
    public static PreviewMetadata cachedPreviewMetadata(Context context,String scope,String path,long expectedSize)throws java.io.IOException{
        if(!FgTeraboxClient.retainedScopeActive(context,scope))return null;
        if(path==null||!path.startsWith("/"))return null;
        java.io.File file=context.getDatabasePath("rounder-terabox-search-v1.db");
        if(!file.isFile())return null;
        PreviewMetadata result=null;
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY)){
            try(Cursor row=db.rawQuery("SELECT o.size,o.modified,o.fs_id,o.parent,o.listing_page,o.checksum "+
                "FROM objects o JOIN accounts a ON a.scope=o.scope "+
                "WHERE o.scope=? AND o.path=? AND o.folder=0 AND o.generation="+
                "CASE WHEN a.active>0 THEN a.active ELSE a.building END "+
                "AND o.modified>0 AND o.fs_id>0 AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path) LIMIT 1",new String[]{scope,path})){
                if(row.moveToFirst()&&(expectedSize<0||row.getLong(0)==expectedSize))result=new PreviewMetadata(row);
            }
        }catch(android.database.SQLException unavailable){return null;}
        return FgTeraboxClient.retainedScopeActive(context,scope)?result:null;
    }
    /** Local candidate for a selected moved/renamed original. No same-hash
     * neighbour or path-only match: one current provider object in the same
     * account, exact length and checksum, no suspect location. This is only
     * a candidate; the ordinary original transport still requires fresh
     * exact metadata before returning bytes. */
    public static FgCloudRevision.Selection currentExactReadLocation(Context context,String scope,FgCloudRevision.Selection prior){
        if(prior==null||prior.md5==null)return prior;
        FgCloudRevision.Selection candidate=currentExactObjectLocation(context,scope,prior.objectId,prior.size,prior.md5);
        return candidate==null||candidate.path.equals(prior.path)&&candidate.modified==prior.modified?prior:candidate;
    }
    /** Same lookup for a complete SHA-certified registry receipt, which
     * retains provider ID/MD5/extent but not the original modification clock.
     * Return an actual observed clock, never manufacture one. */
    public static FgCloudRevision.Selection currentExactObjectLocation(Context context,String scope,long fsId,long bytes,String md5){
        if(fsId<=0||bytes<0||md5==null||!md5.matches("[0-9a-f]{32}")||
            !FgTeraboxClient.retainedScopeActive(context,scope))return null;
        java.io.File file=context.getDatabasePath("rounder-terabox-search-v1.db");
        if(!file.isFile())return null;
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY);
            Cursor rows=db.rawQuery("SELECT o.path,o.modified,o.size,o.checksum FROM objects o JOIN accounts a ON a.scope=o.scope "+
                "WHERE o.scope=? AND o.generation=CASE WHEN a.active>0 THEN a.active ELSE a.building END AND o.fs_id=? AND o.folder=0 "+
                "AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path) LIMIT 2",
                new String[]{scope,Long.toString(fsId)})){
            if(!rows.moveToFirst())return null;
            String candidate=rows.getString(0);long modified=rows.getLong(1);
            if(modified<=0||rows.getLong(2)!=bytes||!md5.equals(FgCloudRevision.checksum(rows.getString(3))))return null;
            if(rows.moveToNext()||!FgTeraboxClient.retainedScopeActive(context,scope))return null;
            return new FgCloudRevision.Selection(candidate,fsId,bytes,modified,md5);
        }catch(android.database.SQLException|IllegalArgumentException unavailable){return null;}
    }

    /** A unique positive catalogue locator for a narrowly selected rating
     * revalidation. A missing cached checksum is not a current content proof
     * and this result NEVER authorizes mutation or publication. The caller
     * must obtain fresh provider ID, extent, clock and matching MD5. */
    public static FgCloudRevision.Selection ratingRevalidationCandidate(Context context,String scope,long fsId,long length,String md5){
        if(fsId<=0||length<=0||md5==null||!md5.matches("[0-9a-f]{32}")||
            !FgTeraboxClient.retainedScopeActive(context,scope))return null;
        java.io.File file=context.getDatabasePath("rounder-terabox-search-v1.db");
        if(!file.isFile())return null;
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY);
            Cursor rows=db.rawQuery("SELECT o.path,o.modified,o.size,o.checksum FROM objects o JOIN accounts a ON a.scope=o.scope "+
                "WHERE o.scope=? AND o.generation=CASE WHEN a.active>0 THEN a.active ELSE a.building END AND o.fs_id=? AND o.folder=0 "+
                "AND NOT EXISTS(SELECT 1 FROM suspect_locations z WHERE z.scope=o.scope AND z.generation=o.generation AND z.path=o.path) LIMIT 2",
                new String[]{scope,Long.toString(fsId)})){
            if(!rows.moveToFirst())return null;
            String path=rows.getString(0);long modified=rows.getLong(1);
            String observed=FgCloudRevision.checksum(rows.getString(3));
            if(modified<=0||rows.getLong(2)!=length||observed!=null&&!observed.equals(md5))return null;
            if(rows.moveToNext()||!FgTeraboxClient.retainedScopeActive(context,scope))return null;
            return new FgCloudRevision.Selection(path,fsId,length,modified,observed);
        }catch(android.database.SQLException|IllegalArgumentException unavailable){return null;}
    }

    /** Pending relocation can wait for an ambiguous/suspect candidate to
     * settle without probing the provider. If no alternative observation
     * exists, stop retrying; a later live delta will nominate it again. */
    public static boolean hasObservedRelocationCandidate(Context context,String scope,String oldPath,long fsId,long bytes,String md5){
        if(fsId<=0||bytes<=0||md5==null||!md5.matches("[0-9a-f]{32}")||!FgTeraboxClient.retainedScopeActive(context,scope))return false;
        java.io.File file=context.getDatabasePath("rounder-terabox-search-v1.db");
        if(!file.isFile())return false;
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY);
            Cursor rows=db.rawQuery("SELECT 1 FROM objects o JOIN accounts a ON a.scope=o.scope "+
                "WHERE o.scope=? AND o.generation=CASE WHEN a.active>0 THEN a.active ELSE a.building END "+
                "AND o.fs_id=? AND o.folder=0 AND o.path<>? AND o.size=? AND o.checksum=? LIMIT 1",
                new String[]{scope,Long.toString(fsId),oldPath,Long.toString(bytes),md5})){
            return rows.moveToFirst()&&FgTeraboxClient.retainedScopeActive(context,scope);
        }
    }

    /** Existing authenticated metadata only: bounded Home selection, no scan,
     * provider listing, original read or acquisition is triggered here. */
    public static final class HomeMedia {
        public final String scope,path,name,kind,parent,objectId,checksum;
        public final long size,modified,listingRank;
        public final int page;
        HomeMedia(String scope,Cursor row){
            this(scope,row.getString(0),row.getString(1),row.getString(2),
                row.isNull(3)?-1:row.getLong(3),row.isNull(4)?0:row.getLong(4),Long.toString(row.getLong(5)),row.getString(6),row.getInt(7),
                row.getString(row.getColumnIndexOrThrow("checksum")),row.getColumnIndex("listing_rank")>=0?row.getLong(row.getColumnIndex("listing_rank")):-1L);
        }
        public HomeMedia(String scope,String path,String name,String kind,long size,long modified,String objectId,String parent,int page,String md5){
            this(scope,path,name,kind,size,modified,objectId,parent,page,md5,-1L);
        }
        private HomeMedia(String scope,String path,String name,String kind,long size,long modified,String objectId,String parent,int page,String md5,long listingRank){
            this.listingRank=listingRank;
            this.scope=scope;this.path=path;this.name=name;this.kind=kind;this.size=size;
            this.checksum=FgCloudRevision.checksum(md5);
            this.modified=modified;this.objectId=objectId;this.parent=parent;this.page=page;
        }
        public Uri uri(){return FgTeraboxDocumentsProvider.uriForAccountVersion(scope,path,size,objectId,modified,checksum);}
    }
    public static final class PreviewItem {
        public final HomeMedia media;
        public final long revision;
        PreviewItem(String scope,Cursor c){media=new HomeMedia(scope,c);revision=c.getLong(8);}
    }
    public static final class PreviewFrontier {
        public final int generation;
        public final long revision;
        public final boolean complete;
        PreviewFrontier(int gen,long revision,boolean complete){this.generation=gen;this.revision=revision;this.complete=complete;}
    }
    /** Offline metadata-only adoption of old, locally prepared derivatives.
     * The retained catalogue is the source of the exact identity, never an
     * inference from a hashed cache filename. This cursor is independent of
     * cloud preparation and is restarted only when the catalogue is replaced. */
    public static final class PreviewAdoptionPage {
        public final String epoch;
        public final java.util.List<PreviewItem> items;
        PreviewAdoptionPage(String epoch,java.util.List<PreviewItem> items){
            this.epoch=epoch;this.items=items;
        }
    }
    public static PreviewAdoptionPage cachedPreviewAdoptionPage(Context context,String scope,
            String epoch,long revision,String after,int limit)throws java.io.IOException {
        if(!FgTeraboxClient.retainedScopeActive(context,scope))return null;
        java.io.File file=context.getDatabasePath("rounder-terabox-search-v1.db");
        if(!file.isFile())return null;
        ArrayList<PreviewItem> result=new ArrayList<>();
        String current;
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY)){
            State snapshot=state(db,scope);
            int generation=snapshot.active>0?snapshot.active:snapshot.building;
            if(generation<=0)return null;
            try(Cursor c=db.rawQuery("SELECT id FROM catalogue_identity",null)){
                if(!c.moveToFirst())return null;
                current=c.getString(0)+":"+generation;
            }
            if(!current.equals(epoch)){revision=-1;after="";}
            // The partial corpus delta index covers every physical file.
            // Classify supported preview producers in the bounded caller
            // page: unsupported formats must not create holes in the cursor.
            try(Cursor rows=db.rawQuery("SELECT path,name,kind,size,modified,fs_id,parent,listing_page,intake_revision,checksum "+
                "FROM objects WHERE scope=? AND generation=? AND folder=0 AND (intake_revision,path)>(?,?) "+
                "ORDER BY intake_revision,path LIMIT ?",new String[]{scope,Integer.toString(generation),
                Long.toString(revision),after,Integer.toString(Math.max(1,Math.min(128,limit)))})){
                while(rows.moveToNext())result.add(new PreviewItem(scope,rows));
            }
            State confirmed=state(db,scope);
            if((confirmed.active>0?confirmed.active:confirmed.building)!=generation)return null;
        }
        if(!FgTeraboxClient.retainedScopeActive(context,scope))return null;
        return new PreviewAdoptionPage(current,result);
    }

    public void admitModelPreview(String model,String token,List<FgCloudRevision.Selection> pins)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        FgModelPreviewDependencies.admit(getWritableDatabase(),scope,model,token,pins);
        cloud.requireScope(scope);
    }
    public List<FgModelPreviewDependencies.Dirty> dirtyModelPreviews()throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        return FgModelPreviewDependencies.dirty(getReadableDatabase(),scope,16);
    }
    public boolean acknowledgeModelPreview(FgModelPreviewDependencies.Dirty observed)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        return FgModelPreviewDependencies.acknowledge(getWritableDatabase(),scope,observed);
    }
    /** Purely metadata-bound reuse of a previously rendered linked model.
     * The complete dependency roster is revalidated under the index write
     * transaction; the actual durable preview must exist. */
    public boolean rebindModelPreview(String model,String id,long size,long modified,String checksum,String token)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        boolean admitted=FgModelPreviewDependencies.rebind(context,getWritableDatabase(),scope,model,id,size,
            FgCloudRevision.canonicalMillis(modified),checksum,token);
        cloud.requireScope(scope);return admitted;
    }
    /** Cache preparation only consumes the durable catalogue. No ensure(),
     * listing request, reindex or original is triggered by these methods. */
    public PreviewFrontier previewFrontier()throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        State s=state(getReadableDatabase(),scope);
        int gen=s.active>0?s.active:s.building;
        return new PreviewFrontier(gen,s.intakeRevision,s.completedAt>0&&s.building==0&&s.error.isEmpty());
    }
    // Core consumes the building generation first, unlike retained previews.
    private static PreviewFrontier artworkIntakeFrontier(State s){
        return new PreviewFrontier(s.building>0?s.building:s.active,s.intakeRevision,
                s.completedAt>0&&s.active>0&&s.building==0&&s.error.isEmpty());
    }
    /** The same metadata-only frontier that the Core importer consumes. */
    public PreviewFrontier artworkIntakeFrontier()throws java.io.IOException{
        String scope=connectedScope();
        cloud.requireScope(scope);
        PreviewFrontier result=artworkIntakeFrontier(state(getReadableDatabase(),scope));
        cloud.requireScope(scope);
        return result;
    }

    private static final String PREVIEW_ROWS="SELECT path,name,kind,size,modified,fs_id,parent,listing_page,intake_revision,checksum FROM objects WHERE scope=? AND generation=? AND folder=0 AND size>0 AND (kind IN ('image','video','audio','book','comic','pdf','archive','document','art-project') OR LOWER(name) LIKE '%.odp' OR LOWER(name) LIKE '%.odg' OR LOWER(name) LIKE '%.obj' OR LOWER(name) LIKE '%.stl' OR LOWER(name) LIKE '%.glb' OR LOWER(name) LIKE '%.gltf' OR LOWER(name) LIKE '%.pmx' OR LOWER(name) LIKE '%.pmd' OR LOWER(name) LIKE '%.txt' OR LOWER(name) LIKE '%.md' OR LOWER(name) LIKE '%.docx' OR LOWER(name) LIKE '%.doc' OR LOWER(name) LIKE '%.rtf' OR LOWER(name) LIKE '%.html' OR LOWER(name) LIKE '%.htm' OR LOWER(name) LIKE '%.pptx' OR LOWER(name) LIKE '%.odt' OR LOWER(name) LIKE '%.ods' OR LOWER(name) LIKE '%.odp' OR LOWER(name) LIKE '%.sdocx' OR LOWER(name) LIKE '%.csv' OR LOWER(name) LIKE '%.xls' OR LOWER(name) LIKE '%.xlsx')";
    public java.util.List<PreviewItem> previewDeltaPage(String folder,int gen,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(previewFrontier().generation!=gen)throw new java.io.IOException("Catalogue generation changed");
        String prefix=folder.equals("/")?"/":folder+"/";
        String upper=folder.equals("/")?"0":folder+"0";
        java.util.ArrayList<PreviewItem> result=new java.util.ArrayList<>();
        try(Cursor rows=getReadableDatabase().rawQuery(PREVIEW_ROWS+
            " AND (intake_revision>? OR (intake_revision=? AND path>?)) AND path>=? AND path<? ORDER BY intake_revision,path COLLATE BINARY LIMIT ?",
            new String[]{scope,Integer.toString(gen),Long.toString(afterRevision),Long.toString(afterRevision),afterPath,prefix,upper,Integer.toString(Math.max(1,Math.min(128,limit)))})){
            while(rows.moveToNext())result.add(new PreviewItem(scope,rows));
        }
        cloud.requireScope(scope);return result;
    }
    /** Target only the already processed portion of a previous preview
     * frontier. A new producer-proof migration must neither reset that
     * frontier nor visit later live deltas ahead of the ordinary worker. */
    public java.util.List<PreviewItem> previewProofGapPage(String folder,int gen,long afterRevision,String afterPath,
            long throughRevision,String throughPath,int limit)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(previewFrontier().generation!=gen)throw new java.io.IOException("Catalogue generation changed");
        String prefix=folder.equals("/")?"/":folder+"/",upper=folder.equals("/")?"0":folder+"0";
        java.util.ArrayList<PreviewItem> result=new java.util.ArrayList<>();
        try(Cursor rows=getReadableDatabase().rawQuery(PREVIEW_ROWS+
            " AND length(checksum)=32 AND checksum NOT GLOB '*[^0-9a-f]*' "+
            "AND (intake_revision>? OR (intake_revision=? AND path>?)) "+
            "AND (intake_revision<? OR (intake_revision=? AND path<=?)) "+
            "AND path>=? AND path<? ORDER BY intake_revision,path COLLATE BINARY LIMIT ?",
            new String[]{scope,Integer.toString(gen),Long.toString(afterRevision),Long.toString(afterRevision),afterPath,
                Long.toString(throughRevision),Long.toString(throughRevision),throughPath,prefix,upper,Integer.toString(Math.max(1,Math.min(128,limit)))})){
            while(rows.moveToNext())result.add(new PreviewItem(scope,rows));
        }
        cloud.requireScope(scope);
        if(previewFrontier().generation!=gen)throw new java.io.IOException("Catalogue generation changed");
        return result;
    }
    /** Recover every already traversed preview observation, not only
     * formerly weak checksum aliases. The worker checks durable pixels
     * first and queues only missing previews, preserving its live frontier. */
    public java.util.List<PreviewItem> previewCoverageGapPage(String folder,int gen,long afterRevision,String afterPath,
            long throughRevision,String throughPath,int limit)throws java.io.IOException{
        return previewCoverageGapPage(folder,gen,afterRevision,afterPath,throughRevision,throughPath,limit,false);
    }
    /** The new BIFF preview producer recovers only old worksheet metadata
     * already behind the live preparation frontier. */
    public java.util.List<PreviewItem> previewLegacyGridGapPage(String folder,int gen,long afterRevision,String afterPath,
            long throughRevision,String throughPath,int limit)throws java.io.IOException{
        return previewCoverageGapPage(folder,gen,afterRevision,afterPath,throughRevision,throughPath,limit,true);
    }
    private java.util.List<PreviewItem> previewCoverageGapPage(String folder,int gen,long afterRevision,String afterPath,
            long throughRevision,String throughPath,int limit,boolean legacyGridOnly)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(previewFrontier().generation!=gen)throw new java.io.IOException("Catalogue generation changed");
        String prefix=folder.equals("/")?"/":folder+"/",upper=folder.equals("/")?"0":folder+"0";
        java.util.ArrayList<PreviewItem> result=new java.util.ArrayList<>();
        try(Cursor rows=getReadableDatabase().rawQuery(PREVIEW_ROWS+(legacyGridOnly?" AND LOWER(name) LIKE '%.xls'":"")+
            " AND (intake_revision>? OR (intake_revision=? AND path>?))"+
            " AND (intake_revision<? OR (intake_revision=? AND path<=?))"+
            " AND path>=? AND path<? ORDER BY intake_revision,path COLLATE BINARY LIMIT ?",
            new String[]{scope,Integer.toString(gen),Long.toString(afterRevision),Long.toString(afterRevision),afterPath,
                Long.toString(throughRevision),Long.toString(throughRevision),throughPath,prefix,upper,
                Integer.toString(Math.max(1,Math.min(128,limit)))})){
            while(rows.moveToNext())result.add(new PreviewItem(scope,rows));
        }
        cloud.requireScope(scope);
        if(previewFrontier().generation!=gen)throw new java.io.IOException("Catalogue generation changed");
        return result;
    }
    /** The scanner's confirmed removal delta is not inferred from a missing
     * preview or a temporary listing miss. No checksum requirement: weaker
     * historical preview identities may also retire on an actual departure. */
    public java.util.List<PreviewItem> previewRemovalPage(String folder,int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(previewFrontier().generation!=generation)throw new java.io.IOException("Catalogue generation changed");
        String prefix=folder.equals("/")?"/":folder+"/",upper=folder.equals("/")?"0":folder+"0";
        java.util.ArrayList<PreviewItem> result=new java.util.ArrayList<>();
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT path,name,kind,size,modified,fs_id,parent,1 AS listing_page,removal_revision AS intake_revision,checksum "+
            "FROM removed_objects WHERE scope=? AND generation=? AND kind<>'folder' AND size>0 "+
            "AND (removal_revision>? OR (removal_revision=? AND path>?)) AND path>=? AND path<? "+
            "ORDER BY removal_revision,path COLLATE BINARY LIMIT ?",
            new String[]{scope,Integer.toString(generation),Long.toString(afterRevision),Long.toString(afterRevision),afterPath,
                prefix,upper,Integer.toString(Math.max(1,Math.min(128,limit)))})){
            while(row.moveToNext())result.add(new PreviewItem(scope,row));
        }
        cloud.requireScope(scope);
        if(previewFrontier().generation!=generation)throw new java.io.IOException("Catalogue generation changed");
        return result;
    }

    /** All-modality metadata deltas for registered custody relocation. The
     * consumer holds a separate cursor, never opens an original and joins
     * only previously certified account/object identities. Suspect rows
     * remain observations, not live read authority. */
    public java.util.List<PreviewItem> relocationDeltaPage(int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(previewFrontier().generation!=generation)throw new java.io.IOException("Catalogue generation changed");
        java.util.ArrayList<PreviewItem> result=new java.util.ArrayList<>();
        String seq=Long.toString(afterRevision);
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT path,name,kind,size,modified,fs_id,parent,listing_page,intake_revision,checksum FROM objects "+
            "WHERE scope=? AND generation=? AND folder=0 AND fs_id>0 AND size>0 "+
            "AND length(checksum)=32 AND checksum NOT GLOB '*[^0-9a-f]*' "+
            "AND (intake_revision>? OR (intake_revision=? AND path>?)) ORDER BY intake_revision,path COLLATE BINARY LIMIT ?",
            new String[]{scope,Integer.toString(generation),seq,seq,afterPath,Integer.toString(Math.max(1,Math.min(256,limit)))})){
            while(row.moveToNext())result.add(new PreviewItem(scope,row));
        }
        cloud.requireScope(scope);
        if(previewFrontier().generation!=generation)throw new java.io.IOException("Catalogue generation changed");
        return result;
    }

    /** Incremental current video metadata, not media acquisition. Native
     * sampled observation is independently gated by the selected E08 export. */
    public java.util.List<PreviewItem> videoObservationMetadataPage(int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        return timedObservationMetadataPage("video",generation,afterRevision,afterPath,limit);
    }
    /** Universal appreciation assessment consumes every retained original
     * revision, independent of previews, folder visibility and media type.
     * Missing or partial proof is a pending assessment, not an omitted row. */
    public java.util.List<PreviewItem> galleryAssessmentMetadataPage(int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        State before=state(getReadableDatabase(),scope);
        if((before.active>0?before.active:before.building)!=generation)throw new java.io.IOException("Gallery assessment generation changed");
        if(limit<1||limit>256)throw new IllegalArgumentException("Assessment page size");
        java.util.ArrayList<PreviewItem> result=new java.util.ArrayList<>();String seq=Long.toString(afterRevision);
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT o.path,o.name,o.kind,o.size,o.modified,o.fs_id,o.parent,o.listing_page,o.intake_revision,o.checksum FROM objects o "+
            "WHERE o.scope=? AND o.generation=? AND o.folder=0 AND (o.intake_revision>? OR (o.intake_revision=? AND o.path>?)) "+
            "ORDER BY o.intake_revision,o.path COLLATE BINARY LIMIT ?",
            new String[]{scope,Integer.toString(generation),seq,seq,afterPath,Integer.toString(limit)})){
            while(row.moveToNext())result.add(new PreviewItem(scope,row));
        }
        cloud.requireScope(scope);
        State latest=state(getReadableDatabase(),scope);
        if((latest.active>0?latest.active:latest.building)!=generation)throw new java.io.IOException("Gallery assessment generation changed");
        return result;
    }
    /** Book intake shares the authoritative retained catalogue, but not
     * media-rating evidence. A bounded metadata cursor never reads file
     * bytes and never requires a browse or another full remote index. */
    public java.util.List<PreviewItem> galleryBookMetadataPage(int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        State before=state(getReadableDatabase(),scope);
        if((before.active>0?before.active:before.building)!=generation)throw new java.io.IOException("Gallery book generation changed");
        if(limit<1||limit>256)throw new IllegalArgumentException("Book metadata page size");
        java.util.ArrayList<PreviewItem> result=new java.util.ArrayList<>();String seq=Long.toString(afterRevision);
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT o.path,o.name,o.kind,o.size,o.modified,o.fs_id,o.parent,o.listing_page,o.intake_revision,o.checksum FROM objects o "+
            "WHERE o.scope=? AND o.generation=? AND o.folder=0 AND (o.intake_revision>? OR (o.intake_revision=? AND o.path>?)) "+
            "AND (lower(o.name) LIKE '%.epub' OR lower(o.name) LIKE '%.cbz' OR lower(o.name) LIKE '%.cbr' OR lower(o.name) LIKE '%.zip' "+
            "OR lower(o.name) LIKE '%.pdf' OR lower(o.name) LIKE '%.txt' OR lower(o.name) LIKE '%.docx' OR lower(o.name) LIKE '%.fb2' "+
            "OR lower(o.name) LIKE '%.mobi' OR lower(o.name) LIKE '%.html' OR lower(o.name) LIKE '%.htm' OR lower(o.name) LIKE '%.xhtml' OR lower(o.name) LIKE '%.odt') "+
            "ORDER BY o.intake_revision,o.path COLLATE BINARY LIMIT ?",
            new String[]{scope,Integer.toString(generation),seq,seq,afterPath,Integer.toString(limit)})){
            while(row.moveToNext())result.add(new PreviewItem(scope,row));
        }
        cloud.requireScope(scope);
        State latest=state(getReadableDatabase(),scope);
        if((latest.active>0?latest.active:latest.building)!=generation)throw new java.io.IOException("Gallery book generation changed");
        return result;
    }
    /** Distinguish an exact retained candidate, a positively changed or
     * departed original, and an unavailable/incomplete inventory. */
    public boolean galleryAssessmentCurrent(int generation,String path,long id,long size,long modified,String checksum)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        State start=state(getReadableDatabase(),scope);
        if((start.active>0?start.active:start.building)!=generation)throw new java.io.IOException("Gallery assessment generation changed");
        boolean result;
        try(Cursor row=getReadableDatabase().rawQuery("SELECT fs_id,size,modified,checksum FROM objects WHERE scope=? AND generation=? AND path=? AND folder=0",
            new String[]{scope,Integer.toString(generation),path})){
            result=row.moveToFirst()&&row.getLong(0)==id&&row.getLong(1)==size&&FgCloudRevision.canonicalMillis(row.getLong(2))==FgCloudRevision.canonicalMillis(modified)
                &&(checksum==null||checksum.equals(FgCloudRevision.checksum(row.getString(3))));
        }
        cloud.requireScope(scope);State latest=state(getReadableDatabase(),scope);
        if((latest.active>0?latest.active:latest.building)!=generation)throw new java.io.IOException("Gallery assessment generation changed");
        return result;
    }

    /** Same exact incremental metadata authority for ordinary acoustic studies. */
    public java.util.List<PreviewItem> audioObservationMetadataPage(int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        return timedObservationMetadataPage("audio",generation,afterRevision,afterPath,limit);
    }
    private java.util.List<PreviewItem> timedObservationMetadataPage(String kind,int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Video observation catalogue changed");
        java.util.ArrayList<PreviewItem> result=new java.util.ArrayList<>();
        String seq=Long.toString(afterRevision);
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT o.path,o.name,o.kind,o.size,o.modified,o.fs_id,o.parent,o.listing_page,o.intake_revision,o.checksum FROM objects o "+
            "WHERE o.scope=? AND o.generation=? AND o.kind=? AND o.folder=0 AND o.fs_id>0 AND o.size>0 AND o.modified>0 "+
            "AND length(o.checksum)=32 AND o.checksum NOT GLOB '*[^0-9a-f]*' "+
            "AND (o.intake_revision>? OR (o.intake_revision=? AND o.path>?)) "+
            "AND NOT EXISTS(SELECT 1 FROM suspect_locations x WHERE x.scope=o.scope AND x.generation=o.generation AND x.path=o.path) "+
            "ORDER BY o.intake_revision,o.path COLLATE BINARY LIMIT ?",
            new String[]{scope,Integer.toString(generation),kind,seq,seq,afterPath,Integer.toString(Math.max(1,Math.min(256,limit)))})){
            while(row.moveToNext())result.add(new PreviewItem(scope,row));
        }
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Video observation catalogue changed");
        return result;
    }
    public static final class DuplicateMetadata {
        public final PreviewItem source;
        public final String peerPath;
        public final long peerId,peerModified;
        DuplicateMetadata(String scope,Cursor c){
            source=new PreviewItem(scope,c);
            peerPath=c.isNull(10)?null:c.getString(10);
            peerId=c.isNull(11)?0:c.getLong(11);
            peerModified=c.isNull(12)?0:c.getLong(12);
        }
    }
    /** Page before joining candidates, so a large ordinary Library does not
     * trigger a whole-population scan at every wake. The existing scoped
     * checksum/size index supports the local exact candidate lookup; neither
     * an original nor a preview is downloaded here. */
    public java.util.List<DuplicateMetadata> duplicateMetadataPage(int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Duplicate catalogue changed");
        java.util.ArrayList<DuplicateMetadata> result=new java.util.ArrayList<>();
        String seq=Long.toString(afterRevision);
        try(Cursor row=getReadableDatabase().rawQuery(
            "WITH source_page AS (SELECT o.* FROM objects o WHERE o.scope=? AND o.generation=? AND o.folder=0 AND o.fs_id>0 AND o.size>0 "+
            "AND length(o.checksum)=32 AND o.checksum NOT GLOB '*[^0-9a-f]*' "+
            "AND (o.intake_revision>? OR (o.intake_revision=? AND o.path>?)) "+
            "AND NOT EXISTS(SELECT 1 FROM suspect_locations x WHERE x.scope=o.scope AND x.generation=o.generation AND x.path=o.path) "+
            "ORDER BY o.intake_revision,o.path COLLATE BINARY LIMIT ?) "+
            "SELECT s.path,s.name,s.kind,s.size,s.modified,s.fs_id,s.parent,s.listing_page,s.intake_revision,s.checksum,p.path,p.fs_id,p.modified "+
            "FROM source_page s LEFT JOIN objects p ON p.scope=s.scope AND p.generation=s.generation AND p.path=("+
            "SELECT peer.path FROM objects peer WHERE peer.scope=s.scope AND peer.generation=s.generation AND peer.checksum=s.checksum AND peer.size=s.size "+
            "AND peer.folder=0 AND peer.fs_id>0 AND peer.fs_id<>s.fs_id AND peer.path<>s.path AND (peer.kind<>'image' OR s.kind<>'image') "+
            "AND NOT EXISTS(SELECT 1 FROM suspect_locations x WHERE x.scope=peer.scope AND x.generation=peer.generation AND x.path=peer.path) "+
            "ORDER BY peer.fs_id,peer.path COLLATE BINARY LIMIT 1) "+
            "ORDER BY s.intake_revision,s.path COLLATE BINARY",
            new String[]{scope,Integer.toString(generation),seq,seq,afterPath,Integer.toString(Math.max(1,Math.min(1024,limit)))})){
            while(row.moveToNext())result.add(new DuplicateMetadata(scope,row));
        }
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Duplicate catalogue changed");
        return result;
    }
    /**
     * One page of an actual checksum candidate cohort at a captured local
     * catalogue revision. Every eligible physical member can compete; MD5
     * and size are discovery evidence only. The scope never reads originals
     * and no missing row authorizes deletion or any owner judgment.
     */
    public java.util.List<PreviewItem> duplicateCohortPage(int generation,long throughRevision,long size,String checksum,
            long afterId,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Duplicate catalogue changed");
        if(size<=0||checksum==null||!checksum.matches("[0-9a-f]{32}")||afterId<0||throughRevision<0)
            throw new IllegalArgumentException("Invalid duplicate cohort cursor");
        java.util.ArrayList<PreviewItem> result=new java.util.ArrayList<>();
        String id=Long.toString(afterId);
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT o.path,o.name,o.kind,o.size,o.modified,o.fs_id,o.parent,o.listing_page,o.intake_revision,o.checksum "+
            "FROM objects o INDEXED BY objects_exact WHERE o.scope=? AND o.generation=? AND o.checksum=? AND o.size=? "+
            "AND o.folder=0 AND o.fs_id>0 AND o.modified>0 AND o.intake_revision<=? AND o.fs_id>=? "+
            "AND (o.fs_id>? OR (o.fs_id=? AND o.path>?)) "+
            "AND NOT EXISTS(SELECT 1 FROM suspect_locations x WHERE x.scope=o.scope AND x.generation=o.generation AND x.path=o.path) "+
            "ORDER BY o.fs_id,o.path COLLATE BINARY LIMIT ?",
            new String[]{scope,Integer.toString(generation),checksum,Long.toString(size),Long.toString(throughRevision),
                id,id,id,afterPath,Integer.toString(Math.max(1,Math.min(256,limit)))})){
            while(row.moveToNext())result.add(new PreviewItem(scope,row));
        }
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Duplicate catalogue changed");
        return result;
    }

    /** Confirmed catalogue removal evidence reopens a previously known
     * checksum cohort, not the owner's taste nor the removed original. */
    public java.util.List<PreviewItem> duplicateCohortRemovalPage(int generation,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Duplicate catalogue changed");
        java.util.ArrayList<PreviewItem> result=new java.util.ArrayList<>();
        String rev=Long.toString(afterRevision);
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT path,name,kind,size,modified,fs_id,parent,1 AS listing_page,removal_revision AS intake_revision,checksum "+
            "FROM removed_objects WHERE scope=? AND generation=? AND kind<>'folder' AND size>0 "+
            "AND length(checksum)=32 AND checksum NOT GLOB '*[^0-9a-f]*' "+
            "AND (removal_revision>? OR (removal_revision=? AND path>?)) "+
            "ORDER BY removal_revision,path COLLATE BINARY LIMIT ?",
            new String[]{scope,Integer.toString(generation),rev,rev,afterPath,Integer.toString(Math.max(1,Math.min(1024,limit)))})){
            while(row.moveToNext())result.add(new PreviewItem(scope,row));
        }
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Duplicate catalogue changed");
        return result;
    }

    /**
     * An obsolete exact duplicate-review peer requires positive local
     * catalogue supersession: a confirmed departure of that very location
     * or a newly observed different revision at its path/physical object.
     * Exact archived departures remain evidence across catalogue generations,
     * but an exact current reappearance of that revision always vetoes.
     * A suspect lookup, omitted page or mere missing row is not evidence.
     * This is only a stale suggestion gate, never a remote delete authority.
     */
    public boolean duplicateMemberSuperseded(int generation,String path,long id,long size,long modified,String checksum)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        PreviewFrontier before=artworkIntakeFrontier(state(getReadableDatabase(),scope));
        if(before.generation!=generation||!before.complete||id<=0||size<=0||modified<=0||
                checksum==null||!checksum.matches("[0-9a-f]{32}"))return false;
        String gen=Integer.toString(generation),object=Long.toString(id),extent=Long.toString(size),clock=Long.toString(modified);
        boolean changed;
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT (NOT EXISTS(SELECT 1 FROM objects o WHERE o.scope=? AND o.generation=? AND o.path=? "+
            "AND o.fs_id=? AND o.size=? AND o.modified=? AND o.checksum=? AND o.folder=0)) AND "+
            "(EXISTS(SELECT 1 FROM removed_objects r WHERE r.scope=? AND r.path=? "+
            "AND r.fs_id=? AND r.size=? AND r.modified=? AND r.checksum=?) OR "+
            "EXISTS(SELECT 1 FROM objects n WHERE n.scope=? AND n.generation=? AND (n.path=? OR n.fs_id=?) "+
            "AND n.folder=0 AND n.fs_id>0 AND n.size>0 AND n.modified>0 AND length(n.checksum)=32 "+
            "AND n.checksum NOT GLOB '*[^0-9a-f]*' AND "+
            "(n.path<>? OR n.fs_id<>? OR n.size<>? OR n.modified<>? OR n.checksum<>?) AND NOT EXISTS "+
            "(SELECT 1 FROM suspect_locations x WHERE x.scope=n.scope AND x.generation=n.generation AND x.path=n.path)))",
            new String[]{scope,gen,path,object,extent,clock,checksum,scope,path,object,extent,clock,checksum,
                scope,gen,path,object,path,object,extent,clock,checksum})){
            changed=row.moveToFirst()&&row.getInt(0)!=0;
        }
        cloud.requireScope(scope);
        PreviewFrontier after=artworkIntakeFrontier(state(getReadableDatabase(),scope));
        // Hold on a concurrent catalogue mutation; a later ordinary tick
        // opens a fresh exact supersession observation.
        return changed&&after.generation==generation&&after.complete&&before.revision==after.revision;
    }

    /** Candidate eligibility only: no absence judgement about an original. */
    public boolean duplicateMemberCurrent(int generation,String path,long id,long size,long modified,String checksum)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Duplicate catalogue changed");
        boolean current;
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT 1 FROM objects o WHERE scope=? AND generation=? AND path=? AND fs_id=? AND size=? AND modified=? AND checksum=? AND folder=0 "+
            "AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path)",
            new String[]{scope,Integer.toString(generation),path,Long.toString(id),Long.toString(size),Long.toString(modified),checksum})){
            current=row.moveToFirst();
        }
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Duplicate catalogue changed");
        return current;
    }
    /** Revalidate a known compact study cohort in bounded SQL pages. No
     * original read and no inferred absence/identity; exact current source
     * metadata and suspect-location gate are required for every supplied row.
     * Each row is [path, objectId, bytes, modified, md5]. */
    public boolean exactVideoStudyCohortCurrent(int generation,java.util.List<String[]> members)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Video study catalogue changed");
        // SQLite's variable budget is per page; the caller's cohort itself
        // has no imposed file-count ceiling.
        final int page=128;
        for(int start=0;start<members.size();start+=page){
            int end=Math.min(members.size(),start+page);
            StringBuilder sql=new StringBuilder("WITH wanted(path,id,bytes,modified,checksum) AS (VALUES ");
            java.util.ArrayList<String> args=new java.util.ArrayList<>();
            for(int i=start;i<end;i++){
                String[] row=members.get(i);
                if(row.length!=5||row[0].isEmpty()||!row[4].matches("[0-9a-f]{32}"))return false;
                if(i>start)sql.append(',');
                sql.append("(?,CAST(? AS INTEGER),CAST(? AS INTEGER),CAST(? AS INTEGER),?)");
                java.util.Collections.addAll(args,row);
            }
            sql.append(") SELECT COUNT(*) FROM wanted w JOIN objects o ON o.path=w.path AND o.fs_id=w.id AND o.size=w.bytes AND o.modified=w.modified AND o.checksum=w.checksum WHERE o.scope=? AND o.generation=? AND o.folder=0 AND o.kind='video' AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path)");
            args.add(scope);args.add(Integer.toString(generation));
            try(Cursor c=getReadableDatabase().rawQuery(sql.toString(),args.toArray(new String[0]))){
                if(!c.moveToFirst()||c.getLong(0)!=end-start)return false;
            }
        }
        cloud.requireScope(scope);
        if(!readableArtworkGeneration(scope,generation,true))throw new java.io.IOException("Video study catalogue changed");
        return true;
    }

    /** Exact provider checksum + byte length candidates. This is not a
     * claim of SHA-256 equality or permission to delete either original. */
    public java.util.List<HomeMedia> exactImageCandidates(String path,String checksum,long size)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(checksum==null||!checksum.matches("[0-9a-f]{32}")||size<=0)return java.util.Collections.emptyList();
        State state=state(getReadableDatabase(),scope);
        int gen=state.active>0?state.active:state.building;
        if(gen<=0)return java.util.Collections.emptyList();
        java.util.ArrayList<HomeMedia> results=new java.util.ArrayList<>();
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT path,name,kind,size,modified,fs_id,parent,listing_page,checksum FROM objects o "+
            "WHERE scope=? AND generation=? AND checksum=? AND size=? AND folder=0 AND kind='image' AND fs_id>0 AND path<>? "+
            "AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path) "+
            "ORDER BY path",new String[]{scope,Integer.toString(gen),checksum,Long.toString(size),path})){
            while(row.moveToNext())results.add(new HomeMedia(scope,row));
        }
        cloud.requireScope(scope);return results;
    }
    /** Every acquisition category can consult the same retained directory
     * index. A name match is discovery evidence, not proof of equal bytes.
     * This never lists the cloud or rebuilds the catalogue. */
    public java.util.List<HomeMedia> retainedExactNames(java.util.List<String> names)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(names==null||names.isEmpty())return java.util.Collections.emptyList();
        State snapshot=state(getReadableDatabase(),scope);
        int gen=snapshot.active>0?snapshot.active:snapshot.building;
        if(gen<=0)return java.util.Collections.emptyList();
        java.util.ArrayList<HomeMedia> result=new java.util.ArrayList<>();
        java.util.ArrayList<String> keys=new java.util.ArrayList<>(new java.util.LinkedHashSet<>(names));
        for(int start=0;start<keys.size();start+=100){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Library lookup stopped");
            java.util.List<String> batch=keys.subList(start,Math.min(start+100,keys.size()));
            String[] args=new String[batch.size()+2];args[0]=scope;args[1]=Integer.toString(gen);
            String marks=String.join(",",java.util.Collections.nCopies(batch.size(),"?"));
            for(int i=0;i<batch.size();i++)args[i+2]=batch.get(i).toLowerCase(Locale.ROOT);
            try(Cursor row=getReadableDatabase().rawQuery(
                "SELECT path,name,kind,size,modified,fs_id,parent,listing_page,checksum FROM objects o "+
                "WHERE scope=? AND generation=? AND needle IN ("+marks+") AND folder=0 AND size>0 AND fs_id>0 "+
                "AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path)",args)){
                while(row.moveToNext())result.add(new HomeMedia(scope,row));
            }
        }
        cloud.requireScope(scope);return result;
    }

    /** Recent actual owned book names for private recommendation evidence.
     * Each media kind has an existing recency index; no folder enumeration. */
    public java.util.List<String> retainedRecentBookNames(int count)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(count<=0)return java.util.Collections.emptyList();
        State state=state(getReadableDatabase(),scope);
        int gen=state.active>0?state.active:state.building;
        if(gen<=0)return java.util.Collections.emptyList();
        java.util.ArrayList<String> names=new java.util.ArrayList<>();
        for(String kind:new String[]{"book","comic","archive"}){
            try(Cursor row=getReadableDatabase().rawQuery(
                "SELECT name FROM objects WHERE scope=? AND generation=? AND kind=? AND folder=0 AND size>0 "+
                "ORDER BY modified DESC,path LIMIT ?",new String[]{scope,Integer.toString(gen),kind,Integer.toString(count)})){
                while(row.moveToNext())names.add(row.getString(0));
            }
        }
        cloud.requireScope(scope);return names;
    }
    /** Positive book ownership evidence from the existing retained catalogue.
     * Prefix is the actual series caption, never a private external query.
     * Absence does not mean the provider listing is exhaustive. */
    public java.util.List<String> retainedBookNames(String prefix)throws java.io.IOException{
        return retainedSeriesNames(prefix,true);
    }
    /** The same indexed prefix range for independently named releases
     * across video, audio, archives, games and model files. */
    public java.util.List<String> retainedSeriesNames(String prefix,boolean booksOnly)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(prefix==null||prefix.length()<2)return java.util.Collections.emptyList();
        State state=state(getReadableDatabase(),scope);
        int gen=state.active>0?state.active:state.building;
        if(gen<=0)return java.util.Collections.emptyList();
        String key=prefix.toLowerCase(Locale.ROOT);
        java.util.ArrayList<String> names=new java.util.ArrayList<>();
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT name FROM objects o WHERE scope=? AND generation=? AND needle>=? AND needle<? "+
            "AND folder=0 AND size>0 AND fs_id>0 "+
            (booksOnly?"AND kind IN ('book','comic','archive','pdf','document') ":"")+
            "AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path) "+
            "ORDER BY needle,path",new String[]{scope,Integer.toString(gen),key,key+"\uffff"})){
            while(row.moveToNext())names.add(row.getString(0));
        }
        cloud.requireScope(scope);return names;
    }
    /** Same local video delta stream for additions, changes and recorded
     * removals. A listing gap is not a removal; only removed_objects may
     * retire a previously indexed episode path. */
    public static final class EpisodeDelta {
        public final String path,name,parent,checksum;
        public final long objectId,size,revision;
        public final boolean removed;
        EpisodeDelta(Cursor row){
            path=row.getString(0);name=row.getString(1);parent=row.getString(2);
            size=row.getLong(3);objectId=row.getLong(4);checksum=row.getString(5);
            revision=row.getLong(6);removed=row.getInt(7)!=0;
        }
    }
    private static final String EPISODE_REMOVALS=
        "SELECT r.path,r.name,r.parent,r.size,r.fs_id,r.checksum,r.removal_revision AS intake_revision,1 AS removed "+
        "FROM removed_objects r WHERE r.scope=? AND r.generation=? AND r.kind='video' AND r.size>0 "+
        "AND (r.removal_revision>? OR (r.removal_revision=? AND r.path>?)) "+
        // A live video at the same path and revision supersedes a tombstone;
        // it must not share a keyset position with its obsolete removal.
        "AND NOT EXISTS(SELECT 1 FROM objects o WHERE o.scope=r.scope AND o.generation=r.generation "+
        "AND o.path=r.path AND o.kind='video' AND o.folder=0 AND o.size>0 AND o.intake_revision>=r.removal_revision)";
    private static final String EPISODE_LIVE=
        "SELECT path,name,parent,size,fs_id,checksum,intake_revision,0 AS removed FROM objects "+
        "WHERE scope=? AND generation=? AND kind='video' AND folder=0 AND size>0 "+
        "AND (intake_revision>? OR (intake_revision=? AND path>?))";
    private java.util.List<EpisodeDelta> episodeChanges(int gen,long afterRevision,String afterPath,int limit,
            boolean removalsOnly)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(previewFrontier().generation!=gen)throw new java.io.IOException("Catalogue generation changed");
        String generation=Integer.toString(gen),revision=Long.toString(afterRevision);
        String size=Integer.toString(Math.max(1,Math.min(256,limit)));
        String order=" ORDER BY intake_revision,path COLLATE BINARY LIMIT ?";
        String query=removalsOnly?EPISODE_REMOVALS+order:EPISODE_LIVE+" UNION ALL "+EPISODE_REMOVALS+order;
        String[] params=removalsOnly?
            new String[]{scope,generation,revision,revision,afterPath,size}:
            new String[]{scope,generation,revision,revision,afterPath,scope,generation,revision,revision,afterPath,size};
        java.util.ArrayList<EpisodeDelta> result=new java.util.ArrayList<>();
        try(Cursor rows=getReadableDatabase().rawQuery(query,params)){
            while(rows.moveToNext())result.add(new EpisodeDelta(rows));
        }
        cloud.requireScope(scope);
        if(previewFrontier().generation!=gen)throw new java.io.IOException("Catalogue generation changed");
        return result;
    }
    public java.util.List<EpisodeDelta> episodeDeltaPage(int gen,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        return episodeChanges(gen,afterRevision,afterPath,limit,false);
    }
    /** One-time local catch-up for proposal databases that previously did
     * not consume recorded removals. No provider list or metadata reindex. */
    public java.util.List<EpisodeDelta> episodeRemovalPage(int gen,long afterRevision,String afterPath,int limit)throws java.io.IOException{
        return episodeChanges(gen,afterRevision,afterPath,limit,true);
    }
    public PreviewItem previewExact(int gen,String path)throws java.io.IOException{
        String scope=connectedScope();cloud.requireScope(scope);
        if(previewFrontier().generation!=gen)throw new java.io.IOException("Catalogue generation changed");
        PreviewItem result=null;
        try(Cursor rows=getReadableDatabase().rawQuery(PREVIEW_ROWS+" AND path=?",new String[]{scope,Integer.toString(gen),path})){
            if(rows.moveToFirst())result=new PreviewItem(scope,rows);
        }
        cloud.requireScope(scope);return result;
    }
    /** A directory listing can omit a checksum even when the exact single
     * file metadata has one. Qualify that same observed identity and enrich
     * only the exact retained row. Never rescan its parent, pick a similar
     * file, infer a hash from pixels, or advance the caller's page cursor
     * past intermediate catalogue changes. */
    public PreviewItem enrichPreviewChecksum(int generation,PreviewItem selected)throws Exception{
        String scope=connectedScope();cloud.requireScope(scope);
        HomeMedia m=selected.media;
        if(!scope.equals(m.scope)||m.modified<=0||m.size<=0)throw new java.io.IOException("Preview selection changed");
        PreviewItem before=previewExact(generation,m.path);
        if(before==null||before.revision!=selected.revision||!before.media.objectId.equals(m.objectId)||
            before.media.size!=m.size||before.media.modified!=m.modified)throw new java.io.IOException("Preview selection changed");
        if(before.media.checksum!=null)return before;
        FgCloudRevision.Selection exact=new FgCloudRevision.Selection(m.path,Long.parseLong(m.objectId),m.size,m.modified);
        JSONObject row=cloud.selectedFileMetadata(m.path);exact.requireDetails(row);cloud.requireScope(scope);
        Object raw=row.opt("md5");
        String checksum=FgCloudRevision.checksum(raw instanceof String?(String)raw:null);
        if(checksum==null)return before; // No fabricated content identity.
        exact.withObservedChecksum(checksum).requireDetails(row);
        SQLiteDatabase db=getWritableDatabase();boolean changed=false;
        db.beginTransactionNonExclusive();
        try{
            State current=state(db,scope);
            int active=current.active>0?current.active:current.building;
            if(active!=generation)throw new java.io.IOException("Preview generation changed");
            String[] args={scope,Integer.toString(generation),m.path,m.objectId,Long.toString(m.size),Long.toString(m.modified)};
            try(Cursor observed=db.rawQuery("SELECT intake_revision,checksum FROM objects o WHERE o.scope=? AND o.generation=? AND o.path=? AND o.fs_id=? AND o.size=? AND o.modified=? AND o.folder=0 "+
                "AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path)",args)){
                if(!observed.moveToFirst())throw new java.io.IOException("Preview source awaiting reconciliation");
                String known=FgCloudRevision.checksum(observed.getString(1));
                if(known==null){
                    if(observed.getLong(0)!=before.revision)throw new java.io.IOException("Preview selection changed during lookup");
                    long revision=advanceRevision(db,scope);
                    android.content.ContentValues values=new android.content.ContentValues();
                    values.put("checksum",checksum);values.put("intake_revision",revision);
                    String[] update={scope,Integer.toString(generation),m.path,m.objectId,Long.toString(m.size),Long.toString(m.modified),Long.toString(before.revision)};
                    if(db.update("objects",values,"scope=? AND generation=? AND path=? AND fs_id=? AND size=? AND modified=? AND intake_revision=? AND folder=0 AND (checksum IS NULL OR checksum='')",update)!=1)
                        throw new java.io.IOException("Preview selection changed during checksum admission");
                    changed=true;
                }else if(!known.equals(checksum))throw new java.io.IOException("Preview checksum conflicts with current catalogue");
            }
            cloud.requireScope(scope);db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        if(changed)notifyCatalogueChanged();
        PreviewItem after=previewExact(generation,m.path);
        if(after==null||!checksum.equals(after.media.checksum)||!m.objectId.equals(after.media.objectId)||
            m.size!=after.media.size||m.modified!=after.media.modified)throw new java.io.IOException("Enriched preview selection changed");
        return after;
    }
    /** Reject a known replacement before reusing a folder or a parent
     * playback cursor. A browsed provider page may arrive before the first
     * scanner pass; absence from the index is not evidence of deletion or
     * a live confirmation. Never initiate a provider scan on this path. */
    public void requireCompatibleFolder(String path,long expectedId)throws java.io.IOException{
        if(path==null||!path.startsWith("/")||"/".equals(path)||expectedId<=0)
            throw new java.io.IOException("No selected folder identity");
        String scope=connectedScope();
        cloud.requireScope(scope);
        try(Cursor row=getReadableDatabase().rawQuery(
            "SELECT o.folder,o.fs_id,EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope "+
            "AND s.generation=o.generation AND s.path=o.path) FROM objects o JOIN accounts a ON o.scope=a.scope "+
            "WHERE o.scope=? AND o.path=? AND o.generation=CASE WHEN a.active>0 THEN a.active ELSE a.building END",
            new String[]{scope,path})){
            if(row.moveToFirst()&&(row.getInt(0)!=1||row.getInt(2)!=0||
                (row.getLong(1)>0&&row.getLong(1)!=expectedId)))
                throw new java.io.IOException("Folder changed or awaiting reconciliation");
        }
        cloud.requireScope(scope);
    }

    /** A local directory page from the retained, previously enumerated
     * account catalogue. Keyset paging never consumes provider offsets.
     * The listing-page hint in each row still belongs to the provider.
     * An initial page requires a completed directory baseline; a continuation
     * may keep reading it during incremental reconciliation. */
    public static final class RetainedDirectoryPage {
        public final java.util.List<HomeMedia> rows;
        public final String nextAfter;
        public final int generation;
        public final long directoryRevision;
        /** Immutable local Gallery view start, including a one-page view. */
        public final String snapshotCursor;
        RetainedDirectoryPage(java.util.List<HomeMedia> rows,String nextAfter,int generation){
            this(rows,nextAfter,generation,0L);
        }
        public RetainedDirectoryPage(java.util.List<HomeMedia> rows,String nextAfter,int generation,long directoryRevision){
            this(rows,nextAfter,generation,directoryRevision,null);
        }
        public RetainedDirectoryPage(java.util.List<HomeMedia> rows,String nextAfter,int generation,long directoryRevision,String snapshotCursor){
            this.rows=java.util.Collections.unmodifiableList(rows);
            this.nextAfter=nextAfter;this.generation=generation;this.directoryRevision=directoryRevision;this.snapshotCursor=snapshotCursor;
        }
    }
    /** Exact same-folder stem candidates from the retained catalogue. No
     * request for another listing or original is required to discover sidecars.
     * Each admitted URI still carries a complete revision and is checked at read. */
    public List<HomeMedia> subtitleSiblings(String directory,String stem)throws java.io.IOException{
        if(stem==null||stem.isEmpty()||directory==null||!directory.startsWith("/"))return java.util.Collections.emptyList();
        String scope=connectedScope();
        if(scope.isEmpty())return java.util.Collections.emptyList();
        cloud.requireScope(scope);
        SQLiteDatabase db=getReadableDatabase();
        State before=state(db,scope);
        int gen=before.active>0?before.active:before.building;
        if(gen<=0)return java.util.Collections.emptyList();
        ArrayList<HomeMedia> rows=new ArrayList<>();
        String prefix=stem+".";
        try(Cursor c=db.rawQuery("SELECT path,name,kind,size,modified,fs_id,parent,listing_page,checksum FROM objects "+
            "WHERE scope=? AND generation=? AND parent=? AND substr(name,1,?)=? COLLATE NOCASE "+
            "AND (lower(name) LIKE '%.srt' OR lower(name) LIKE '%.ass' OR lower(name) LIKE '%.ssa' "+
            "OR lower(name) LIKE '%.vtt' OR lower(name) LIKE '%.ttml' OR lower(name) LIKE '%.sub' "+
            "OR lower(name) LIKE '%.idx' OR lower(name) LIKE '%.sup' OR lower(name) LIKE '%.smi' "+
            "OR lower(name) LIKE '%.scc' OR lower(name) LIKE '%.ttxt') ORDER BY path",
            new String[]{scope,Integer.toString(gen),directory,Integer.toString(prefix.length()),prefix})){
            while(c.moveToNext()){
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Subtitle discovery interrupted");
                rows.add(new HomeMedia(scope,c));
            }
        }
        cloud.requireScope(scope);
        State latest=state(db,scope);
        if((latest.active>0?latest.active:latest.building)!=gen)throw new java.io.IOException("Subtitle catalogue changed");
        return rows;
    }
    public RetainedDirectoryPage retainedDirectoryPage(String directory,String after,int limit,
                                                        int expectedGeneration)throws java.io.IOException{
        if(directory==null||!directory.startsWith("/")||
            directory.length()>4096||directory.indexOf('\\')>=0||
            directory.chars().anyMatch(Character::isISOControl)||
            (!directory.equals("/")&&(directory.endsWith("/")||directory.contains("//")))||
            java.util.Arrays.asList(directory.split("/")).contains("..")||
            java.util.Arrays.asList(directory.split("/")).contains("."))
            throw new IllegalArgumentException("Invalid directory");
        String prefix=directory.equals("/")?"/":directory+"/";
        String cursor=after==null?"":after;
        if(!cursor.isEmpty()&&(!cursor.startsWith(prefix)||cursor.length()<=prefix.length()||
            cursor.substring(prefix.length()).contains("/")))
            throw new IllegalArgumentException("Directory cursor outside folder");
        if(limit<1||limit>256||expectedGeneration<0)
            throw new IllegalArgumentException("Invalid directory page");
        String scope=connectedScope();
        if(scope.isEmpty())throw new java.io.IOException("Directory account disconnected");
        cloud.requireScope(scope);
        SQLiteDatabase db=getReadableDatabase();
        State before=state(db,scope);
        int gen=before.active>0?before.active:before.building;
        if(expectedGeneration>0&&gen!=expectedGeneration)
            throw new java.io.IOException("Directory catalogue generation changed");
        if(gen<=0)return null;
        if(expectedGeneration==0){
            try(Cursor baseline=db.rawQuery("SELECT 1 FROM directory_checks WHERE scope=? AND path=? AND checked_at>0 AND checked_at<=?",
                    new String[]{scope,directory,Long.toString(System.currentTimeMillis())})){
                if(!baseline.moveToFirst())return null;
            }
        }
        ArrayList<HomeMedia> rows=new ArrayList<>(limit);
        boolean more=false;
        try(Cursor c=db.rawQuery("SELECT path,name,kind,size,modified,fs_id,parent,listing_page,checksum FROM objects "+
            "WHERE scope=? AND generation=? AND parent=? AND path>? ORDER BY path LIMIT ?",
            new String[]{scope,Integer.toString(gen),directory,cursor,Integer.toString(limit+1)})){
            while(c.moveToNext()){
                if(Thread.currentThread().isInterrupted())
                    throw new java.io.InterruptedIOException("Directory read cancelled");
                if(rows.size()==limit){more=true;break;}
                rows.add(new HomeMedia(scope,c));
            }
        }
        cloud.requireScope(scope);
        State latest=state(db,scope);
        if((latest.active>0?latest.active:latest.building)!=gen)
            throw new java.io.IOException("Directory catalogue generation changed");
        return new RetainedDirectoryPage(rows,more?rows.get(rows.size()-1).path:null,gen);
    }
    /** Bounded path-indexed metadata stream for a Gallery projection. Descendant
     * matching uses a literal path range, never wildcard interpretation. The
     * consumer pins generation/revision before scanning and publishes only a
     * complete coherent view. No provider request or original read. */
    public RetainedDirectoryPage retainedGalleryRows(String directory,String after,int limit,
            int generation,long revision,boolean descendants)throws java.io.IOException{
        return retainedGalleryRows(directory,after,limit,generation,revision,descendants,"");
    }
    public RetainedDirectoryPage retainedGalleryRows(String directory,String after,int limit,
            int generation,long revision,boolean descendants,String filenameQuery)throws java.io.IOException{
        if(limit<1||limit>256||generation<=0||revision<0||!directory.startsWith("/")||after==null)
            throw new IllegalArgumentException("Invalid Gallery projection");
        final String scope=connectedScope();cloud.requireScope(scope);
        SQLiteDatabase db=getReadableDatabase();
        final String prefix=directory.equals("/")?"/":directory+"/";
        String upper=prefix.substring(0,prefix.length()-1)+"0";
        State before=state(db,scope);
        if((before.active>0?before.active:before.building)!=generation||before.intakeRevision!=revision)
            throw new java.io.IOException("Gallery inventory changed; retry");
        ArrayList<HomeMedia> result=new ArrayList<>(limit);boolean more=false;
        String where=descendants?"((path>=? AND path<? AND folder=0) OR (parent=? AND folder=1))":"parent=?";
        ArrayList<String> args=new ArrayList<>();args.add(scope);args.add(Integer.toString(generation));args.add(after);
        if(descendants){args.add(prefix);args.add(upper);}args.add(directory);
        if(filenameQuery!=null&&!filenameQuery.isBlank()){
            FgFilenameSearch.Field column=android.os.Build.VERSION.SDK_INT>=30?FgFilenameSearch.Field.DOCUMENT:FgFilenameSearch.Field.LEGACY_DIRECTORY;
            where+=" AND "+column.match(filenameQuery,args);
        }
        args.add(Integer.toString(limit+1));
        try(Cursor rows=db.rawQuery("SELECT path,name,kind,size,modified,fs_id,parent,listing_page,checksum,listing_rank FROM objects WHERE scope=? AND generation=? AND path>? AND "+where+" ORDER BY path LIMIT ?",args.toArray(new String[0]))){
            while(rows.moveToNext()){
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Gallery projection cancelled");
                if(result.size()==limit){more=true;break;}result.add(new HomeMedia(scope,rows));
            }
        }
        State latest=state(db,scope);
        if((latest.active>0?latest.active:latest.building)!=generation||latest.intakeRevision!=revision)
            throw new java.io.IOException("Gallery inventory changed; retry");
        cloud.requireScope(scope);
        return new RetainedDirectoryPage(result,more?result.get(result.size()-1).path:null,generation,revision);
    }

    /** Reuse a recently completed, non-conflicted directory observation
     * for naming and companion discovery. Exact app moves update these
     * same rows; this avoids enumerating a huge remote directory for each
     * individual name. An incomplete/old snapshot is NOT absence evidence
     * and returns false, requiring the caller's existing provider scan.
     * The mutation still verifies actual original, destination and collision.
     */
    public boolean recentOrganizationNames(String expectedScope,String directory,String[] terms,
             java.util.function.BiConsumer<String,Long> visit)throws java.io.IOException{
        if(expectedScope==null||!expectedScope.equals(connectedScope())||terms==null||terms.length==0)
            return false;
        cloud.requireScope(expectedScope);
        // API 29's old materialized search columns do not share the exact
        // NFKC companion matching law. Fall back to the existing scan.
        if(android.os.Build.VERSION.SDK_INT<30)return false;
        long now=System.currentTimeMillis();
        SQLiteDatabase db=getReadableDatabase();
        db.beginTransactionNonExclusive();
        try{
            State latest=state(db,expectedScope);
            int gen=latest.active>0?latest.active:latest.building;
            if(gen<=0)return false;
            String[] scopePath={expectedScope,Integer.toString(gen),directory};
            try(Cursor baseline=db.rawQuery("SELECT MAX(checked_at,delta_at) FROM directory_checks WHERE scope=? AND path=? AND checked_at>0",
                    new String[]{expectedScope,directory})){
                if(!baseline.moveToFirst()||baseline.getLong(0)<now-15L*60L*1000L||baseline.getLong(0)>now)return false;
            }
            if(android.database.DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM pending WHERE scope=? AND generation=? AND path=?",scopePath)>0||
                android.database.DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM suspect_locations WHERE scope=? AND generation=? AND parent=?",scopePath)>0||
                android.database.DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM incoming_catalogue WHERE scope=? AND path=?",new String[]{expectedScope,directory})>0)
                return false;
            java.util.ArrayList<String> args=new java.util.ArrayList<>(java.util.Arrays.asList(scopePath));
            java.util.ArrayList<String> predicates=new java.util.ArrayList<>();
            for(String term:terms){
                if(term==null||term.isEmpty())return false;
                predicates.add(FgFilenameSearch.Field.DOCUMENT.literal(term,args));
            }
            try(Cursor rows=db.rawQuery("SELECT name,fs_id FROM objects WHERE scope=? AND generation=? AND parent=? AND ("+
                    String.join(" OR ",predicates)+")",args.toArray(new String[0]))){
                while(rows.moveToNext()){
                    if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Organization metadata read stopped");
                    visit.accept(rows.getString(0),rows.getLong(1));
                }
            }
            cloud.requireScope(expectedScope);
            db.setTransactionSuccessful();
            return true;
        }finally{db.endTransaction();}
    }

    private static final String LISTING_RANK_KEY="CASE WHEN listing_rank>=0 THEN listing_rank ELSE 9223372036854775807 END";
    /** Fixed-width rank followed by UTF-8 bytes; the path only breaks ties
     * for unobserved (or suspect) entries, never replaces observed offsets. */
    public static String listingOrderComponent(long rank,String name){
        StringBuilder key=new StringBuilder(String.format(Locale.ROOT,"%019d",rank<0?Long.MAX_VALUE:rank));
        key.append(':');
        for(byte b:name.getBytes(java.nio.charset.StandardCharsets.UTF_8)){
            int n=b&255;key.append(Character.forDigit(n>>>4,16)).append(Character.forDigit(n&15,16));
        }
        return key.append('!').toString();
    }
    /** Observed ancestor order for the same retained generation/revision.
     * The projection calls this once per distinct parent, not once per file. */
    public String galleryAncestorOrder(String directory,String parent,int generation,long revision)throws java.io.IOException{
        if(directory.equals(parent))return "";
        String prefix="/".equals(directory)?"/":directory+"/";
        if(!parent.startsWith(prefix)||parent.length()<=prefix.length())throw new java.io.IOException("Gallery parent escaped folder");
        String scope=connectedScope();cloud.requireScope(scope);
        SQLiteDatabase db=getReadableDatabase();State before=state(db,scope);
        if((before.active>0?before.active:before.building)!=generation||before.intakeRevision!=revision)
            throw new java.io.IOException("Gallery inventory changed; retry");
        StringBuilder key=new StringBuilder();String edge=directory;
        for(String name:parent.substring(prefix.length()).split("/")){
            edge="/".equals(edge)?"/"+name:edge+"/"+name;
            long rank=-1L;
            try(Cursor row=db.rawQuery("SELECT listing_rank FROM objects WHERE scope=? AND generation=? AND path=? AND folder=1",
                new String[]{scope,Integer.toString(generation),edge})){if(row.moveToFirst())rank=row.getLong(0);}
            key.append(listingOrderComponent(rank,name));
        }
        State after=state(db,scope);
        if((after.active>0?after.active:after.building)!=generation||after.intakeRevision!=revision)
            throw new java.io.IOException("Gallery inventory changed; retry");
        return key.toString();
    }

    /** Whole-folder SQL order/filter over retained rows. A cursor binds the
     * query, catalogue, generation and this directory's mutation sequence.
     * Changes elsewhere in a large Library do not invalidate this view. */
    public RetainedDirectoryPage retainedDirectoryView(String directory,String after,int limit,
            int expectedGeneration,String order,String name,Long minimum,Long maximum)throws java.io.IOException{
        FgDirectoryOrder.orderBy(order); // validate before opening the database
        if(name==null || name.length()>256 || name.indexOf('\0')>=0 ||
            minimum!=null&&minimum<0 || maximum!=null&&maximum<0 ||
            minimum!=null&&maximum!=null&&minimum>maximum)
            throw new IllegalArgumentException("Invalid folder filter");
        RetainedDirectoryPage baseline=retainedDirectoryPage(directory,"",1,expectedGeneration);
        if(baseline==null)return null;
        String scope=connectedScope();cloud.requireScope(scope);
        JSONArray cursorBinding=new JSONArray().put(corpusCatalogueIdentity()).put(scope).put(directory)
            .put(baseline.generation).put(order).put(name).put(minimum).put(maximum);
        if(FgDirectoryOrder.chronological(order))cursorBinding.put("cloud-clock-ms-v1");
        if("Folder order".equals(order))cursorBinding.put("provider-listing-rank-v1");
        String binding=cursorBinding.toString();
        SQLiteDatabase db=getReadableDatabase();
        db.beginTransactionNonExclusive();
        try{
            State state=state(db,scope);
            if((state.active>0?state.active:state.building)!=baseline.generation)
                throw new java.io.IOException("Folder catalogue changed; refresh the folder");
            long revision=0;
            try(Cursor c=db.rawQuery("SELECT revision FROM directory_revisions WHERE scope=? AND generation=? AND parent=?",
                    new String[]{scope,Integer.toString(baseline.generation),directory})){
                if(c.moveToFirst())revision=c.getLong(0);
            }
            ArrayList<String> args=new ArrayList<>(java.util.Arrays.asList(scope,Integer.toString(baseline.generation),directory));
            String where="scope=? AND generation=? AND parent=?";
            if(!name.isEmpty()){
                FgFilenameSearch.Field column=android.os.Build.VERSION.SDK_INT>=30?
                    FgFilenameSearch.Field.DOCUMENT:FgFilenameSearch.Field.LEGACY_DIRECTORY;
                where+=" AND "+column.literal(name,args);
            }
            if(minimum!=null){where+=" AND (folder=1 OR size>=?)";args.add(Long.toString(minimum));}
            if(maximum!=null){where+=" AND (folder=1 OR size>=0 AND size<=?)";args.add(Long.toString(maximum));}
            if(after!=null&&!after.isEmpty()){
                try{
                    if(after.length()>16384)throw new IllegalArgumentException();
                    JSONObject cursor=new JSONObject(after);
                    if(!cursor.getString("binding").equals(binding)||cursor.getLong("revision")!=revision)
                        throw new java.io.IOException("Folder or filter changed; refresh the folder");
                    String path=cursor.getString("path");
                    try(Cursor last=db.rawQuery("SELECT name,folder,size,modified,listing_rank FROM objects WHERE scope=? AND generation=? AND parent=? AND path=?",
                            new String[]{scope,Integer.toString(baseline.generation),directory,path})){
                        if(!last.moveToFirst())throw new java.io.IOException("Folder cursor is no longer available");
                        if("Folder order".equals(order)){
                            String rank=Long.toString(last.getLong(4)<0?Long.MAX_VALUE:last.getLong(4));
                            where+=" AND ("+LISTING_RANK_KEY+">CAST(? AS INTEGER) OR ("+LISTING_RANK_KEY+"=CAST(? AS INTEGER) AND path>?))";
                            java.util.Collections.addAll(args,rank,rank,path);
                        }else{
                            FgDirectoryOrder.Predicate keyset=FgDirectoryOrder.afterCloud(order,path,last.getString(0),last.getInt(1)==1,
                                last.isNull(2)?-1:last.getLong(2),FgCloudRevision.canonicalMillis(last.isNull(3)?0:last.getLong(3)));
                            where+=" AND "+keyset.sql;args.addAll(keyset.args);
                        }
                    }
                }catch(org.json.JSONException|IllegalArgumentException e){throw new java.io.IOException("Invalid folder continuation",e);}
            }
            args.add(Integer.toString(limit+1));
            ArrayList<HomeMedia> rows=new ArrayList<>(limit);boolean more=false;
            String orderSql="Folder order".equals(order)?LISTING_RANK_KEY+",path":FgDirectoryOrder.cloudOrderBy(order,false);
            try(Cursor c=db.rawQuery("SELECT path,name,kind,size,modified,fs_id,parent,listing_page,checksum,listing_rank FROM objects WHERE "+where+
                    " ORDER BY "+orderSql+" LIMIT ?",args.toArray(new String[0]))){
                while(c.moveToNext()){
                    if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Folder query cancelled");
                    if(rows.size()==limit){more=true;break;}
                    rows.add(new HomeMedia(scope,c));
                }
            }
            String next=null;
            if(more)try{next=new JSONObject().put("binding",binding).put("revision",revision)
                .put("path",rows.get(rows.size()-1).path).toString();}
                catch(org.json.JSONException e){throw new java.io.IOException(e);}
            cloud.requireScope(scope);db.setTransactionSuccessful();
            return new RetainedDirectoryPage(rows,next,baseline.generation,revision);
        }finally{db.endTransaction();}
    }

    /** Queue exactly this already indexed folder, retaining its last
     * known baseline and any partially reconciled provider page cursor.
     * The ordinary recursive scanner can consume the same durable task. */
    public int queueRetainedDirectoryRefresh(String directory)throws java.io.IOException{
        RetainedDirectoryPage baseline=retainedDirectoryPage(directory,"",1,0);
        if(baseline==null)throw new java.io.IOException("No retained directory baseline");
        String scope=connectedScope();
        cloud.requireScope(scope);
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransactionNonExclusive();
        try{
            State latest=state(db,scope);
            if(latest.active!=baseline.generation)
                throw new java.io.IOException("Directory catalogue changed");
            int gen=latest.active;
            db.execSQL("INSERT OR IGNORE INTO pending(scope,generation,path,page) VALUES(?,?,?,1)",
                new Object[]{scope,gen,directory});
            db.execSQL("UPDATE accounts SET building=? WHERE scope=?",
                new Object[]{gen,scope});
            cloud.requireScope(scope);
            db.setTransactionSuccessful();
            return gen;
        }finally{db.endTransaction();}
    }

    /** Explicit folder refresh runs a bounded slice of the existing
     * reconciler, not a second recursive scan or an offset-only display
     * update. Completion means the selected directory's pagination ended;
     * suspected absences still require the normal independent verification. */
    public boolean refreshRetainedDirectory(String directory,int pageBudget)throws Exception{
        if(pageBudget<1||pageBudget>32)throw new IllegalArgumentException("Invalid refresh budget");
        int gen=queueRetainedDirectoryRefresh(directory);
        String scope=connectedScope();
        java.util.concurrent.locks.ReentrantLock lease=SCAN_LOCKS.computeIfAbsent(scope,k->new java.util.concurrent.locks.ReentrantLock());
        if(!lease.tryLock(200,TimeUnit.MILLISECONDS))return false;
        try{
            SQLiteDatabase db=getWritableDatabase();
            FgTeraboxClient scoped=FgTeraboxClient.forScope(context,scope);
            long deadline=SystemClock.elapsedRealtime()+12_000L;
            for(int i=0;i<pageBudget&&SystemClock.elapsedRealtime()<deadline;i++){
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Folder refresh cancelled");
                scoped.requireScope(scope);
                State current=state(db,scope);
                if(current.active!=gen)throw new java.io.IOException("Directory catalogue changed");
                if(current.scanRetryAt>System.currentTimeMillis())
                    throw new java.io.IOException("Catalogue temporarily deferred");
                Task task;
                try(Cursor cursor=db.rawQuery("SELECT path,page,attempts,epoch,retry_at FROM pending WHERE scope=? AND generation=? AND path=?",
                    new String[]{scope,Integer.toString(gen),directory})){
                    if(!cursor.moveToFirst())break;
                    if(cursor.getLong(4)>System.currentTimeMillis())
                        throw new java.io.IOException("Folder refresh awaiting its retry deadline");
                    task=new Task(cursor.getString(0),cursor.getInt(1),cursor.getInt(2),cursor.getLong(3));
                }
                try{
                    scoped.refreshDirectoryPageForIndex(directory,task.page,rows->{
                        if(Thread.currentThread().isInterrupted())
                            throw new java.io.InterruptedIOException("Folder refresh cancelled");
                        scoped.requireScope(scope);
                        if(rows==null)throw new IncompleteListing();
                        writePage(db,scope,gen,task,rows);
                    });
                }catch(Exception failure){
                    if(Thread.currentThread().isInterrupted())throw failure;
                    Exception classified=classifyDirectoryFailure(scope,scoped,task,failure,()->true,deadline);
                    if(folderFailure(classified)){
                        scoped.requireScope(scope);
                        deferPage(db,scope,gen,task,classified);
                    }
                    throw classified;
                }
            }
            db.beginTransactionNonExclusive();
            try{
                scoped.requireScope(scope);
                boolean done=android.database.DatabaseUtils.longForQuery(db,
                    "SELECT COUNT(*) FROM pending WHERE scope=? AND generation=? AND path=?",
                    new String[]{scope,Integer.toString(gen),directory})==0;
                if(done&&pendingStatus(db,scope,gen).count==0)
                    db.execSQL("UPDATE accounts SET building=0,error=NULL,scan_retry_at=0 WHERE scope=? AND building=?",
                        new Object[]{scope,gen});
                db.setTransactionSuccessful();
                return done;
            }finally{db.endTransaction();}
        }finally{lease.unlock();}
    }

    /** Revision-bound representative candidates from all indexed descendants.
     * Rotation is keyset-based: folder banners never enumerate a remote
     * folder or request a new original. Callers verify the local preview. */
    public static java.util.List<HomeMedia> cachedFolderBannerCandidates(Context context,
            String scope,String folder,String after,int limit)throws java.io.IOException {
        ArrayList<HomeMedia> result=new ArrayList<>();
        if(!FgTeraboxClient.retainedScopeActive(context,scope)||folder==null||!folder.startsWith("/"))return result;
        java.io.File file=context.getDatabasePath("rounder-terabox-search-v1.db");
        if(!file.isFile())return result;
        String prefix=folder.equals("/")?"/":folder+"/";
        String upper=prefix.substring(0,prefix.length()-1)+"0";
        String cursor=after!=null&&after.startsWith(prefix)?after:"";
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY)){
            State snapshot=state(db,scope);
            int generation=snapshot.active>0?snapshot.active:snapshot.building;
            if(generation<=0)return result;
            try(Cursor rows=db.rawQuery("SELECT path,name,kind,size,modified,fs_id,parent,listing_page,checksum "+
                "FROM objects WHERE scope=? AND generation=? AND path>=? AND path<? AND path>? "+
                "AND folder=0 "+
                "AND size>0 AND fs_id>0 AND modified>0 ORDER BY path LIMIT ?",
                new String[]{scope,Integer.toString(generation),prefix,upper,cursor,Integer.toString(Math.max(1,Math.min(256,limit)))})){
                while(rows.moveToNext())result.add(new HomeMedia(scope,rows));
            }
        }
        if(!FgTeraboxClient.retainedScopeActive(context,scope))result.clear();
        return result;
    }

    /** Resolve a bounded page of known prepared paths in the current
     * account generation. Path primary-key probes avoid enumerating
     * unprepared catalogue rows, even in folders with millions of files. */
    public static java.util.List<HomeMedia> cachedPreparedFolderBanners(Context context,String scope,
            String folder,java.util.List<String> paths)throws java.io.IOException {
        ArrayList<HomeMedia> result=new ArrayList<>();
        if(!FgTeraboxClient.retainedScopeActive(context,scope)||folder==null||!folder.startsWith("/")||paths.isEmpty())return result;
        if(paths.size()>256)throw new IllegalArgumentException("Invalid bounded banner page");
        java.io.File file=context.getDatabasePath("rounder-terabox-search-v1.db");
        if(!file.isFile())return result;
        String prefix=folder.equals("/")?"/":folder+"/";
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY)){
            State snapshot=state(db,scope);
            int generation=snapshot.active>0?snapshot.active:snapshot.building;
            if(generation<=0)return result;
            ArrayList<String> args=new ArrayList<>();args.add(scope);args.add(Integer.toString(generation));
            StringBuilder keys=new StringBuilder();
            for(String path:paths){
                if(path==null||!path.startsWith(prefix))continue;
                if(keys.length()>0)keys.append(',');
                keys.append('?');args.add(path);
            }
            if(keys.length()==0)return result;
            try(Cursor rows=db.rawQuery("SELECT path,name,kind,size,modified,fs_id,parent,listing_page,checksum FROM objects o "+
                "WHERE scope=? AND generation=? AND path IN ("+keys+") AND folder=0 AND size>0 AND fs_id>0 AND modified>0 "+
                "AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path) ORDER BY path",
                args.toArray(new String[0]))){
                while(rows.moveToNext())result.add(new HomeMedia(scope,rows));
            }
        }
        if(!FgTeraboxClient.retainedScopeActive(context,scope))result.clear();
        return result;
    }

    public static java.util.List<HomeMedia> cachedHomeMedia(Context context,FgTeraboxClient client,String kind,int limit)throws java.io.IOException{
        String scope=client.metadataScope();client.requireScope(scope);
        if(!java.util.Arrays.asList("image","video","book","comic","pdf").contains(kind))
            throw new IllegalArgumentException("Invalid Home media type");
        int count=Math.max(1,Math.min(12,limit));
        ArrayList<HomeMedia> result=new ArrayList<>(count);
        java.io.File file=context.getDatabasePath("rounder-terabox-search-v1.db");
        if(!file.isFile())return result;
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY)){
            State snapshot=state(db,scope);
            int generation=snapshot.active>0?snapshot.active:snapshot.building;
            if(generation>0){
                boolean video="video".equals(kind);
                String select="SELECT o.path,o.name,"+(video?"'video' AS kind":"o.kind")+
                    ",o.size,o.modified,o.fs_id,o.parent,o.listing_page,o.checksum FROM objects o "+
                    "WHERE o.scope=? AND o.generation=? AND o.kind=? AND o.folder=0 AND o.size>0 AND o.fs_id>0 AND o.modified>0";
                String order=" ORDER BY modified DESC,path LIMIT ?";
                ArrayList<String> args=new ArrayList<>(java.util.Arrays.asList(scope,Integer.toString(generation),kind));
                String sql=select;
                if(video)sql+=" AND "+FgTeraboxVideoFormats.retainedFileFilter(args);
                sql+=order;
                args.add(Integer.toString(count));
                if(video){
                    // Each donor can use the retained recency index on the
                    // exact scope, generation and kind. Rank their bounded
                    // results together; never rewrite the stored kind/row.
                    args.addAll(java.util.Arrays.asList(scope,Integer.toString(generation),"file"));
                    String legacy=select+" AND "+FgTeraboxVideoFormats.retainedFileFilter(args)+order;
                    args.add(Integer.toString(count));
                    sql="SELECT * FROM ("+sql+") UNION ALL SELECT * FROM ("+legacy+")"+order;
                    args.add(Integer.toString(count));
                }
                try(Cursor rows=db.rawQuery(sql,args.toArray(new String[0]))){
                    while(rows.moveToNext())result.add(new HomeMedia(scope,rows));
                }
            }
        }catch(android.database.SQLException unavailable){result.clear();}
        client.requireScope(scope);
        return result;
    }
    /** Recent real media from previously browsed directory metadata. Home
     * need not wait for a recursive scan of an entire cloud account. Cache
     * only, bounded breadth-first traversal, no provider listing or media read.
     * Each row is an exact direct child with a complete provider revision. */
    public static java.util.List<HomeMedia> cachedHomeDirectoryMedia(FgTeraboxClient client,
            java.util.List<String> rememberedFolders)throws java.io.IOException{
        try{return homeDirectoryMedia(client,rememberedFolders,false);}
        catch(java.io.IOException failure){throw failure;}
        catch(Exception failure){throw new java.io.IOException("Home catalogue unavailable",failure);}
    }
    /** Populate real Home shelves independently; one book must not stop
     * artwork or video lookup. Never trigger a recursive library scan here. */
    private static String homeShelf(String kind){
        if("image".equals(kind))return "image";
        if("video".equals(kind))return "video";
        return "reading";
    }
    private static int homeFolderPriority(String path,java.util.Set<String> missing){
        String name=path.substring(path.lastIndexOf('/')+1).toLowerCase(java.util.Locale.ROOT);
        if(missing.contains("image")&&java.util.Arrays.asList("art","artwork","artworks","images","illustrations","cosplay").contains(name))return 0;
        if(missing.contains("video")&&java.util.Arrays.asList("videos","video","films","anime","movies","animation","vidéos").contains(name))return 0;
        if(missing.contains("reading")&&java.util.Arrays.asList("books","book","manga","manhwa","comics","novels","livres").contains(name))return 0;
        return path.equals("/")?0:1;
    }
    public static java.util.List<HomeMedia> homeDirectoryMedia(FgTeraboxClient client,
            java.util.List<String> rememberedFolders,boolean firstVisit)throws Exception{
        return homeDirectoryMedia(client,rememberedFolders,firstVisit,
            new java.util.HashSet<>(java.util.Arrays.asList("image","video","reading")));
    }
    public static java.util.List<HomeMedia> homeDirectoryMedia(FgTeraboxClient client,
            java.util.List<String> rememberedFolders,boolean firstVisit,java.util.Set<String> requestedShelves)throws Exception{
        String scope=client.metadataScope();client.requireScope(scope);
        java.util.HashSet<String> missing=new java.util.HashSet<>(requestedShelves);
        missing.retainAll(java.util.Arrays.asList("image","video","reading"));
        java.util.ArrayDeque<String> pending=new java.util.ArrayDeque<>();
        if(rememberedFolders!=null)for(String folder:rememberedFolders){
            if(folder!=null&&folder.startsWith("/")&&folder.length()<=4096&&pending.size()<8)
                pending.addLast(folder);
        }
        pending.addLast("/");
        java.util.HashSet<String> visited=new java.util.HashSet<>();
        java.util.LinkedHashMap<String,HomeMedia> matches=new java.util.LinkedHashMap<>();
        int reads=0;
        int budget=firstVisit?12:24;
        while(!pending.isEmpty()&&reads<budget&&(!firstVisit||!missing.isEmpty())){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Home metadata cancelled");
            // Prefer a known, actually enumerated directory for a missing
            // shelf. Do not waste the bounded network budget on other types.
            String folder=pending.stream().min(java.util.Comparator.comparingInt(
                path->homeFolderPriority(path,missing))).orElseThrow(IllegalStateException::new);
            pending.remove(folder);
            if(!visited.add(folder))continue;
            String prefix=folder.equals("/")?"/":folder+"/";
            for(int page=1;page<=(firstVisit?1:2)&&reads<budget;page++){
                reads++;
                JSONArray rows=client.cachedDirectoryPage(folder,page,true);
                if(rows==null&&firstVisit)rows=client.listPageCached(folder,page);
                if(rows==null)break;
                for(int i=0;i<rows.length();i++){
                    JSONObject row=rows.optJSONObject(i);
                    if(row==null)continue;
                    String path=row.optString("path","");
                    if(!path.startsWith(prefix))continue;
                    String child=path.substring(prefix.length());
                    if(child.isEmpty()||child.equals(".")||child.equals("..")||child.contains("/")||child.indexOf('\\')>=0)continue;
                    if(row.optInt("isdir",0)!=0){
                        if(pending.size()<48&&!visited.contains(path))pending.addLast(path);
                        continue;
                    }
                    String name=row.optString("server_filename",child);
                    // Directory fallback uses the same media presentation
                    // as the retained Home query, not the older scan kind.
                    String kind=FgTeraboxVideoFormats.mime(name.toLowerCase(Locale.ROOT))!=null?"video":category(name);
                    if(!java.util.Arrays.asList("image","video","book","comic","pdf").contains(kind))continue;
                    long size=FgCloudRevision.number(row,"size",-1),modified=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row,"server_mtime",0));
                    long id=FgCloudRevision.number(row,"fs_id",0);
                    if(size<=0||modified<=0||id<=0)continue;
                    matches.put(path,new HomeMedia(scope,path,name,kind,size,modified,Long.toString(id),folder,page,row.optString("md5")));
                    missing.remove(homeShelf(kind));
                }
                if(rows.length()<FgTeraboxClient.pageSize())break;
            }
        }
        client.requireScope(scope);
        ArrayList<HomeMedia> ranked=new ArrayList<>(matches.values());
        ranked.sort(java.util.Comparator.comparingLong((HomeMedia item)->item.modified).reversed().thenComparing(item->item.path));
        java.util.HashMap<String,Integer> counts=new java.util.HashMap<>();
        ArrayList<HomeMedia> result=new ArrayList<>();
        for(HomeMedia item:ranked){
            int count=counts.getOrDefault(item.kind,0);
            if(count>=12)continue;
            result.add(item);counts.put(item.kind,count+1);
        }
        return result;
    }

    /** Existing folder candidates only. A complete snapshot is useful for
     * deep automatic mapping; partial results must not certify uniqueness.
     * No original media is read, and only the authorized account is queried. */
    public static final class DestinationFolders {
        public final java.util.List<String> paths;
        /** Baseline coverage is historical enumeration evidence. Complete
         * additionally means no currently pending directory work. Neither
         * alone certifies that every folder is fresh at this moment. */
        public final boolean complete,baseline,fresh;
        DestinationFolders(java.util.List<String> paths,boolean complete,boolean baseline,boolean fresh){
            this.paths=paths;this.complete=complete;this.baseline=baseline;this.fresh=fresh;
        }
    }
    public DestinationFolders destinationFolders()throws java.io.IOException{
        String scope=connectedScope();
        if(scope.isEmpty())throw new java.io.IOException("Destination account disconnected");
        cloud.requireScope(scope);
        SQLiteDatabase db=getReadableDatabase();
        State before=state(db,scope);
        int gen=before.active>0?before.active:before.building;
        ArrayList<String> paths=new ArrayList<>();
        if(gen>0)try(Cursor c=db.rawQuery("SELECT path FROM objects WHERE scope=? AND generation=? AND kind='folder' AND folder=1 ORDER BY path LIMIT 50001",
            new String[]{scope,Integer.toString(gen)})){
            while(c.moveToNext()){
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Destination lookup cancelled");
                paths.add(c.getString(0));
            }
        }
        cloud.requireScope(scope);
        State after=state(db,scope);
        long now=System.currentTimeMillis();
        boolean baseline=gen>0&&before.active==gen&&before.completedAt>0&&before.completedAt<=now&&
            after.active==gen&&after.intakeRevision==before.intakeRevision&&paths.size()<=50000;
        boolean complete=baseline&&before.building==0&&after.building==0&&before.error.isEmpty()&&after.error.isEmpty();
        // Freshness is independently measured from directory checks, not
        // an initial-completion timestamp that must never reset the index.
        boolean fresh=complete&&android.database.DatabaseUtils.longForQuery(db,
            "SELECT COUNT(*) FROM directory_checks WHERE scope=? AND (checked_at<? OR checked_at>?)",
            new String[]{scope,Long.toString(now-REFRESH_MS),Long.toString(now)})==0;
        if(paths.size()>50000)paths.remove(paths.size()-1);
        return new DestinationFolders(java.util.Collections.unmodifiableList(paths),complete,baseline,fresh);
    }
    /** Indexed candidate locations for one exact provider folder identity.
     * These are hints only; the caller must independently verify the live ID.
     * The provider identity index makes relocation a targeted lookup rather
     * than a new recursive Library scan. */
    public java.util.List<String> folderPathsForIdentity(String expectedScope,long folderId)throws java.io.IOException{
        if(folderId<=0||expectedScope==null||expectedScope.isEmpty()||!expectedScope.equals(connectedScope()))
            throw new java.io.IOException("Invalid destination identity scope");
        cloud.requireScope(expectedScope);
        SQLiteDatabase db=getReadableDatabase();State snapshot=state(db,expectedScope);
        java.util.LinkedHashSet<String> paths=new java.util.LinkedHashSet<>();
        for(int generation:new int[]{snapshot.active,snapshot.building}){
            if(generation<=0)continue;
            try(Cursor c=db.rawQuery("SELECT path FROM objects WHERE scope=? AND generation=? AND fs_id=? AND folder=1 ORDER BY path",
                new String[]{expectedScope,Integer.toString(generation),Long.toString(folderId)})){
                while(c.moveToNext()){
                    if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Destination lookup cancelled");
                    paths.add(c.getString(0));
                }
            }
        }
        cloud.requireScope(expectedScope);
        return new java.util.ArrayList<>(paths);
    }
    /** Metadata snapshot, never opens file contents. */
    public SQLiteDatabase metadata(){return getReadableDatabase();}
    public String currentScope(){return connectedScope();}
    public int currentGeneration(){
        String scope=connectedScope();
        if(scope.isEmpty())return 0;
        State state=state(getReadableDatabase(),scope);
        return state.active>0?state.active:state.building;
    }
    private static final class Suspect {
        final String path;final long sourceRevision;final int attempts;
        Suspect(Cursor row){path=row.getString(0);sourceRevision=row.getLong(1);attempts=row.getInt(2);}
    }
    /** A listing miss by itself is not a deletion. Confirm exact absence
     * separately and only then retire the catalogue location. A positive
     * observation or concurrent revision change invalidates this evidence. */
    private void verifySuspectLocations(SQLiteDatabase db,FgTeraboxClient scoped,String scope,int gen,
            java.util.function.BooleanSupplier keepGoing,long deadline)throws Exception{
        ArrayList<Suspect> candidates=new ArrayList<>();
        try(Cursor rows=db.rawQuery("SELECT s.path,s.source_revision,s.attempts FROM suspect_locations s "+
            "JOIN objects o ON o.scope=s.scope AND o.generation=s.generation AND o.path=s.path AND o.intake_revision=s.source_revision "+
            "WHERE s.scope=? AND s.generation=? AND s.retry_at<=? ORDER BY s.retry_at,s.path LIMIT 4",
            new String[]{scope,Integer.toString(gen),Long.toString(System.currentTimeMillis())})){
            while(rows.moveToNext())candidates.add(new Suspect(rows));
        }
        for(Suspect candidate:candidates){
            if(SystemClock.elapsedRealtime()>=deadline)return;
            if(!keepGoing.getAsBoolean()||Thread.currentThread().isInterrupted())
                throw new java.io.InterruptedIOException("Catalogue verification interrupted");
            FgTeraboxClient.PathPresence presence=scoped.probePathPresence(scope,candidate.path);
            scoped.requireScope(scope);
            boolean removed=false;
            boolean restored=false;
            db.beginTransactionNonExclusive();
            try{
                if(state(db,scope).active!=gen){db.setTransactionSuccessful();return;}
                String[] args={scope,Integer.toString(gen),candidate.path,Long.toString(candidate.sourceRevision)};
                boolean current;
                try(Cursor match=db.rawQuery("SELECT 1 FROM suspect_locations s JOIN objects o ON o.scope=s.scope AND o.generation=s.generation "+
                    "AND o.path=s.path AND o.intake_revision=s.source_revision WHERE s.scope=? AND s.generation=? AND s.path=? AND s.source_revision=?",
                    args)){current=match.moveToFirst();}
                if(current){
                    if(presence==FgTeraboxClient.PathPresence.ABSENT){
                        // This changes only local metadata and emits a
                        // history event. Never deletes a provider file.
                        retireLocation(db,scope,gen,candidate.path);
                        removed=true;
                    }else if(presence==FgTeraboxClient.PathPresence.PRESENT){
                        restored=db.delete("suspect_locations","scope=? AND generation=? AND path=? AND source_revision=?",args)>0;
                    }else{
                        long delay=Math.min(24L*60*60*1000L,5L*60*1000L*(1L<<Math.min(candidate.attempts,8)));
                        db.execSQL("UPDATE suspect_locations SET attempts=?,retry_at=? WHERE scope=? AND generation=? AND path=? AND source_revision=?",
                            new Object[]{Math.min(candidate.attempts+1,30),System.currentTimeMillis()+delay,
                                scope,gen,candidate.path,candidate.sourceRevision});
                    }
                }
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            if(removed||restored)notifyCatalogueChanged();
        }
    }

    /** Indexable binary path-prefix range; '/' is immediately before '0'. */
    private static final String LOCATION_RANGE="(path=? OR (path>=? AND path<?))";
    private static void archiveLocation(SQLiteDatabase db,String scope,int gen,String path,long revision){
        db.execSQL("INSERT OR IGNORE INTO removed_objects(scope,generation,path,name,parent,kind,size,modified,fs_id,checksum,source_revision,removal_revision,marked) "+
            "SELECT scope,generation,path,name,parent,kind,size,modified,fs_id,checksum,intake_revision,?,COALESCE((SELECT marked FROM preview_marks m WHERE m.scope=objects.scope AND m.path=objects.path),0) "+
            "FROM objects WHERE scope=? AND generation=? AND "+LOCATION_RANGE,
            new Object[]{revision,scope,gen,path,path+"/",path+"0"});
    }
    private static void retireLocation(SQLiteDatabase db,String scope,int gen,String path){
        long revision=advanceRevision(db,scope);
        archiveLocation(db,scope,gen,path,revision);
        String[] scoped={scope,Integer.toString(gen),path,path+"/",path+"0"};
        String[] unversioned={scope,path,path+"/",path+"0"};
        String where="scope=? AND generation=? AND "+LOCATION_RANGE;
        int removed=db.delete("objects",where,scoped);
        db.delete("pending",where,scoped);
        db.delete("suspect_locations",where,scoped);
        db.delete("preview_marks","scope=? AND "+LOCATION_RANGE,unversioned);
        db.delete("directory_checks","scope=? AND "+LOCATION_RANGE,unversioned);
        db.delete("scan_seen","scope=? AND generation=? AND (parent=? OR (parent>=? AND parent<?))",scoped);
        db.delete("scan_seen","scope=? AND generation=? AND parent=? AND path=?",
            new String[]{scope,Integer.toString(gen),parentPath(path),path});
        db.execSQL("UPDATE accounts SET indexed=MAX(0,indexed-?) WHERE scope=?",new Object[]{removed,scope});
        db.execSQL("INSERT OR IGNORE INTO catalogue_removals(scope) VALUES(?)",new Object[]{scope});
        db.execSQL("UPDATE catalogue_removals SET removed=removed+? WHERE scope=?",new Object[]{removed,scope});
    }
    /** A single-file receipt must not retire an unrelated replacement or
     * transplant a newly indexed folder tree with the same old path. */
    public void noteFileDeparture(String scope,String path,long fsId,long size,String md5)throws java.io.IOException{
        if(fsId<=0||size<=0||md5==null||path==null||!path.startsWith("/")||path.endsWith("/")||
                scope==null||!scope.equals(connectedScope()))throw new java.io.IOException("Cloud identity changed");
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransactionNonExclusive();
        try{
            State latest=state(db,scope);
            int gen=latest.active>0?latest.active:latest.building;
            if(gen>0){
                String[] args={scope,Integer.toString(gen),path,Long.toString(fsId),Long.toString(size),md5,path+"/",path+"0"};
                if(android.database.DatabaseUtils.longForQuery(db,
                    "SELECT count(*) FROM objects o WHERE o.scope=? AND o.generation=? AND o.path=? AND "+
                    "o.folder=0 AND o.fs_id=? AND o.size=? AND (o.checksum IS NULL OR o.checksum='' OR o.checksum=?) "+
                    "AND NOT EXISTS (SELECT 1 FROM objects child WHERE "+
                    "child.scope=o.scope AND child.generation=o.generation AND child.path>=? AND child.path<?)",args)==1)
                    retireLocation(db,scope,gen,path);
                invalidateDirectory(db,scope,gen,parentPath(path));
            }
            cloud.requireScope(scope);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        notifyCatalogueChanged();
    }
    /** Provider-acknowledged policy departure, fenced by the selected
     * modification clock as well as identity/content. A known moved or
     * restored same-ID observation must not retire that current object. */
    public boolean noteFileDepartureRevision(String scope,String path,long fsId,long size,String md5,long modified)throws java.io.IOException{
        if(fsId<=0||size<=0||modified<=0||md5==null||!md5.matches("[0-9a-f]{32}")||path==null||
            !path.startsWith("/")||path.endsWith("/")||scope==null||!scope.equals(connectedScope()))
            throw new java.io.IOException("Cloud identity changed");
        SQLiteDatabase db=getWritableDatabase();boolean exact=true;
        db.beginTransactionNonExclusive();
        try{
            State latest=state(db,scope);int gen=latest.active>0?latest.active:latest.building;
            if(gen>0){
                String[] identity={scope,Integer.toString(gen),Long.toString(fsId)};
                try(Cursor rows=db.rawQuery("SELECT path,size,modified,checksum,folder FROM objects WHERE scope=? AND generation=? AND fs_id=?",identity)){
                    int count=0;
                    while(rows.moveToNext()){
                        count++;
                        String checksum=rows.getString(3);
                        if(count>1||!path.equals(rows.getString(0))||rows.getLong(1)!=size||rows.getLong(2)!=modified||
                            (checksum!=null&&!checksum.isEmpty()&&!md5.equalsIgnoreCase(checksum))||rows.getInt(4)!=0){exact=false;break;}
                    }
                }
                if(exact&&android.database.DatabaseUtils.longForQuery(db,
                    "SELECT count(*) FROM objects WHERE scope=? AND generation=? AND path=? AND fs_id=?",
                    new String[]{scope,Integer.toString(gen),path,Long.toString(fsId)})==1){
                    if(android.database.DatabaseUtils.longForQuery(db,
                        "SELECT count(*) FROM objects WHERE scope=? AND generation=? AND path>=? AND path<?",
                        new String[]{scope,Integer.toString(gen),path+"/",path+"0"})>0)exact=false;
                    else retireLocation(db,scope,gen,path);
                }
                invalidateDirectory(db,scope,gen,parentPath(path));
            }
            cloud.requireScope(scope);db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        notifyCatalogueChanged();return exact;
    }
    /** Keep recursive search accurate after a confirmed owner operation. */
    public void noteDeleted(String expectedScope,String oldPath){
        if(expectedScope==null||!expectedScope.equals(connectedScope()))return;
        if(oldPath==null||"/".equals(oldPath)||!oldPath.startsWith("/"))return;
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransactionNonExclusive();
        try{
            State latest=state(db,expectedScope);
            int gen=latest.active>0?latest.active:latest.building;
            if(gen>0){
                retireLocation(db,expectedScope,gen,oldPath);
                invalidateDirectory(db,expectedScope,gen,parentPath(oldPath));
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        notifyCatalogueChanged();
    }
    /** Update cloud folder descendants without leaving old indexed paths behind. */
    public void noteMoved(String expectedScope,String oldPath,String newPath){
        if(expectedScope==null||!expectedScope.equals(connectedScope()))return;
        if(oldPath==null||newPath==null||"/".equals(oldPath)||
           !oldPath.startsWith("/")||!newPath.startsWith("/"))return;
        SQLiteDatabase db=getWritableDatabase();
        String parent=newPath.substring(0,newPath.lastIndexOf('/'));
        if(parent.isEmpty())parent="/";
        String name=newPath.substring(newPath.lastIndexOf('/')+1);
        String childWhere="scope=? AND substr(path,1,length(?))=? AND "+
            "substr(path,length(?)+1,1)='/'";
        db.beginTransactionNonExclusive();
        try{
            State latest=state(db,expectedScope);
            if(latest.active<=0&&latest.building<=0){db.setTransactionSuccessful();return;}
            int gen=latest.active>0?latest.active:latest.building;
            if(oldPath.equals(newPath)||newPath.startsWith(oldPath+"/")||oldPath.startsWith(newPath+"/")){
                db.setTransactionSuccessful();return;
            }
            // Fresh observations can already contain the target. Avoid
            // UNIQUE violations or replacing unrelated recognition history.
            boolean collision=android.database.DatabaseUtils.longForQuery(db,
                "SELECT COUNT(*) FROM objects WHERE scope=? AND generation=? AND "+LOCATION_RANGE,
                new String[]{expectedScope,Integer.toString(gen),newPath,newPath+"/",newPath+"0"})>0;
            if(collision){
                retireLocation(db,expectedScope,gen,oldPath);
                invalidateDirectory(db,expectedScope,gen,parentPath(oldPath));
                invalidateDirectory(db,expectedScope,gen,parent);
                db.setTransactionSuccessful();
                return;
            }
            long revision=advanceRevision(db,expectedScope);
            // Old paths are no longer live, even when a rename changes an
            // image extension or its legacy provider identity is unknown.
            archiveLocation(db,expectedScope,gen,oldPath,revision);
            db.delete("suspect_locations","scope=? AND generation=? AND "+LOCATION_RANGE,
                new String[]{expectedScope,Integer.toString(gen),oldPath,oldPath+"/",oldPath+"0"});
            // SQL expressions use original row values; descendants first
            // avoids temporarily hiding them behind a renamed parent.
            db.execSQL("UPDATE objects SET "+
                "path=? || substr(path,length(?)+1),"+
                "parent=CASE WHEN parent=? THEN ? ELSE "+
                "? || substr(parent,length(?)+1) END,intake_revision=? WHERE "+childWhere+" AND generation=?",
                new Object[]{newPath,oldPath,oldPath,newPath,
                    newPath,oldPath,revision,expectedScope,oldPath,oldPath,oldPath,gen});
            db.execSQL("UPDATE objects SET path=?,parent=?,name=?,needle=?,intake_revision=?,listing_rank=-1 "+
                "WHERE scope=? AND path=? AND generation=?",
                new Object[]{newPath,parent,name,name.toLowerCase(Locale.ROOT),revision,
                    expectedScope,oldPath,gen});
            // A rename can change a file extension. Preserve its provider
            // identity, but don't retain an obsolete media classification.
            db.execSQL("UPDATE objects SET kind=CASE WHEN folder=1 THEN 'folder' ELSE ? END WHERE scope=? AND path=? AND generation=?",
                new Object[]{category(name),expectedScope,newPath,gen});
            db.execSQL("INSERT OR IGNORE INTO preview_marks(scope,path,marked) SELECT scope,? || substr(path,length(?)+1),marked "+
                "FROM preview_marks WHERE scope=? AND "+LOCATION_RANGE,
                new Object[]{newPath,oldPath,expectedScope,oldPath,oldPath+"/",oldPath+"0"});
            db.delete("preview_marks","scope=? AND "+LOCATION_RANGE,
                new String[]{expectedScope,oldPath,oldPath+"/",oldPath+"0"});
            db.execSQL("INSERT OR IGNORE INTO pending(scope,generation,path,page,epoch) "+
                "SELECT scope,generation,? || substr(path,length(?)+1),1,epoch+1 FROM pending "+
                "WHERE scope=? AND generation=? AND "+LOCATION_RANGE,
                new Object[]{newPath,oldPath,expectedScope,gen,oldPath,oldPath+"/",oldPath+"0"});
            db.delete("pending","scope=? AND generation=? AND "+LOCATION_RANGE,
                new String[]{expectedScope,Integer.toString(gen),oldPath,oldPath+"/",oldPath+"0"});
            db.execSQL("INSERT OR IGNORE INTO directory_checks(scope,path,checked_at,delta_at,delta_watermark) "+
                "SELECT scope,? || substr(path,length(?)+1),checked_at,delta_at,delta_watermark FROM directory_checks WHERE scope=? AND "+LOCATION_RANGE,
                new Object[]{newPath,oldPath,expectedScope,oldPath,oldPath+"/",oldPath+"0"});
            db.delete("directory_checks","scope=? AND "+LOCATION_RANGE,
                new String[]{expectedScope,oldPath,oldPath+"/",oldPath+"0"});
            db.execSQL("DELETE FROM scan_seen WHERE scope=? AND (parent=? OR substr(parent,1,length(?)+1)=? || '/')",
                new Object[]{expectedScope,oldPath,oldPath,oldPath});
            db.execSQL("UPDATE pending SET page=1,epoch=epoch+1 WHERE scope=? AND (path=? OR substr(path,1,length(?)+1)=? || '/')",
                new Object[]{expectedScope,newPath,newPath,newPath});
            invalidateDirectory(db,expectedScope,gen,parentPath(oldPath));
            if(!parentPath(oldPath).equals(parent))invalidateDirectory(db,expectedScope,gen,parent);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        notifyCatalogueChanged();
    }
    @Override public synchronized void close(){
        closed=true;
        cancelPendingQuery();
        for(ScheduledFuture<?> task:scheduledRetries.values())task.cancel(false);
        scheduledRetries.clear();
        scanner.shutdownNow();queries.shutdownNow();
        super.close();
    }
    /** Refresh is not permission to discard durable metadata. */
    public void clear(){ensure(true);}
}
