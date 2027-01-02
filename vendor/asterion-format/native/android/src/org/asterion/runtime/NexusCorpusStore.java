package org.asterion.runtime;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteFullException;
import android.os.Build;
import android.os.CancellationSignal;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Durable, disposable metadata/cursor replica and exact canonical outbox.
 * It never allocates canonical identities or owns independently editable
 * canonical facts, and stores no original media. All updates are snapshot
 * pages or receipts returned by the one configured authority. */
public final class NexusCorpusStore implements Closeable {
    private static final long JOURNAL_HEADER_RESERVE=2L*65536;
    private static final long PLATFORM_DB_WORKSPACE=16L<<20;
    private static final long MAX_PROJECTED_SOURCE_BYTES=2L<<20;
    private static final long ROLLBACK_MAGIC=0xd9d505f920a163d7L;
    private static final Set<File> OWNED_PATHS=new HashSet<>();
    private final SQLiteDatabase db;
    private final File databaseFile,journalFile;
    private final RandomAccessFile ownership;
    private final ForeignMemory.Lease workspace;
    private final long maximumBytes,maximumPages,pageSize;
    private boolean closed;

    public NexusCorpusStore(Context context,File file,long maximumBytes)throws IOException {
        NexusCorpusClient.require(file!=null&&maximumBytes>JOURNAL_HEADER_RESERVE,
            "E_RESOURCE_EXHAUSTED: metadata grant cannot hold a rollback header");
        this.maximumBytes=maximumBytes;
        databaseFile=file.getCanonicalFile();
        journalFile=sidecar("-journal");
        // All writers through this dedicated store share the same lifetime lock.
        // Leave the zero-byte lock inode in place to avoid two locks after unlink.
        // On POSIX, closing a second descriptor for an already locked inode
        // can drop this process's lock. Reject duplicate local opens first.
        synchronized(OWNED_PATHS){
            NexusCorpusClient.require(OWNED_PATHS.add(databaseFile),"E_CONFLICT: metadata store is already owned");
        }
        SQLiteDatabase opened=null;
        RandomAccessFile owner=null;
        ForeignMemory.Lease reserved=null;
        try{
            reserved=ForeignMemory.reserve(PLATFORM_DB_WORKSPACE);
            workspace=reserved;
            owner=new RandomAccessFile(sidecar(".asterion-owner"),"rw");
            ownership=owner;
            FileLock lock=ownership.getChannel().tryLock();
            NexusCorpusClient.require(lock!=null,"E_CONFLICT: metadata store is already owned");
            checkExistingFiles();
            // The helper would run schema transactions before imposing the cap.
            // No localized-collator metadata writes or auto-delete-on-corruption
            // may precede admission. This file is not a shared Library database.
            int flags=SQLiteDatabase.CREATE_IF_NECESSARY|SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            android.database.DatabaseErrorHandler preserve=database->{
                throw new IllegalStateException("E_INTEGRITY: preserve corrupt metadata for recovery");
            };
            if(Build.VERSION.SDK_INT>=28){
                opened=SQLiteDatabase.openDatabase(databaseFile,new SQLiteDatabase.OpenParams.Builder()
                    .setOpenFlags(flags).setJournalMode("DELETE").setSynchronousMode("EXTRA")
                    .setErrorHandler(preserve).build());
            }else{
                opened=SQLiteDatabase.openDatabase(databaseFile.getPath(),null,flags,preserve);
                opened.disableWriteAheadLogging();
                opened.execSQL("PRAGMA synchronous=EXTRA");
            }
            requireDeleteJournal(opened);
            // EXTRA also synchronizes the directory after DELETE-mode journal
            // removal; a successful outbox save must not restore on power loss
            // merely because the journal deletion was not persistent.
            opened.setForeignKeyConstraintsEnabled(true);
            opened.setMaxSqlCacheSize(32);
            opened.execSQL("PRAGMA cache_size=-2048");
            try(Cursor mmap=opened.rawQuery("PRAGMA mmap_size=0",null)){
                if(mmap.moveToFirst())NexusCorpusClient.require(mmap.getLong(0)==0,"E_CAPABILITY: metadata store failed to disable mapped pages");
            }
            pageSize=scalar(opened,"PRAGMA page_size");
            maximumPages=admittedPages(maximumBytes,pageSize);
            db=opened;
            beginStorageTransaction();
            try{
                int version=db.getVersion();
                if(version==0)createSchema(db);
                else if(version!=11)upgradeSchema(db,version);
                if(version!=11)db.setVersion(11);
                checkStorage();
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }catch(IOException|RuntimeException|Error error){
            if(opened!=null)try{opened.close();}catch(RuntimeException close){error.addSuppressed(close);}
            if(owner!=null)try{owner.close();}catch(IOException close){error.addSuppressed(close);}
            if(reserved!=null)reserved.close();
            releasePath();
            if(error instanceof Error)throw (Error)error;
            if(error instanceof IOException)throw (IOException)error;
            if(error instanceof SQLiteFullException)throw new IOException(
                "E_RESOURCE_EXHAUSTED: metadata schema and rollback cannot fit the admitted pager ceiling",error);
            throw storageFailure("E_STORAGE: open bounded corpus metadata",error);
        }
    }

    private static void createSchema(SQLiteDatabase database){
        database.execSQL("CREATE TABLE snapshots(id TEXT PRIMARY KEY,pin TEXT NOT NULL,query_digest TEXT NOT NULL,asset_cursor TEXT,asset_count INTEGER NOT NULL DEFAULT 0,asset_complete INTEGER NOT NULL DEFAULT 0,taxonomy_cursor TEXT,taxonomy_count INTEGER NOT NULL DEFAULT 0,taxonomy_complete INTEGER NOT NULL DEFAULT 0,taxonomy_header TEXT)");
        database.execSQL("CREATE TABLE assets(snapshot TEXT NOT NULL,id TEXT NOT NULL,ordinal INTEGER NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(snapshot,id),UNIQUE(snapshot,ordinal))");
        database.execSQL("CREATE TABLE taxonomy(snapshot TEXT NOT NULL,namespace TEXT NOT NULL,id TEXT NOT NULL,ordinal INTEGER NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(snapshot,namespace,id),UNIQUE(snapshot,ordinal))");
        database.execSQL("CREATE TABLE mutations(id TEXT PRIMARY KEY,digest TEXT NOT NULL,request TEXT NOT NULL,state TEXT NOT NULL,response TEXT)");
        database.execSQL("CREATE TABLE prepared(snapshot TEXT NOT NULL,asset TEXT NOT NULL,recipe TEXT NOT NULL,source_revision TEXT NOT NULL,observation TEXT NOT NULL,PRIMARY KEY(snapshot,asset,recipe))");
        createObservedTables(database);
        createObservedAdmissions(database);
        createVerificationFrontier(database);
        createObservedQueryBindings(database);
        createObservedCounts(database);
        createArtworkPartitions(database);
    }

    private static void upgradeSchema(SQLiteDatabase database,int oldVersion){
        if(oldVersion<1||oldVersion>10)throw new IllegalStateException("E_UNSUPPORTED: explicit metadata schema migration required");
        if(oldVersion==1)createObservedTables(database);
        if(oldVersion<3)createObservedAdmissions(database);
        if(oldVersion<4)createVerificationFrontier(database);
        if(oldVersion<5)createObservedQueryBindings(database);
        if(oldVersion<6)createObservedCounts(database);
        if(oldVersion==7)database.execSQL("ALTER TABLE artwork_partition_batches ADD COLUMN deferred_count INTEGER NOT NULL DEFAULT 0");
        createArtworkPartitions(database);
    }

    /** E01 may derive independently audited partitions from one already
     * verified population. Three real provider snapshot leases are retained;
     * each admitted selection contains only its actual partition members. */
    private static void createArtworkPartitions(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS artwork_partition_batches(run TEXT NOT NULL,plan TEXT NOT NULL,parent_snapshot TEXT NOT NULL,parent_digest TEXT NOT NULL,population INTEGER NOT NULL,next_selected INTEGER NOT NULL DEFAULT 0,complete INTEGER NOT NULL DEFAULT 0,deferred_count INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(run,plan),FOREIGN KEY(run,parent_snapshot) REFERENCES observed_admissions(run,snapshot) ON DELETE CASCADE)");
        db.execSQL("CREATE TABLE IF NOT EXISTS artwork_partition_roles(run TEXT NOT NULL,plan TEXT NOT NULL,role TEXT NOT NULL CHECK(role IN ('construction','development','sealed')),snapshot TEXT NOT NULL,PRIMARY KEY(run,snapshot),UNIQUE(run,plan,role),FOREIGN KEY(run,plan) REFERENCES artwork_partition_batches(run,plan) ON DELETE CASCADE,FOREIGN KEY(run,snapshot) REFERENCES observed_admissions(run,snapshot) ON DELETE CASCADE)");
        db.execSQL("CREATE TABLE IF NOT EXISTS artwork_partition_deferred(run TEXT NOT NULL,plan TEXT NOT NULL,ordinal INTEGER NOT NULL,asset TEXT NOT NULL,PRIMARY KEY(run,plan,ordinal),UNIQUE(run,plan,asset),FOREIGN KEY(run,plan) REFERENCES artwork_partition_batches(run,plan) ON DELETE CASCADE)");
        db.execSQL("CREATE TABLE IF NOT EXISTS artwork_partition_incremental(run TEXT NOT NULL,plan TEXT NOT NULL,prior TEXT NOT NULL,fresh_count INTEGER NOT NULL DEFAULT 0,replay_offset INTEGER NOT NULL,PRIMARY KEY(run,plan),FOREIGN KEY(run,plan) REFERENCES artwork_partition_batches(run,plan) ON DELETE CASCADE)");
        db.execSQL("CREATE TABLE IF NOT EXISTS artwork_partition_source(run TEXT NOT NULL,plan TEXT NOT NULL,selection TEXT NOT NULL,excluded_count INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(run,plan),FOREIGN KEY(run,plan) REFERENCES artwork_partition_batches(run,plan) ON DELETE CASCADE)");
        db.execSQL("CREATE TABLE IF NOT EXISTS artwork_partition_ranked_replay(run TEXT NOT NULL,plan TEXT NOT NULL,ordinal INTEGER NOT NULL,score REAL NOT NULL,tie INTEGER NOT NULL,processed INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(run,plan,ordinal),FOREIGN KEY(run,plan) REFERENCES artwork_partition_batches(run,plan) ON DELETE CASCADE)");
        db.execSQL("CREATE INDEX IF NOT EXISTS artwork_partition_ranked_frontier ON artwork_partition_ranked_replay(run,plan,processed,score DESC,tie)");
    }
    private long deferredArtworkCount(String inventory,String plan){
        try(Cursor row=db.rawQuery("SELECT COUNT(*) FROM artwork_partition_deferred WHERE run=? AND plan=?",new String[]{inventory,plan})){
            if(!row.moveToFirst())throw new IllegalStateException("E_INTEGRITY: Artwork deferred census");
            return row.getLong(0);
        }
    }
    private static boolean artworkGroupingComplete(JSONObject asset){
        JSONObject provenance=asset.optJSONObject("provenance");JSONArray groups=asset.optJSONArray("groups");
        if(provenance==null||provenance.optString("sourceWork").trim().isEmpty()||groups==null||groups.length()==0)return false;
        for(int i=0;i<groups.length();i++)if(!(groups.opt(i) instanceof String)||groups.optString(i).trim().isEmpty())return false;
        return true;
    }
    /** Actual provider-relative parent paths, not a content classifier. Defaults
     * are editable; an explicit folder includes every descendant irrespective
     * of category names. Never train from outside the selected population. */
    public static boolean artworkFolderMatches(JSONObject asset,JSONObject selection)throws Exception{
        if(selection==null)return true;
        String kind=selection.getString("kind");
        // Geometry starts from its exact original-model admission, not an
        // Artwork/Cosplay folder. Role eligibility is separately witnessed.
        if("geometry-curriculum".equals(kind)||"geometry-role".equals(kind)){
            JSONArray originals=selection.optJSONArray("labOriginals");
            if(originals==null)return true;
            String sha=asset.getString("originalSha256");
            for(int i=0;i<originals.length();i++)if(sha.equals(originals.getString(i)))return true;
            return false;
        }
        if("visual-local-laboratory".equals(kind)||"sound-local-laboratory".equals(kind)){
            JSONObject metadata=asset.optJSONObject("metadata");
            if(metadata==null||!("sound-local-laboratory".equals(kind)?"nexus-neutral-sound-laboratory":"nexus-neutral-visual-laboratory").equals(metadata.optString("sourceKind")))return false;
            JSONArray originals=selection.getJSONArray("labOriginals");String sha=asset.getString("originalSha256");
            for(int i=0;i<originals.length();i++)if(sha.equals(originals.getString(i)))return true;
            return false;
        }
        if("sound-curriculum".equals(kind)){JSONObject metadata=asset.optJSONObject("metadata");
            if(metadata!=null&&"nexus-neutral-sound-laboratory".equals(metadata.optString("sourceKind")))return false;
            String mime=asset.optString("mime",asset.optString("originalMime",""));
            return mime.startsWith("audio/")||mime.equals("application/ogg")||mime.equals("application/x-flac");}
        if("writing-curriculum".equals(kind)){String mime=asset.optString("mime",asset.optString("originalMime",""));
            return mime.equals("text/plain")||mime.equals("text/markdown")||mime.equals("application/epub+zip");}
        if("animation-curriculum".equals(kind)){String mime=asset.optString("mime",asset.optString("originalMime",""));
            return mime.startsWith("video/")||mime.equals("image/gif")||mime.equals("image/apng");}
        JSONObject metadata=asset.optJSONObject("metadata");
        if(metadata==null||!"terabox".equals(metadata.optString("sourceKind")))return false;
        String path=metadata.optString("relativePath");
        if(path.isEmpty())return false;
        String[] parts=path.split("/");
        if(parts.length<2)return false;
        if("folder".equals(kind)){
            String folder=selection.getString("path");
            NexusCorpusClient.require(folder.startsWith("/")&&!folder.endsWith("/")&&!folder.contains("//"),"E_SCOPE: exact selected Library folder");
            return ("/"+path).startsWith(folder+"/");
        }
        NexusCorpusClient.require("category".equals(kind),"E_SCOPE: selected Artwork population");
        String expected=selection.getString("name");
        NexusCorpusClient.require(!expected.isEmpty()&&!expected.contains("/"),"E_SCOPE: default Library folder name");
        String nearest=null;
        for(int i=0;i<parts.length-1;i++){
            if(parts[i].equalsIgnoreCase("Artwork")||parts[i].equalsIgnoreCase("Cosplay"))nearest=parts[i];
        }
        return nearest!=null&&nearest.equalsIgnoreCase(expected);
    }
    private long excludedArtworkCount(String inventory,String plan){
        try(Cursor row=db.rawQuery("SELECT excluded_count FROM artwork_partition_source WHERE run=? AND plan=?",new String[]{inventory,plan})){
            return row.moveToFirst()?row.getLong(0):0L;
        }
    }
    private JSONObject artworkPartition(String inventory,String snapshotId)throws Exception{
        try(Cursor row=db.rawQuery("SELECT r.plan,r.role,b.parent_snapshot,b.parent_digest,b.population,b.complete,b.deferred_count FROM artwork_partition_roles r JOIN artwork_partition_batches b ON b.run=r.run AND b.plan=r.plan WHERE r.run=? AND r.snapshot=?",new String[]{inventory,snapshotId})){
            if(!row.moveToFirst())return null;
            JSONObject proof=new JSONObject().put("plan",row.getString(0)).put("role",row.getString(1)).put("parentSnapshot",row.getString(2))
                .put("parentDigest",row.getString(3)).put("population",row.getLong(4)).put("complete",row.getInt(5)!=0);
            long deferred=row.getLong(6);
            if(deferred>0)proof.put("deferredCount",deferred);
            try(Cursor inc=db.rawQuery("SELECT prior,fresh_count,replay_offset FROM artwork_partition_incremental WHERE run=? AND plan=?",new String[]{inventory,row.getString(0)})){
                if(inc.moveToFirst())proof.put("incrementalParent",new JSONObject(inc.getString(0))).put("freshConstructionCount",inc.getLong(1)).put("replayOffset",inc.getLong(2));
            }
            try(Cursor source=db.rawQuery("SELECT selection,excluded_count FROM artwork_partition_source WHERE run=? AND plan=?",new String[]{inventory,row.getString(0)})){
                if(source.moveToFirst())proof.put("sourceSelection",new JSONObject(source.getString(0))).put("excludedCount",source.getLong(1));
            }
            return proof;
        }
    }
    private static void createObservedCounts(SQLiteDatabase db){
        // Backfill once, in the same bounded schema transaction. The existing
        // (run,state,ordinal) index supplies GROUP BY order without a sort.
        // Subsequently even a per-page progress check reads at most six rows.
        db.execSQL("CREATE TABLE observed_counts(run TEXT NOT NULL,state TEXT NOT NULL CHECK(state IN ('excluded-by-mime-policy','unrequested','unavailable','pending','verified','failed')),population INTEGER NOT NULL CHECK(typeof(population)='integer' AND population>=0),PRIMARY KEY(run,state),FOREIGN KEY(run) REFERENCES observed_runs(id) ON DELETE CASCADE)");
        db.execSQL("INSERT INTO observed_counts(run,state,population) SELECT run,state,COUNT(*) FROM observed_assets INDEXED BY observed_work GROUP BY run,state");
        db.execSQL("CREATE TRIGGER observed_count_insert AFTER INSERT ON observed_assets BEGIN "
            +"INSERT OR IGNORE INTO observed_counts VALUES(NEW.run,NEW.state,0); "
            +"UPDATE observed_counts SET population=population+1 WHERE run=NEW.run AND state=NEW.state; "
            +"SELECT CASE WHEN changes()!=1 THEN RAISE(ABORT,'invalid observed insert counter') END; END");
        db.execSQL("CREATE TRIGGER observed_count_update AFTER UPDATE OF state ON observed_assets WHEN OLD.state<>NEW.state BEGIN "
            +"UPDATE observed_counts SET population=population-1 WHERE run=OLD.run AND state=OLD.state; "
            +"SELECT CASE WHEN changes()!=1 THEN RAISE(ABORT,'missing observed state counter') END; "
            +"INSERT OR IGNORE INTO observed_counts VALUES(NEW.run,NEW.state,0); "
            +"UPDATE observed_counts SET population=population+1 WHERE run=NEW.run AND state=NEW.state; "
            +"SELECT CASE WHEN changes()!=1 THEN RAISE(ABORT,'invalid observed state counter') END; END");
        db.execSQL("CREATE TRIGGER observed_count_delete AFTER DELETE ON observed_assets BEGIN "
            +"UPDATE observed_counts SET population=population-1 WHERE run=OLD.run AND state=OLD.state; END");
    }

    static JSONObject observedCounts(SQLiteDatabase db,String id,long expected)throws Exception{
        JSONObject counts=new JSONObject();
        long total=0;
        try(Cursor c=db.rawQuery("SELECT state,population FROM observed_counts WHERE run=?",new String[]{id})){
            while(c.moveToNext()){
                long count=c.getLong(1);
                total=Math.addExact(total,count);
                if(count>0)counts.put(c.getString(0),count);
            }
        }
        NexusCorpusClient.require(total==expected,"E_INTEGRITY: observed state counts do not match the retained frontier");
        return counts;
    }

    private void releasePath(){synchronized(OWNED_PATHS){OWNED_PATHS.remove(databaseFile);}}

    private File sidecar(String suffix){return new File(databaseFile.getPath()+suffix);}

    // One main database; no ATTACH, SAVEPOINT, VACUUM, page-size change or WAL.
    // With cache spill disabled, DELETE/EXTRA rollback has one sector header
    // and at most one original image per original page (page no. + checksum).
    // Two maximum SQLite sectors reserve header and alignment conservatively.
    static long admittedPages(long grant,long page)throws IOException{
        NexusCorpusClient.require(page>=512&&page<=65536&&(page&(page-1))==0,"E_INTEGRITY: invalid SQLite page size");
        long count=grant>JOURNAL_HEADER_RESERVE?(grant-JOURNAL_HEADER_RESERVE)/(2*page+8):0;
        NexusCorpusClient.require(count>0,"E_RESOURCE_EXHAUSTED: metadata grant cannot hold a page and rollback image");
        return count;
    }

    private static void requireDeleteJournal(SQLiteDatabase database)throws IOException{
        try(Cursor row=database.rawQuery("PRAGMA journal_mode=DELETE",null)){
            NexusCorpusClient.require(row.moveToFirst()&&"delete".equalsIgnoreCase(row.getString(0)),
                "E_UNSUPPORTED: metadata storage requires a single DELETE rollback journal");
        }
    }

    private void checkExistingFiles()throws IOException{
        NexusCorpusClient.require(!sidecar("-wal").exists()&&!sidecar("-shm").exists(),
            "E_UNSUPPORTED: preserve metadata WAL and recover it before bounded reopening");
        long main=databaseFile.length(),rollback=journalFile.length();
        if(main>=20)try(RandomAccessFile header=new RandomAccessFile(databaseFile,"r")){
            header.seek(18);
            NexusCorpusClient.require(header.readUnsignedByte()!=2&&header.readUnsignedByte()!=2,
                "E_UNSUPPORTED: metadata WAL format requires explicit recovery before reopening");
        }
        // A hot journal may restore an older, longer image. Admit that
        // footprint before the platform opens SQLite and performs recovery.
        if(rollback>=28)try(RandomAccessFile header=new RandomAccessFile(journalFile,"r")){
            if(header.readLong()==ROLLBACK_MAGIC){
                header.seek(16);
                long originalPages=Integer.toUnsignedLong(header.readInt());
                header.readInt();
                long originalPage=Integer.toUnsignedLong(header.readInt());
                NexusCorpusClient.require(originalPage>=512&&originalPage<=65536&&(originalPage&(originalPage-1))==0,
                    "E_INTEGRITY: invalid metadata rollback page geometry");
                main=Math.max(main,originalPages*originalPage);
            }
        }
        checkOverlap(main,rollback);
    }

    private void checkOverlap(long main,long rollback)throws IOException{
        NexusCorpusClient.require(main<=maximumBytes&&rollback<=maximumBytes-main,
            "E_RESOURCE_EXHAUSTED: metadata database plus rollback journal exceeds storage grant");
    }

    private static IOException storageFailure(String operation,Throwable error){
        if(error instanceof SQLiteFullException)return new IOException(
            "E_RESOURCE_EXHAUSTED: metadata and rollback pager ceiling reached",error);
        return new IOException(operation,error);
    }

    private void beginStorageTransaction()throws IOException{
        // A transaction pins the writable primary connection. Reapply these
        // connection-local settings to cover Android closing an idle connection.
        db.beginTransaction();
        boolean admitted=false;
        try{
            db.execSQL("PRAGMA cache_spill=OFF");
            db.execSQL("PRAGMA temp_store=MEMORY");
            NexusCorpusClient.require(scalar(db,"PRAGMA cache_spill")==0&&scalar(db,"PRAGMA synchronous")==3
                &&scalar(db,"PRAGMA temp_store")==2,
                "E_UNSUPPORTED: bounded metadata pager settings unavailable");
            long requestedMaximum=maximumPages*pageSize;
            long actualMaximum=db.setMaximumSize(requestedMaximum);
            NexusCorpusClient.require(actualMaximum<=requestedMaximum&&databaseFile.length()<=requestedMaximum,
                "E_RESOURCE_EXHAUSTED: retained metadata leaves insufficient rollback capacity");
            checkStorage();
            admitted=true;
        }finally{if(!admitted)db.endTransaction();}
    }

    private static void createObservedTables(SQLiteDatabase db){
        db.execSQL("CREATE TABLE observed_runs(id TEXT PRIMARY KEY,collection_id TEXT NOT NULL,collection_policy TEXT NOT NULL,authority_epoch TEXT NOT NULL,cursor TEXT,next_ordinal INTEGER NOT NULL DEFAULT 0,enumerated INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE observed_assets(run TEXT NOT NULL,asset TEXT NOT NULL,ordinal INTEGER NOT NULL,source_revision TEXT NOT NULL,payload TEXT NOT NULL,state TEXT NOT NULL,verification TEXT,PRIMARY KEY(run,asset),UNIQUE(run,ordinal),FOREIGN KEY(run) REFERENCES observed_runs(id) ON DELETE CASCADE)");
        db.execSQL("CREATE INDEX observed_work ON observed_assets(run,state,ordinal)");
    }

    private static void createVerificationFrontier(SQLiteDatabase db){
        db.execSQL("ALTER TABLE observed_runs ADD COLUMN last_poll_ordinal INTEGER NOT NULL DEFAULT -1");
        db.execSQL("ALTER TABLE observed_runs ADD COLUMN prefer_pending INTEGER NOT NULL DEFAULT 0");
    }

    private static void createObservedAdmissions(SQLiteDatabase db){
        db.execSQL("CREATE TABLE observed_admissions(run TEXT NOT NULL,snapshot TEXT NOT NULL,revision TEXT NOT NULL,next_observed INTEGER NOT NULL DEFAULT 0,selected_count INTEGER NOT NULL DEFAULT 0,chain TEXT NOT NULL,complete INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(run,snapshot),FOREIGN KEY(run) REFERENCES observed_runs(id) ON DELETE CASCADE,FOREIGN KEY(snapshot) REFERENCES snapshots(id) ON DELETE CASCADE)");
        db.execSQL("CREATE TABLE observed_selection(run TEXT NOT NULL,snapshot TEXT NOT NULL,ordinal INTEGER NOT NULL,asset TEXT NOT NULL,PRIMARY KEY(run,snapshot,ordinal),UNIQUE(run,snapshot,asset),FOREIGN KEY(run,snapshot) REFERENCES observed_admissions(run,snapshot) ON DELETE CASCADE)");
    }

    private static void createObservedQueryBindings(SQLiteDatabase db){
        db.execSQL("CREATE TABLE observed_queries(run TEXT NOT NULL,snapshot TEXT NOT NULL,query TEXT NOT NULL,PRIMARY KEY(run,snapshot),FOREIGN KEY(run) REFERENCES observed_runs(id) ON DELETE CASCADE,FOREIGN KEY(snapshot) REFERENCES snapshots(id) ON DELETE CASCADE)");
    }

    /** The provider pin intentionally carries a digest, not a collection ID.
     * Retain its exact verified query separately; never add local fields to
     * the provider's immutable lease object. Missing proof fails closed. */
    static void validateObservedQuery(JSONObject inventory,JSONObject pin,JSONObject query)throws Exception{
        Object verified=query.opt("verifiedOnly");
        int expected=query.has("mime")?4:3;
        NexusAcquisition.validateSnapshotKey(query.getString("snapshotRequestId"));
        NexusCorpusClient.require(query.length()==expected&&Boolean.TRUE.equals(verified)&&
            inventory.getString("collectionId").equals(query.getString("collectionId"))&&
            (!query.has("mime")||query.getString("mime").matches("[A-Za-z0-9.+-]+/([A-Za-z0-9.+-]+|[*])"))&&
            NexusCorpusClient.sha256(query).equals(pin.getString("queryDigest")),
            "E_SCOPE: verified snapshot query does not bind this exact observed collection");
        JSONArray purposes=pin.getJSONArray("purposes");
        NexusCorpusClient.require(purposes.length()==1&&"library_read".equals(purposes.getString(0)),
            "E_PERMISSION: embedded read-only snapshot required");
    }

    synchronized void retainObservedSnapshot(String inventory,JSONObject pin,JSONObject verifiedQuery)throws IOException{
        try{
            validateObservedQuery(observedProgress(inventory),pin,verifiedQuery);
            String snapshot=pin.getString("id"),encoded=NexusCorpusClient.canonicalJson(verifiedQuery);
            retain(pin);
            beginStorageTransaction();try{
                db.execSQL("INSERT OR IGNORE INTO observed_queries(run,snapshot,query) VALUES(?,?,?)",
                    new Object[]{inventory,snapshot,encoded});
                validateStoredObservedQuery(inventory,snapshot,observedProgress(inventory),pin);
                checkStorage();db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }catch(IOException e){throw e;}catch(Exception e){throw storageFailure("E_INTEGRITY: exact embedded snapshot query",e);}
    }

    private void validateStoredObservedQuery(String inventory,String snapshot,JSONObject observed,JSONObject pin)throws Exception{
        try(Cursor row=db.rawQuery("SELECT query FROM observed_queries WHERE run=? AND snapshot=?",new String[]{inventory,snapshot})){
            NexusCorpusClient.require(row.moveToFirst(),"E_PENDING: reissue the exact collection's verified snapshot request before admitting it");
            validateObservedQuery(observed,pin,new JSONObject(row.getString(0)));
        }
    }

    /** Existing Nexus inventory is the authority for discovery and verification.
     * This second cursor records only metadata and receipts for the currently
     * authorized acquisition selection. It never writes original bytes. */
    public synchronized JSONObject retainObserved(NexusCorpusClient client,String collection,String inventoryKey,JSONArray requestedMimes)throws IOException{
        try{
            NexusCorpusClient.require(client.isEmbedded()&&requestedMimes!=null&&requestedMimes.length()>0&&requestedMimes.length()<=64,"E_PERMISSION: embedded corpus and exact acquisition media selection");
            java.util.TreeSet<String> mimes=new java.util.TreeSet<>();
            for(int i=0;i<requestedMimes.length();i++){
                String value=requestedMimes.getString(i);
                NexusCorpusClient.require(value.matches("[a-zA-Z0-9.+-]+/([a-zA-Z0-9.+-]+|[*])"),"E_SCHEMA: acquisition media type");
                mimes.add(value);
            }
            String policy=new JSONArray(mimes).toString();JSONObject capabilities=client.capabilities();
            String epoch=NexusCorpusClient.nonempty(capabilities,"authorityEpoch");
            JSONObject inventory=client.inventoryBegin(collection,"library_read",inventoryKey);
            String id=NexusCorpusClient.nonempty(inventory,"inventoryId");
            NexusCorpusClient.require(collection.equals(inventory.getString("collectionId"))&&"library_read".equals(inventory.getString("purpose")),"E_AUTHORITY: acquired inventory retargeted");
            beginStorageTransaction();try{
                try(Cursor cursor=db.rawQuery("SELECT collection_id,collection_policy,authority_epoch FROM observed_runs WHERE id=?",new String[]{id})){
                    if(cursor.moveToFirst()){
                        NexusCorpusClient.require(collection.equals(cursor.getString(0))&&policy.equals(cursor.getString(1))&&epoch.equals(cursor.getString(2)),"E_CONFLICT: exact observed inventory scope changed");
                    }else{
                        db.execSQL("INSERT INTO observed_runs(id,collection_id,collection_policy,authority_epoch) VALUES(?,?,?,?)",new Object[]{id,collection,policy,epoch});
                    }
                }
                checkStorage();db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            return observedProgress(id);
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_PENDING: observed acquisition inventory enrollment",error);}
    }

    public synchronized JSONObject observedProgress(String id)throws IOException{
        try(Cursor row=db.rawQuery("SELECT collection_id,collection_policy,authority_epoch,cursor,next_ordinal,enumerated FROM observed_runs WHERE id=?",new String[]{id})){
            NexusCorpusClient.require(row.moveToFirst(),"E_UNAVAILABLE: observed acquisition inventory");
            JSONObject counts=observedCounts(db,id,row.getLong(4));
            boolean enumerated=row.getInt(5)!=0;
            return new JSONObject().put("inventoryId",id).put("collectionId",row.getString(0)).put("mimes",new JSONArray(row.getString(1)))
                .put("authorityEpoch",row.getString(2)).put("cursor",row.isNull(3)?JSONObject.NULL:row.getString(3)).put("nextOrdinal",row.getLong(4))
                .put("enumerated",enumerated).put("counts",counts).put("originalMediaCopied",false)
                .put("compatibleOriginalsVerified",enumerated&&counts.optLong("unrequested")==0&&counts.optLong("pending")==0&&counts.optLong("failed")==0&&counts.optLong("unavailable")==0)
                .put("claimsAtomicProviderRevision",false);
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_STORAGE: observed acquisition progress",error);}
    }

    private static boolean accepts(JSONArray mimes,String mime)throws Exception{
        for(int i=0;i<mimes.length();i++){String rule=mimes.getString(i);
            if(rule.equals(mime)||(rule.endsWith("/*")&&mime.startsWith(rule.substring(0,rule.length()-1))))return true;
        }
        return false;
    }

    static boolean hasStableVerificationPin(JSONObject asset)throws Exception{
        if(asset.optLong("originalBytes",-1)<=0)return false;
        if(!asset.isNull("originalSha256"))return NexusCorpusClient.validateObservedInventoryAsset(asset,null);
        return asset.isNull("relativePath")?asset.optLong("modified",-1)>0:asset.optString("providerMd5").matches("[0-9a-f]{32}");
    }

    public synchronized JSONObject advanceObserved(NexusCorpusClient client,String id,int pageSize,int maximumPages,CancellationSignal cancelled)throws IOException{
        try{
            NexusCorpusClient.require(client.isEmbedded()&&pageSize>0&&pageSize<=256&&maximumPages>0&&maximumPages<=128,"E_RESOURCE: bounded embedded discovery activation");
            JSONObject state=observedProgress(id);String epoch=client.capabilities().getString("authorityEpoch");
            NexusCorpusClient.require(epoch.equals(state.getString("authorityEpoch")),"E_STALE: observed source authority changed");
            for(int pageNumber=0;pageNumber<maximumPages&&!state.getBoolean("enumerated");pageNumber++){
                if(cancelled!=null)cancelled.throwIfCanceled();
                String cursor=state.isNull("cursor")?null:state.getString("cursor");
                JSONObject page=client.inventoryPage(id,cursor,pageSize),summary=page.getJSONObject("inventory");
                JSONArray assets=page.getJSONArray("assets"),mimes=state.getJSONArray("mimes");long first=state.getLong("nextOrdinal");
                NexusCorpusClient.require(id.equals(summary.getString("inventoryId"))&&state.getString("collectionId").equals(summary.getString("collectionId"))&&
                    "library_read".equals(summary.getString("purpose"))&&page.getLong("first")==first,"E_INTEGRITY: observed frontier retargeted");
                JSONObject discoveryFailure=NexusCorpusClient.inventoryDiscoveryFailure(page,assets.length());
                if(assets.length()==0&&discoveryFailure!=null)return state.put("discoveryFailure",discoveryFailure);
                if(assets.length()==0&&page.getBoolean("awaitingMore"))return state.put("awaitingMore",true);
                beginStorageTransaction();try{
                    for(int i=0;i<assets.length();i++){
                        JSONObject asset=assets.getJSONObject(i);
                        db.execSQL("INSERT INTO observed_assets(run,asset,ordinal,source_revision,payload,state) VALUES(?,?,?,?,?,?)",
                            new Object[]{id,asset.getString("assetId"),Math.addExact(first,i),asset.getString("sourceRevision"),asset.toString(),
                                !accepts(mimes,asset.getString("mime"))?"excluded-by-mime-policy":hasStableVerificationPin(asset)?"unrequested":"unavailable"});
                    }
                    ContentValues next=new ContentValues();
                    if(page.isNull("next"))next.putNull("cursor");else next.put("cursor",page.getString("next"));
                    next.put("next_ordinal",Math.addExact(first,assets.length()));next.put("enumerated",page.getBoolean("complete")?1:0);
                    NexusCorpusClient.require(db.update("observed_runs",next,"id=? AND next_ordinal=? AND enumerated=0",new String[]{id,Long.toString(first)})==1,
                        "E_CONFLICT: another source reader advanced the observed frontier");
                    checkStorage();db.setTransactionSuccessful();
                }finally{db.endTransaction();}
                state=observedProgress(id);
                if(discoveryFailure!=null)return state.put("discoveryFailure",discoveryFailure);
            }
            return state;
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_PENDING: embedded inventory retained its last committed metadata page",error);}
    }

    /** Starts/polls the real provider worker under a bounded existing caller
     * policy. Terminal failures remain visible; only explicit retry changes
     * them. A crash can safely poll the same recognized original identity. */
    public synchronized JSONObject verifyObserved(NexusCorpusClient client,String id,int maximumRows,CancellationSignal cancelled)throws IOException{
        try{
            NexusCorpusClient.require(client.isEmbedded()&&maximumRows>0&&maximumRows<=64,"E_RESOURCE: bounded embedded verification activation");
            JSONObject progress=observedProgress(id);
            NexusCorpusClient.require(progress.getString("authorityEpoch").equals(client.capabilities().getString("authorityEpoch")),"E_STALE: observed source authority changed");
            JSONArray selected=verificationBatch(db,id,maximumRows,progress.getJSONObject("counts").optLong("unrequested"),
                progress.getJSONObject("counts").optLong("pending"));
            boolean queueFull=false;
            for(int i=0;i<selected.length();i++){
                if(cancelled!=null)cancelled.throwIfCanceled();
                JSONObject work=selected.getJSONObject(i);
                String state=work.getString("state");
                boolean firstAttempt="unrequested".equals(state);
                if(firstAttempt&&queueFull)continue;
                try{
                    advanceVerification(client,id,work.getJSONObject("asset"),state,work.getLong("ordinal"));
                }catch(IOException error){
                    if(!firstAttempt||!isVerificationQueueFull(error))throw error;
                    queueFull=true;
                    // Do not skip the original or mark it failed: the provider
                    // allocated no slot. Let a one-row activation poll next.
                    ContentValues frontier=new ContentValues();frontier.put("prefer_pending",1);
                    beginStorageTransaction();try{
                        NexusCorpusClient.require(db.update("observed_runs",frontier,"id=?",new String[]{id})==1,
                            "E_CONFLICT: observed verification frontier removed");
                        checkStorage();db.setTransactionSuccessful();
                    }finally{db.endTransaction();}
                }
            }
            return observedProgress(id).put("verificationQueueFull",queueFull);
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_PENDING: earlier source verification receipts remain committed",error);}
    }

    /** Select both lanes before provider calls so a newly started original
     * cannot also occupy a poll slot in the same activation. Indexed ordinal
     * ranges rotate existing polls without scanning/sorting the pending set. */
    static JSONArray verificationBatch(SQLiteDatabase db,String id,int limit,long fresh,long pending)throws Exception{
        long lastPoll;boolean preferPending;
        try(Cursor row=db.rawQuery("SELECT last_poll_ordinal,prefer_pending FROM observed_runs WHERE id=?",new String[]{id})){
            NexusCorpusClient.require(row.moveToFirst(),"E_UNAVAILABLE: observed verification frontier");
            lastPoll=row.getLong(0);preferPending=row.getInt(1)!=0;
        }
        int freshTarget=(int)Math.min(fresh,limit/2+(limit%2==1&&!preferPending?1:0));
        int pollLimit=(int)Math.min(pending,limit-freshTarget);
        int startLimit=(int)Math.min(fresh,limit-pollLimit);
        JSONArray batch=new JSONArray();
        appendVerificationRows(db,batch,id,"unrequested",">",-1,startLimit);
        int beforePoll=batch.length();
        appendVerificationRows(db,batch,id,"pending",">",lastPoll,pollLimit);
        appendVerificationRows(db,batch,id,"pending","<=",lastPoll,pollLimit-(batch.length()-beforePoll));
        return batch;
    }

    private static void appendVerificationRows(SQLiteDatabase db,JSONArray batch,String id,String state,String side,long cutoff,int limit)throws Exception{
        if(limit<=0)return;
        try(Cursor rows=db.rawQuery("SELECT payload,ordinal FROM observed_assets WHERE run=? AND state=? AND ordinal "+side+" ? ORDER BY ordinal LIMIT ?",
                new String[]{id,state,Long.toString(cutoff),Integer.toString(limit)})){
            while(rows.moveToNext())batch.put(new JSONObject().put("asset",new JSONObject(rows.getString(0))).put("state",state).put("ordinal",rows.getLong(1)));
        }
    }

    static boolean isVerificationQueueFull(IOException error){
        // This is the current Nexus inventoryVerify queue refusal, not an
        // arbitrary resource/integrity error from the provider.
        return "E_PARTNER_RESOURCE: Verification queue is full".equals(error.getMessage());
    }

    static boolean observedVerificationBlocked(JSONObject inventory)throws Exception{
        JSONObject counts=inventory.getJSONObject("counts");
        return inventory.getBoolean("enumerated")&&counts.optLong("unrequested")==0&&counts.optLong("pending")==0
            &&(counts.optLong("failed")>0||counts.optLong("unavailable")>0);
    }

    public synchronized JSONObject retryObserved(NexusCorpusClient client,String id,String asset,CancellationSignal cancelled)throws IOException{
        try{
            if(cancelled!=null)cancelled.throwIfCanceled();
            NexusCorpusClient.require(client.isEmbedded()&&observedProgress(id).getString("authorityEpoch").equals(client.capabilities().getString("authorityEpoch")),
                "E_AUTHORITY: exact embedded observed retry binding");
            JSONObject row;
            try(Cursor c=db.rawQuery("SELECT payload FROM observed_assets WHERE run=? AND asset=? AND state='failed'",new String[]{id,asset})){
                NexusCorpusClient.require(c.moveToFirst(),"E_SCOPE: only an explicitly failed observed original may retry");row=new JSONObject(c.getString(0));
            }
            return advanceVerification(client,id,row,"failed",-1);
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_PENDING: exact observed retry",error);}
    }

    private JSONObject advanceVerification(NexusCorpusClient client,String inventory,JSONObject observed,String previousState,long ordinal)throws Exception{
        boolean retry="failed".equals(previousState);
        String id=observed.getString("assetId"),source=observed.getString("sourceRevision");
        JSONObject receipt=client.inventoryVerify(inventory,id,source,retry);
        NexusCorpusClient.require(id.equals(receipt.getString("assetId"))&&source.equals(receipt.getString("sourceRevision")),
            "E_INTEGRITY: verified receipt belongs to a different observed source");
        String state;
        switch(receipt.getString("state")){
            case "READY":
                NexusCorpusClient.digest(receipt.getString("originalSha256"));
                if(NexusCorpusClient.validateObservedInventoryAsset(observed,null))
                    NexusCorpusClient.require(observed.getString("originalSha256").equals(receipt.getString("originalSha256")),
                        "E_INTEGRITY: fresh verification differs from the exact retained registered digest");
                state="verified";break;
            case "FAILED": state="failed";break;
            case "PENDING": case "VERIFYING": state="pending";break;
            default: throw new IOException("E_SCHEMA: original verification state");
        }
        beginStorageTransaction();try{
            ContentValues values=new ContentValues();values.put("state",state);values.put("verification",receipt.toString());
            NexusCorpusClient.require(db.update("observed_assets",values,"run=? AND asset=? AND source_revision=? AND state=?",
                new String[]{inventory,id,source,previousState})==1,"E_CONFLICT: observed verification already advanced");
            if(!retry){
                boolean poll="pending".equals(previousState);
                ContentValues frontier=new ContentValues();frontier.put("prefer_pending",poll?0:1);
                if(poll)frontier.put("last_poll_ordinal",ordinal);
                NexusCorpusClient.require(db.update("observed_runs",frontier,"id=?",new String[]{inventory})==1,
                    "E_CONFLICT: observed verification frontier removed");
            }
            checkStorage();db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        return receipt;
    }

    /** A fresh verified snapshot may follow discovery across process death.
     * Check the exact source identity, original hash and provider location
     * rather than substituting a distinct copy with the same bytes. */
    static String observedSelectionStep(String prior,JSONObject asset)throws Exception{
        NexusCorpusClient.digest(prior);
        for(String key:new String[]{"assetRevision","metadataRevision","originalSha256"})NexusCorpusClient.digest(asset.getString(key));
        // All hash fields have fixed widths and the opaque asset ID is last.
        // Match native_nexus_corpus.rs byte for byte, independent of JSON serialization.
        return NexusCorpusClient.sha256Text("ASTERION/observed-selection/1:"+prior+":"+asset.getString("assetRevision")+":"+asset.getString("metadataRevision")+":"+asset.getString("originalSha256")+":"+asset.getString("assetId"));
    }
    private JSONObject admission(String inventory,String snapshotId)throws Exception{
        try(Cursor row=db.rawQuery("SELECT revision,next_observed,selected_count,chain,complete FROM observed_admissions WHERE run=? AND snapshot=?",new String[]{inventory,snapshotId})){
            NexusCorpusClient.require(row.moveToFirst(),"E_PENDING: observed snapshot has no admitted selection");
            JSONObject result=new JSONObject().put("inventoryId",inventory).put("snapshotId",snapshotId).put("revision",row.getString(0))
                .put("nextObserved",row.getLong(1)).put("count",row.getLong(2)).put("digest",row.getString(3)).put("complete",row.getInt(4)!=0)
                .put("claimsCanonicalTruth",false);
            JSONObject partition=artworkPartition(inventory,snapshotId);if(partition!=null)result.put("artworkPartition",partition);
            return result;
        }
    }
    /** A provider snapshot can include other previously verified files. Admit
     * only the independently observed and verified selection. The underlying
     * snapshot and every original receipt keep their unmodified provider IDs.
     * Each page commits a compact ordered selection and its digest frontier. */
    public synchronized JSONObject admitObservedSnapshot(NexusCorpusClient client,String inventory,String snapshotId,int pageSize,int maximumPages,CancellationSignal cancelled)throws IOException{
        try{
            NexusCorpusClient.require(client.isEmbedded()&&pageSize>0&&pageSize<=256&&maximumPages>0&&maximumPages<=128,"E_RESOURCE: bounded embedded observed snapshot admission");
            NexusCorpusClient.require(artworkPartition(inventory,snapshotId)==null,"E_SCOPE: use the exact Artwork partition continuation");
            JSONObject pin=snapshot(snapshotId),observed=observedProgress(inventory);
            long count=observed.getJSONObject("counts").optLong("verified");
            String revision=pin.getString("revision");
            NexusCorpusClient.require(observed.getBoolean("compatibleOriginalsVerified")&&count>0&&count<=pin.getLong("assetCount"),
                "E_PENDING: exact selected inventory must be independently verified and present in a verified snapshot");
            NexusCorpusClient.require(observed.getString("authorityEpoch").equals(pin.getString("authorityEpoch"))&&
                pin.getString("authorityEpoch").equals(client.capabilities().getString("authorityEpoch")),"E_STALE: observed admission source authority changed");
            validateStoredObservedQuery(inventory,snapshotId,observed,pin);
            beginStorageTransaction();try{
                db.execSQL("INSERT OR IGNORE INTO observed_admissions(run,snapshot,revision,chain) VALUES(?,?,?,?)",new Object[]{inventory,snapshotId,revision,NexusCorpusClient.sha256Text("ASTERION/observed-selection/1")});
                checkStorage();db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            for(int page=0;page<maximumPages;page++){
                if(cancelled!=null)cancelled.throwIfCanceled();
                JSONObject state=admission(inventory,snapshotId);
                long first=state.getLong("nextObserved"),selected=state.getLong("count");
                NexusCorpusClient.require(revision.equals(state.getString("revision"))&&selected<=count,"E_STALE: observed admission frontier changed");
                if(state.getBoolean("complete"))return state;
                // Materialize only the metadata index, not original bytes.
                if(!progress(snapshotId).getBoolean("assetComplete")){advance(client,snapshotId,pageSize,1,false,cancelled);continue;}
                String chain=state.getString("digest");
                long next=first;boolean complete=false;
                beginStorageTransaction();try{
                    try(Cursor rows=db.rawQuery("SELECT ordinal,asset,state FROM observed_assets WHERE run=? AND ordinal>=? ORDER BY ordinal LIMIT ?",new String[]{inventory,Long.toString(first),Integer.toString(pageSize)})){
                        while(rows.moveToNext()){
                            if(cancelled!=null)cancelled.throwIfCanceled();
                            NexusCorpusClient.require(rows.getLong(0)==next,"E_INTEGRITY: observed population ordinal gap");
                            next=Math.addExact(next,1);
                            String status=rows.getString(2);
                            if("excluded-by-mime-policy".equals(status))continue;
                            NexusCorpusClient.require("verified".equals(status),"E_PENDING: selected original is not verified");
                            String id=rows.getString(1);
                            JSONObject match=reconcileObservedOriginal(inventory,id,snapshotId);
                            chain=observedSelectionStep(chain,match.getJSONObject("verifiedAsset"));
                            db.execSQL("INSERT INTO observed_selection(run,snapshot,ordinal,asset) VALUES(?,?,?,?)",new Object[]{inventory,snapshotId,selected,id});
                            selected=Math.addExact(selected,1);
                        }
                    }
                    NexusCorpusClient.require(next>first||next==observed.getLong("nextOrdinal"),"E_INTEGRITY: retained observed population incomplete");
                    if(next==observed.getLong("nextOrdinal")){
                        NexusCorpusClient.require(selected==count,"E_INTEGRITY: selected population count changed");
                        complete=true;
                    }
                    ContentValues values=new ContentValues();values.put("next_observed",next);values.put("selected_count",selected);values.put("chain",chain);values.put("complete",complete?1:0);
                    NexusCorpusClient.require(db.update("observed_admissions",values,"run=? AND snapshot=? AND revision=? AND next_observed=? AND complete=0",new String[]{inventory,snapshotId,revision,Long.toString(first)})==1,"E_CONFLICT: observed admission frontier advanced");
                    checkStorage();db.setTransactionSuccessful();
                }finally{db.endTransaction();}
                if(complete)return admission(inventory,snapshotId);
            }
            return admission(inventory,snapshotId);
        }catch(IOException e){throw e;}catch(Exception e){throw storageFailure("E_PENDING: exact observed acquisition admission remains resumable",e);}
    }

    @FunctionalInterface public interface ArtworkRole { String role(JSONObject verifiedAsset)throws Exception; }
    @FunctionalInterface public interface ArtworkPriority {
        double score(JSONObject verifiedAsset)throws Exception;
        default double[] scores(List<JSONObject> verifiedAssets)throws Exception{
            double[] result=new double[verifiedAssets.size()];
            for(int i=0;i<result.length;i++)result[i]=score(verifiedAssets.get(i));
            return result;
        }
    }
    private static final String[] ARTWORK_ROLES={"construction","development","sealed"};
    /** Advance one frozen full admission into three exact, disjoint selections.
     * Role assignment is provided by the owner's retained group plan, never
     * guessed by the numerical runtime. The host still performs the existing
     * independent identity/work/derivative audit before constructing anything.
     * The same parent ordinal is accounted for once. A missing source-work
     * or identity assertion is retained as a deferred original, not routed
     * silently into training or allowed to block every unrelated work. */
    public synchronized JSONObject admitArtworkPartitions(NexusCorpusClient client,String inventory,String parentSnapshot,
            String plan,JSONObject targets,ArtworkRole selector,int pageSize,int maximumPages,CancellationSignal cancelled)throws IOException{
        return admitArtworkPartitions(client,inventory,parentSnapshot,plan,targets,null,selector,pageSize,maximumPages,cancelled);
    }
    /** As before, the independent roles account for every verified original.
     * A successor orders genuinely fresh construction originals first, then
     * the unchanged construction members as a rotating replay population.
     * Development and sealed populations never enter that training order. */
    public synchronized JSONObject admitArtworkPartitions(NexusCorpusClient client,String inventory,String parentSnapshot,
            String plan,JSONObject targets,JSONObject incremental,ArtworkRole selector,int pageSize,int maximumPages,CancellationSignal cancelled)throws IOException{
        return admitArtworkPartitions(client,inventory,parentSnapshot,plan,targets,incremental,null,selector,pageSize,maximumPages,cancelled);
    }
    public synchronized JSONObject admitArtworkPartitions(NexusCorpusClient client,String inventory,String parentSnapshot,
            String plan,JSONObject targets,JSONObject incremental,JSONObject sourceSelection,ArtworkRole selector,int pageSize,int maximumPages,CancellationSignal cancelled)throws IOException{
        return admitArtworkPartitions(client,inventory,parentSnapshot,plan,targets,incremental,sourceSelection,selector,null,pageSize,maximumPages,cancelled);
    }
    public synchronized JSONObject admitArtworkPartitions(NexusCorpusClient client,String inventory,String parentSnapshot,
            String plan,JSONObject targets,JSONObject incremental,JSONObject sourceSelection,ArtworkRole selector,ArtworkPriority priority,int pageSize,int maximumPages,CancellationSignal cancelled)throws IOException{
        try{
            NexusCorpusClient.digest(plan);
            NexusCorpusClient.require(client.isEmbedded()&&targets.length()==3&&selector!=null&&pageSize>0&&pageSize<=256&&maximumPages>0&&maximumPages<=128,"E_RESOURCE: exact Artwork partition activation");
            JSONObject parent=requireObservedAdmission(client,inventory,parentSnapshot);
            NexusCorpusClient.require(parent.optJSONObject("artworkPartition")==null,"E_SCOPE: partition the complete verified parent, not another partition");
            JSONObject observed=observedProgress(inventory);long total=parent.getLong("count");String parentDigest=parent.getString("digest");
            final String ordering=sourceSelection==null?"":sourceSelection.optString("replayOrdering");
            final boolean ranked=incremental!=null&&("observed-objective-difficulty/1".equals(ordering)||"observed-objective-learning-progress/2".equals(ordering)||"observed-exact-view-learning-progress/3".equals(ordering));
            NexusCorpusClient.require(!ranked||priority!=null,"E_SCOPE: frozen difficulty ordering requires actual owner observation lookup");
            final long transferTotal=incremental==null?total:Math.multiplyExact(total,2L);
            long replayOffset=0;
            if(incremental!=null){
                String predecessor=incremental.getString("requestDigest");NexusCorpusClient.digest(predecessor);
                JSONObject original=incremental.getJSONObject("construction");
                JSONObject old=admission(original.getString("inventoryId"),original.getString("snapshotId"));
                JSONObject oldPartition=old.getJSONObject("artworkPartition");
                NexusCorpusClient.require(old.getBoolean("complete")&&old.getLong("count")==original.getLong("selectionCount")&&
                    old.getString("digest").equals(original.getString("selectionDigest"))&&old.getString("revision").equals(original.getString("snapshotRevision"))&&
                    oldPartition.getBoolean("complete")&&oldPartition.getString("role").equals("construction"),"E_STALE: exact previously learned Artwork population unavailable");
                NexusCorpusClient.require(total>0,"E_INTEGRITY: current Artwork population");
                replayOffset=Long.parseLong(predecessor.substring(0,15),16)%total;
            }
            Set<String> unique=new HashSet<>();unique.add(parentSnapshot);
            JSONObject pins=new JSONObject();
            for(String role:ARTWORK_ROLES){String id=targets.getString(role);NexusCorpusClient.require(unique.add(id),"E_SCOPE: distinct provider snapshot leases required");
                JSONObject pin=snapshot(id);validateStoredObservedQuery(inventory,id,observed,pin);
                NexusCorpusClient.require(pin.getString("authorityEpoch").equals(observed.getString("authorityEpoch")),"E_STALE: Artwork partition source changed");
                pins.put(role,pin);
            }
            beginStorageTransaction();try{
                db.execSQL("INSERT OR IGNORE INTO artwork_partition_batches(run,plan,parent_snapshot,parent_digest,population) VALUES(?,?,?,?,?)",new Object[]{inventory,plan,parentSnapshot,parentDigest,total});
                try(Cursor batch=db.rawQuery("SELECT parent_snapshot,parent_digest,population FROM artwork_partition_batches WHERE run=? AND plan=?",new String[]{inventory,plan})){
                    NexusCorpusClient.require(batch.moveToFirst()&&parentSnapshot.equals(batch.getString(0))&&parentDigest.equals(batch.getString(1))&&total==batch.getLong(2),"E_STALE: Artwork partition parent changed");
                }
                if(incremental!=null){
                    db.execSQL("INSERT OR IGNORE INTO artwork_partition_incremental(run,plan,prior,replay_offset) VALUES(?,?,?,?)",new Object[]{inventory,plan,incremental.toString(),replayOffset});
                }
                try(Cursor inc=db.rawQuery("SELECT prior,replay_offset FROM artwork_partition_incremental WHERE run=? AND plan=?",new String[]{inventory,plan})){
                    if(incremental==null)NexusCorpusClient.require(!inc.moveToFirst(),"E_STALE: Artwork incremental predecessor changed");
                    else NexusCorpusClient.require(inc.moveToFirst()&&NexusCorpusClient.canonicalJson(new JSONObject(inc.getString(0))).equals(NexusCorpusClient.canonicalJson(incremental))&&inc.getLong(1)==replayOffset,"E_STALE: Artwork incremental predecessor changed");
                }
                if(sourceSelection!=null)db.execSQL("INSERT OR IGNORE INTO artwork_partition_source(run,plan,selection) VALUES(?,?,?)",new Object[]{inventory,plan,sourceSelection.toString()});
                try(Cursor chosen=db.rawQuery("SELECT selection FROM artwork_partition_source WHERE run=? AND plan=?",new String[]{inventory,plan})){
                    if(sourceSelection==null)NexusCorpusClient.require(!chosen.moveToFirst(),"E_STALE: Artwork source selection changed");
                    else NexusCorpusClient.require(chosen.moveToFirst()&&NexusCorpusClient.canonicalJson(new JSONObject(chosen.getString(0))).equals(NexusCorpusClient.canonicalJson(sourceSelection)),"E_STALE: Artwork selected folder changed");
                }
                for(String role:ARTWORK_ROLES){String id=targets.getString(role);String revision=pins.getJSONObject(role).getString("revision");
                    JSONObject existing=artworkPartition(inventory,id);
                    if(existing==null){
                        try(Cursor collision=db.rawQuery("SELECT 1 FROM observed_admissions WHERE run=? AND snapshot=?",new String[]{inventory,id})){
                            NexusCorpusClient.require(!collision.moveToFirst(),"E_CONFLICT: target already has an independent admission");}
                        db.execSQL("INSERT INTO observed_admissions(run,snapshot,revision,chain) VALUES(?,?,?,?)",new Object[]{inventory,id,revision,NexusCorpusClient.sha256Text("ASTERION/observed-selection/1")});
                        db.execSQL("INSERT INTO artwork_partition_roles(run,plan,role,snapshot) VALUES(?,?,?,?)",new Object[]{inventory,plan,role,id});
                    }else NexusCorpusClient.require(plan.equals(existing.getString("plan"))&&role.equals(existing.getString("role")),"E_STALE: Artwork partition role changed");
                }
                checkStorage();db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            for(int page=0;page<maximumPages;page++){
                if(cancelled!=null)cancelled.throwIfCanceled();
                long first;boolean completed;
                try(Cursor batch=db.rawQuery("SELECT next_selected,complete FROM artwork_partition_batches WHERE run=? AND plan=?",new String[]{inventory,plan})){
                    NexusCorpusClient.require(batch.moveToFirst(),"E_INTEGRITY: Artwork partition frontier");first=batch.getLong(0);completed=batch.getInt(1)!=0;
                }
                if(completed)break;
                boolean materialized=true;
                for(String role:ARTWORK_ROLES){String id=targets.getString(role);if(!progress(id).getBoolean("assetComplete")){advance(client,id,pageSize,1,false,cancelled);materialized=false;}}
                if(!materialized)continue;
                boolean replay=incremental!=null&&first>=total;
                long position=replay?(first-total+replayOffset)%total:first;
                JSONArray rows;
                ArrayList<Long> replayOrdinals=new ArrayList<>();
                if(ranked&&replay){
                    rows=new JSONArray();
                    // Indexed keyset: no OFFSET scan and no repeated scan of
                    // fresh, excluded or held-out original metadata.
                    try(Cursor frontier=db.rawQuery("SELECT ordinal FROM artwork_partition_ranked_replay WHERE run=? AND plan=? AND processed=0 ORDER BY score DESC,tie LIMIT "+pageSize,new String[]{inventory,plan})){
                        while(frontier.moveToNext())replayOrdinals.add(frontier.getLong(0));
                    }
                    for(long ordinal:replayOrdinals){
                        if(cancelled!=null)cancelled.throwIfCanceled();
                        JSONArray exact=selectedAssets(inventory,parentSnapshot,ordinal,1);
                        NexusCorpusClient.require(exact.length()==1,"E_INTEGRITY: missing ranked replay original");
                        rows.put(exact.getJSONObject(0));
                    }
                }else{
                    int pageCount=(int)Math.min(pageSize,Math.min(total-position,replay?transferTotal-first:total-first));
                    rows=selectedAssets(inventory,parentSnapshot,position,pageCount);
                    NexusCorpusClient.require(rows.length()>0,"E_INTEGRITY: empty Artwork partition page");
                }
                beginStorageTransaction();try{
                    long deferredInPage=0,freshInPage=0,excludedInPage=0;
                    ArrayList<JSONObject> rankedAssets=new ArrayList<>();
                    ArrayList<Long> rankedOrdinals=new ArrayList<>();
                    for(int i=0;i<rows.length();i++){
                        if(cancelled!=null)cancelled.throwIfCanceled();JSONObject asset=rows.getJSONObject(i);
                        if(!artworkFolderMatches(asset,sourceSelection)){if(!replay)excludedInPage++;continue;}
                        String role=selector.role(asset);String id=asset.getString("assetId");
                        if("excluded-role".equals(role)){
                            NexusCorpusClient.require(sourceSelection!=null&&(("geometry-role".equals(sourceSelection.optString("kind"))&&incremental==null)||"animation-curriculum".equals(sourceSelection.optString("kind"))||"sound-curriculum".equals(sourceSelection.optString("kind"))||"sound-local-laboratory".equals(sourceSelection.optString("kind")))&&artworkGroupingComplete(asset),"E_EVIDENCE: technical role exclusion requires independently grouped original and frozen observed source eligibility");
                            if("sound-curriculum".equals(sourceSelection.optString("kind"))||"sound-local-laboratory".equals(sourceSelection.optString("kind")))NexusCorpusClient.require("actual-original-audio-packet-clock".equals(sourceSelection.optString("eligibilityPolicy")),"E_EVIDENCE: actual Sound eligibility receipt");
                            if("animation-curriculum".equals(sourceSelection.optString("kind")))NexusCorpusClient.require("actual-original-presentation-clock".equals(sourceSelection.optString("eligibilityPolicy")),"E_EVIDENCE: actual animation eligibility receipt");
                            NexusCorpusClient.digest(sourceSelection.getString("census"));
                            if(!replay)excludedInPage++;continue;
                        }
                        if(incremental!=null){
                            if(replay){
                                if(ranked)NexusCorpusClient.require("construction-replay".equals(role),"E_STALE: ranked original changed construction role");
                                if(!"construction-replay".equals(role))continue;
                                role="construction";
                            }
                            else if("construction-replay".equals(role)){
                                if(ranked){
                                    rankedAssets.add(asset);rankedOrdinals.add(position+i);
                                }
                                continue;
                            }
                            else if("construction-new".equals(role)){role="construction";freshInPage++;}
                        }
                        if("deferred".equals(role)){
                            NexusCorpusClient.require(!artworkGroupingComplete(asset),"E_EVIDENCE: complete Artwork source grouping cannot be silently deferred");
                            db.execSQL("INSERT INTO artwork_partition_deferred(run,plan,ordinal,asset) VALUES(?,?,?,?)",new Object[]{inventory,plan,position+i,id});
                            deferredInPage++;continue;
                        }
                        NexusCorpusClient.require(role!=null&&targets.has(role)&&artworkGroupingComplete(asset),"E_EVIDENCE: missing exact Artwork work-group assignment");
                        String target=targets.getString(role);JSONObject destination=admission(inventory,target);
                        JSONObject match=reconcileObservedOriginal(inventory,id,target).getJSONObject("verifiedAsset");
                        NexusCorpusClient.require(asset.getString("originalSha256").equals(match.getString("originalSha256"))&&asset.getString("assetRevision").equals(match.getString("assetRevision"))&&asset.getString("metadataRevision").equals(match.getString("metadataRevision")),"E_STALE: Artwork role original differs from the frozen source");
                        String chain=observedSelectionStep(destination.getString("digest"),match);long selected=destination.getLong("count");
                        db.execSQL("INSERT INTO observed_selection(run,snapshot,ordinal,asset) VALUES(?,?,?,?)",new Object[]{inventory,target,selected,id});
                        db.execSQL("UPDATE observed_admissions SET selected_count=?,chain=? WHERE run=? AND snapshot=? AND complete=0",new Object[]{selected+1,chain,inventory,target});
                        if(ranked&&replay)db.execSQL("UPDATE artwork_partition_ranked_replay SET processed=1 WHERE run=? AND plan=? AND ordinal=? AND processed=0",new Object[]{inventory,plan,replayOrdinals.get(i)});
                    }
                    if(!rankedAssets.isEmpty()){
                        if(cancelled!=null)cancelled.throwIfCanceled();
                        double[] scores=priority.scores(rankedAssets);
                        NexusCorpusClient.require(scores.length==rankedAssets.size(),"E_INTEGRITY: exact rehearsal score extent");
                        for(int i=0;i<scores.length;i++){
                            if(cancelled!=null)cancelled.throwIfCanceled();
                            double score=scores[i];long ordinal=rankedOrdinals.get(i),tie=Math.floorMod(ordinal-replayOffset,total);
                            NexusCorpusClient.require(Double.isFinite(score)&&score>=0,"E_NUMERIC: finite observed rehearsal difficulty");
                            db.execSQL("INSERT OR IGNORE INTO artwork_partition_ranked_replay(run,plan,ordinal,score,tie) VALUES(?,?,?,?,?)",new Object[]{inventory,plan,ordinal,score,tie});
                        }
                    }
                    long next=Math.addExact(first,rows.length());boolean all;
                    if(ranked){
                        all=next>=total;
                        if(all)try(Cursor pending=db.rawQuery("SELECT 1 FROM artwork_partition_ranked_replay WHERE run=? AND plan=? AND processed=0 LIMIT 1",new String[]{inventory,plan})){all=!pending.moveToFirst();}
                    }else all=next==transferTotal;
                    if(sourceSelection!=null&&excludedInPage>0)db.execSQL("UPDATE artwork_partition_source SET excluded_count=excluded_count+? WHERE run=? AND plan=?",new Object[]{excludedInPage,inventory,plan});
                    if(incremental!=null&&freshInPage>0)db.execSQL("UPDATE artwork_partition_incremental SET fresh_count=fresh_count+? WHERE run=? AND plan=?",new Object[]{freshInPage,inventory,plan});
                    if(all){long sum=0;for(String role:ARTWORK_ROLES){String target=targets.getString(role);long count=admission(inventory,target).getLong("count");
                            NexusCorpusClient.require(count>0,"E_EVIDENCE: fewer than three independent nonempty Artwork populations");sum=Math.addExact(sum,count);
                            db.execSQL("UPDATE observed_admissions SET next_observed=?,complete=1 WHERE run=? AND snapshot=?",new Object[]{observed.getLong("nextOrdinal"),inventory,target});}
                        NexusCorpusClient.require(Math.addExact(Math.addExact(sum,deferredArtworkCount(inventory,plan)),excludedArtworkCount(inventory,plan))==total,"E_INTEGRITY: Artwork partition is not an exact coverage of the parent");
                        if(ranked)db.execSQL("DELETE FROM artwork_partition_ranked_replay WHERE run=? AND plan=?",new Object[]{inventory,plan});
                    }
                    db.execSQL("UPDATE artwork_partition_batches SET next_selected=?,complete=?,deferred_count=deferred_count+? WHERE run=? AND plan=? AND next_selected=?",new Object[]{next,all?1:0,deferredInPage,inventory,plan,first});
                    checkStorage();db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }
            JSONObject result=new JSONObject();boolean complete=true;for(String role:ARTWORK_ROLES){JSONObject row=admission(inventory,targets.getString(role));complete&=row.getBoolean("complete");result.put(role,row);}
            return new JSONObject().put("complete",complete).put("roles",result).put("plan",plan);
        }catch(IOException e){throw e;}catch(Exception e){throw storageFailure("E_PENDING: exact Artwork partition remains resumable",e);}
    }

    public synchronized JSONObject requireObservedAdmission(NexusCorpusClient client,String inventory,String snapshotId)throws IOException{
        try{
            JSONObject state=admission(inventory,snapshotId),pin=snapshot(snapshotId),observed=observedProgress(inventory),retained=progress(snapshotId);
            NexusCorpusClient.require(client.isEmbedded()&&state.getBoolean("complete")&&retained.getBoolean("assetComplete")&&observed.getBoolean("compatibleOriginalsVerified")
                &&state.getString("revision").equals(pin.getString("revision"))&&state.getLong("nextObserved")==observed.getLong("nextOrdinal")
                &&((state.optJSONObject("artworkPartition")==null&&state.getLong("count")==observed.getJSONObject("counts").optLong("verified"))||
                    (state.optJSONObject("artworkPartition")!=null&&state.getJSONObject("artworkPartition").getBoolean("complete")&&state.getLong("count")>0&&state.getJSONObject("artworkPartition").getLong("population")==observed.getJSONObject("counts").optLong("verified")))
                &&retained.getLong("assetCount")==pin.getLong("assetCount")&&observed.getString("authorityEpoch").equals(pin.getString("authorityEpoch"))
                &&pin.getString("authorityEpoch").equals(client.capabilities().getString("authorityEpoch")),
                "E_PENDING: exact observed selection admission not current or incomplete");
            validateStoredObservedQuery(inventory,snapshotId,observed,pin);
            JSONObject partition=state.optJSONObject("artworkPartition");
            if(partition!=null){JSONObject parent=admission(inventory,partition.getString("parentSnapshot"));
                NexusCorpusClient.require(parent.optJSONObject("artworkPartition")==null&&parent.getBoolean("complete")&&parent.getLong("count")==partition.getLong("population")&&parent.getString("digest").equals(partition.getString("parentDigest")),"E_STALE: frozen Artwork partition parent changed");
                if(partition.has("incrementalParent")){
                    long fresh=partition.getLong("freshConstructionCount");
                    try(Cursor count=db.rawQuery("SELECT a.selected_count FROM artwork_partition_roles r JOIN observed_admissions a ON a.run=r.run AND a.snapshot=r.snapshot WHERE r.run=? AND r.plan=? AND r.role='construction'",new String[]{inventory,partition.getString("plan")})){
                        NexusCorpusClient.require(count.moveToFirst()&&fresh>=0&&fresh<=count.getLong(0),"E_INTEGRITY: Artwork incremental source count changed");
                    }
                }
                long deferred=deferredArtworkCount(inventory,partition.getString("plan"));
                NexusCorpusClient.require(deferred==partition.optLong("deferredCount",0),"E_INTEGRITY: deferred Artwork census changed");
                try(Cursor missing=db.rawQuery("SELECT 1 FROM artwork_partition_deferred d LEFT JOIN observed_selection s ON s.run=d.run AND s.snapshot=? AND s.ordinal=d.ordinal AND s.asset=d.asset WHERE d.run=? AND d.plan=? AND s.asset IS NULL LIMIT 1",new String[]{partition.getString("parentSnapshot"),inventory,partition.getString("plan")})){
                    NexusCorpusClient.require(!missing.moveToFirst(),"E_INTEGRITY: deferred Artwork source differs from the frozen parent");
                }
                try(Cursor roles=db.rawQuery("SELECT COUNT(*),SUM(a.selected_count),MIN(a.complete) FROM artwork_partition_roles r JOIN observed_admissions a ON a.run=r.run AND a.snapshot=r.snapshot WHERE r.run=? AND r.plan=?",new String[]{inventory,partition.getString("plan")})){
                    NexusCorpusClient.require(roles.moveToFirst()&&roles.getInt(0)==3&&Math.addExact(Math.addExact(roles.getLong(1),deferred),excludedArtworkCount(inventory,partition.getString("plan")))==parent.getLong("count")&&roles.getInt(2)==1,"E_INTEGRITY: Artwork partition coverage changed");}
            }
            return state;
        }catch(IOException e){throw e;}catch(Exception e){throw storageFailure("E_PENDING: observed acquisition admission",e);}
    }

    @FunctionalInterface
    interface AssetPageConsumer<T>{T accept(JSONArray page)throws Exception;}

    public synchronized JSONArray selectedAssets(String inventory,String snapshotId,long first,int limit)throws IOException{
        return withSelectedAssets(inventory,snapshotId,first,limit,page->page);
    }

    /** Metadata-only candidate discovery for the independent Artwork
     * localizer. The ordinal window is still exact; SQLite filters only
     * explicit reviewed source supports before projecting JSON into Java.
     * Review semantics and rights are checked again by the caller/native
     * source. No original is opened and no evaluator partition is accepted. */
    public synchronized JSONArray selectedReviewedConstructionAssets(String inventory,String snapshotId,long first,int limit)throws IOException{
        return selectedReviewedAssets(inventory,snapshotId,"construction",first,limit);
    }
    /** Exact independently admitted role; never crosses the selected population. */
    public synchronized JSONArray selectedReviewedAssets(String inventory,String snapshotId,String role,long first,int limit)throws IOException{
        try{
            JSONObject state=admission(inventory,snapshotId);
            NexusCorpusClient.require(("construction".equals(role)||"development".equals(role)||"sealed".equals(role))&&
                state.getBoolean("complete")&&role.equals(state.getJSONObject("artworkPartition").getString("role"))&&
                first>=0&&first<=state.getLong("count")&&limit>0&&limit<=512,"E_PERMISSION: exact reviewed construction selection page");
            long end=Math.min(state.getLong("count"),Math.addExact(first,limit));
            final String sql="SELECT s.ordinal,a.payload FROM observed_selection s JOIN assets a ON a.snapshot=s.snapshot AND a.id=s.asset WHERE s.run=? AND s.snapshot=? AND s.ordinal>=? AND s.ordinal<? AND EXISTS(SELECT 1 FROM json_each(a.payload,'$.observations') v WHERE json_extract(v.value,'$.scope')='reviewed-region' AND json_extract(v.value,'$.sourceTable')='fusion_e08_region_teaching' AND json_extract(v.value,'$.record.positive')=1) ORDER BY s.ordinal";
            final String[] args={inventory,snapshotId,Long.toString(first),Long.toString(end)};
            try(ForeignMemory.Lease projection=ForeignMemory.reserve(projectedJsonBytes(db,sql,args))){
                JSONArray result=new JSONArray();
                try(Cursor c=db.rawQuery(sql,args)){
                    long previous=first-1;
                    while(c.moveToNext()){
                        long ordinal=c.getLong(0);
                        NexusCorpusClient.require(ordinal>previous&&ordinal<end,"E_INTEGRITY: reviewed selection ordinal");
                        result.put(new JSONObject().put("ordinal",ordinal).put("asset",new JSONObject(c.getString(1))));
                        previous=ordinal;
                    }
                }
                return result;
            }catch(android.database.sqlite.SQLiteException unsupported){
                // Historical devices lacking SQLite JSON functions keep
                // the same bounded metadata page, never a media fallback.
                String why=String.valueOf(unsupported.getMessage());
                if(!why.contains("no such function")&&!why.contains("no such table")&&!why.contains("no such module"))throw unsupported;
                JSONArray rows=selectedAssets(inventory,snapshotId,first,Math.toIntExact(end-first)),result=new JSONArray();
                for(int i=0;i<rows.length();i++){
                    JSONObject asset=rows.getJSONObject(i);JSONArray observations=asset.optJSONArray("observations");boolean reviewed=false;
                    if(observations!=null)for(int j=0;j<observations.length();j++){
                        JSONObject row=observations.optJSONObject(j);
                        if(row!=null&&"reviewed-region".equals(row.optString("scope"))&&"fusion_e08_region_teaching".equals(row.optString("sourceTable"))&&row.optJSONObject("record")!=null&&row.getJSONObject("record").optInt("positive")==1){reviewed=true;break;}
                    }
                    if(reviewed)result.put(new JSONObject().put("ordinal",first+i).put("asset",asset));
                }
                return result;
            }
        }catch(IOException e){throw e;}catch(Exception e){throw storageFailure("E_STORAGE: selected reviewed construction metadata",e);}
    }

    /** Locate an explicitly selected signed K01 original by exact SHA within
     * an already authorized snapshot. Return bounded metadata only; no original
     * access and no guessed filename/identity matching. */
    public synchronized JSONArray selectedReviewedOriginal(String inventory,String snapshotId,String role,String sha)throws IOException{
        try{
            JSONObject state=admission(inventory,snapshotId);
            NexusCorpusClient.require(("construction".equals(role)||"development".equals(role)||"sealed".equals(role))&&
                state.getBoolean("complete")&&role.equals(state.getJSONObject("artworkPartition").getString("role"))&&sha.matches("[0-9a-f]{64}"),
                "E_PERMISSION: exact reviewed selected original lookup");
            final String sql="SELECT s.ordinal,a.payload FROM observed_selection s JOIN assets a ON a.snapshot=s.snapshot AND a.id=s.asset WHERE s.run=? AND s.snapshot=? AND json_extract(a.payload,'$.originalSha256')=? AND EXISTS(SELECT 1 FROM json_each(a.payload,'$.observations') v WHERE json_extract(v.value,'$.scope')='reviewed-region' AND json_extract(v.value,'$.sourceTable')='fusion_e08_region_teaching' AND json_extract(v.value,'$.record.positive')=1) ORDER BY s.ordinal";
            final String[] args={inventory,snapshotId,sha};
            try(ForeignMemory.Lease projection=ForeignMemory.reserve(projectedJsonBytes(db,sql,args))){
                JSONArray result=new JSONArray();
                try(Cursor c=db.rawQuery(sql,args)){
                    while(c.moveToNext())result.put(new JSONObject().put("ordinal",c.getLong(0)).put("asset",new JSONObject(c.getString(1))));
                }
                return result;
            }catch(android.database.sqlite.SQLiteException unsupported){
                String why=String.valueOf(unsupported.getMessage());
                if(!why.contains("no such function")&&!why.contains("no such table")&&!why.contains("no such module"))throw unsupported;
                // Older SQLite without exact JSON selection can still Create
                // normally; don't repeatedly scan the entire Library per K01.
                return new JSONArray();
            }
        }catch(IOException e){throw e;}catch(Exception e){throw storageFailure("E_STORAGE: selected reviewed original metadata",e);}
    }

    /** Size the exact indexed projection before opening its payload cursor.
     * The consuming native index request may serialize this page while the
     * same memory grant is held; never spend it again on a second lookup. */
    synchronized <T> T withSelectedAssets(String inventory,String snapshotId,long first,int limit,
            AssetPageConsumer<T> consumer)throws IOException{
        try{
            JSONObject state=admission(inventory,snapshotId);
            NexusCorpusClient.require(state.getBoolean("complete")&&first>=0&&first<=state.getLong("count")&&limit>0&&limit<=512,"E_PERMISSION: exact bounded admitted selection page");
            final String sql="SELECT s.ordinal,a.payload FROM observed_selection s JOIN assets a ON a.snapshot=s.snapshot AND a.id=s.asset WHERE s.run=? AND s.snapshot=? AND s.ordinal>=? ORDER BY s.ordinal LIMIT ?";
            final String[] args={inventory,snapshotId,Long.toString(first),Integer.toString(limit)};
            try(ForeignMemory.Lease projection=ForeignMemory.reserve(projectedJsonBytes(db,sql,args))){
                JSONArray result=new JSONArray();
                try(Cursor c=db.rawQuery(sql,args)){
                    while(c.moveToNext()){
                        NexusCorpusClient.require(c.getLong(0)==first+result.length(),"E_INTEGRITY: observed selection ordinal gap");
                        result.put(new JSONObject(c.getString(1)));
                    }
                }
                NexusCorpusClient.require(result.length()==Math.min((long)limit,state.getLong("count")-first),"E_INTEGRITY: incomplete admitted observed selection page");
                return consumer.accept(result);
            }
        }catch(IOException e){throw e;}catch(Exception e){throw storageFailure("E_STORAGE: selected source metadata",e);}
    }

    /** Independent promotion check. Historical registry SHA remains a
     * pin until a READY receipt from this exact inventory is observed. */
    static void requireExactObservedPromotion(String collectionId,String id,JSONObject observed,JSONObject receipt,JSONObject actual)throws Exception{
        JSONObject metadata=actual.getJSONObject("metadata");
        boolean registered=NexusCorpusClient.validateObservedInventoryAsset(observed,collectionId),collection=false;
        JSONArray groups=actual.getJSONArray("sourceGroups");
        for(int i=0;i<groups.length();i++){
            JSONObject group=groups.getJSONObject(i);
            collection|=collectionId.equals(group.optString("collectionId"))&&id.equals(group.optString("sourceIdentity"))&&
                (!registered||"registry-all".equals(group.optString("kind")));
        }
        NexusCorpusClient.require(collection&&id.equals(observed.getString("assetId"))&&id.equals(actual.getString("assetId"))&&
            "READY".equals(receipt.getString("state"))&&id.equals(receipt.getString("assetId"))&&
            observed.getString("sourceRevision").equals(receipt.getString("sourceRevision"))&&
            observed.getString("providerIdentity").equals(metadata.getString("locationIdentity"))&&
            receipt.getString("originalSha256").equals(actual.getString("originalSha256"))&&
            observed.getLong("originalBytes")==actual.getLong("originalBytes")&&observed.getString("mime").equals(actual.getString("mime"))&&
            (observed.isNull("relativePath")||observed.getString("relativePath").equals(metadata.optString("relativePath"))),
            "E_STALE: verified snapshot must contain this same observed source revision, location and content");
        String md5=observed.isNull("providerMd5")?"":observed.getString("providerMd5"),suffix="";
        if(registered){
            NexusCorpusClient.require(md5.isEmpty()&&observed.getString("sourceKind").equals(metadata.getString("sourceKind"))&&
                observed.getString("originalSha256").equals(receipt.getString("originalSha256"))&&
                observed.getString("sourceRevision").equals(actual.getString("assetRevision")),
                "E_STALE: registered source proof, actual donor or retained revision differs");
        }else if("device-tree".equals(metadata.getString("sourceKind"))){
            NexusCorpusClient.require(md5.isEmpty()&&observed.getLong("modified")==metadata.getLong("sourceModifiedEpochMs"),
                "E_STALE: device identity differs");suffix=":"+observed.getLong("modified");
        }else if("terabox".equals(metadata.getString("sourceKind"))){
            NexusCorpusClient.require(md5.matches("[0-9a-f]{32}"),"E_INTEGRITY: cloud proof lacks provider checksum");
        }else throw new IOException("E_SCHEMA: observed source kind is not a provider inventory");
        NexusCorpusClient.require(NexusCorpusClient.sha256Text(id+":"+actual.getString("originalSha256")+":"+actual.getLong("originalBytes")+":"+md5+suffix).equals(actual.getString("assetRevision")),
            "E_STALE: verified source revision differs from observed identity");
    }

    public synchronized JSONObject reconcileObservedOriginal(String inventory,String id,String snapshotId)throws IOException{
        try{
            JSONObject inventoryState=observedProgress(inventory),pin=snapshot(snapshotId);
            NexusCorpusClient.require(inventoryState.getString("authorityEpoch").equals(pin.getString("authorityEpoch")),
                "E_STALE: verified snapshot belongs to a different source authority");
            JSONObject observed,receipt;
            try(Cursor c=db.rawQuery("SELECT payload,verification FROM observed_assets WHERE run=? AND asset=? AND state='verified'",new String[]{inventory,id})){
                NexusCorpusClient.require(c.moveToFirst(),"E_PENDING: verified original receipt is not yet available");
                observed=new JSONObject(c.getString(0));receipt=new JSONObject(c.getString(1));
            }
            JSONObject actual=asset(snapshotId,id);
            requireExactObservedPromotion(inventoryState.getString("collectionId"),id,observed,receipt,actual);
            return new JSONObject().put("observed",observed).put("verification",receipt).put("verifiedAsset",actual)
                .put("snapshotId",snapshotId).put("snapshotRevision",pin.getString("revision")).put("claimsCanonicalTruth",false);
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_PENDING: exact observed-original promotion to verified snapshot",error);}
    }

    private static long scalar(SQLiteDatabase database,String query){
        try(Cursor cursor=database.rawQuery(query,null)){
            if(!cursor.moveToFirst())throw new IllegalStateException("E_INTEGRITY: SQLite page accounting");
            return cursor.getLong(0);
        }
    }
    private void checkStorage()throws IOException{
        long pages=scalar(db,"PRAGMA page_count"),rollback=journalFile.length();
        NexusCorpusClient.require(pages>=0&&pages<=maximumPages,
            "E_RESOURCE_EXHAUSTED: metadata main pager ceiling reached");
        // page_count includes unflushed growth; file length also sees any
        // retained old allocation. The commit reserves both potential peaks.
        checkOverlap(Math.max(pages*pageSize,databaseFile.length()),rollback);
    }
    public synchronized void retain(JSONObject snapshot)throws IOException {
        try{String id=NexusCorpusClient.nonempty(snapshot,"id");String encoded=snapshot.toString();beginStorageTransaction();
            try{try(Cursor cursor=db.rawQuery("SELECT pin FROM snapshots WHERE id=?",new String[]{id})){
                if(cursor.moveToFirst()){JSONObject prior=new JSONObject(cursor.getString(0));
                    for(String key:new String[]{"revision","taxonomyRevision","queryDigest","canonicalAuthority","authorityEpoch","assetCount"})
                        NexusCorpusClient.require(prior.get(key).equals(snapshot.get(key)),"E_CONFLICT: existing immutable corpus snapshot cannot be replaced");
                    NexusCorpusClient.require(NexusCorpusClient.canonicalJson(prior.getJSONArray("purposes")).equals(NexusCorpusClient.canonicalJson(snapshot.getJSONArray("purposes")))&&
                        NexusCorpusClient.canonicalJson(prior.opt("researchAuthorization")).equals(NexusCorpusClient.canonicalJson(snapshot.opt("researchAuthorization"))),
                        "E_PERMISSION: renewal cannot change acquisition or research scope");
                    ContentValues values=new ContentValues();values.put("pin",encoded);db.update("snapshots",values,"id=?",new String[]{id});
                }else{ContentValues values=new ContentValues();values.put("id",id);values.put("pin",encoded);values.put("query_digest",snapshot.getString("queryDigest"));db.insertOrThrow("snapshots",null,values);}
            }checkStorage();db.setTransactionSuccessful();}finally{db.endTransaction();}
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_STORAGE: retain exact corpus snapshot",error);}
    }
    public synchronized JSONObject snapshot(String id)throws IOException {
        try(Cursor cursor=db.rawQuery("SELECT pin FROM snapshots WHERE id=?",new String[]{id})){
            NexusCorpusClient.require(cursor.moveToFirst(),"E_UNAVAILABLE: actual retained corpus snapshot");return new JSONObject(cursor.getString(0));
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_STORAGE: corpus snapshot read",error);}
    }
    /** Resume an existing exact provider snapshot after process death. The
     * cached grant must match the opening host query, purposes, authority
     * epoch and the transaction's exact committed taxonomy revision.
     * An unrelated or newer snapshot is never substituted. */
    public synchronized JSONObject canonicalSnapshot(String queryDigest,JSONArray purposes,String authority,String epoch,
            String taxonomyRevision)throws IOException {
        try(Cursor cursor=db.rawQuery("SELECT pin FROM snapshots WHERE query_digest=? ORDER BY taxonomy_complete DESC,taxonomy_count DESC,id ASC",
                new String[]{queryDigest})){
            String scope=NexusCorpusClient.canonicalJson(purposes);
            while(cursor.moveToNext()){
                JSONObject pin=new JSONObject(cursor.getString(0));
                if(authority.equals(pin.optString("canonicalAuthority"))&&epoch.equals(pin.optString("authorityEpoch"))&&
                    taxonomyRevision.equals(pin.optString("taxonomyRevision"))&&scope.equals(NexusCorpusClient.canonicalJson(pin.getJSONArray("purposes")))){
                    return pin;
                }
            }
            return null;
        }catch(Exception error){throw new IOException("E_STORAGE: exact retained canonical snapshot lookup",error);}
    }
    public synchronized JSONObject progress(String id)throws IOException {
        try(Cursor cursor=db.rawQuery("SELECT asset_cursor,asset_count,asset_complete,taxonomy_cursor,taxonomy_count,taxonomy_complete FROM snapshots WHERE id=?",new String[]{id})){
            NexusCorpusClient.require(cursor.moveToFirst(),"E_UNAVAILABLE: retained corpus cursor");
            return new JSONObject().put("snapshot",id).put("assetCursor",cursor.isNull(0)?JSONObject.NULL:new JSONObject(cursor.getString(0)).get("cursor"))
                .put("assetCount",cursor.getLong(1)).put("assetComplete",cursor.getInt(2)!=0)
                .put("taxonomyCursor",cursor.isNull(3)?JSONObject.NULL:new JSONObject(cursor.getString(3)).get("cursor"))
                .put("taxonomyCount",cursor.getLong(4)).put("taxonomyComplete",cursor.getInt(5)!=0)
                .put("canonicalAuthority","external-read-only-snapshot").put("originalMediaCopied",false);
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_STORAGE: corpus cursor read",error);}
    }
    private synchronized void accept(String id,JSONObject prior,JSONObject page,boolean taxonomy)throws Exception {
        String prefix=taxonomy?"taxonomy":"asset",table=taxonomy?"taxonomy":"assets";
        JSONArray rows=page.getJSONArray(taxonomy?"entries":"assets");long first=page.getLong("first");
        beginStorageTransaction();try{
            JSONObject current=progress(id);NexusCorpusClient.require(current.getLong(prefix+"Count")==prior.getLong(prefix+"Count")&&
                NexusCorpusClient.canonicalJson(current.get(prefix+"Cursor")).equals(NexusCorpusClient.canonicalJson(prior.get(prefix+"Cursor")))&&
                !current.getBoolean(prefix+"Complete")&&first==current.getLong(prefix+"Count"),"E_CONFLICT: another corpus worker advanced this cursor");
            for(int i=0;i<rows.length();i++){JSONObject row=rows.getJSONObject(i);ContentValues value=new ContentValues();
                value.put("snapshot",id);value.put("id",row.getString(taxonomy?"canonicalId":"assetId"));value.put("ordinal",Math.addExact(first,i));value.put("payload",row.toString());
                if(taxonomy)value.put("namespace",row.getString("canonicalNamespace"));
                // Duplicate IDs across pages are an integrity error, never a
                // last-writer-wins alias or a silently shortened population.
                db.insertOrThrow(table,null,value);
            }
            ContentValues values=new ContentValues();values.put(prefix+"_cursor",new JSONObject().put("cursor",page.get("next")).toString());
            values.put(prefix+"_count",Math.addExact(first,rows.length()));values.put(prefix+"_complete",page.getBoolean("complete")?1:0);
            if(taxonomy&&first==0)values.put("taxonomy_header",new JSONObject().put("namespaces",page.getJSONArray("namespaces"))
                .put("families",page.getJSONArray("families")).put("recognitionOrder",page.getJSONArray("recognitionOrder")).put("taxonomySemantics",page.getJSONObject("taxonomySemantics")).toString());
            db.update("snapshots",values,"id=?",new String[]{id});checkStorage();db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    /** One page is one durable transaction. No fixed collection ceiling or
     * full-corpus restart is imposed when this bounded activation ends. */
    public synchronized JSONObject advance(NexusCorpusClient client,String id,int pageSize,int maximumPages,boolean taxonomy,CancellationSignal cancelled)throws IOException {
        try{NexusCorpusClient.require(!taxonomy||!client.isEmbedded(),"E_AUTHORITY: embedded legacy taxonomy is migration evidence, not canonical delegation");NexusCorpusClient.require(pageSize>0&&maximumPages>0,"E_RESOURCE: bounded enumeration activation required");
            JSONObject pin=snapshot(id);String prefix=taxonomy?"taxonomy":"asset";
            for(int i=0;i<maximumPages;i++){
                if(cancelled!=null)cancelled.throwIfCanceled();JSONObject state=progress(id);if(state.getBoolean(prefix+"Complete"))return state;
                if(pin.getLong("expiresAtEpochMs")<=System.currentTimeMillis()+30000){pin=client.renew(pin);retain(pin);}
                JSONObject page=taxonomy?client.taxonomy(pin,state.get(prefix+"Cursor"),pageSize):client.page(pin,state.get(prefix+"Cursor"),pageSize);
                accept(id,state,page,taxonomy);
            }return progress(id);
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_PENDING: enumeration paused at its last committed exact page",error);}
    }
    /** Count the exact indexed projection without requesting its TEXT from
     * the Java cursor. Both queries run while this owned store is serialized. */
    private static long projectedJsonBytes(SQLiteDatabase database,String select,String[] args)throws IOException{
        try(Cursor row=database.rawQuery("SELECT COALESCE(SUM(length(CAST(payload AS BLOB))),0), COUNT(*) FROM ("+select+")",args)){
            if(!row.moveToFirst())throw new IOException("E_INTEGRITY: metadata JSON projection extent");
            long bytes=row.getLong(0),count=row.getLong(1);
            if(bytes<0||bytes>MAX_PROJECTED_SOURCE_BYTES||count<0||count>4096)
                throw new IOException("E_RESOURCE_EXHAUSTED: bounded retained metadata page");
            return Math.addExact(Math.addExact(64L<<10,Math.multiplyExact(bytes,64)),Math.multiplyExact(count,256));
        }catch(ArithmeticException problem){throw new IOException("E_LIMIT: retained metadata JSON projection",problem);}
    }
    public synchronized JSONObject asset(String snapshot,String id)throws IOException {
        final String sql="SELECT payload FROM assets WHERE snapshot=? AND id=?";
        final String[] args={snapshot,id};
        try(ForeignMemory.Lease projection=ForeignMemory.reserve(projectedJsonBytes(db,sql,args));
                Cursor cursor=db.rawQuery(sql,args)){
            NexusCorpusClient.require(cursor.moveToFirst(),"E_UNAVAILABLE: exact snapshot asset");
            return new JSONObject(cursor.getString(0));
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_STORAGE: snapshot asset",error);}
    }
    public synchronized JSONArray assets(String snapshot,long first,int limit)throws IOException {
        return withAssets(snapshot,first,limit,page->page);
    }
    synchronized <T> T withAssets(String snapshot,long first,int limit,AssetPageConsumer<T> consumer)throws IOException {
        NexusCorpusClient.require(first>=0&&limit>0&&limit<=4096,"E_RESOURCE: bounded metadata page");
        final String sql="SELECT ordinal,id,payload FROM assets WHERE snapshot=? AND ordinal>=? ORDER BY ordinal LIMIT ?";
        final String[] args={snapshot,Long.toString(first),Integer.toString(limit)};
        try(ForeignMemory.Lease projection=ForeignMemory.reserve(projectedJsonBytes(db,sql,args))){
            JSONArray rows=new JSONArray();
            try(Cursor cursor=db.rawQuery(sql,args)){
                while(cursor.moveToNext()){
                    NexusCorpusClient.require(cursor.getLong(0)==Math.addExact(first,rows.length()),"E_INTEGRITY: retained Nexus source metadata ordinal gap");
                    JSONObject asset=new JSONObject(cursor.getString(2));
                    NexusCorpusClient.require(cursor.getString(1).equals(asset.getString("assetId")),"E_INTEGRITY: retained Nexus source metadata identity differs");
                    rows.put(asset);
                }
            }
            return consumer.accept(rows);
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_STORAGE: indexed source metadata page",error);}
    }
    public synchronized JSONObject taxonomy(String snapshot,long first,int limit)throws IOException {
        try{
            NexusCorpusClient.require(first>=0&&limit>0&&limit<=4096&&progress(snapshot).getBoolean("taxonomyComplete"),
                "E_PENDING: canonical replica must be completely enumerated before use");
            String headSql="SELECT taxonomy_header AS payload FROM snapshots WHERE id=?";
            String rowSql="SELECT payload FROM taxonomy WHERE snapshot=? AND ordinal>=? ORDER BY ordinal LIMIT ?";
            String[] headArgs={snapshot},rowArgs={snapshot,Long.toString(first),Integer.toString(limit)};
            long extent=Math.addExact(projectedJsonBytes(db,headSql,headArgs),projectedJsonBytes(db,rowSql,rowArgs));
            try(ForeignMemory.Lease projection=ForeignMemory.reserve(extent)){
                JSONObject header;
                try(Cursor cursor=db.rawQuery(headSql,headArgs)){
                    NexusCorpusClient.require(cursor.moveToFirst()&&!cursor.isNull(0),"E_INCOMPLETE: canonical family definitions");
                    header=new JSONObject(cursor.getString(0));
                }
                JSONArray rows=new JSONArray();
                try(Cursor cursor=db.rawQuery(rowSql,rowArgs)){
                    while(cursor.moveToNext())rows.put(new JSONObject(cursor.getString(0)));
                }
                if(!header.has("taxonomySemantics")){
                    header.put("taxonomySemantics",header.getJSONObject("taxonomy"));header.remove("taxonomy");
                }
                return header.put("entries",rows).put("first",first).put("snapshot",snapshot(snapshot)).put("localAllocationAllowed",false).put("localCanonicalEditsAllowed",false);
            }
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_STORAGE: complete canonical mirror page",error);}
    }
    /** Freeze before the first remote effect. Retrying always sends exactly
     * the same operation bytes; crashes cannot allocate a second CH/SE ID. */
    public synchronized JSONObject mutate(NexusCorpusClient client,JSONObject mutation)throws IOException {
        try{NexusCorpusClient.require(!client.isEmbedded(),"E_AUTHORITY: embedded canonical writes belong to native K07");NexusCorpusClient.validateMutation(mutation);String id=mutation.getString("idempotencyKey"),digest=NexusCorpusClient.sha256(mutation);boolean retry=false;
            beginStorageTransaction();try{try(Cursor cursor=db.rawQuery("SELECT digest,state,response FROM mutations WHERE id=?",new String[]{id})){
                if(cursor.moveToFirst()){NexusCorpusClient.require(digest.equals(cursor.getString(0)),"E_CONFLICT: canonical idempotency key already binds different effects");
                    if(!cursor.isNull(2)&&!"pending".equals(cursor.getString(1)))return new JSONObject(cursor.getString(2));retry=true;
                }else{ContentValues value=new ContentValues();value.put("id",id);value.put("digest",digest);value.put("request",mutation.toString());value.put("state","pending");db.insertOrThrow("mutations",null,value);}
            }checkStorage();db.setTransactionSuccessful();}finally{db.endTransaction();}
            JSONObject response=retry?client.mutationStatus(mutation):client.canonical(mutation);
            // The partner's pending state means no decision yet; replay is
            // safe only under its advertised exact idempotency contract.
            if(retry&&"pending".equals(response.getString("state")))response=client.canonical(mutation);
            beginStorageTransaction();try{ContentValues value=new ContentValues();value.put("state",response.getString("state"));value.put("response",response.toString());
                NexusCorpusClient.require(db.update("mutations",value,"id=? AND digest=?",new String[]{id,digest})==1,"E_INTEGRITY: canonical outbox changed");checkStorage();db.setTransactionSuccessful();
            }finally{db.endTransaction();}return response;
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_PENDING: canonical outbox retained for exact idempotent recovery",error);}
    }
    private static JSONObject preparationProducer(NativePackage file,String revision)throws Exception{
        JSONObject caps=new JSONObject(file.requestDirect("{\"method\":\"capabilities\"}"));
        NexusCorpusClient.require(caps.getBoolean("compute")&&"Authorized".equals(caps.getString("authority"))
            &&revision.equals(caps.getString("revision")),"E_PERMISSION: current trusted file-owned preparation producer is required");
        NexusCorpusClient.nonempty(caps,"namespace");return caps;
    }
    /** The current original lease can reauthorize only that exact input.
     * Other operative dependencies require their own live admission, so
     * those observations are prepared anew rather than reused from SQLite. */
    static boolean reusablePreparationDependencies(JSONArray dependencies,JSONObject input){
        if(dependencies==null)return false;
        for(int i=0;i<dependencies.length();i++){
            JSONObject row=dependencies.optJSONObject(i);
            if(row==null||!"query".equals(row.optString("leaseOperation"))
                ||!row.has("namespace")||!row.has("revision")||!row.has("object")
                ||!input.optString("namespace","missing").equals(row.optString("namespace"))
                ||!input.optString("revision","missing").equals(row.optString("revision"))
                ||!input.optString("object","missing").equals(row.optString("object")))return false;
        }
        return true;
    }

    /** Bound series of preparations of exactly one original. The temporary
     * verified native import is shared only while this same live lease and
     * producer are active, never across originals, snapshots or purposes.
     * Each operation still receives its own exact recipe and cache receipt. */
    @FunctionalInterface public interface OriginalStudies<T>{
        T run(OriginalPreparation source)throws IOException;
    }
    public final class OriginalPreparation {
        private final NativePackage file;
        private final NexusCorpusClient.Original original;
        private final JSONObject asset;
        private final String snapshotId,assetId,purpose,revision,namespace;
        private final long maximumBytes;
        private final CancellationSignal cancelled;
        private final boolean multiple;
        private JSONObject input;
        private boolean active=true;
        private OriginalPreparation(NativePackage file,NexusCorpusClient.Original original,JSONObject asset,
                String snapshotId,String assetId,String purpose,String revision,String namespace,long maximumBytes,CancellationSignal cancelled,boolean multiple){
            this.file=file;this.original=original;this.asset=asset;this.snapshotId=snapshotId;this.assetId=assetId;
            this.purpose=purpose;this.revision=revision;this.namespace=namespace;this.maximumBytes=maximumBytes;this.cancelled=cancelled;this.multiple=multiple;
        }
        public JSONObject prepare(String operation,JSONObject selection)throws IOException{
            try{
                NexusCorpusClient.require(active&&Thread.holdsLock(NexusCorpusStore.this),"E_AUTHORITY: original study session is closed or outside its owner");
                if(cancelled!=null)cancelled.throwIfCanceled();
                original.checkLive();
                NexusCorpusClient.require(namespace.equals(preparationProducer(file,revision).getString("namespace")),
                    "E_STALE: original study preparation producer changed");
                JSONObject binding=new JSONObject().put("asset",asset).put("operation",operation).put("revision",revision)
                    .put("producerNamespace",namespace).put("selection",selection).put("purpose",purpose);
                String recipe=NexusCorpusClient.sha256(binding);
                try(Cursor cursor=db.rawQuery("SELECT observation,source_revision FROM prepared WHERE snapshot=? AND asset=? AND recipe=?",new String[]{snapshotId,assetId,recipe})){
                    if(cursor.moveToFirst()&&asset.getString("assetRevision").equals(cursor.getString(1))){
                        JSONObject cached=new JSONObject(cursor.getString(0));
                        NexusCorpusClient.require(cached.getBoolean("reusableOriginalOnly")&&namespace.equals(cached.getString("producerNamespace"))
                            &&revision.equals(cached.getString("producerRevision"))&&operation.equals(cached.getString("operation"))
                            &&recipe.equals(cached.getString("recipeDigest")),"E_INTEGRITY: cached preparation binding changed");
                        if(cancelled!=null)cancelled.throwIfCanceled();
                        NexusCorpusClient.require(namespace.equals(preparationProducer(file,revision).getString("namespace")),
                            "E_STALE: retained preparation producer changed");
                        original.checkLive();
                        return cached.put("cacheReused",true).put("currentOriginalGrantExpiresAt",original.receipt.getLong("expiresAtEpochMs"));
                    }
                }
                if(input==null)input=original.prepareInput(file,maximumBytes);
                JSONObject handle=new JSONObject();for(String key:new String[]{"namespace","revision","object","lease","lease_epoch","generation","selector"})handle.put(key,input.get(key));
                JSONObject request=new JSONObject().put("method","nativeInvoke").put("operation",operation).put("revision",revision)
                    .put("inputs",new JSONObject().put("resource",handle).put("selection",selection).put("revision",revision));
                JSONObject output=new JSONObject(file.request(request.toString()));original.checkLive();
                JSONObject observed=output.getJSONObject("result");NexusCorpusClient.require(!observed.getBoolean("canonicalWrite")&&observed.getBoolean("empiricalTruthNotInvented")&&
                    revision.equals(observed.getString("sourceRevision"))&&NexusCorpusClient.sha256(handle).equals(
                        NexusCorpusClient.sha256(observed.getJSONObject("source").getJSONObject("resource"))),
                    "E_INTEGRITY: preparation lost its actual operative producer or original source");
                boolean reusable=reusablePreparationDependencies(output.optJSONArray("dependencies"),handle);
                JSONObject result=new JSONObject().put("schema","asterion.nexus-prepared-observation/1").put("asset",new JSONObject(asset.toString())).put("recipeDigest",recipe)
                    .put("producerNamespace",namespace).put("producerRevision",revision).put("operation",operation).put("observation",observed)
                    .put("execution",output.getJSONObject("receipt")).put("originalReceipt",new JSONObject(original.receipt.toString())).put("claimsCanonicalTruth",false)
                    .put("inputLifetime",multiple?"released-after-source-studies":"released-after-preparation").put("reusableOriginalOnly",reusable).put("cacheReused",false);
                if(cancelled!=null)cancelled.throwIfCanceled();
                original.checkLive();
                if(reusable){
                    beginStorageTransaction();try{
                        ContentValues value=new ContentValues();value.put("snapshot",snapshotId);value.put("asset",assetId);value.put("recipe",recipe);
                        value.put("source_revision",asset.getString("assetRevision"));value.put("observation",result.toString());
                        db.insertOrThrow("prepared",null,value);checkStorage();db.setTransactionSuccessful();
                    }finally{db.endTransaction();}
                }
                return result;
            }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_EVIDENCE: exact native corpus preparation incomplete",error);}
        }
        private void finish(){
            active=false;
            if(input!=null)try{file.request(new JSONObject().put("method","nativeReleaseInput").put("namespace",input.getString("namespace")).put("revision",input.getString("revision")).toString());}
                catch(Exception release){/* The session still owns the bounded temporary file; close releases it. */}
            finally{input=null;}
        }
    }
    public synchronized <T>T withOriginalPreparation(NexusCorpusClient client,NativePackage file,String snapshotId,String assetId,String purpose,
            String executableRevision,long maximumOriginalBytes,CancellationSignal cancelled,OriginalStudies<T> studies)throws IOException{
        return withOriginalPreparation(client,file,snapshotId,assetId,purpose,executableRevision,maximumOriginalBytes,cancelled,true,studies);
    }
    private <T>T withOriginalPreparation(NexusCorpusClient client,NativePackage file,String snapshotId,String assetId,String purpose,
            String executableRevision,long maximumOriginalBytes,CancellationSignal cancelled,boolean multiple,OriginalStudies<T> studies)throws IOException{
        try{
            if(cancelled!=null)cancelled.throwIfCanceled();
            JSONObject asset=asset(snapshotId,assetId),pin=snapshot(snapshotId);
            NexusCorpusClient.require(maximumOriginalBytes>0&&asset.getLong("originalBytes")<=maximumOriginalBytes,
                "E_RESOURCE: original exceeds the current preparation grant");
            if(client.isEmbedded())NexusCorpusClient.require(file.nexusLibrary()==client,
                "E_AUTHORITY: prepared original and compute session must use the same embedded Library");
            JSONObject producer=preparationProducer(file,executableRevision);String namespace=producer.getString("namespace");
            if(pin.getLong("expiresAtEpochMs")<=System.currentTimeMillis()+30000){pin=client.renew(pin);retain(pin);}
            // Reacquire permission for this actual original once. Cached
            // observations must still pass the live grant and producer check.
            try(NexusCorpusClient.Original original=client.original(pin,asset,client.isEmbedded()?"library_read":purpose,cancelled)){
                OriginalPreparation session=new OriginalPreparation(file,original,asset,snapshotId,assetId,purpose,executableRevision,namespace,maximumOriginalBytes,cancelled,multiple);
                try{return studies.run(session);}finally{session.finish();}
            }
        }catch(IOException error){throw error;}catch(Exception error){throw storageFailure("E_EVIDENCE: exact native corpus preparation incomplete",error);}
    }

    /** Execute an exact file-owned preparation or reuse its prior
     * observation. Cache reuse never reuses or supplies source authority. */
    public synchronized JSONObject prepare(NexusCorpusClient client,NativePackage file,String snapshotId,String assetId,String purpose,
            String operation,String executableRevision,JSONObject selection,long maximumOriginalBytes,CancellationSignal cancelled)throws IOException{
        return withOriginalPreparation(client,file,snapshotId,assetId,purpose,executableRevision,maximumOriginalBytes,cancelled,
            false,source->source.prepare(operation,selection));
    }
    @Override public synchronized void close()throws IOException{
        if(closed)return;
        db.close(); // keep ownership if the platform could not close the DB
        closed=true;
        try{ownership.close();}finally{workspace.close();releasePath();}
    }
}
