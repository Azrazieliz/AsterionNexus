package com.asterion.nexus

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import com.openlocal.office.core.FgCloudRevision
import org.json.JSONArray
import org.json.JSONObject
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * An explicitly scoped, bounded traversal of the live TeraBox provider.
 * This is a disposable acquisition journal, not a second media library.
 * Unknown SHA-256 values remain null. Only the existing verification
 * engine can promote an original into the authoritative Nexus registry.
 */
internal object NexusCorpusInventory{
    private val P=NexusCorpusProtocol
    private const val JOB=0x4e435032
    // Work windows do not cap a retained population. SQLite long
    // ordinals, duplicate constraints and actual available storage govern.
    private const val CATALOGUE_PAGE=1024
    private const val MAX_ACTIVE_JOURNALS=64
    private const val PROVIDER_PAGE=100
    private val worker=AtomicBoolean(false)
    private class Journal(c:Context):SQLiteOpenHelper(c,"nexus_corpus_inventory_v1.sqlite",null,22){
        override fun onConfigure(db:SQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE inventory(id TEXT PRIMARY KEY,pkg TEXT NOT NULL,signer TEXT NOT NULL,collection_id TEXT NOT NULL,purpose TEXT NOT NULL,operation_key TEXT NOT NULL,secret TEXT NOT NULL,created INTEGER NOT NULL,expires INTEGER NOT NULL,state TEXT NOT NULL,error TEXT NOT NULL DEFAULT '',next_ordinal INTEGER NOT NULL DEFAULT 0,connection_epoch TEXT NOT NULL DEFAULT 'legacy',UNIQUE(pkg,signer,operation_key))")
            db.execSQL("CREATE TABLE folders(id INTEGER PRIMARY KEY AUTOINCREMENT,inventory_id TEXT NOT NULL REFERENCES inventory(id) ON DELETE CASCADE,path TEXT NOT NULL,page INTEGER NOT NULL DEFAULT 1,complete INTEGER NOT NULL DEFAULT 0,boundary TEXT NOT NULL DEFAULT '',UNIQUE(inventory_id,path))")
            db.execSQL("CREATE INDEX folders_work ON folders(inventory_id,complete,id)")
            db.execSQL("CREATE TABLE inventory_entries(inventory_id TEXT NOT NULL REFERENCES inventory(id) ON DELETE CASCADE,ordinal INTEGER NOT NULL,asset_id TEXT NOT NULL,fs_id INTEGER NOT NULL,path TEXT NOT NULL,bytes INTEGER NOT NULL,md5 TEXT NOT NULL,mime TEXT NOT NULL,revision TEXT NOT NULL,display_name TEXT NOT NULL DEFAULT '',modified INTEGER NOT NULL DEFAULT -1,registered_donor TEXT NOT NULL DEFAULT '',PRIMARY KEY(inventory_id,ordinal),UNIQUE(inventory_id,asset_id),UNIQUE(inventory_id,path))")
            db.execSQL("CREATE TABLE verification(id TEXT PRIMARY KEY,inventory_id TEXT NOT NULL REFERENCES inventory(id) ON DELETE CASCADE,ordinal INTEGER NOT NULL,state TEXT NOT NULL,sha TEXT,error TEXT NOT NULL DEFAULT '',updated INTEGER NOT NULL,UNIQUE(inventory_id,ordinal),FOREIGN KEY(inventory_id,ordinal) REFERENCES inventory_entries(inventory_id,ordinal) ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX verification_work ON verification(state,updated)")
            installVerificationRetry(db)
            NexusRegisteredVerificationHistory.install(db)
            db.execSQL("CREATE INDEX inventory_entries_fs_id ON inventory_entries(inventory_id,fs_id)")
            createFacts(db)
            createCapture(db)
            createFactProgress(db)
            createFactFailures(db)
            createDelta(db)
            NexusDeviceInventoryDelta.install(db)
            createRetainedRefresh(db)
            NexusInventoryFactReuse.install(db)
            NexusDeviceDirectoryDelta.install(db)
            createCatalogueOnly(db)
            createAssessmentDemand(db)
            createConnectionIndex(db)
            installDiscoveryRetry(db)
            installLocalSourceIndex(db)
        }
        private fun installLocalSourceIndex(db:SQLiteDatabase){
            // Sparse index, not another full index over a personal library.
            db.execSQL("CREATE INDEX IF NOT EXISTS inventory_entries_local_only ON inventory_entries(inventory_id,registered_donor) WHERE registered_donor IN ('nexus-neutral-visual-laboratory','nexus-neutral-sound-laboratory','nexus-neutral-public-geometry','nexus-neutral-public-animation')")
        }
        private fun installDiscoveryRetry(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE inventory_scan_retry(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE,"+
                "folder_id INTEGER NOT NULL REFERENCES folders(id) ON DELETE CASCADE,page INTEGER NOT NULL,"+
                "attempts INTEGER NOT NULL,retry_at INTEGER NOT NULL)")
        }
        private fun installVerificationRetry(db:SQLiteDatabase){
            db.execSQL("ALTER TABLE verification ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE verification ADD COLUMN retry_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE INDEX verification_due ON verification(retry_at,updated,id) WHERE state IN ('PENDING','VERIFYING')")
        }
        private fun createConnectionIndex(db:SQLiteDatabase){
            db.execSQL("CREATE INDEX inventory_connection_latest ON inventory(pkg,signer,collection_id,connection_epoch,purpose,created DESC,id DESC)")
        }
        private fun createAssessmentDemand(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE inventory_assessment_demand(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE,requested_at INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX inventory_latest_ready ON inventory(pkg,signer,collection_id,purpose,created DESC,id DESC) WHERE state='READY'")
            db.execSQL("CREATE INDEX inventory_active_work ON inventory(created,id) WHERE state IN ('PENDING','SCANNING')")
        }
        private fun createCatalogueOnly(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE inventory_catalogue_only(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE)")
        }
        private fun createRetainedRefresh(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE inventory_retained_refresh(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE,baseline_id TEXT NOT NULL REFERENCES inventory(id))")
        }
        private fun createDelta(db:SQLiteDatabase){
            db.execSQL("ALTER TABLE inventory_capture ADD COLUMN catalogue_identity TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE TABLE inventory_delta(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE,baseline_id TEXT NOT NULL,baseline_revision INTEGER NOT NULL,added INTEGER NOT NULL,updated INTEGER NOT NULL,removed INTEGER NOT NULL,unchanged INTEGER NOT NULL)")
        }
        private fun createFactFailures(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE fact_failures(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE,attempts INTEGER NOT NULL,retry_at INTEGER NOT NULL,error TEXT NOT NULL)")
        }
        private fun createFactProgress(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE fact_progress(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE,next_ordinal INTEGER NOT NULL DEFAULT 0,applied_evidence TEXT NOT NULL,target_evidence TEXT NOT NULL DEFAULT '',after_asset TEXT NOT NULL DEFAULT '',applied_proof TEXT NOT NULL DEFAULT '',target_proof TEXT NOT NULL DEFAULT '',after_proof TEXT NOT NULL DEFAULT '')")
            db.execSQL("CREATE TABLE fact_dirty(inventory_id TEXT NOT NULL,ordinal INTEGER NOT NULL,PRIMARY KEY(inventory_id,ordinal),FOREIGN KEY(inventory_id,ordinal) REFERENCES inventory_entries(inventory_id,ordinal) ON DELETE CASCADE)")
            db.execSQL("""CREATE TRIGGER fact_verify_change AFTER UPDATE OF state,sha ON verification
                WHEN NEW.state<>OLD.state OR COALESCE(NEW.sha,'')<>COALESCE(OLD.sha,'')
                BEGIN INSERT OR IGNORE INTO fact_dirty VALUES(NEW.inventory_id,NEW.ordinal); END""")
        }
        private fun createCapture(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE inventory_capture(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE,method TEXT NOT NULL,generation INTEGER NOT NULL,revision INTEGER NOT NULL,completed_at INTEGER NOT NULL)")
        }
        private fun createFacts(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE inventory_facts(inventory_id TEXT NOT NULL, ordinal INTEGER NOT NULL, sha TEXT, availability TEXT NOT NULL, integrity TEXT NOT NULL, provenance TEXT NOT NULL, eligibility TEXT NOT NULL, modality TEXT NOT NULL, PRIMARY KEY(inventory_id,ordinal), FOREIGN KEY(inventory_id,ordinal) REFERENCES inventory_entries(inventory_id,ordinal) ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX inventory_facts_sha ON inventory_facts(inventory_id,sha)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            check(oldVersion in 1..21&&newVersion==22)
            if(oldVersion<3){
            if(oldVersion<2){
                db.execSQL("ALTER TABLE inventory_entries ADD COLUMN display_name TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE inventory_entries ADD COLUMN modified INTEGER NOT NULL DEFAULT -1")
            }
            db.execSQL("ALTER TABLE folders ADD COLUMN boundary TEXT NOT NULL DEFAULT ''")
            // Existing partial offsets have no observed boundary receipt.
            // Retain them as failed history rather than silently skip entries.
            db.execSQL("UPDATE inventory SET state='FAILED',error='STALE' WHERE state IN ('PENDING','SCANNING') AND EXISTS(SELECT 1 FROM folders WHERE inventory_id=inventory.id AND complete=0 AND page>1)")
            }
            if(oldVersion<4)createFacts(db)
            if(oldVersion<5)createCapture(db)
            if(oldVersion<6)createFactProgress(db)
            if(oldVersion<7)createFactFailures(db)
            if(oldVersion<8)createDelta(db)
            if(oldVersion<9)db.execSQL("ALTER TABLE inventory_entries ADD COLUMN registered_donor TEXT NOT NULL DEFAULT ''")
            if(oldVersion in 6..9){
                db.execSQL("ALTER TABLE fact_progress ADD COLUMN applied_proof TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE fact_progress ADD COLUMN target_proof TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE fact_progress ADD COLUMN after_proof TEXT NOT NULL DEFAULT ''")
            }
            db.execSQL("CREATE INDEX IF NOT EXISTS inventory_entries_fs_id ON inventory_entries(inventory_id,fs_id)")
            if(oldVersion<11)NexusDeviceInventoryDelta.install(db)
            if(oldVersion<12)NexusRegisteredVerificationHistory.migrate(db)
            if(oldVersion<13)createRetainedRefresh(db)
            if(oldVersion<14)NexusInventoryFactReuse.install(db)
            if(oldVersion<15)NexusDeviceDirectoryDelta.install(db)
            if(oldVersion<16)createCatalogueOnly(db)
            if(oldVersion<17)createAssessmentDemand(db)
            if(oldVersion<18){
                // Bind historical observations to the pre-existing source
                // connection without changing any source ID or deleting rows.
                db.execSQL("ALTER TABLE inventory ADD COLUMN connection_epoch TEXT NOT NULL DEFAULT 'legacy'")
                createConnectionIndex(db)
            }
            if(oldVersion<19)installVerificationRetry(db)
            if(oldVersion<20)installDiscoveryRetry(db)
            if(oldVersion<22){db.execSQL("DROP INDEX IF EXISTS inventory_entries_local_only");installLocalSourceIndex(db)}
        }
    }
    private data class Inventory(val id:String,val pkg:String,val signer:String,val collection:String,val purpose:String,
        val operationKey:String,val secret:String,val expires:Long,val state:String,val error:String,val count:Long,
        val connectionEpoch:String)
    private data class Folder(val id:Long,val path:String,val page:Int,val boundary:String)
    internal data class Entry(val ordinal:Long,val id:String,val fsId:Long,val path:String,val bytes:Long,
        val md5:String,val mime:String,val revision:String,val name:String,val modified:Long,val registeredDonor:String="")
    private fun inventory(row:Cursor)=Inventory(row.getString(0),row.getString(1),row.getString(2),row.getString(3),
        row.getString(4),row.getString(5),row.getString(6),row.getLong(7),row.getString(8),row.getString(9),row.getLong(10),row.getString(11))
    private fun entry(row:Cursor)=Entry(row.getLong(0),row.getString(1),row.getLong(2),row.getString(3),
        row.getLong(4),row.getString(5),row.getString(6),row.getString(7),row.getString(8),row.getLong(9),row.getString(10))
    private const val COLUMNS="id,pkg,signer,collection_id,purpose,operation_key,secret,expires,state,error,next_ordinal,connection_epoch"
    // Exact local public courses use the same authenticated transport, not
    // the same broad registry population. Never select one as a Library
    // capture simply because it completed more recently.
    private const val ORDINARY_INVENTORY="operation_key NOT LIKE 'neutral-visual:%' AND operation_key NOT LIKE 'neutral-sound:%' AND operation_key NOT LIKE 'neutral-geometry:%' AND operation_key NOT LIKE 'neutral-animation:%' AND NOT EXISTS(SELECT 1 FROM inventory_entries local_source WHERE local_source.inventory_id=inventory.id AND local_source.registered_donor IN ('nexus-neutral-visual-laboratory','nexus-neutral-sound-laboratory','nexus-neutral-public-geometry','nexus-neutral-public-animation'))"
    private fun ordinaryInventory(db:SQLiteDatabase,i:Inventory)=!i.operationKey.startsWith("neutral-visual:",ignoreCase=true)&&
        !i.operationKey.startsWith("neutral-sound:",ignoreCase=true)&&!i.operationKey.startsWith("neutral-geometry:",ignoreCase=true)&&!i.operationKey.startsWith("neutral-animation:",ignoreCase=true)&&
        !db.rawQuery("SELECT 1 FROM inventory_entries WHERE inventory_id=? AND registered_donor IN ('nexus-neutral-visual-laboratory','nexus-neutral-sound-laboratory','nexus-neutral-public-geometry','nexus-neutral-public-animation') LIMIT 1",
            arrayOf(i.id)).use{it.moveToFirst()}
    private const val ENTRY_COLUMNS="ordinal,asset_id,fs_id,path,bytes,md5,mime,revision,display_name,modified,registered_donor"
    private const val INSERT_ENTRY="INSERT INTO inventory_entries(inventory_id,ordinal,asset_id,fs_id,path,bytes,md5,mime,revision,display_name,modified) VALUES(?,?,?,?,?,?,?,?,?,?,?)"
    private fun get(db:SQLiteDatabase,id:String):Inventory{
        P.require(P.uuid.matches(id),"SCHEMA","Invalid inventory ID")
        return db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE id=?",arrayOf(id)).use{
            P.require(it.moveToFirst(),"UNAVAILABLE","Inventory no longer retained");inventory(it)
        }
    }
    private fun requireOwner(c:Context,p:NexusPartnerBridge.Partner,i:Inventory){
        P.require(i.pkg==p.pkg&&i.signer==p.signer,"PERMISSION","Inventory belongs to another partner")
        NexusPartnerBridge.requireCorpusApproval(c,p)
    }
    private fun scope(c:Context,p:NexusPartnerBridge.Partner,i:Inventory):NexusCorpusConsent.Scope{
        requireOwner(c,p,i)
        val s=NexusCorpusConsent.requireScope(c,p,i.collection)
        NexusCorpusConsent.requireConnection(s,i.connectionEpoch)
        P.require(s.kind in setOf("terabox","device-tree","registry-all")&&s.allowsInventoryPurpose(i.purpose)&&(s.inherited||i.expires>System.currentTimeMillis())&&
            i.state!="CANCELLED","REVOKED","Inventory authorization ended")
        return s
    }
    private fun partner(i:Inventory)=NexusPartnerBridge.Partner(i.pkg,i.pkg,i.signer,true)
    private fun retention(i:Inventory,s:NexusCorpusConsent.Scope)=if(s.inherited)Long.MAX_VALUE else i.expires
    private fun summary(i:Inventory,s:NexusCorpusConsent.Scope)=JSONObject().put("inventoryId",i.id).put("collectionId",i.collection)
        .put("purpose",i.purpose).put("state",i.state).put("errorCode",i.error).put("observedAssetCount",i.count)
        .put("expiresAtEpochMs",retention(i,s)).put("consistency","observed-provider-traversal-not-atomic-provider-revision")
    private fun schedule(c:Context){
        val scheduler=c.getSystemService(JobScheduler::class.java)
        if(scheduler.getPendingJob(JOB)!=null)return
        val job=JobInfo.Builder(JOB,ComponentName(c,NexusCorpusInventoryJob::class.java))
            .setPersisted(true)
            .setRequiresStorageNotLow(true).setBackoffCriteria(30_000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
        P.require(scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS,"RESOURCE","Inventory worker could not be scheduled")
    }
    /** An explicit review leaves a durable proof frontier before this
     * dispatch. Demand only currently authorized matching inventories;
     * never create a new provider traversal or an acquisition. */
    internal fun reviewEvidenceChanged(c:Context,kind:String,sourceScope:String){
        if(kind=="direct")return
        val p=NexusPartnerBridge.embeddedOwner(c)
        val matching=NexusCorpusConsent.scopes(c,p).filter{
            it.kind==kind&&when(kind){"registry-all"->true;"terabox"->it.account==sourceScope;else->it.root==sourceScope}
        }
        if(matching.isEmpty())return
        var demanded=false
        Journal(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                for(source in matching){
                    db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE pkg=? AND signer=? AND collection_id=? AND connection_epoch=? AND purpose='library_read' AND $ORDINARY_INVENTORY AND state='READY' ORDER BY created DESC,id DESC LIMIT 1",
                        arrayOf(p.pkg,p.signer,source.id,source.connectionEpoch)).use{rows->
                        if(rows.moveToFirst()){
                            val i=inventory(rows);scope(c,p,i);markAssessmentDemand(db,i.id);demanded=true
                        }
                    }
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        if(demanded)schedule(c)
    }
    /** A historical immutable observation is not a running worker. Never
     * make the owner cancel retained evidence to start ordinary indexing. */
    private fun requireAdmissionCapacity(c:Context,db:SQLiteDatabase){
        val active=db.rawQuery("SELECT COUNT(*) FROM inventory WHERE state IN ('PENDING','SCANNING')",null).use{it.moveToFirst();it.getLong(0)}
        P.require(active<MAX_ACTIVE_JOURNALS,"RESOURCE","Too many in-flight source observations; complete an active request")
        P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Retained metadata storage budget exhausted; no historical observations were removed")
    }
    private fun markAssessmentDemand(db:SQLiteDatabase,id:String){
        db.execSQL("INSERT OR IGNORE INTO inventory_assessment_demand VALUES(?,?)",arrayOf(id,System.currentTimeMillis()))
    }
    private fun retainedRefreshBase(db:SQLiteDatabase,id:String):String?=
        db.rawQuery("SELECT baseline_id FROM inventory_retained_refresh WHERE inventory_id=?",arrayOf(id)).use{
            if(it.moveToFirst())it.getString(0)else null
        }
    @Synchronized fun begin(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject=
        beginInternal(c,p,b,null)
    @Synchronized internal fun beginRetainedRefresh(c:Context,p:NexusPartnerBridge.Partner,collection:String,
                                                     baseline:String,key:String):JSONObject=
        beginInternal(c,p,JSONObject().put("collectionId",collection).put("purpose","library_read").put("inventoryKey",key),baseline)
    private fun catalogueOnly(db:SQLiteDatabase,id:String):Boolean=
        db.rawQuery("SELECT 1 FROM inventory_catalogue_only WHERE inventory_id=?",arrayOf(id)).use{it.moveToFirst()}
    /** Whole-Library intake uses the existing scanner exclusively. A missing
     * or concurrently changing catalogue must not start another traversal. */
    @Synchronized internal fun beginCatalogueObservation(c:Context,p:NexusPartnerBridge.Partner,collection:String,key:String):JSONObject=
        beginInternal(c,p,JSONObject().put("collectionId",collection).put("purpose","library_read").put("inventoryKey",key),null,true)
    private fun beginInternal(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject,baseline:String?,onlyCatalogue:Boolean=false):JSONObject{
        val s=NexusCorpusConsent.requireScope(c,p,P.text(b,"collectionId",64))
        val purpose=P.purposes(JSONArray().put(P.text(b,"purpose",80))).single()
        P.require(!onlyCatalogue||(s.inherited&&s.kind=="terabox"&&s.root=="/"&&purpose=="library_read"),"PERMISSION","Catalogue-only observation requires an inherited cloud account root")
        P.require(s.kind in setOf("terabox","device-tree","registry-all")&&s.allowsInventoryPurpose(purpose),"PERMISSION","Authorize an exact provider folder and purpose")
        val key=P.text(b,"inventoryKey",128)
        P.require(key.matches(Regex("^[A-Za-z0-9._:-]+$")),"SCHEMA","Invalid inventory key")
        val i=Journal(c).use{h->
            val db=h.writableDatabase;db.beginTransaction()
            try{
                val existing=db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE pkg=? AND signer=? AND operation_key=?",
                    arrayOf(p.pkg,p.signer,key)).use{if(it.moveToFirst())inventory(it)else null}
                if(existing!=null){
                    P.require(existing.collection==s.id&&existing.purpose==purpose&&
                        (baseline==null||retainedRefreshBase(db,existing.id)==baseline)&&(!onlyCatalogue||catalogueOnly(db,existing.id)),
                        "STALE","Inventory key already binds another scope or refresh base")
                    scope(c,p,existing);db.setTransactionSuccessful();existing
                }else{
                    requireAdmissionCapacity(c,db)
                    if(baseline!=null){
                        val prior=get(db,baseline)
                        scope(c,p,prior)
                        P.require(s.inherited&&s.kind in setOf("registry-all","terabox")&&prior.collection==s.id&&
                            prior.purpose=="library_read"&&prior.state=="READY","STALE","Retained refresh requires its completed source baseline")
                        P.require(db.rawQuery("SELECT 1 FROM inventory_capture WHERE inventory_id=? AND method IN ('retained-registry-revision','retained-terabox-catalogue')",arrayOf(baseline)).use{it.moveToFirst()},
                            "STALE","Retained refresh requires a tracked catalogue revision")
                    }
                    val now=System.currentTimeMillis();val id=UUID.randomUUID().toString()
                    db.execSQL("INSERT INTO inventory(id,pkg,signer,collection_id,purpose,operation_key,secret,created,expires,connection_epoch,state) VALUES(?,?,?,?,?,?,?,?,?,?,'PENDING')",
                        arrayOf(id,p.pkg,p.signer,s.id,purpose,key,UUID.randomUUID().toString()+UUID.randomUUID().toString(),now,if(s.inherited)Long.MAX_VALUE else minOf(s.expires,now+P.RETENTION),s.connectionEpoch))
                    val root=if(s.kind=="device-tree")NexusCorpusDevice.root(c,s.root) else s.root
                    db.execSQL("INSERT INTO folders(inventory_id,path) VALUES(?,?)",arrayOf(id,root))
                    if(s.kind=="device-tree")NexusDeviceInventoryDelta.begin(db,id,root)
                    if(baseline!=null)db.execSQL("INSERT INTO inventory_retained_refresh VALUES(?,?)",arrayOf(id,baseline))
                    if(onlyCatalogue)db.execSQL("INSERT INTO inventory_catalogue_only VALUES(?)",arrayOf(id))
                    val created=get(db,id);db.setTransactionSuccessful();created
                }
            }finally{db.endTransaction()}
        }
        if(i.state in setOf("PENDING","SCANNING"))schedule(c)
        return JSONObject().put("inventory",summary(i,s))
    }
    /** New targeted retained observation. Only the selected known subtree
     * is enumerated. Existing native jobs keep their original inventory ID. */
    @Synchronized internal fun beginDeviceRefresh(c:Context,p:NexusPartnerBridge.Partner,collection:String,
                                              baseline:String,target:String,key:String):JSONObject{
        val s=NexusCorpusConsent.requireScope(c,p,collection)
        P.require(s.inherited&&s.kind=="device-tree"&&key.matches(Regex("^[A-Za-z0-9._:-]{1,128}$")),"PERMISSION","Invalid device observation request")
        val created=Journal(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                val existing=db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE pkg=? AND signer=? AND operation_key=?",arrayOf(p.pkg,p.signer,key)).use{
                    if(it.moveToFirst())inventory(it)else null
                }
                if(existing!=null){
                    scope(c,p,existing)
                    P.require(existing.collection==collection&&NexusDeviceInventoryDelta.matchesRequest(db,existing.id,baseline,target),"STALE","Observation request changed")
                    db.setTransactionSuccessful();existing
                }else{
                    val prior=get(db,baseline);scope(c,p,prior)
                    val root=NexusDeviceInventoryDelta.root(db,baseline)
                    P.require(prior.state=="READY"&&prior.collection==collection&&prior.purpose=="library_read"&&root!=null&&
                        NexusDeviceInventoryDelta.targetKnown(db,baseline,target,root!!),"STALE","Complete retained directory membership required; observe the source or a known parent first")
                    P.require(NexusCorpusDevice.stat(c,s.root,target).directory,"STALE","Selected subtree is no longer a directory")
                    requireAdmissionCapacity(c,db)
                    val id=UUID.randomUUID().toString()
                    db.execSQL("INSERT INTO inventory(id,pkg,signer,collection_id,purpose,operation_key,secret,created,expires,connection_epoch,state) VALUES(?,?,?,?,?,?,?,?,?,?,'PENDING')",
                        arrayOf(id,p.pkg,p.signer,collection,"library_read",key,UUID.randomUUID().toString()+UUID.randomUUID().toString(),System.currentTimeMillis(),Long.MAX_VALUE,s.connectionEpoch))
                    val copied=NexusDeviceInventoryDelta.seed(db,id,baseline,target,prior.count)
                    P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory metadata storage exhausted")
                    db.execSQL("UPDATE inventory SET next_ordinal=? WHERE id=?",arrayOf(copied,id))
                    scope(c,p,get(db,id));val result=get(db,id);db.setTransactionSuccessful();result
                }
            }finally{db.endTransaction()}
        }
        if(created.state in setOf("PENDING","SCANNING"))schedule(c)
        return JSONObject().put("inventory",summary(created,s))
    }
    internal data class DeviceProbeSlice(val ready:NexusDeviceDirectoryDelta.Ready?,val more:Boolean)
    internal fun probeDeviceSlice(c:Context,p:NexusPartnerBridge.Partner,id:String,stop:()->Boolean):DeviceProbeSlice=
        Journal(c).use{h->
            val db=h.writableDatabase;val i=get(db,id);val s=scope(c,p,i)
            if(i.state!="READY"||s.kind!="device-tree"||!s.inherited||i.purpose!="library_read")return@use DeviceProbeSlice(null,false)
            val before=NexusDeviceDirectoryDelta.progress(db,s.id)
            val cycle=if(before!=null&&before.optString("baselineInventoryId")==i.id)before.optLong("completedCycles") else 0L
            val ready=NexusDeviceDirectoryDelta.probe(c,db,s.id,s.root,i.id,8,stop){scope(c,p,get(db,i.id));Unit}
            val after=NexusDeviceDirectoryDelta.progress(db,s.id)
            // Continue a bounded metadata observation cycle, but do not
            // begin a new cycle immediately when all directories were visited.
            DeviceProbeSlice(ready,ready==null&&after!=null&&after.optLong("completedCycles")==cycle)
        }
    internal fun probeDevice(c:Context,p:NexusPartnerBridge.Partner,id:String,stop:()->Boolean):NexusDeviceDirectoryDelta.Ready?=
        probeDeviceSlice(c,p,id,stop).ready
    internal fun abandonDeviceProbe(c:Context,p:NexusPartnerBridge.Partner,collection:String,baseline:String,key:String){
        NexusCorpusConsent.requireScope(c,p,collection)
        Journal(c).use{h->NexusDeviceDirectoryDelta.abandon(h.writableDatabase,collection,baseline,key)}
    }
    @Synchronized internal fun beginDeviceDirectoryRefresh(c:Context,p:NexusPartnerBridge.Partner,collection:String,
                                              baseline:String,target:String,probeKey:String,key:String):JSONObject{
        val s=NexusCorpusConsent.requireScope(c,p,collection)
        P.require(s.inherited&&s.kind=="device-tree"&&key.matches(Regex("^[A-Za-z0-9._:-]{1,128}$")),"PERMISSION","Invalid device directory request")
        val created=Journal(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                val existing=db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE pkg=? AND signer=? AND operation_key=?",arrayOf(p.pkg,p.signer,key)).use{
                    if(it.moveToFirst())inventory(it)else null
                }
                if(existing!=null){
                    scope(c,p,existing)
                    P.require(existing.collection==collection&&NexusDeviceDirectoryDelta.matchesRequest(db,existing.id,baseline,target,probeKey),"STALE","Directory observation request changed")
                    db.setTransactionSuccessful();existing
                }else{
                    val prior=get(db,baseline);scope(c,p,prior)
                    P.require(prior.state=="READY"&&prior.collection==collection&&prior.purpose=="library_read","STALE","Completed device baseline required")
                    requireAdmissionCapacity(c,db)
                    val id=UUID.randomUUID().toString()
                    db.execSQL("INSERT INTO inventory(id,pkg,signer,collection_id,purpose,operation_key,secret,created,expires,connection_epoch,state) VALUES(?,?,?,?,?,?,?,?,?,?,'PENDING')",
                        arrayOf(id,p.pkg,p.signer,collection,"library_read",key,UUID.randomUUID().toString()+UUID.randomUUID().toString(),System.currentTimeMillis(),Long.MAX_VALUE,s.connectionEpoch))
                    val copied=NexusDeviceDirectoryDelta.seed(db,id,collection,baseline,target,probeKey,prior.count,Long.MAX_VALUE,Long.MAX_VALUE)
                    P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory metadata storage exhausted")
                    db.execSQL("UPDATE inventory SET next_ordinal=? WHERE id=?",arrayOf(copied,id))
                    scope(c,p,get(db,id));val result=get(db,id);db.setTransactionSuccessful();result
                }
            }finally{db.endTransaction()}
        }
        if(created.state in setOf("PENDING","SCANNING"))schedule(c)
        return JSONObject().put("inventory",summary(created,s))
    }
    internal fun latestDeviceBaseline(c:Context,p:NexusPartnerBridge.Partner,collection:String):String?=Journal(c).use{h->
        val s=NexusCorpusConsent.requireScope(c,p,collection)
        P.require(s.kind=="device-tree"&&s.inherited,"PERMISSION","Connected device tree required")
        val db=h.readableDatabase
        db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE pkg=? AND signer=? AND collection_id=? AND connection_epoch=? AND purpose='library_read' AND state='READY' AND id IN (SELECT inventory_id FROM device_layout WHERE complete=1) ORDER BY created DESC,id DESC LIMIT 1",arrayOf(p.pkg,p.signer,collection,s.connectionEpoch)).use{
            if(it.moveToFirst()){val i=inventory(it);scope(c,p,i);i.id}else null
        }
    }
    // Host-only metadata read for optional preview preparation. Never
    // starts evidence verification, intelligence or a new provider traversal.
    internal data class CapturePin(val identity:String,val generation:Int,val revision:Long){
        fun json()=JSONObject().put("identity",identity).put("generation",generation).put("revision",revision)
    }
    internal data class RetainedObservation(val id:String,val key:String,val state:String,val capture:CapturePin?=null)
    /** Reuse one existing request identity across host entry points. No provider I/O. */
    internal fun latestRetainedObservation(c:Context,p:NexusPartnerBridge.Partner,collection:String):RetainedObservation?=
        Journal(c).use{h->
            val s=NexusCorpusConsent.requireScope(c,p,collection)
            P.require(s.inherited&&s.kind in setOf("registry-all","terabox","device-tree"),"PERMISSION","Connected Library source required")
            h.readableDatabase.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE pkg=? AND signer=? AND collection_id=? AND connection_epoch=? AND purpose='library_read' AND $ORDINARY_INVENTORY AND state IN ('READY','PENDING','SCANNING') AND (state='READY' OR NOT EXISTS(SELECT 1 FROM inventory_retained_refresh rr WHERE rr.inventory_id=inventory.id)) ORDER BY CASE WHEN state='READY' THEN 0 ELSE 1 END,created DESC,id DESC LIMIT 1",arrayOf(p.pkg,p.signer,collection,s.connectionEpoch)).use{
                if(it.moveToFirst()){val i=inventory(it);scope(c,p,i);RetainedObservation(i.id,i.operationKey,i.state)}else null
            }
        }
    internal fun findObservationByKey(c:Context,p:NexusPartnerBridge.Partner,collection:String,key:String,
                                      includeCapture:Boolean=false):RetainedObservation?=
        Journal(c).use{h->
            NexusCorpusConsent.requireScope(c,p,collection)
            val db=h.readableDatabase
            val observed=db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE pkg=? AND signer=? AND operation_key=?",arrayOf(p.pkg,p.signer,key)).use{
                if(!it.moveToFirst())null else inventory(it)
            }?:return@use null
            P.require(observed.collection==collection&&observed.purpose=="library_read","STALE","Retained request belongs to another scope")
            if(observed.state=="CANCELLED")return@use null
            scope(c,p,observed)
            val capture=if(includeCapture)db.rawQuery(
                "SELECT catalogue_identity,generation,revision FROM inventory_capture WHERE inventory_id=? AND method IN ('retained-terabox-catalogue','retained-registry-revision')",arrayOf(observed.id)).use{
                if(it.moveToFirst())CapturePin(it.getString(0),it.getInt(1),it.getLong(2)) else null
            }else null
            RetainedObservation(observed.id,observed.operationKey,observed.state,capture)
        }
    internal fun latestPreviewInventory(c:Context,p:NexusPartnerBridge.Partner,collection:String):String?{
        val s=NexusCorpusConsent.requireScope(c,p,collection)
        P.require(s.kind=="device-tree"&&s.inherited,"PERMISSION","Connected device folder required")
        return latestRetainedObservation(c,p,collection)?.id
    }
    /** Every page and open rechecks all pinned observations, including
     * those traversed on previous pages. An unfinished journal may append
     * rows but may not replace or cancel the originally pinned extent. */
    internal fun validateRetainedQuerySources(c:Context,p:NexusPartnerBridge.Partner,sources:List<NexusRetainedLibraryQuery.Source>){
        Journal(c).use{h->
            val db=h.readableDatabase
            if(android.os.Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly()else db.beginTransactionNonExclusive()
            try{
                for(source in sources){
                    val current=NexusCorpusConsent.requireScope(c,p,source.collection)
                    NexusCorpusConsent.requireConnection(current,source.connectionEpoch)
                    if(source.inventory.isEmpty())continue
                    val i=get(db,source.inventory);val s=scope(c,p,i)
                    P.require(s.id==source.collection&&s.kind==source.kind&&s.root==source.root&&s.inherited&&
                        i.purpose=="library_read"&&ordinaryInventory(db,i)&&i.count>=source.count&&
                        (source.state!="READY"||i.state=="READY"&&i.count==source.count),
                        "STALE","Pinned Library observation changed; reopen the query")
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    internal fun previewRows(c:Context,p:NexusPartnerBridge.Partner,id:String,first:Long,limit:Int):List<Entry> = Journal(c).use{h->
        val db=h.readableDatabase;val i=get(db,id);val s=scope(c,p,i)
        P.require(s.kind=="device-tree"&&s.inherited&&i.purpose=="library_read","PERMISSION","Expected retained device observation")
        P.require(i.state in setOf("READY","PENDING","SCANNING")&&first in 0..i.count&&limit in 1..128,"STATE","Preview inventory cursor unavailable")
        val result=db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND ordinal>=? AND ordinal<? ORDER BY ordinal LIMIT ?",arrayOf(id,first.toString(),i.count.toString(),limit.toString())).use{rows->
            buildList{while(rows.moveToNext())add(entry(rows))}
        }
        P.require(result.withIndex().all{(index,e)->e.ordinal==first+index},"INTEGRITY","Preview observation lost ordinal continuity")
        scope(c,p,get(db,id));result
    }
    /** One-time preview producer migration over an exact retained device
     * observation. This is a filtered metadata cursor, not a rescan of the
     * connected folder or a new inventory request. */
    internal fun previewAnimationRows(c:Context,p:NexusPartnerBridge.Partner,id:String,first:Long,before:Long,limit:Int):List<Entry> =
        previewFormatRows(c,p,id,first,before,limit,false)
    internal fun previewLegacyGridRows(c:Context,p:NexusPartnerBridge.Partner,id:String,first:Long,before:Long,limit:Int):List<Entry> =
        previewFormatRows(c,p,id,first,before,limit,true)
    private fun previewFormatRows(c:Context,p:NexusPartnerBridge.Partner,id:String,first:Long,before:Long,limit:Int,grid:Boolean):List<Entry> = Journal(c).use{h->
        val db=h.readableDatabase;val i=get(db,id);val s=scope(c,p,i)
        P.require(s.kind=="device-tree"&&s.inherited&&i.purpose=="library_read","PERMISSION","Expected retained device observation")
        P.require(i.state in setOf("READY","PENDING","SCANNING")&&first in 0..before&&before<=i.count&&limit in 1..128,"STATE","Animation preview inventory cursor unavailable")
        val format=if(grid)"(LOWER(display_name) LIKE '%.xls' OR (mime='application/vnd.ms-excel' AND LOWER(display_name) NOT LIKE '%.csv' AND LOWER(display_name) NOT LIKE '%.xlsx'))"
            else "(mime='image/x-ugoira' OR LOWER(display_name) LIKE '%.ugoira.zip' OR LOWER(display_name) LIKE '%.ugoira')"
        val result=db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND ordinal>=? AND ordinal<? AND " +
            "$format ORDER BY ordinal LIMIT ?",
            arrayOf(id,first.toString(),before.toString(),limit.toString())).use{rows->buildList{while(rows.moveToNext())add(entry(rows))}}
        scope(c,p,get(db,id));result
    }
    /** Host-local literal metadata query. This is not a new native
     * intelligence protocol; the pinned upstream has no matching search
     * operation. No source scan, original read or verification is started. */
    internal fun retainedQuerySources(c:Context,p:NexusPartnerBridge.Partner,only:String?=null):List<NexusRetainedLibraryQuery.Source> = Journal(c).use{h->
        val scopes=NexusCorpusConsent.scopes(c,p).filter{only==null||it.id==only}.sortedBy{it.id}
        val db=h.readableDatabase
        if(android.os.Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly()else db.beginTransactionNonExclusive()
        try{
            scopes.map{s->
                val latest=db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE pkg=? AND signer=? AND collection_id=? AND connection_epoch=? AND purpose='library_read' AND $ORDINARY_INVENTORY AND state IN ('READY','PENDING','SCANNING','FAILED') AND (state='READY' OR NOT EXISTS(SELECT 1 FROM inventory_retained_refresh rr WHERE rr.inventory_id=inventory.id)) ORDER BY CASE WHEN state='READY' THEN 0 ELSE 1 END,created DESC,id DESC LIMIT 1",arrayOf(p.pkg,p.signer,s.id,s.connectionEpoch)).use{
                    if(it.moveToFirst())inventory(it)else null
                }
                if(latest==null)NexusRetainedLibraryQuery.Source(s.id,s.kind,s.root,"",0L,"NOT_CAPTURED","",s.connectionEpoch)
                else{
                    scope(c,p,latest)
                    val capture=db.rawQuery("SELECT method,catalogue_identity,generation,revision FROM inventory_capture WHERE inventory_id=?",arrayOf(latest.id)).use{
                        if(it.moveToFirst())P.canonical(JSONArray().put(it.getString(0)).put(it.getString(1)).put(it.getInt(2)).put(it.getLong(3)))
                        else NexusDeviceInventoryDelta.report(db,latest.id)?.let{P.canonical(it)}.orEmpty()
                    }
                    NexusRetainedLibraryQuery.Source(s.id,s.kind,s.root,latest.id,latest.count,latest.state,capture,s.connectionEpoch)
                }
            }
        }finally{db.endTransaction()}
    }
    internal fun retainedQueryRows(c:Context,p:NexusPartnerBridge.Partner,source:NexusRetainedLibraryQuery.Source,
                                  filter:NexusRetainedLibraryQuery.Filter,first:Long,limit:Int):List<Entry> = Journal(c).use{h->
        val db=h.readableDatabase
        val i=get(db,source.inventory)
        val s=scope(c,p,i)
        P.require(s.id==source.collection&&s.kind==source.kind&&s.root==source.root&&s.connectionEpoch==source.connectionEpoch&&s.inherited&&i.purpose=="library_read"&&
            i.count>=source.count&&first in 0..source.count&&limit in 1..129,"STALE","Retained query source changed")
        val clauses=ArrayList<String>()
        val args=ArrayList<String>()
        clauses.add("inventory_id=? AND ordinal>=? AND ordinal<?")
        args.add(i.id);args.add(first.toString());args.add(source.count.toString())
        if(filter.name.isNotEmpty()){
            // instr treats %, _, quotes and backslashes as literal text.
            // SQLite NOCASE/lower folds ASCII only; non-ASCII is exact.
            clauses.add("(instr(lower(display_name),lower(?))>0 OR (display_name='' AND instr(lower(path),lower(?))>0))")
            args.add(filter.name);args.add(filter.name)
        }
        if(filter.mimePrefix.isNotEmpty()){
            clauses.add("substr(mime,1,?)=?")
            args.add(filter.mimePrefix.length.toString());args.add(filter.mimePrefix)
        }
        if(filter.minimumBytes!=null){clauses.add("bytes>=?");args.add(filter.minimumBytes.toString())}
        if(filter.maximumBytes!=null){clauses.add("bytes>=0 AND bytes<=?");args.add(filter.maximumBytes.toString())}
        args.add(limit.toString())
        val result=db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE "+clauses.joinToString(" AND ")+" ORDER BY ordinal LIMIT ?",args.toTypedArray()).use{rows->
            buildList{while(rows.moveToNext())add(entry(rows))}
        }
        scope(c,p,get(db,i.id));result
    }
    internal fun retainedOrderedQuery(c:Context,p:NexusPartnerBridge.Partner,pin:NexusRetainedLibraryQuery.Pin,
                                      cursor:NexusRetainedLibraryQuery.Cursor?,limit:Int):List<NexusRetainedLibraryQuery.Row> = Journal(c).use{h->
        val sources=pin.sources.withIndex().filter{(_,s)->s.inventory.isNotEmpty()&&
            (pin.filter.collection.isEmpty()||pin.filter.collection==s.collection)}
        if(sources.isEmpty())return@use emptyList()
        val db=h.readableDatabase
        if(android.os.Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly()else db.beginTransactionNonExclusive()
        try{
            for((_,source) in sources){
                val i=get(db,source.inventory);val s=scope(c,p,i)
                P.require(s.id==source.collection&&s.kind==source.kind&&s.root==source.root&&s.connectionEpoch==source.connectionEpoch&&
                    s.inherited&&i.purpose=="library_read"&&ordinaryInventory(db,i)&&i.count>=source.count&&
                    (source.state!="READY"||i.state=="READY"&&i.count==source.count),"STALE","Pinned ordered source changed")
            }
            val f=pin.filter
            val plan=NexusRetainedOrder.Plan(sources.map{(index,s)->NexusRetainedOrder.Source(index,s.inventory,s.count,s.collection,s.kind)},
                f.order,f.name,f.mimePrefix,f.minimumBytes,f.maximumBytes)
            val anchor=cursor?.let{
                val q=plan.anchor(it.source,it.nextOrdinal)
                db.rawQuery(q.sql,q.args).use{row->
                    P.require(row.moveToFirst(),"STALE","Retained ordered continuation no longer belongs to the filtered population")
                    NexusRetainedOrder.Anchor(row.getString(0),row.getLong(1),row.getLong(2),row.getString(3))
                }
            }
            val q=plan.page(anchor,limit)
            val rows=db.rawQuery(q.sql,q.args).use{cursor->buildList{
                while(cursor.moveToNext())add(NexusRetainedLibraryQuery.Row(pin.sources[cursor.getInt(11)],entry(cursor)))
            }}
            db.setTransactionSuccessful();rows
        }finally{db.endTransaction()}
    }
    internal fun openRetainedHostOriginal(c:Context,p:NexusPartnerBridge.Partner,source:NexusRetainedLibraryQuery.Source,row:Entry):android.net.Uri{
        // Revalidate the exact historical observation, then use its real
        // operational source URI for existing specialist readers. A normal
        // UI read does not gain canonical or acquisition authority.
        val selected=observed(c,p,JSONObject().put("inventoryId",source.inventory)
            .put("assetId",row.id).put("sourceRevision",row.revision))
        P.require(selected.scope.id==source.collection&&selected.scope.connectionEpoch==source.connectionEpoch&&selected.entry==row&&row.ordinal<source.count,"STALE","Retained query selection changed")
        // Keep the original tied to the exact cancellable inventory lease.
        return android.net.Uri.parse(original(c,p,JSONObject().put("inventoryId",source.inventory)
            .put("assetId",row.id).put("sourceRevision",row.revision)).getJSONObject("original").getString("uri"))
    }
    fun status(c:Context,p:NexusPartnerBridge.Partner,id:String):JSONObject=Journal(c).use{h->
        val i=get(h.readableDatabase,id);val s=scope(c,p,i)
        val pending=h.readableDatabase.rawQuery("SELECT 1 FROM verification WHERE inventory_id=? AND state IN ('PENDING','VERIFYING') LIMIT 1",arrayOf(id)).use{it.moveToFirst()}
        if(i.state in setOf("PENDING","SCANNING")||pending)schedule(c)
        JSONObject().put("inventory",summary(i,s))
    }
    @Synchronized fun resume(c:Context,p:NexusPartnerBridge.Partner,id:String):JSONObject{
        val result=Journal(c).use{h->
            val db=h.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                val i=get(db,id);val s=scope(c,p,i)
                P.require(i.state=="FAILED"&&i.error in setOf("UNAVAILABLE","RESOURCE"),"STALE","Only a transient failed inventory may resume its retained checkpoint")
                requireAdmissionCapacity(c,db)
                db.execSQL("UPDATE inventory SET state='PENDING',error='' WHERE id=?",arrayOf(id))
                val result=JSONObject().put("inventory",summary(get(db,id),s))
                db.setTransactionSuccessful();result
            }finally{db.endTransaction()}
        }
        schedule(c);return result
    }
    @Synchronized fun cancel(c:Context,p:NexusPartnerBridge.Partner,id:String):JSONObject=Journal(c).use{h->
        val db=h.writableDatabase
        db.beginTransaction()
        try{
            val i=get(db,id);requireOwner(c,p,i)
            db.execSQL("UPDATE inventory SET state='CANCELLED' WHERE id=?",arrayOf(id))
            db.delete("verification","inventory_id=?",arrayOf(id))
            db.delete("inventory_entries","inventory_id=?",arrayOf(id))
            db.delete("folders","inventory_id=?",arrayOf(id))
            db.delete("device_members","inventory_id=?",arrayOf(id))
            db.delete("device_layout","inventory_id=?",arrayOf(id))
            db.delete("inventory_assessment_demand","inventory_id=?",arrayOf(id))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        JSONObject().put("inventoryId",id).put("state","CANCELLED")
    }
    private fun cursor(i:Inventory,ordinal:Long)=ordinal.toString()+"."+P.signature(i.secret,i.id+":inventory:"+ordinal)
    private fun position(i:Inventory,raw:Any?):Long{
        if(raw==null||raw==JSONObject.NULL)return 0
        P.require(raw is String,"CURSOR","Invalid inventory cursor")
        val s=raw as String
        val ordinal=s.substringBefore('.').toLongOrNull()?:throw NexusCorpusProtocol.Denied("CURSOR","Invalid inventory ordinal")
        P.require(ordinal in 0..i.count&&P.equalSecret(s,cursor(i,ordinal)),"CURSOR","Cursor does not bind this retained inventory")
        return ordinal
    }
    internal fun asset(e:Entry,s:NexusCorpusConsent.Scope):JSONObject {
        P.require(s.kind!="registry-all","INTEGRITY","Registered projection requires its recorded donor")
        return JSONObject().put("assetId",e.id).put("sourceRevision",e.revision)
        .put("providerIdentity",if(s.kind=="device-tree")e.path else e.fsId.toString())
        .put("displayName",e.name.ifBlank{e.path.substringAfterLast('/')})
        .put("relativePath",if(s.kind!="terabox")JSONObject.NULL else e.path.removePrefix(s.root).trimStart('/'))
        .put("modified",if(e.modified>0)e.modified else JSONObject.NULL)
        .put("originalBytes",if(e.bytes>=0)e.bytes else JSONObject.NULL).put("providerMd5",if(e.md5.isEmpty())JSONObject.NULL else e.md5)
        .put("mime",e.mime).put("originalSha256",JSONObject.NULL).put("verificationStatus","not-verified-by-this-inventory")
    }
    private fun inventoryAsset(c:Context,e:Entry,s:NexusCorpusConsent.Scope):JSONObject {
        if(s.kind!="registry-all")return asset(e,s)
        // v8 journals did not retain the donor. Resolve only the exact existing
        // location and mark this as a current lookup, not a historical assertion.
        val captured=e.registeredDonor.isNotEmpty()
        val donor=if(captured)e.registeredDonor else registered(c,e).sourceKind
        return NexusRegisteredSource.inventoryPin(s.id,e.id,e.fsId,e.path,e.bytes,e.revision,
            e.name,e.mime,donor,e.modified,captured)
    }
    fun page(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject,budget:Int):JSONObject=Journal(c).use{h->
        val db=h.readableDatabase;val i=get(db,P.text(b,"inventoryId",64));val s=scope(c,p,i)
        P.require(i.state in setOf("PENDING","SCANNING","READY","FAILED"),"STATE","Inventory is unavailable")
        if(i.state in setOf("PENDING","SCANNING"))schedule(c)
        val first=position(i,b.opt("cursor"));val limit=P.integer(b,"limit",1,P.MAX_PAGE.toLong()).toInt()
        val rows=JSONArray();var used=2048
        db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND ordinal>=? AND ordinal<? ORDER BY ordinal LIMIT ?",
            arrayOf(i.id,first.toString(),i.count.toString(),limit.toString())).use{r->
            while(r.moveToNext()){
                val e=entry(r);P.require(e.ordinal==first+rows.length(),"INTEGRITY","Inventory ordinal gap")
                val a=inventoryAsset(c,e,s)
                val size=P.utf8(a.toString()).size+1;if(used+size>budget)break
                rows.put(a);used+=size
            }
        }
        val next=first+rows.length()
        P.require(next<=i.count&&(next==i.count||rows.length()>0),"RESOURCE","Reply cannot hold next complete inventory entry")
        scope(c,p,get(db,i.id))
        JSONObject().put("inventory",summary(i,s)).put("first",first).put("assets",rows)
            .put("next",if(next==i.count&&i.state=="READY")JSONObject.NULL else cursor(i,next))
            .put("complete",next==i.count&&i.state=="READY")
            .put("awaitingMore",next==i.count&&i.state in setOf("PENDING","SCANNING"))
    }
    private fun entryById(db:SQLiteDatabase,i:Inventory,id:String):Entry=
        db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND asset_id=?",arrayOf(i.id,id)).use{
            P.require(it.moveToFirst(),"PERMISSION","Asset is not in this inventory");entry(it)
        }
    /** Reopen the same READY, byte-verified inventory row, independent of
     * the client's copy of the metadata. No read, retry, or scan is started. */
    fun requireExactCloudRead(c:Context,l:NexusCorpusSnapshots.Lease,source:NexusCorpusSnapshots.Source,
                              witness:NexusObservedCloudRead.Witness):FgCloudRevision.Selection=Journal(c).use{h->
        val db=h.readableDatabase
        val i=get(db,witness.inventory)
        val current=scope(c,l.partner,i)
        P.require(i.state=="READY"&&i.purpose=="library_read","STALE","Observed original population is no longer ready")
        val e=entryById(db,i,source.asset.getString("assetId"))
        val sha=db.rawQuery("SELECT sha FROM verification WHERE inventory_id=? AND ordinal=? AND state='READY'",
            arrayOf(i.id,e.ordinal.toString())).use{if(it.moveToFirst())it.getString(0)else null}
        NexusObservedCloudRead.pin(witness,current,l.scope,e,source,sha)
    }

    /** Original reads do not depend on verification or a completed scan.
     * The issued token identifies an observed entry, not a byte digest. */
    data class Observed(val inventoryId:String,val entry:Entry,val scope:NexusCorpusConsent.Scope,val expires:Long)
    private fun readToken(i:Inventory,e:Entry,expires:Long)=P.signature(i.secret,
        "observed:"+i.id+":"+e.ordinal+":"+e.revision+":"+expires)
    private fun observed(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):Observed=Journal(c).use{h->
        val db=h.readableDatabase;val i=get(db,P.text(b,"inventoryId",64));val s=scope(c,p,i)
        val e=entryById(db,i,P.text(b,"assetId",256))
        P.require(e.revision==P.text(b,"sourceRevision",64),"STALE","Observed source changed")
        Observed(i.id,e,s,minOf(retention(i,s),System.currentTimeMillis()+P.LEASE))
    }
    fun original(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject{
        val selected=observed(c,p,b)
        // A registered inventory read must retain its inventory lease:
        // delegating to an ordinary live locator loses cancellation authority.
        if(selected.scope.kind=="registry-all")registered(c,selected.entry)
        else NexusObservedLibrary.check(c,selected)
        return Journal(c).use{h->
            val i=get(h.readableDatabase,selected.inventoryId);scope(c,p,i)
            val e=selected.entry
            val uri=android.net.Uri.Builder().scheme("content").authority(c.packageName+".corpus")
                .appendPath("observed").appendPath(i.id).appendPath(e.ordinal.toString())
                .appendPath(selected.expires.toString()).appendPath(readToken(i,e,selected.expires)).build()
            JSONObject().put("original",inventoryAsset(c,e,selected.scope).put("uri",uri.toString())
                .put("expiresAtEpochMs",selected.expires).put("readOnly",true)
                .put("contentDigestVerified",false))
        }
    }
    fun resolveOriginal(c:Context,p:NexusPartnerBridge.Partner,uri:android.net.Uri):Observed=Journal(c).use{h->
        val parts=uri.pathSegments
        P.require(uri.scheme=="content"&&uri.authority==c.packageName+".corpus"&&uri.query==null&&uri.fragment==null&&
            parts.size==5&&parts[0]=="observed","PERMISSION","Invalid observed original descriptor")
        val db=h.readableDatabase;val i=get(db,parts[1]);val s=scope(c,p,i)
        val ordinal=parts[2].toLongOrNull()?:-1L
        val expires=parts[3].toLongOrNull()?:-1L
        P.require(ordinal in 0 until i.count&&expires>System.currentTimeMillis()&&expires<=retention(i,s),"EXPIRED","Renew the observed original descriptor")
        val e=db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND ordinal=?",
            arrayOf(i.id,ordinal.toString())).use{
            P.require(it.moveToFirst(),"UNAVAILABLE","Observed original no longer retained");entry(it)
        }
        P.require(P.equalSecret(parts[4],readToken(i,e,expires)),"PERMISSION","Observed original descriptor was altered")
        Observed(i.id,e,s,expires)
    }
    fun metadata(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject{
        val selected=observed(c,p,b)
        val result=if(selected.scope.kind=="registry-all"){
            val item=registered(c,selected.entry)
            NexusObservedLibrary.registeredMetadata(c,item,selected.scope.id)
        }else NexusObservedLibrary.metadata(c,selected,b.optBoolean("resolveContentRating",false))
        // Recheck the live library source before returning any result.
        val current=observed(c,p,b)
        if(current.scope.kind=="registry-all")registered(c,current.entry)
        return JSONObject().put("asset",result)
    }
    /** Read actual retained transient failures for an explicitly resumed
     * preparation. The native store remains the verification authority for
     * its observed selection; this only identifies retryable provider rows. */
    fun retryableAssets(c:Context,p:NexusPartnerBridge.Partner,id:String,limit:Int):List<String> = Journal(c).use{h->
        val db=h.readableDatabase
        val inventory=get(db,id);scope(c,p,inventory)
        val rows=ArrayList<String>()
        db.rawQuery("""SELECT e.asset_id FROM verification v
            JOIN inventory_entries e ON e.inventory_id=v.inventory_id AND e.ordinal=v.ordinal
            WHERE v.inventory_id=? AND (v.state='REVALIDATION_REQUIRED' OR (v.state='FAILED' AND v.error IN ('UNAVAILABLE','RESOURCE')))
            ORDER BY v.updated,v.ordinal LIMIT ?""".trimIndent(),
            arrayOf(id,limit.coerceIn(1,64).toString())).use{r->while(r.moveToNext())rows.add(r.getString(0))}
        scope(c,p,get(db,id))
        rows
    }
    private fun requireVerificationCapacity(db:SQLiteDatabase){
        val pending=db.rawQuery("SELECT COUNT(*) FROM verification WHERE state IN ('PENDING','VERIFYING')",null)
            .use{it.moveToFirst();it.getLong(0)}
        P.require(pending<64,"RESOURCE","Verification queue is full")
    }
    @Synchronized fun verify(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject{
        val result=Journal(c).use{h->
            val db=h.writableDatabase;val i=get(db,P.text(b,"inventoryId",64));val s=scope(c,p,i)
            P.require(i.state in setOf("PENDING","SCANNING","READY","FAILED"),"STATE","Inventory is unavailable")
            val e=entryById(db,i,P.text(b,"assetId",256))
            P.require(e.revision==P.text(b,"sourceRevision",64),"STALE","Selected provider revision changed")
            P.require(e.bytes>0&&(when(s.kind){
                "device-tree"->e.modified>0
                "registry-all"->P.sha.matches(e.path.substringAfter(':',""))
                else->e.md5.matches(Regex("^[0-9a-f]{32}$"))
            }),"UNAVAILABLE","Provider lacks a stable original extent and revision")
            db.beginTransaction()
            try{
                val existing=db.rawQuery("SELECT id,state,sha,error FROM verification WHERE inventory_id=? AND ordinal=?",
                    arrayOf(i.id,e.ordinal.toString())).use{v->
                    if(!v.moveToFirst())null else JSONObject().put("verificationId",v.getString(0)).put("state",v.getString(1))
                        .put("originalSha256",if(v.isNull(2))JSONObject.NULL else v.getString(2)).put("errorCode",v.getString(3))
                }
                val v=if(existing!=null){
                    val priorState=existing.getString("state")
                    if(priorState=="REVALIDATION_REQUIRED"||priorState=="FAILED"&&b.optBoolean("retry")){
                        P.require(priorState=="REVALIDATION_REQUIRED"||existing.getString("errorCode") in setOf("UNAVAILABLE","RESOURCE"),
                            "STALE","Only a historical or transient failed original may verify the retained revision")
                        requireVerificationCapacity(db)
                        db.execSQL("UPDATE verification SET state='PENDING',error='',attempts=0,retry_at=0,updated=? WHERE id=?",
                            arrayOf<Any>(System.currentTimeMillis(),existing.getString("verificationId")))
                        existing.put("state","PENDING").put("errorCode","")
                    }
                    existing
                }else{
                    val id=UUID.randomUUID().toString()
                    requireVerificationCapacity(db)
                    db.execSQL("INSERT INTO verification(id,inventory_id,ordinal,state,updated) VALUES(?,?,?,'PENDING',?)",
                        arrayOf(id,i.id,e.ordinal,System.currentTimeMillis()))
                    JSONObject().put("verificationId",id).put("state","PENDING").put("originalSha256",JSONObject.NULL)
                }
                NexusRegisteredVerificationHistory.append(db,v)
                db.setTransactionSuccessful();v.put("assetId",e.id).put("sourceRevision",e.revision)
            }finally{db.endTransaction()}
        }
        if(result.getString("state") in setOf("PENDING","VERIFYING"))schedule(c)
        return JSONObject().put("verification",result)
    }
    /** One provider page and its next-folder position commit together. On
     * interruption, the uncommitted page is read again, never skipped. */
    private fun cloudBoundary(folder:String,rows:JSONArray):String{
        // This receipt has always hashed the raw checksum array below.
        // Keep its historical shape independent of the playback format.
        val basic=NexusCloudPlaybackCursor.providerFingerprint(folder,rows,includeChecksum=false)
        val checksums=JSONArray()
        for(n in 0 until rows.length())checksums.put(rows.getJSONObject(n).optString("md5"))
        return P.digest(basic+":"+P.canonical(checksums))
    }
    private fun deviceBoundary(page:NexusCorpusDevice.Page):String=P.digest(P.canonical(JSONArray(page.entries.map{
        JSONArray().put(it.id).put(it.name).put(it.mime).put(it.bytes).put(it.modified)
    })))
    internal fun registered(c:Context,e:Entry):NexusRegistry.Item {
        val hash=NexusRegisteredSource.inventoryHash(e.id,e.fsId,e.path,e.bytes,e.revision)
        val item=NexusRegistry(c).corpusFindLocation(e.fsId,hash)
        P.require(item!=null&&e.id==NexusRegisteredSource.id(e.fsId)&&item.length==e.bytes&&item.mime==e.mime&&
            (e.registeredDonor.isEmpty()||item.sourceKind==e.registeredDonor),"STALE","Registered source changed")
        return item!!
    }
    private fun registeredEntry(r:Cursor,offset:Int):Entry{
        val location=r.getLong(offset);val sha=r.getString(offset+1);val bytes=r.getLong(offset+4)
        val id=NexusRegisteredSource.id(location)
        P.require(location>0&&P.sha.matches(sha)&&bytes>0&&!r.isNull(offset+6),"INTEGRITY","Invalid registered source row")
        return Entry(0,id,location,location.toString()+":"+sha,bytes,"",
            NexusRegistry.canonicalComicMime(r.getString(offset+2),r.getString(offset+3)),
            NexusRegisteredSource.revision(location,sha,bytes),r.getString(offset+2),r.getLong(offset+5),r.getString(offset+6))
    }
    private fun registeredPage(reg:SQLiteDatabase,after:Long,ceiling:Long):List<Entry>{
        val rows=ArrayList<Entry>()
        reg.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,o.byte_length,o.verified_at,l.source_kind FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id>? AND l.id<=? AND l.source_kind NOT IN ('cloud-verified','nexus-neutral-visual-laboratory','nexus-neutral-sound-laboratory','nexus-neutral-public-geometry','nexus-neutral-public-animation') AND NOT EXISTS(SELECT 1 FROM publication_staging p WHERE p.sha256=l.sha256) ORDER BY l.id LIMIT ?",
            arrayOf(after.toString(),ceiling.toString(),PROVIDER_PAGE.toString())).use{r->while(r.moveToNext())rows.add(registeredEntry(r,0))}
        return rows
    }
    private fun registryBoundary(rows:List<Entry>,donorBound:Boolean)=P.digest(P.canonical(JSONArray(rows.map{e->
        JSONArray().put(e.id).put(e.path).put(e.bytes).put(e.mime).put(e.revision).put(e.name).put(e.modified)
            .apply{if(donorBound)put(e.registeredDonor)}
    })))
    private fun captureRegistryDelta(c:Context,db:SQLiteDatabase,i:Inventory,reg:SQLiteDatabase,stamp:NexusRegistryInventoryRevision.Stamp,stop:()->Boolean):Boolean{
        val requiredBase=retainedRefreshBase(db,i.id).orEmpty()
        val prior=db.rawQuery("""SELECT a.id,b.revision,a.next_ordinal FROM inventory a
            JOIN inventory_capture b ON b.inventory_id=a.id WHERE a.id<>? AND a.pkg=? AND a.signer=? AND a.collection_id=?
            AND a.purpose=? AND a.state='READY' AND b.method='retained-registry-revision' AND b.catalogue_identity=? AND b.revision<=?
            AND (?='' OR (a.id=? AND b.revision<?))
            ORDER BY b.revision DESC,a.created DESC LIMIT 1""",arrayOf(i.id,i.pkg,i.signer,i.collection,i.purpose,stamp.epoch,stamp.revision.toString(),
                requiredBase,requiredBase,stamp.revision.toString())).use{
            if(it.moveToFirst())Triple(it.getString(0),it.getLong(1),it.getLong(2))else null
        }?:return false
        NexusRegistryInventoryDelta.stage(db)
        try{
            NexusRegistryInventoryRevision.changes(reg,prior.second,stamp.revision).use{r->
                var n=0L
                while(r.moveToNext()){
                    if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Registry delta cancelled")
                    if(++n%512L==0L)P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory metadata storage exhausted")
                    val e=if(r.isNull(1))null else{
                        P.require(!r.isNull(4)&&!r.isNull(5),"INTEGRITY","Registered location has no original record")
                        registeredEntry(r,1)
                    }
                    NexusRegistryInventoryDelta.touch(db,r.getLong(0),e)
                }
            }
            // Older ordinary snapshots might contain neutral laboratory
            // originals from a legacy all-registry scan. Remove their
            // membership in the new observation only, never historical
            // rows or original bytes. The sparse index handles this even
            // when no corresponding registry location changed.
            db.rawQuery("SELECT fs_id FROM inventory_entries old WHERE inventory_id=? AND registered_donor IN ('nexus-neutral-visual-laboratory','nexus-neutral-sound-laboratory','nexus-neutral-public-geometry','nexus-neutral-public-animation') AND NOT EXISTS(SELECT 1 FROM registry_delta_touched t WHERE t.fs_id=old.fs_id)",arrayOf(prior.first)).use{r->
                while(r.moveToNext()){
                    if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Registry delta cancelled")
                    NexusRegistryInventoryDelta.touch(db,r.getLong(0),null)
                }
            }
            P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory metadata storage exhausted")
            val result=NexusRegistryInventoryDelta.materialize(db,i.id,prior.first,prior.third)
            if(stop())throw InterruptedIOException("Registry delta cancelled")
            scope(c,partner(i),get(db,i.id))
            db.execSQL("INSERT INTO inventory_capture VALUES(?,?,?,?,?,?)",arrayOf(i.id,"retained-registry-revision",0,stamp.revision,System.currentTimeMillis(),stamp.epoch))
            db.execSQL("INSERT INTO inventory_delta VALUES(?,?,?,?,?,?,?)",arrayOf(i.id,prior.first,prior.second,
                result.getLong("added"),result.getLong("updated"),result.getLong("removed"),result.getLong("unchanged")))
            db.execSQL("UPDATE folders SET complete=1 WHERE inventory_id=?",arrayOf(i.id))
            db.execSQL("UPDATE inventory SET state='READY',next_ordinal=?,error='' WHERE id=?",arrayOf(result.getLong("population"),i.id))
            return true
        }finally{NexusRegistryInventoryDelta.drop(db)}
    }
    private fun scanNeutralVisualRegistryPage(c:Context,db:SQLiteDatabase,i:Inventory,s:NexusCorpusConsent.Scope,
                                              folder:Folder,population:JSONObject,stop:()->Boolean,kind:String?=NexusNeutralVisualDataset.KIND):Boolean{
        P.require(s.kind=="registry-all"&&i.pkg==c.packageName,"PERMISSION","Public neutral inventory belongs to the embedded local source only")
        val items=population.getJSONArray("items");val digest=P.digest(population)
        db.beginTransactionNonExclusive()
        try{
            val current=get(db,i.id);scope(c,partner(i),current)
            P.require(current.state in setOf("PENDING","SCANNING")&&current.count in 0L..items.length().toLong(),"STALE","Neutral inventory changed")
            if(folder.boundary.isNotBlank()){val state=JSONObject(folder.boundary)
                P.require(state.getString("population")==digest&&state.getLong("nextOrdinal")==current.count,"STALE","Public neutral source cursor changed")}
            var ordinal=current.count
            val end=minOf(items.length().toLong(),Math.addExact(ordinal,PROVIDER_PAGE.toLong()))
            NexusRegistry(c).corpusReadDatabase().use{reg->
                if(android.os.Build.VERSION.SDK_INT>=35)reg.beginTransactionReadOnly()else reg.beginTransactionNonExclusive()
                try{
                    while(ordinal<end){
                        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException()
                        val selected=items.getJSONObject(ordinal.toInt());val location=selected.getLong("location");val sha=selected.getString("sha256")
                        val e=reg.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,o.byte_length,o.verified_at,l.source_kind FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id=? AND l.sha256=? AND l.source_kind=?",
                            arrayOf(location.toString(),sha,kind?:selected.getString("sourceKind"))).use{r->
                            P.require(r.moveToFirst(),"STALE","The exact neutral public original is unavailable");registeredEntry(r,0)}
                        val expected=if(kind==null)selected else selected.getJSONObject("descriptor")
                        P.require(e.bytes==expected.getLong("bytes")&&e.mime==expected.getString("mime"),"STALE","Neutral public original extent changed")
                        db.execSQL("INSERT INTO inventory_entries(inventory_id,"+ENTRY_COLUMNS+") VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                            arrayOf(i.id,ordinal,e.id,e.fsId,e.path,e.bytes,e.md5,e.mime,e.revision,e.name,e.modified,e.registeredDonor));ordinal++
                    }
                }finally{reg.endTransaction()}
            }
            val done=ordinal==items.length().toLong()
            val next=JSONObject().put("population",digest).put("nextOrdinal",ordinal)
            scope(c,partner(i),get(db,i.id))
            db.execSQL("UPDATE folders SET page=?,complete=?,boundary=? WHERE id=? AND inventory_id=?",
                arrayOf(folder.page+1,if(done)1 else 0,next.toString(),folder.id,i.id))
            db.execSQL("UPDATE inventory SET state=?,next_ordinal=?,error='' WHERE id=?",
                arrayOf(if(done)"READY" else "SCANNING",ordinal,i.id))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private fun scanRegistryPage(c:Context,db:SQLiteDatabase,i:Inventory,s:NexusCorpusConsent.Scope,
                                 folder:Folder,stop:()->Boolean):Boolean{
        NexusNativePreparation.neutralVisualInventory(c,i.operationKey,i.collection)?.let{return scanNeutralVisualRegistryPage(c,db,i,s,folder,it,stop)}
        NexusNativePreparation.neutralSoundInventory(c,i.operationKey,i.collection)?.let{return scanNeutralVisualRegistryPage(c,db,i,s,folder,it,stop,NexusNeutralSoundDataset.KIND)}
        NexusNativePreparation.neutralGeometryInventory(c,i.operationKey,i.collection)?.let{return scanNeutralVisualRegistryPage(c,db,i,s,folder,it,stop,null)}
        NexusNativePreparation.neutralAnimationInventory(c,i.operationKey,i.collection)?.let{return scanNeutralVisualRegistryPage(c,db,i,s,folder,it,stop,null)}
        val state=folder.boundary.takeIf{it.isNotBlank()}?.let{JSONObject(it)}
        val after=state?.getLong("after")?:0L
        db.beginTransactionNonExclusive()
        try{
            val current=get(db,i.id);scope(c,partner(i),current)
            P.require(current.state in setOf("PENDING","SCANNING"),"REVOKED","Inventory cancelled")
            NexusRegistry(c).corpusReadDatabase().use{reg->
                if(android.os.Build.VERSION.SDK_INT>=35)reg.beginTransactionReadOnly() else reg.beginTransactionNonExclusive()
                try{
                    val stamp=NexusRegistryInventoryRevision.stamp(reg)
                    if(state==null&&current.count==0L&&stamp!=null&&captureRegistryDelta(c,db,current,reg,stamp,stop)){
                        db.setTransactionSuccessful();return true
                    }
                    P.require(retainedRefreshBase(db,current.id)==null,"STALE","Tracked registry delta unavailable; establish a new baseline explicitly")
                    val pinned=if(state==null)stamp else if(state.has("registryEpoch")){
                        P.require(stamp!=null&&stamp.epoch==state.getString("registryEpoch")&&stamp.revision==state.getLong("registryRevision"),
                            "STALE","Registered Library changed during revision-bound traversal; begin a new inventory")
                        stamp
                    }else null
                    val ceiling=state?.getLong("ceiling")?:reg.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null).use{it.moveToFirst();it.getLong(0)}
                    if(state!=null){
                        val previous=registeredPage(reg,state.getLong("previousAfter"),ceiling)
                        P.require(registryBoundary(previous,state.optBoolean("donorBound",false))==state.getString("digest"),"STALE","Registered Library changed at retained page boundary")
                    }
                    val rows=registeredPage(reg,after,ceiling)
                    if(stop())throw InterruptedIOException()
                    var ordinal=current.count
                    for(e in rows){
                        if(stop())throw InterruptedIOException()
                        P.require(ordinal in 0 until Long.MAX_VALUE,"RESOURCE","Inventory ordinal overflow")
                        db.execSQL("INSERT INTO inventory_entries(inventory_id,"+ENTRY_COLUMNS+") VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",arrayOf(i.id,ordinal,e.id,e.fsId,e.path,e.bytes,e.md5,e.mime,e.revision,e.name,e.modified,e.registeredDonor))
                        ordinal++
                    }
                    val done=rows.size<PROVIDER_PAGE
                    val next=JSONObject().put("ceiling",ceiling).put("previousAfter",after)
                        .put("after",rows.lastOrNull()?.fsId?:after).put("donorBound",true).put("digest",registryBoundary(rows,true))
                    if(pinned!=null){
                        next.put("registryEpoch",pinned.epoch).put("registryRevision",pinned.revision)
                        if(done)db.execSQL("INSERT INTO inventory_capture VALUES(?,?,?,?,?,?)",arrayOf(i.id,"retained-registry-revision",0,pinned.revision,System.currentTimeMillis(),pinned.epoch))
                    }
                    P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory storage budget exhausted")
                    scope(c,partner(i),get(db,i.id))
                    db.execSQL("UPDATE folders SET page=?,complete=?,boundary=? WHERE id=? AND inventory_id=?",arrayOf(folder.page+1,if(done)1 else 0,next.toString(),folder.id,i.id))
                    db.execSQL("UPDATE inventory SET state=?,next_ordinal=?,error='' WHERE id=?",arrayOf(if(done)"READY" else "SCANNING",ordinal,i.id))
                }finally{reg.endTransaction()}
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }

    private data class FactProgress(val next:Long,val applied:String,val target:String,val after:String,
                                    val appliedProof:String,val targetProof:String,val afterProof:String)
    private fun factProgress(db:SQLiteDatabase,id:String):FactProgress?=
        db.rawQuery("SELECT next_ordinal,applied_evidence,target_evidence,after_asset,applied_proof,target_proof,after_proof FROM fact_progress WHERE inventory_id=?",arrayOf(id)).use{
            if(it.moveToFirst())FactProgress(it.getLong(0),it.getString(1),it.getString(2),it.getString(3),it.getString(4),it.getString(5),it.getString(6))else null
        }
    private fun proofRevision(c:Context):String=NexusRegistry(c).corpusReadDatabase().use{NexusCorpusProofRevision.stamp(it)}
    private fun proofReset(previous:String,current:String):Boolean {
        if(previous==current)return false
        return !NexusCorpusProofRevision.tracked(previous)||!NexusCorpusProofRevision.tracked(current)||
            stampEpoch(previous)!=stampEpoch(current)||stampRevision(previous)>stampRevision(current)
    }
    /** Stage only matching observed locations. Retained proof changes are
     * independent of verification attempts in this particular inventory. */
    private fun queueProofChanges(db:SQLiteDatabase,reg:SQLiteDatabase,s:NexusCorpusConsent.Scope,
                                  i:Inventory,state:FactProgress,current:String){
        val target=state.targetProof.ifEmpty{current}
        val key=when(s.kind){"device-tree"->s.root;"terabox"->s.account;else->""}
        val changed=ArrayList<String>()
        NexusCorpusProofRevision.changed(reg,s.kind,key,stampRevision(state.appliedProof),stampRevision(target),state.afterProof,PROVIDER_PAGE).use{
            while(it.moveToNext())changed.add(it.getString(0))
        }
        for(value in changed){
            when(s.kind){
                "device-tree"->db.execSQL("INSERT OR IGNORE INTO fact_dirty SELECT inventory_id,ordinal FROM inventory_entries WHERE inventory_id=? AND path=?",arrayOf(i.id,value))
                "terabox"->db.execSQL("INSERT OR IGNORE INTO fact_dirty SELECT inventory_id,ordinal FROM inventory_entries WHERE inventory_id=? AND fs_id=?",arrayOf(i.id,value.toLong()))
                "registry-all"->db.execSQL("INSERT OR IGNORE INTO fact_dirty SELECT inventory_id,ordinal FROM inventory_facts WHERE inventory_id=? AND sha=?",arrayOf(i.id,value))
            }
        }
        if(changed.size<PROVIDER_PAGE)
            db.execSQL("UPDATE fact_progress SET applied_proof=?,target_proof='',after_proof='' WHERE inventory_id=?",arrayOf(target,i.id))
        else db.execSQL("UPDATE fact_progress SET target_proof=?,after_proof=? WHERE inventory_id=?",arrayOf(target,changed.last(),i.id))
    }
    private fun stampEpoch(stamp:String)=stamp.substringBefore(':')
    private fun stampRevision(stamp:String)=stamp.substringAfter(':',"-1").toLong()
    private fun factPending(db:SQLiteDatabase,i:Inventory,evidence:String,proof:String):Boolean{
        val state=factProgress(db,i.id)?:return true
        return state.next<i.count||state.applied!=evidence||state.target.isNotEmpty()||state.appliedProof!=proof||state.targetProof.isNotEmpty()||
            db.rawQuery("SELECT 1 FROM fact_dirty WHERE inventory_id=? LIMIT 1",arrayOf(i.id)).use{it.moveToFirst()}
    }
    private fun factEntry(db:SQLiteDatabase,id:String,asset:String):Entry?=
        db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND asset_id=?",arrayOf(id,asset)).use{
            if(it.moveToFirst())entry(it)else null
        }
    private fun factsForRows(c:Context,db:SQLiteDatabase,reg:SQLiteDatabase,evidence:NexusCorpusEvidence.Reader,
                            s:NexusCorpusConsent.Scope,i:Inventory,rows:List<Entry>,stop:()->Boolean){
        val registry=NexusRegistry(c)
        val reviews=NexusNativeReviewEvidence.Reader(reg)
        for(e in rows){
            if(stop())throw InterruptedIOException()
            val verified=db.rawQuery("SELECT sha FROM verification WHERE inventory_id=? AND ordinal=? AND state='READY'",arrayOf(i.id,e.ordinal.toString())).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getString(0)else null
        }
        val existingSha=verified?:when(s.kind){
                "registry-all"->e.path.substringAfter(':',"").takeIf{P.sha.matches(it)}
                "device-tree"->reg.rawQuery("SELECT sha256 FROM device_content_proofs WHERE tree_uri=? AND document_id=? AND bytes=? AND modified=? AND mime=?",
                    arrayOf(s.root,e.path,e.bytes.toString(),e.modified.toString(),e.mime)).use{if(it.moveToFirst())it.getString(0)else null}
                else->if(e.md5.isEmpty())null else reg.rawQuery("SELECT r.sha256 FROM remote_locations r JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5 WHERE r.account=? AND r.fs_id=? AND r.path=? AND r.bytes=? AND r.remote_md5=?",
                    arrayOf(s.account,e.fsId.toString(),e.path,e.bytes.toString(),e.md5)).use{if(it.moveToFirst())it.getString(0)else null}
            }
            val location=NexusNativeReviewEvidence.observed(s,e)
            val reviewed=reviews.retainedDigest(location,location.revision(e.bytes,e.mime,e.modified,e.md5,e.path),e.bytes)
            P.require(reviewed==null||existingSha==null||reviewed==existingSha,"STALE","Conflicting retained original proofs")
            val sha=existingSha?:reviewed
            val revision=sha?.let{P.digest(e.id+":"+it+":"+e.bytes+":"+e.md5+(if(s.kind=="device-tree")":"+e.modified else ""))}
            val assertion=if(sha!=null&&revision!=null)evidence.get(e.id,revision,sha)else null
            val work=assertion?.optJSONObject("provenance")?.optString("sourceWork")?.isNotBlank()==true
            val grouped=(assertion?.optJSONArray("groups")?.length()?:0)>0
            val rights=assertion?.optJSONObject("memoryRights")
            val stable=e.bytes>0&&when(s.kind){"registry-all"->sha!=null;"device-tree"->e.modified>0;else->e.md5.matches(Regex("^[0-9a-f]{32}$"))}
            val availability=if(s.kind=="registry-all"){
                val item=reg.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id=? AND l.sha256=? AND l.source_kind<>'cloud-verified' AND NOT EXISTS(SELECT 1 FROM publication_staging p WHERE p.sha256=l.sha256)",arrayOf(e.fsId.toString(),sha.orEmpty())).use{
                if(it.moveToFirst())NexusRegistry.Item(it.getLong(0),it.getString(1),it.getString(2),it.getString(3),it.getString(4),it.getString(5),it.getLong(6))else null
            }
                when{
                    item==null||item.length!=e.bytes||NexusRegistry.canonicalComicMime(item.displayName,item.mime)!=e.mime->"source-changed"
                    registry.localPresent(item)->"local-present-not-reopened"
                    registry.corpusEvictedLocation(reg,item)!=null->"recorded-cloud-backing-not-reopened"
                    else->"no-retained-readable-backing"
                }
            }else "provider-listed-not-reopened"
            val provenance=when{work&&grouped->"work-and-groups-recorded";work->"work-only";grouped->"groups-only";else->"unknown"}
            val eligibility=when{
                availability in setOf("source-changed","no-retained-readable-backing")->"unavailable"
                !stable->"unstable-original-pin"
                rights?.optBoolean("learn")==true&&work&&grouped->"learning-rights-recorded"
                rights?.optBoolean("remember")==true&&work&&grouped->"retention-rights-only"
                rights!=null->"no-learning-rights"
                else->"authorization-unestablished"
            }
            db.execSQL("INSERT OR REPLACE INTO inventory_facts VALUES(?,?,?,?,?,?,?,?)",arrayOf(i.id,e.ordinal,sha,availability,
                if(sha!=null)"retained-byte-proof" else "not-byte-verified",provenance,eligibility,NexusCorpusMedia.modality(e.name,e.mime)))
        db.delete("fact_dirty","inventory_id=? AND ordinal=?",arrayOf(i.id,e.ordinal.toString()))
        }
    }

    /** Baseline local assessment, followed by exact verification and owner
     * assertion deltas. No provider enumeration or original reads. */
    private fun collectFacts(c:Context,db:SQLiteDatabase,i:Inventory,stop:()->Boolean):Boolean{
        val s=scope(c,partner(i),i)
        return NexusRegistry(c).corpusReadDatabase().use{reg->
            if(android.os.Build.VERSION.SDK_INT>=35)reg.beginTransactionReadOnly()
            else reg.beginTransactionNonExclusive()
            try{NexusCorpusEvidence.Reader(c).use{evidence->
                val proof=NexusCorpusProofRevision.stamp(reg)
                db.beginTransactionNonExclusive()
                try{
                    scope(c,partner(i),get(db,i.id))
                    if(factProgress(db,i.id)==null){
                        // Preserve the applied frontiers of the exact old
                        // observations. The existing delta machinery then
                        // advances them; only changed/missing rows need work.
                        NexusInventoryFactReuse.seed(db,i.id,i.count,evidence.revision,proof)
                    }
                    db.execSQL("INSERT OR IGNORE INTO fact_progress(inventory_id,applied_evidence,applied_proof) VALUES(?,?,?)",arrayOf(i.id,evidence.revision,proof))
                    val state=checkNotNull(factProgress(db,i.id))
                    var didWork=true
                    if(proofReset(state.appliedProof,proof)||state.targetProof.isNotEmpty()&&proofReset(state.targetProof,proof)){
                        // New or restored registry schema/epoch: keep old observations
                        // but rebuild local assessments once, not provider originals.
                        db.execSQL("UPDATE fact_progress SET next_ordinal=0,applied_evidence=?,target_evidence='',after_asset='',applied_proof=?,target_proof='',after_proof='' WHERE inventory_id=?",arrayOf(evidence.revision,proof,i.id))
                    }else if(state.next<i.count){
                        val rows=ArrayList<Entry>()
                        db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND ordinal>=? AND ordinal<? ORDER BY ordinal LIMIT ?",arrayOf(i.id,state.next.toString(),i.count.toString(),PROVIDER_PAGE.toString())).use{r->while(r.moveToNext())rows.add(entry(r))}
                        P.require(rows.isNotEmpty()&&rows.first().ordinal==state.next&&rows.last().ordinal==state.next+rows.size-1,"INTEGRITY","Inventory facts lost ordinal continuity")
                        factsForRows(c,db,reg,evidence,s,i,rows,stop)
                        db.execSQL("UPDATE fact_progress SET next_ordinal=? WHERE inventory_id=?",arrayOf(state.next+rows.size,i.id))
                    }else{
                        val dirty=ArrayList<Entry>()
                        db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND ordinal IN (SELECT ordinal FROM fact_dirty WHERE inventory_id=? ORDER BY ordinal LIMIT ?) ORDER BY ordinal",
                            arrayOf(i.id,i.id,PROVIDER_PAGE.toString())).use{r->while(r.moveToNext())dirty.add(entry(r))}
                        if(dirty.isNotEmpty())factsForRows(c,db,reg,evidence,s,i,dirty,stop)
                        else if(state.appliedProof!=proof||state.targetProof.isNotEmpty())
                            queueProofChanges(db,reg,s,i,state,proof)
                        else if(state.applied==evidence.revision&&state.target.isEmpty())didWork=false
                        else if(evidence.revision=="none"||stampEpoch(state.applied)!=stampEpoch(evidence.revision)||
                            state.target.isNotEmpty()&&stampEpoch(state.target)!=stampEpoch(evidence.revision)||
                            stampRevision(state.applied)>stampRevision(evidence.revision)||
                            state.target.isNotEmpty()&&stampRevision(state.target)>stampRevision(evidence.revision)){
                            // Replaced evidence database: old assertions may
                            // have disappeared. Only local facts are rebuilt.
                            db.execSQL("UPDATE fact_progress SET next_ordinal=0,applied_evidence=?,target_evidence='',after_asset='' WHERE inventory_id=?",
                                arrayOf(evidence.revision,i.id))
                        }else{
                            val target=state.target.ifEmpty{evidence.revision}
                            val changed=evidence.changedAssets(stampRevision(state.applied),stampRevision(target),state.after,PROVIDER_PAGE)
                            val rows=changed.mapNotNull{factEntry(db,i.id,it)}
                            factsForRows(c,db,reg,evidence,s,i,rows,stop)
                            if(changed.size<PROVIDER_PAGE){
                                db.execSQL("UPDATE fact_progress SET applied_evidence=?,target_evidence='',after_asset='' WHERE inventory_id=?",arrayOf(target,i.id))
                            }else{
                                db.execSQL("UPDATE fact_progress SET target_evidence=?,after_asset=? WHERE inventory_id=?",arrayOf(target,changed.last(),i.id))
                            }
                        }
                    }
                    if(stop())throw InterruptedIOException()
                    // Clear demand only after this exact committed evidence
                    // and proof frontier is fully assessed.
                    if(!factPending(db,i,evidence.revision,proof))
                        db.delete("inventory_assessment_demand","inventory_id=?",arrayOf(i.id))
                    db.setTransactionSuccessful()
                    didWork
                }finally{db.endTransaction()}
            }}finally{reg.endTransaction()}
        }
    }
    fun report(c:Context,p:NexusPartnerBridge.Partner,id:String):JSONObject=Journal(c).use{h->
        val db=h.writableDatabase;val i=get(db,id);val s=scope(c,p,i)
        val evidenceRevision=NexusCorpusEvidence.revision(c)
        val proof=proofRevision(c)
        val pendingFacts=factPending(db,i,evidenceRevision,proof)
        val failure=db.rawQuery("SELECT attempts,retry_at,error FROM fact_failures WHERE inventory_id=?",arrayOf(i.id)).use{
            if(it.moveToFirst())JSONObject().put("attempts",it.getInt(0)).put("retryAt",it.getLong(1)).put("errorCode",it.getString(2))else null
        }
        if(i.state=="READY"&&pendingFacts)markAssessmentDemand(db,i.id)
        if(i.state in setOf("PENDING","SCANNING")||i.state=="READY"&&pendingFacts)schedule(c)
        val dimensions=JSONObject()
        val queries=linkedMapOf(
            "mime" to "SELECT mime,COUNT(*) FROM inventory_entries WHERE inventory_id=? GROUP BY mime ORDER BY mime",
            "modality" to "SELECT modality,COUNT(*) FROM inventory_facts WHERE inventory_id=? GROUP BY modality ORDER BY modality",
            "availability" to "SELECT availability,COUNT(*) FROM inventory_facts WHERE inventory_id=? GROUP BY availability ORDER BY availability",
            "integrity" to "SELECT CASE WHEN v.state='READY' THEN 'verified-this-inventory' WHEN v.state='FAILED' THEN 'verification-failed' WHEN v.state='REVALIDATION_REQUIRED' THEN 'historical-revalidation-required' ELSE f.integrity END,COUNT(*) FROM inventory_facts f LEFT JOIN verification v ON v.inventory_id=f.inventory_id AND v.ordinal=f.ordinal WHERE f.inventory_id=? GROUP BY 1 ORDER BY 1",
            "provenance" to "SELECT provenance,COUNT(*) FROM inventory_facts WHERE inventory_id=? GROUP BY provenance ORDER BY provenance",
            "acquisitionEligibility" to "SELECT eligibility,COUNT(*) FROM inventory_facts WHERE inventory_id=? GROUP BY eligibility ORDER BY eligibility")
        for((name,sql) in queries){
            val values=JSONObject()
            db.rawQuery(sql,arrayOf(id)).use{r->while(r.moveToNext())values.put(r.getString(0),r.getLong(1))}
            dimensions.put(name,values)
        }
        val count=db.rawQuery("SELECT COUNT(*) FROM inventory_facts WHERE inventory_id=?",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
        // Use the same retained/verified identity basis as the cross-source
        // report, excluding failed verification and unavailable backing.
        val hashes=NexusInventoryReconciliation.summarize(db,listOf(id))
        val distinct=hashes.getLong("distinctKnownContentHashes")
        val unknown=hashes.getLong("locationsWithUnresolvedContentHash")
        val capture=db.rawQuery("SELECT method,generation,revision,completed_at FROM inventory_capture WHERE inventory_id=?",arrayOf(id)).use{
            if(it.moveToFirst())JSONObject().put("method",it.getString(0)).put("generation",it.getInt(1))
                .put("revision",it.getLong(2)).put("catalogueCompletedAt",it.getLong(3))else null
        }
        val delta=db.rawQuery("SELECT baseline_id,baseline_revision,added,updated,removed,unchanged FROM inventory_delta WHERE inventory_id=?",arrayOf(id)).use{
            if(it.moveToFirst())JSONObject().put("baselineInventoryId",it.getString(0)).put("baselineCatalogueRevision",it.getLong(1))
                .put("added",it.getLong(2)).put("updated",it.getLong(3)).put("removed",it.getLong(4)).put("unchanged",it.getLong(5))else null
        }
        val assessmentCurrent=!pendingFacts&&evidenceRevision==NexusCorpusEvidence.revision(c)&&NexusCorpusProofRevision.tracked(proof)&&proof==proofRevision(c)
        JSONObject().put("inventory",summary(i,s)).put("sourceKind",s.kind).put("dimensions",dimensions)
            .put("capture",capture?:NexusDeviceInventoryDelta.report(db,id)?:JSONObject().put("method","provider-enumeration")).put("delta",delta?:JSONObject.NULL)
            .put("factCount",count).put("factsCurrent",assessmentCurrent).put("evidenceRevision",evidenceRevision)
            .put("factReuse",NexusInventoryFactReuse.report(db,id)?:JSONObject.NULL)
            .put("deviceDiscovery",if(s.kind=="device-tree")NexusDeviceDirectoryDelta.progress(db,s.id)?:JSONObject.NULL else JSONObject.NULL)
            .put("verifiedLocationsInThisInventory",hashes.getLong("verifiedLocationsInSelectedInventories"))
            .put("distinctVerifiedContentHashes",hashes.getLong("distinctVerifiedContentHashes"))
            .put("registryProofRevision",proof).put("registryProofChangesTracked",NexusCorpusProofRevision.tracked(proof))
            .put("availabilityFreshness","retained-local-assessment-not-live-original-revalidation")
            .put("assessmentFailure",failure?:JSONObject.NULL)
            .put("complete",i.state=="READY"&&count==i.count&&assessmentCurrent)
            .put("distinctKnownContentHashesWithinSource",distinct).put("unknownContentHashLocations",unknown)
            .put("countUnit","observed-source-locations-not-unique-content").put("classification","metadata-and-retained-proof-only")
            .put("thisReportStartsAcquisition",false).put("thisReportStartsTraining",false)
    }
    /** Aggregate only the current authorized source selection. Historical
     * journals remain intact but are never added to current coverage. */
    fun reconcile(c:Context,p:NexusPartnerBridge.Partner,selection:Map<String,String>):JSONObject{
        NexusPartnerBridge.requireCorpusApproval(c,p)
        val connections=NexusCorpusConsent.scopes(c,p).associate{it.id to it.connectionEpoch}
        val expected=connections.keys
        // Never open the evidence database while holding the journal writer:
        // assessment opens evidence first, then journal.
        val evidenceRevision=NexusCorpusEvidence.revision(c)
        val proof=proofRevision(c)
        val requested=ArrayList<String>()
        val result=Journal(c).use{h->
        val db=h.readableDatabase
        if(android.os.Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly()
        else db.beginTransactionNonExclusive()
        try{
            val sources=JSONArray()
            val ids=ArrayList<String>()
            var enumerated=0
            var assessed=0
            for(collection in expected.sorted()){
                val row=JSONObject().put("collectionId",collection)
                val selected=selection[collection]
                if(selected==null){row.put("state","NOT_CAPTURED")}
                else try{
                    val i=get(db,selected)
                    P.require(i.collection==collection,"STALE","Inventory belongs to another collection")
                    val s=scope(c,p,i)
                    P.require(s.inherited&&i.purpose=="library_read","PERMISSION","Not an inherited Library observation")
                    ids.add(i.id)
                    row.put("inventoryId",i.id).put("state",i.state).put("observedAssetCount",i.count)
                    if(i.state=="READY"){
                        enumerated++
                        val count=db.rawQuery("SELECT COUNT(*) FROM inventory_facts WHERE inventory_id=?",arrayOf(i.id)).use{r->r.moveToFirst();r.getLong(0)}
                        if(count==i.count&&!factPending(db,i,evidenceRevision,proof))assessed++
                        else requested.add(i.id)
                    }
                }catch(e:NexusCorpusProtocol.Denied){row.put("state","UNAVAILABLE").put("errorCode",e.code)}
                sources.put(row)
            }
            val result=NexusInventoryReconciliation.summarize(db,ids)
            result.put("sources",sources).put("authorizedSourceCount",expected.size)
                .put("includedSourceCount",ids.size).put("enumeratedSourceCount",enumerated)
                .put("assessedSourceCount",assessed).put("evidenceRevision",evidenceRevision)
                .put("registryProofRevision",proof).put("registryProofChangesTracked",NexusCorpusProofRevision.tracked(proof))
                .put("consistency","retained-per-source-observations-not-one-live-provider-revision")
                .put("thisReportStartsAcquisition",false).put("thisReportStartsTraining",false)
        }finally{db.endTransaction()}
        }
        NexusPartnerBridge.requireCorpusApproval(c,p)
        val scopeCurrent=connections==NexusCorpusConsent.scopes(c,p).associate{it.id to it.connectionEpoch}
        val evidenceCurrent=evidenceRevision==NexusCorpusEvidence.revision(c)
        val proofCurrent=NexusCorpusProofRevision.tracked(proof)&&proof==proofRevision(c)
        // Do not return old observations for revoked scopes, even labelled
        // stale. The caller can repeat the report with current authorization.
        P.require(scopeCurrent,"STALE","Authorized Library scope changed during reconciliation")
        if(requested.isNotEmpty()){
            Journal(c).use{h->
                val db=h.writableDatabase
                db.beginTransactionNonExclusive()
                try{
                    for(id in requested){
                        val i=get(db,id);scope(c,p,i)
                        if(i.state=="READY")markAssessmentDemand(db,id)
                    }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            schedule(c)
        }
        return result.put("scopeCurrent",true).put("evidenceCurrent",evidenceCurrent)
            .put("registryProofCurrent",proofCurrent)
            .put("retainedCoverageComplete",evidenceCurrent&&proofCurrent&&expected.isNotEmpty()&&result.getInt("assessedSourceCount")==expected.size)
    }
    /** Capture the existing complete search index in one consistent metadata
     * transaction. If no suitable retained catalogue exists, continue the
     * real provider traversal; never declare a partial index complete. */
    /** Reuse a complete exact retained observation if its catalogue stamp
     * has not advanced. This says nothing about unseen remote changes. */
    fun retainedCatalogueCurrent(c:Context,p:NexusPartnerBridge.Partner,id:String):Boolean{
        val pin=Journal(c).use{h->
            val db=h.readableDatabase;val i=get(db,id);val s=scope(c,p,i)
            if(i.state!="READY"||s.kind !in setOf("terabox","registry-all"))return false
            val method=if(s.kind=="registry-all")"retained-registry-revision" else "retained-terabox-catalogue"
            val receipt=db.rawQuery("SELECT catalogue_identity,generation,revision FROM inventory_capture WHERE inventory_id=? AND method=?",arrayOf(id,method)).use{
                if(it.moveToFirst())Triple(it.getString(0),it.getInt(1),it.getLong(2)) else null
            }?:return false
            if(s.kind=="registry-all"){
                return NexusRegistry(c).corpusReadDatabase().use{reg->
                    val stamp=NexusRegistryInventoryRevision.stamp(reg)
                    stamp!=null&&stamp.epoch==receipt.first&&stamp.revision==receipt.third
                }
            }
            s.account to receipt
        }
        val client=FgTeraboxClient.forScope(c,pin.first)
        return FgTeraboxSearchIndex(c,client,pin.first,null).use{
            it.corpusCatalogueIdentity()==pin.second.first&&it.artworkCatalogComplete(pin.second.second,pin.second.third)
        }
    }
    /** Only a newer revision in the same retained identity is eligible.
     * Reset, incomplete and absent catalogues cannot trigger traversal. */
    internal fun retainedCatalogueAdvanced(c:Context,p:NexusPartnerBridge.Partner,id:String):Boolean{
        val pin=Journal(c).use{h->
            val db=h.readableDatabase;val i=get(db,id);val s=scope(c,p,i)
            if(i.state!="READY"||s.kind !in setOf("terabox","registry-all"))return false
            val method=if(s.kind=="registry-all")"retained-registry-revision" else "retained-terabox-catalogue"
            val receipt=db.rawQuery("SELECT catalogue_identity,generation,revision FROM inventory_capture WHERE inventory_id=? AND method=?",arrayOf(id,method)).use{
                if(it.moveToFirst())Triple(it.getString(0),it.getInt(1),it.getLong(2))else null
            }?:return false
            s to receipt
        }
        val s=pin.first;val receipt=pin.second
        if(s.kind=="registry-all")return NexusRegistry(c).corpusReadDatabase().use{reg->
            val stamp=NexusRegistryInventoryRevision.stamp(reg)
            stamp!=null&&stamp.epoch==receipt.first&&stamp.revision>receipt.third
        }
        val client=FgTeraboxClient.forScope(c,s.account)
        return FgTeraboxSearchIndex(c,client,s.account,null).use{
            it.hasCorpusCatalogueAdvance(receipt.first,receipt.second,receipt.third)
        }
    }
    private fun captureDelta(c:Context,db:SQLiteDatabase,i:Inventory,s:NexusCorpusConsent.Scope,index:FgTeraboxSearchIndex,identity:String,stop:()->Boolean):Boolean{
        val requiredBase=retainedRefreshBase(db,i.id).orEmpty()
        val prior=db.rawQuery("""SELECT a.id,b.generation,b.revision FROM inventory a
            JOIN inventory_capture b ON b.inventory_id=a.id WHERE a.id<>? AND a.pkg=? AND a.signer=? AND a.collection_id=?
            AND a.purpose=? AND a.state='READY' AND b.method='retained-terabox-catalogue' AND b.catalogue_identity=?
            AND (?='' OR a.id=?)
            ORDER BY b.revision DESC,a.created DESC LIMIT 1""",arrayOf(i.id,i.pkg,i.signer,i.collection,i.purpose,identity,requiredBase,requiredBase)).use{
            if(it.moveToFirst())Triple(it.getString(0),it.getInt(1),it.getLong(2))else null
        }?:return false
        return index.copyCorpusCatalogueDelta(identity,prior.second,prior.third){generation,revision,completed,population,changed,removed->
            P.require(requiredBase.isEmpty()||revision>prior.third,"STALE","Tracked catalogue did not advance")
            NexusCatalogueDelta.stage(db)
            try{
                var staged=0L
                val prefix="terabox:"+P.digest(s.account)+":"
                db.compileStatement("INSERT INTO nexus_capture_changed VALUES(?,?,?,?,?,?,?,?,?)").use{insert->
                    while(changed.moveToNext()){
                        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Catalogue delta cancelled")
                        val path=P.root(changed.getString(0));val name=changed.getString(1).takeIf{it.isNotBlank()}?:path.substringAfterLast('/')
                        val bytes=changed.getLong(2);val modified=if(changed.isNull(3)||changed.getLong(3)<=0)-1L else FgCloudRevision.canonicalMillis(changed.getLong(3))/1000L
                        val fsId=changed.getLong(4)
                        val md5=if(changed.isNull(5))"" else changed.getString(5).lowercase(java.util.Locale.ROOT).takeIf{it.matches(Regex("^[0-9a-f]{32}$"))}.orEmpty()
                        P.require(P.inside(s.root,path)&&fsId>0&&bytes>=0,"INTEGRITY","Invalid catalogue delta")
                        staged=Math.addExact(staged,1L)
                        if(staged%512L==0L){
                            P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory metadata storage exhausted")
                            FgTeraboxClient.forScope(c,s.account).requireScope(s.account)
                        }
                        val id=prefix+fsId;val mime=NexusRegistry.canonicalComicMime(name,FgTeraboxClient.mime(path))
                        val rev=P.digest(id+":"+bytes+":"+md5+":"+modified+":"+path)
                        insert.clearBindings();insert.bindString(1,id);insert.bindLong(2,fsId);insert.bindString(3,path)
                        insert.bindLong(4,bytes);insert.bindString(5,md5);insert.bindString(6,mime)
                        insert.bindString(7,rev);insert.bindString(8,name);insert.bindLong(9,modified)
                        insert.executeInsert()
                    }
                }
                db.compileStatement("INSERT INTO nexus_capture_removed VALUES(?)").use{insert->
                    while(removed.moveToNext()){
                        if(stop())throw InterruptedIOException("Catalogue delta cancelled")
                        val path=P.root(removed.getString(0));P.require(P.inside(s.root,path),"INTEGRITY","Removal outside source")
                        insert.clearBindings();insert.bindString(1,path);insert.executeInsert()
                    }
                }
                P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory metadata storage exhausted")
                NexusCatalogueDelta.materialize(db,i.id,prior.first,population)
                val counts=NexusCatalogueDelta.counts(db,i.id,prior.first)
                if(stop())throw InterruptedIOException("Catalogue delta cancelled")
                scope(c,partner(i),get(db,i.id))
                db.execSQL("INSERT INTO inventory_capture VALUES(?,?,?,?,?,?)",arrayOf(i.id,"retained-terabox-catalogue",generation,revision,completed,identity))
                db.execSQL("INSERT INTO inventory_delta VALUES(?,?,?,?,?,?,?)",arrayOf(i.id,prior.first,prior.third,
                    counts.getLong("added"),counts.getLong("updated"),counts.getLong("removed"),counts.getLong("unchanged")))
                db.execSQL("UPDATE folders SET complete=1 WHERE inventory_id=?",arrayOf(i.id))
                db.execSQL("UPDATE inventory SET state='READY',next_ordinal=?,error='' WHERE id=?",arrayOf(population,i.id))
            }finally{NexusCatalogueDelta.drop(db)}
        }
    }
    private fun captureCatalogue(c:Context,db:SQLiteDatabase,i:Inventory,s:NexusCorpusConsent.Scope,
                                 folder:Folder,stop:()->Boolean):Boolean{
        if(folder.path!="/"||s.root!="/")return false
        val resumed=folder.boundary.takeIf{it.startsWith("{")}?.let{runCatching{JSONObject(it)}.getOrNull()}
            ?.takeIf{it.optString("method")=="retained-catalogue-page/1"}
        if(resumed==null&&(i.count!=0L||folder.page!=1))return false
        val client=FgTeraboxClient.forScope(c,s.account)
        return FgTeraboxSearchIndex(c,client,s.account,null).use{index->
            db.beginTransactionNonExclusive()
            try{
                val current=get(db,i.id);scope(c,partner(i),current)
                P.require(current.count==i.count&&current.state in setOf("PENDING","SCANNING"),"STALE","Inventory capture already advanced")
                val identity=index.corpusCatalogueIdentity()
                if(resumed!=null)P.require(resumed.getString("identity")==identity&&resumed.getLong("ordinal")==current.count,
                    "STALE","Retained catalogue continuation changed")
                val captured=(resumed==null&&captureDelta(c,db,i,s,index,identity,stop))||
                    (retainedRefreshBase(db,i.id)==null&&index.copyCorpusCataloguePage(identity,resumed?.getInt("generation")?:0,
                        resumed?.getLong("revision")?:-1L,resumed?.getString("after").orEmpty(),CATALOGUE_PAGE){generation,revision,completed,rows->
                        var ordinal=current.count;var count=0
                        var last=resumed?.getString("after").orEmpty()
                        val prefix="terabox:"+P.digest(s.account)+":"
                        db.compileStatement(INSERT_ENTRY).use{insert->
                            while(rows.moveToNext()){
                                if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Catalogue capture cancelled")
                                val path=P.root(rows.getString(0))
                                val name=rows.getString(1).takeIf{it.isNotBlank()}?:path.substringAfterLast('/')
                                val bytes=rows.getLong(2)
                                val modified=if(rows.isNull(3)||rows.getLong(3)<=0)-1L else FgCloudRevision.canonicalMillis(rows.getLong(3))/1000L
                                val fsId=rows.getLong(4)
                                val md5=if(rows.isNull(5))"" else rows.getString(5).lowercase(java.util.Locale.ROOT).takeIf{it.matches(Regex("^[0-9a-f]{32}$"))}.orEmpty()
                                P.require(P.inside(s.root,path)&&fsId>0&&bytes>=0&&ordinal in 0 until Long.MAX_VALUE,"INTEGRITY","Invalid retained catalogue row")
                                val id=prefix+fsId
                                val mime=NexusRegistry.canonicalComicMime(name,FgTeraboxClient.mime(path))
                                val sourceRevision=P.digest(id+":"+bytes+":"+md5+":"+modified+":"+path)
                                insert.clearBindings();insert.bindString(1,i.id);insert.bindLong(2,ordinal);insert.bindString(3,id)
                                insert.bindLong(4,fsId);insert.bindString(5,path);insert.bindLong(6,bytes);insert.bindString(7,md5)
                                insert.bindString(8,mime);insert.bindString(9,sourceRevision);insert.bindString(10,name);insert.bindLong(11,modified)
                                insert.executeInsert();ordinal++;count++;last=path
                            }
                        }
                        P.require(!stop(),"REVOKED","Catalogue capture cancelled")
                        P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory metadata storage exhausted")
                        scope(c,partner(i),get(db,i.id))
                        val done=count<CATALOGUE_PAGE
                        if(done)db.execSQL("INSERT INTO inventory_capture VALUES(?,?,?,?,?,?)",
                            arrayOf(i.id,"retained-terabox-catalogue",generation,revision,completed,identity))
                        val checkpoint=JSONObject().put("method","retained-catalogue-page/1").put("identity",identity)
                            .put("generation",generation).put("revision",revision).put("ordinal",ordinal).put("after",last)
                        db.execSQL("UPDATE folders SET complete=?,page=?,boundary=? WHERE id=? AND inventory_id=?",
                            arrayOf(if(done)1 else 0,Math.addExact(folder.page,1),checkpoint.toString(),folder.id,i.id))
                        db.execSQL("UPDATE inventory SET state=?,next_ordinal=?,error='' WHERE id=?",
                            arrayOf(if(done)"READY" else "SCANNING",ordinal,i.id))
                    })
                if(resumed!=null&&!captured)throw NexusCorpusProtocol.Denied("STALE","Exact retained catalogue revision changed during paged observation")
                if(captured){
                    db.delete("inventory_scan_retry","inventory_id=?",arrayOf(i.id))
                    db.setTransactionSuccessful()
                }
                captured
            }finally{db.endTransaction()}
        }
    }
    private fun nextScanFolder(db:SQLiteDatabase,i:Inventory):Folder?=
        db.rawQuery("SELECT id,path,page,boundary FROM folders WHERE inventory_id=? AND complete=0 ORDER BY id LIMIT 1",arrayOf(i.id)).use{
            if(!it.moveToFirst())null else Folder(it.getLong(0),it.getString(1),it.getInt(2),it.getString(3))
        }
    private fun scanPage(c:Context,db:SQLiteDatabase,i:Inventory,p:NexusPartnerBridge.Partner,
                         s:NexusCorpusConsent.Scope,folder:Folder?,stop:()->Boolean):Boolean{
        if(folder==null){
            db.beginTransactionNonExclusive()
            try{
                val current=get(db,i.id);scope(c,p,current)
                P.require(current.state in setOf("PENDING","SCANNING"),"REVOKED","Inventory no longer active")
                if(s.kind=="device-tree")NexusDeviceInventoryDelta.complete(db,i.id,current.count)
                db.execSQL("UPDATE inventory SET state='READY',error='' WHERE id=? AND state IN ('PENDING','SCANNING')",arrayOf(i.id))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return false
        }
        if(s.kind=="device-tree")return scanDevicePage(c,db,i,s,folder,stop)
        if(s.kind=="registry-all")return scanRegistryPage(c,db,i,s,folder,stop)
        if(captureCatalogue(c,db,i,s,folder,stop))return true
        P.require(!catalogueOnly(db,i.id),"UNAVAILABLE","Wait for a complete compatible cloud catalogue; no second provider traversal was started")
        P.require(retainedRefreshBase(db,i.id)==null,"STALE","Tracked cloud delta unavailable; establish a new baseline explicitly")
        P.require(folder.page>0&&folder.page<Int.MAX_VALUE&&P.inside(s.root,folder.path),"INTEGRITY","Invalid provider traversal continuation")
        val client=FgTeraboxClient.forScope(c,s.account);client.requireScope(s.account)
        if(folder.page>1){
            P.require(P.sha.matches(folder.boundary),"STALE","Retained traversal has no previous page receipt")
            val previous=client.listPage(folder.path,folder.page-1)
            P.require(cloudBoundary(folder.path,previous)==folder.boundary,"STALE","Cloud directory changed at the retained traversal boundary; begin a new inventory")
        }
        val rows=client.listPage(folder.path,folder.page)
        val boundary=cloudBoundary(folder.path,rows)
        P.require(rows.length()==0||boundary!=folder.boundary,"STALE","Provider repeated the previous directory page")
        client.requireScope(s.account)
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException()
        P.require(rows.length()<=PROVIDER_PAGE,"INTEGRITY","Provider returned an oversized directory page")
        db.beginTransaction()
        try{
            val current=get(db,i.id);scope(c,p,current)
            P.require(current.state in setOf("PENDING","SCANNING"),"REVOKED","Inventory cancelled")
            var ordinal=current.count
            for(n in 0 until rows.length()){
                if(stop())throw InterruptedIOException()
                val raw=rows.getJSONObject(n);val path=P.root(raw.getString("path"))
                P.require(P.inside(s.root,path)&&path.substringBeforeLast('/').ifEmpty{"/"}==folder.path,"INTEGRITY","Provider returned an out-of-scope directory entry")
                val type=FgCloudRevision.number(raw,"isdir",-1L)
                P.require(type==0L||type==1L,"INTEGRITY","Provider entry type missing")
                if(type==1L){
                    // Repeated paths indicate page drift or provider loops;
                    // fail explicitly rather than falsely finish a collection.
                    db.execSQL("INSERT INTO folders(inventory_id,path) VALUES(?,?)",arrayOf(i.id,path))
                }else{
                    P.require(ordinal in 0 until Long.MAX_VALUE,"RESOURCE","Inventory ordinal overflow")
                    val fsId=FgCloudRevision.number(raw,"fs_id",-1L)
                    val bytes=FgCloudRevision.number(raw,"size",-1L)
                    val modified=FgCloudRevision.number(raw,"server_mtime",-1L)
                    P.require(fsId>0&&bytes>=0,"INTEGRITY","Provider entry lacks stable identity or extent")
                    val md5=NexusCloudObservation.checksum(raw)
                    val mime=NexusRegistry.canonicalComicMime(path.substringAfterLast('/'),FgTeraboxClient.mime(path))
                    val id="terabox:"+P.digest(s.account)+":"+fsId
                    val revision=P.digest(id+":"+bytes+":"+md5+":"+modified+":"+path)
                    db.execSQL(INSERT_ENTRY,arrayOf(i.id,ordinal,id,fsId,path,bytes,md5,mime,revision,path.substringAfterLast('/'),modified))
                    ordinal++
                }
            }
            P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory storage budget exhausted")
            db.execSQL("UPDATE folders SET page=?,complete=?,boundary=? WHERE id=? AND inventory_id=?",arrayOf(folder.page+1,if(rows.length()<PROVIDER_PAGE)1 else 0,boundary,folder.id,i.id))
            db.execSQL("UPDATE inventory SET state='SCANNING',next_ordinal=?,error='' WHERE id=?",arrayOf(ordinal,i.id))
            db.delete("inventory_scan_retry","inventory_id=?",arrayOf(i.id))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private fun scanDevicePage(c:Context,db:SQLiteDatabase,i:Inventory,s:NexusCorpusConsent.Scope,
                               folder:Folder,stop:()->Boolean):Boolean{
        if(folder.page>1){
            P.require(P.sha.matches(folder.boundary),"STALE","Retained traversal has no previous page receipt")
            val previous=NexusCorpusDevice.children(c,s.root,folder.path,folder.page-1,PROVIDER_PAGE,stop)
            P.require(deviceBoundary(previous)==folder.boundary,"STALE","Device directory changed at the retained traversal boundary; begin a new inventory")
        }
        val page=NexusCorpusDevice.children(c,s.root,folder.path,folder.page,PROVIDER_PAGE,stop)
        val boundary=deviceBoundary(page)
        P.require(page.entries.isEmpty()||boundary!=folder.boundary,"STALE","Device provider repeated the previous directory page")
        db.beginTransaction()
        try{
            val current=get(db,i.id);scope(c,partner(i),current)
            P.require(current.state in setOf("PENDING","SCANNING"),"REVOKED","Inventory cancelled")
            var ordinal=current.count
            for(e in page.entries){
                if(stop())throw InterruptedIOException()
                NexusDeviceInventoryDelta.member(db,i.id,folder.path,e.id,e.directory)
                if(e.directory){
                    db.execSQL("INSERT INTO folders(inventory_id,path) VALUES(?,?)",arrayOf(i.id,e.id))
                }else{
                    P.require(ordinal in 0 until Long.MAX_VALUE,"RESOURCE","Inventory ordinal overflow")
                    db.execSQL(INSERT_ENTRY,arrayOf(i.id,ordinal,
                        NexusCorpusDevice.assetId(s.root,e.id),0L,e.id,e.bytes,"",e.mime,
                        NexusCorpusDevice.revision(s.root,e),e.name,e.modified))
                    ordinal++
                }
            }
            P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory storage budget exhausted")
            db.execSQL("UPDATE folders SET page=?,complete=?,boundary=? WHERE id=? AND inventory_id=?",arrayOf(folder.page+1,if(page.more)0 else 1,boundary,folder.id,i.id))
            db.execSQL("UPDATE inventory SET state='SCANNING',next_ordinal=?,error='' WHERE id=?",arrayOf(ordinal,i.id))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private data class PendingVerification(val id:String,val inventory:String,val ordinal:Long,val attempts:Int)
    private fun verifyOne(c:Context,db:SQLiteDatabase,stop:()->Boolean):Boolean{
        val pending=db.rawQuery("SELECT id,inventory_id,ordinal,attempts FROM verification "+
            "WHERE state IN ('PENDING','VERIFYING') AND retry_at<=? ORDER BY updated,id LIMIT 1",
            arrayOf(System.currentTimeMillis().toString())).use{
            if(!it.moveToFirst())null else PendingVerification(it.getString(0),it.getString(1),it.getLong(2),it.getInt(3))
        }?:return false
        try{
            val i=get(db,pending.inventory);val p=partner(i);val s=scope(c,p,i)
            val e=db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND ordinal=?",arrayOf(i.id,pending.ordinal.toString())).use{
                P.require(it.moveToFirst(),"UNAVAILABLE","Selected inventory original no longer retained");entry(it)
            }
            db.execSQL("UPDATE verification SET state='VERIFYING',error='',retry_at=0,updated=? WHERE id=?",
                arrayOf<Any>(System.currentTimeMillis(),pending.id))
            var lastCheck=0L
            val stopped={
                if(stop()||Thread.currentThread().isInterrupted)true
                else if(android.os.SystemClock.elapsedRealtime()-lastCheck>=500){
                    lastCheck=android.os.SystemClock.elapsedRealtime()
                    // Preserve the actual revoked/expired source result.
                    // It is not a cancellation that should be replayed.
                    scope(c,p,get(db,i.id));false
                }else false
            }
            val sha=if(s.kind=="registry-all"){
                val item=registered(c,e)
                val registry=NexusRegistry(c)
                if(registry.localPresent(item)){
                    NexusRegisteredOriginalVerifier.verify(item.length,item.sha256,null,stopped,
                        {registry.original(item).inputStream()},
                        {scope(c,p,get(db,i.id));Unit},
                        {
                            val current=registered(c,e)
                            P.require(registry.localPresent(current),"STALE","Registered local backing changed")
                        })
                }else{
                    val backing=registry.corpusEvictedLocation(item)
                        ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","No original backing")
                    val client=FgTeraboxClient.forScope(c,backing.account)
                    // The receipt is identity, not a new byte proof. Read
                    // and compare both digests under one live revision.
                    var pinned:FgCloudRevision.Selection?=null
                    fun boundary(){
                        scope(c,p,get(db,i.id))
                        val current=registry.corpusEvictedLocation(registered(c,e))
                        P.require(current!=null&&current.account==backing.account&&current.fsId==backing.fsId&&
                            current.path==backing.path&&current.length==backing.length&&current.md5==backing.md5&&
                            current.length==item.length&&current.sha256==item.sha256,"STALE","Registered cloud backing changed")
                        client.requireScope(backing.account)
                        val details=client.selectedFileDetails(backing.path)
                        pinned=NexusCloudObservation.retainedRevision(backing.path,backing.fsId,backing.length,
                            backing.md5,details,pinned)
                            ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","TeraBox original revision clock unavailable")
                        client.requireScope(backing.account)
                    }
                    NexusRegisteredOriginalVerifier.verifyCloud(item.length,item.sha256,backing.md5,stopped,{complete->
                        val revision=checkNotNull(pinned)
                        if(complete)client.openCompleteVerificationStream(revision.path,revision)
                        else client.openVerificationStream(revision.path,revision.size,revision)
                    },{client.requireScope(backing.account)},::boundary)
                }
                registered(c,e);item.sha256
            }else{
                NexusObservedLibrary.verifyStableOriginal(c,s,e,stopped)
            }
            db.beginTransactionNonExclusive()
            try{
                if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Verification interrupted")
                scope(c,p,get(db,i.id))
                db.execSQL("UPDATE verification SET state='READY',sha=?,error='',attempts=0,retry_at=0,updated=? WHERE id=? AND state='VERIFYING'",
                    arrayOf<Any>(sha,System.currentTimeMillis(),pending.id))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }catch(e:Exception){
            val now=System.currentTimeMillis()
            val decision=NexusCorpusVerificationRetry.after(e,stop()||Thread.currentThread().isInterrupted,pending.attempts,now)
            db.execSQL("UPDATE verification SET state=?,error=?,attempts=?,retry_at=?,updated=? WHERE id=? AND state IN ('PENDING','VERIFYING')",
                arrayOf<Any>(decision.state,decision.error,decision.attempts,decision.retryAt,now,pending.id))
            if(e is InterruptedException)Thread.currentThread().interrupt()
        }
        return true
    }
    private fun nextScan(db:SQLiteDatabase,now:Long):Inventory?=
        db.rawQuery("""SELECT $COLUMNS FROM inventory WHERE state IN ('PENDING','SCANNING')
            AND NOT EXISTS(SELECT 1 FROM inventory_scan_retry r JOIN folders f
                ON f.id=r.folder_id AND f.inventory_id=r.inventory_id AND f.page=r.page AND f.complete=0
                WHERE r.inventory_id=inventory.id AND r.retry_at>?)
            ORDER BY created,id LIMIT 1""",arrayOf(now.toString())).use{
            if(it.moveToFirst())inventory(it)else null
        }

    private fun deferScan(db:SQLiteDatabase,i:Inventory,folder:Folder,failure:Exception,now:Long):Boolean{
        val prior=db.rawQuery("SELECT attempts FROM inventory_scan_retry WHERE inventory_id=? AND folder_id=? AND page=?",
            arrayOf(i.id,folder.id.toString(),folder.page.toString())).use{if(it.moveToFirst())it.getInt(0)else 0}
        val retry=NexusCorpusDiscoveryRetry.defer(failure,prior,now)?:return false
        // Only the attempted unfinished page can be deferred. Cancellation
        // or a progressed cursor wins without mutating retained inventory.
        db.execSQL("""INSERT OR REPLACE INTO inventory_scan_retry(inventory_id,folder_id,page,attempts,retry_at)
            SELECT f.inventory_id,f.id,f.page,?,? FROM folders f JOIN inventory i ON i.id=f.inventory_id
            WHERE i.id=? AND f.id=? AND f.page=? AND f.complete=0 AND i.state IN ('PENDING','SCANNING')""",
            arrayOf(retry.attempts,retry.retryAt,i.id,folder.id,folder.page))
        return true
    }

    fun drain(c:Context,stop:()->Boolean):Boolean{
        if(!worker.compareAndSet(false,true))return true
        try{return Journal(c).use{h->
            val db=h.writableDatabase
            // Bound each OS invocation; selected verification has precedence
            // over further folder enumeration and never copies a cloud file.
            repeat(32){
                if(stop()||Thread.currentThread().isInterrupted)return@use true
                if(verifyOne(c,db,stop))return@repeat
                val i=nextScan(db,System.currentTimeMillis())
                if(i==null){
                    val evidenceRevision=NexusCorpusEvidence.revision(c)
                    val proof=proofRevision(c)
                    // Reassess the latest complete observation for each
                    // authorized source, plus explicitly requested history and
                    // exact dirty verification rows. A global proof/evidence
                    // revision is not a request to revisit every old journal.
                    val candidates=db.rawQuery("""SELECT $COLUMNS FROM inventory WHERE state='READY'
                        AND (EXISTS(SELECT 1 FROM inventory_assessment_demand q WHERE q.inventory_id=inventory.id)
                            OR EXISTS(SELECT 1 FROM fact_dirty d WHERE d.inventory_id=inventory.id)
                            OR NOT EXISTS(SELECT 1 FROM inventory newer WHERE newer.state='READY'
                                AND newer.pkg=inventory.pkg AND newer.signer=inventory.signer
                                AND newer.collection_id=inventory.collection_id AND newer.connection_epoch=inventory.connection_epoch AND newer.purpose=inventory.purpose
                                AND (newer.created>inventory.created OR (newer.created=inventory.created AND newer.id>inventory.id))))
                        AND (NOT EXISTS(SELECT 1 FROM fact_progress f WHERE f.inventory_id=inventory.id
                                AND f.next_ordinal>=inventory.next_ordinal AND f.applied_evidence=?
                                AND f.target_evidence='' AND f.applied_proof=? AND f.target_proof='')
                            OR EXISTS(SELECT 1 FROM fact_dirty d WHERE d.inventory_id=inventory.id))
                        ORDER BY CASE WHEN EXISTS(SELECT 1 FROM inventory_assessment_demand q WHERE q.inventory_id=inventory.id) THEN 0 ELSE 1 END,
                            created DESC,id DESC""",arrayOf(evidenceRevision,proof)).use{rows->
                        buildList{while(rows.moveToNext())add(inventory(rows))}
                    }
                    val authorized=candidates.filter{runCatching{scope(c,partner(it),it)}.isSuccess}
                    val now=System.currentTimeMillis()
                    val candidate=authorized.firstOrNull{i->
                        db.rawQuery("SELECT retry_at FROM fact_failures WHERE inventory_id=?",arrayOf(i.id)).use{
                            !it.moveToFirst()||it.getLong(0)<=now
                        }
                    }?:return@use authorized.isNotEmpty()||db.rawQuery(
                        "SELECT 1 WHERE EXISTS(SELECT 1 FROM verification WHERE state IN ('PENDING','VERIFYING')) "+
                            "OR EXISTS(SELECT 1 FROM inventory WHERE state IN ('PENDING','SCANNING'))",null
                    ).use{it.moveToFirst()}
                    try{
                        collectFacts(c,db,candidate,stop)
                        db.delete("fact_failures","inventory_id=?",arrayOf(candidate.id))
                    }catch(e:Exception){
                        if(e is InterruptedIOException||stop()||Thread.currentThread().isInterrupted)return@use true
                        val prior=db.rawQuery("SELECT attempts FROM fact_failures WHERE inventory_id=?",arrayOf(candidate.id)).use{
                            if(it.moveToFirst())it.getInt(0)else 0
                        }
                        val delay=minOf(60L*60_000L,30_000L*(1L shl prior.coerceIn(0,7)))
                        val error=if(e is NexusCorpusProtocol.Denied)e.code else if(e is android.database.sqlite.SQLiteConstraintException)"INTEGRITY" else "UNAVAILABLE"
                        db.execSQL("INSERT OR REPLACE INTO fact_failures VALUES(?,?,?,?)",arrayOf(candidate.id,minOf(prior+1,100),now+delay,error))
                        // Other inventories remain eligible immediately; the
                        // retained failed frontier is retried by JobScheduler.
                    }
                    return@repeat
                }
                val folder=nextScanFolder(db,i)
                var cloud=false
                try{
                    val p=partner(i);val source=scope(c,p,i)
                    cloud=source.kind=="terabox"
                    scanPage(c,db,i,p,source,folder,stop)
                }catch(e:Exception){
                    if(NexusCorpusDiscoveryRetry.interrupted(e,stop()||Thread.currentThread().isInterrupted)||
                        !cloud&&e is InterruptedIOException){
                        if(e is InterruptedException)Thread.currentThread().interrupt()
                        return@use true
                    }
                    if(cloud&&folder!=null&&deferScan(db,i,folder,e,System.currentTimeMillis()))return@repeat
                    db.beginTransactionNonExclusive()
                    try{
                        db.execSQL("UPDATE inventory SET state='FAILED',error=? WHERE id=? AND state IN ('PENDING','SCANNING')",
                            arrayOf(if(e is NexusCorpusProtocol.Denied)e.code else if(e is android.database.sqlite.SQLiteConstraintException)"INTEGRITY" else "UNAVAILABLE",i.id))
                        db.delete("inventory_scan_retry","inventory_id=?",arrayOf(i.id))
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                }
            }
            true
        }}finally{worker.set(false)}
    }
}
