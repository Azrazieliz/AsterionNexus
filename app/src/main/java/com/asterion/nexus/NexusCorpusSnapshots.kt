package com.asterion.nexus

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.AtomicFile
import com.ailm.android.runtime.NexusCorpusFusion
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Durable *read leases* over existing records. Only immutable metadata and
 * the cursor/pin are retained here, never a second editable library, copies
 * of original media, a recognition engine, or a canonical authority.
 *
 * The current Asterion v1 consumer requires a SHA-256 on every page row.
 * This producer therefore admits explicitly verified-only queries; it does
 * not claim to enumerate all unverified provider files. */
internal object NexusCorpusSnapshots {
    private val P=NexusCorpusProtocol
    private const val JOB=0x4e435031
    private const val MAX_SNAPSHOTS=64
    private const val MAX_OWNER_SNAPSHOTS=64
    private val running=AtomicBoolean(false)
    data class Source(val ordinal:Long,val asset:JSONObject,val kind:String,val account:String,
                      val fsId:Long,val path:String,val md5:String,val locationId:Long)
    data class Lease(val state:JSONObject,val pin:JSONObject,val scope:NexusCorpusConsent.Scope,
                     val partner:NexusPartnerBridge.Partner)
    private fun root(c:Context)=File(c.filesDir,"nexus-corpus-snapshots-v1").apply{
        check(isDirectory||mkdirs()||isDirectory)
    }
    private fun valid(id:String){P.require(P.uuid.matches(id),"SCHEMA","Invalid snapshot identifier")}
    private fun stateFile(c:Context,id:String):AtomicFile{valid(id);return AtomicFile(File(root(c),id+".json"))}
    private fun databaseFile(c:Context,id:String):File{valid(id);return File(root(c),id+".sqlite")}
    private fun buildingFile(c:Context,id:String):File{valid(id);return File(root(c),id+".building")}
    private fun load(c:Context,id:String):JSONObject{
        val raw=try{stateFile(c,id).readFully()}catch(_:java.io.FileNotFoundException){
            throw NexusCorpusProtocol.Denied("UNAVAILABLE","Snapshot no longer retained")
        }
        P.require(raw.size<=128*1024,"INTEGRITY","Snapshot journal extent invalid")
        val state=JSONObject(String(raw,Charsets.UTF_8))
        P.require(state.getString("id")==id,"INTEGRITY","Snapshot journal identity mismatch")
        return state
    }
    @Synchronized private fun save(c:Context,state:JSONObject){
        val target=stateFile(c,state.getString("id"))
        val bytes=P.utf8(state.toString())
        P.require(bytes.size<=128*1024,"RESOURCE","Snapshot journal too large")
        val stream=target.startWrite()
        try{stream.write(bytes);target.finishWrite(stream)}
        catch(e:Exception){target.failWrite(stream);throw e}
    }
    private fun states(c:Context):List<JSONObject> = root(c).listFiles().orEmpty().asSequence()
        .filter{it.name.endsWith(".json")&&P.uuid.matches(it.nameWithoutExtension)}
        .mapNotNull{runCatching{load(c,it.nameWithoutExtension)}.getOrNull()}.toList()
    private fun owner(s:JSONObject,p:NexusPartnerBridge.Partner)=
        s.getString("package")==p.pkg&&s.getString("signer")==p.signer
    private fun ownerOf(s:JSONObject)=NexusPartnerBridge.Partner(s.getString("package"),s.getString("package"),s.getString("signer"),true)
    private fun requireOwner(c:Context,s:JSONObject,p:NexusPartnerBridge.Partner){
        P.require(owner(s,p),"PERMISSION","Snapshot belongs to another partner")
        NexusPartnerBridge.requireCorpusApproval(c,p)
    }
    private fun authorized(c:Context,s:JSONObject,p:NexusPartnerBridge.Partner):NexusCorpusConsent.Scope{
        requireOwner(c,s,p)
        if(p.pkg==c.packageName){
            val purposes=s.getJSONArray("purposes")
            val research=s.optJSONObject("researchAuthorization")
            if(research!=null){
                val grant=NexusResearchSourceAuthority.requireLive(c,p,research.getString("id"),s.getJSONObject("query"),purposes)
                P.require(P.same(grant.pin(),research),"REVOKED","Research source authority changed")
            }else P.require(P.purposes(purposes)==listOf("library_read"),"REVOKED","Legacy snapshot lacks explicit source-use authorization")
        }
        val scope=NexusCorpusConsent.requireScope(c,p,s.getString("collection"))
        NexusCorpusConsent.requireConnection(scope,s.optString("connectionEpoch",NexusCorpusConsent.LEGACY_CONNECTION))
        return scope
    }
    private fun deleteDb(c:Context,id:String){
        SQLiteDatabase.deleteDatabase(databaseFile(c,id))
        SQLiteDatabase.deleteDatabase(buildingFile(c,id))
    }
    @Synchronized private fun clean(c:Context){
        val now=System.currentTimeMillis()
        for(s in states(c)){
            val id=s.getString("id")
            val expired=s.optLong("retainUntil")<=now
            val revoked=runCatching{authorized(c,s,ownerOf(s))}.exceptionOrNull()
            // Disconnected cloud accounts are transient, not revocation.
            val noAuthority=revoked is NexusCorpusProtocol.Denied&&revoked.code in setOf("REVOKED","PERMISSION")
            val state=s.optString("state")
            if(state=="RELEASED"){
                if(!running.get())deleteDb(c,id)
                if(expired&&!running.get())stateFile(c,id).delete()
            }else if((expired||noAuthority)&&state!="BUILDING"){
                deleteDb(c,id);stateFile(c,id).delete()
            }
        }
    }
    private fun validateQuery(scope:NexusCorpusConsent.Scope,query:JSONObject){
        P.keys(query,setOf("collectionId","verifiedOnly","mime","minimumRating","maximumRating","canonicalId","tagId","baselineSnapshotId","legacyMigration","snapshotRequestId"))
        P.require(P.text(query,"collectionId",64)==scope.id,"PERMISSION","Explicit collection selection required")
        P.require(query.opt("verifiedOnly")==true,"UNSUPPORTED",
            "This producer currently supports registered SHA-256-verified originals only")
        if(query.has("snapshotRequestId"))P.require(P.uuid.matches(P.text(query,"snapshotRequestId",64)),"SCHEMA","Invalid preparation request identity")
        if(query.has("legacyMigration")){
            P.require(query.opt("legacyMigration")==true&&scope.allowsCanonicalRead(),"PERMISSION","Explicit legacy migration permission required")
            P.require(!query.has("baselineSnapshotId"),"UNSUPPORTED","Prepare full migration records, not an incremental migration")
        }
        if(query.has("baselineSnapshotId"))P.require(P.uuid.matches(P.text(query,"baselineSnapshotId",64)),"SCHEMA","Invalid historical baseline")
        if(query.has("mime"))P.require(P.text(query,"mime",128).matches(Regex("^[a-zA-Z0-9.+-]+/([a-zA-Z0-9.+-]+|\\*)$")),
            "SCHEMA","Invalid MIME filter")
        val min=if(query.has("minimumRating"))P.integer(query,"minimumRating",-100,100) else -100
        val max=if(query.has("maximumRating"))P.integer(query,"maximumRating",-100,100) else 100
        P.require(min<=max,"SCHEMA","Invalid rating range")
        for(key in listOf("canonicalId","tagId"))if(query.has(key)){
            P.require(scope.allowsCanonicalRead(),"PERMISSION","Knowledge filters require explicit knowledge access")
            P.text(query,key,256)
        }
    }
    private fun comparisonQuery(query:JSONObject)=P.copy(query).apply{remove("baselineSnapshotId");remove("snapshotRequestId")}
    private fun baseline(c:Context,p:NexusPartnerBridge.Partner,scope:NexusCorpusConsent.Scope,query:JSONObject):Lease?{
        if(!query.has("baselineSnapshotId"))return null
        val old=currentLease(c,p,P.text(query,"baselineSnapshotId",64))
        P.require(old.scope.id==scope.id&&old.scope.allowsCanonicalRead()==scope.allowsCanonicalRead()&&
            P.same(comparisonQuery(old.state.getJSONObject("query")),comparisonQuery(query)),
            "PERMISSION","Baseline must be the same authorized collection and filters")
        P.require(old.state.getLong("retainUntil")>System.currentTimeMillis()&&databaseFile(c,old.pin.getString("id")).isFile,
            "UNAVAILABLE","Historical baseline is no longer retained")
        return old
    }
    private fun schedule(c:Context){
        val scheduler=c.getSystemService(JobScheduler::class.java)
        // The journal is persisted before scheduling. Repeating begin after a
        // process death safely schedules the same unpublished preparation.
        if(scheduler.getPendingJob(JOB)!=null)return
        val job=JobInfo.Builder(JOB,ComponentName(c,NexusCorpusSnapshotJob::class.java))
            .setPersisted(true).setRequiresStorageNotLow(true)
            .setMinimumLatency(0).setBackoffCriteria(30_000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
        P.require(scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS,"RESOURCE","Snapshot worker could not be scheduled")
    }
    @Synchronized fun begin(c:Context,p:NexusPartnerBridge.Partner,body:JSONObject,
                           research:NexusResearchSourceAuthority.Grant?=null):JSONObject{
        val query=body.getJSONObject("query")
        val scope=NexusCorpusConsent.requireScope(c,p,P.text(query,"collectionId",64))
        validateQuery(scope,query)
        val previous=baseline(c,p,scope,query)
        val purposes=body.getJSONArray("purposes")
        P.require(P.purposes(purposes).all{scope.allowsPurpose(it)},"PERMISSION","Purpose is outside collection approval")
        if(p.pkg==c.packageName){
            if(research==null)P.require(P.purposes(purposes)==listOf("library_read"),"PERMISSION","Explicit research source authority required")
            else {
                val live=NexusResearchSourceAuthority.requireLive(c,p,research.id,query,purposes)
                P.require(P.same(live.pin(),research.pin()),"PERMISSION","Research grant differs")
            }
        }else P.require(research==null,"PERMISSION","Embedded research authorization cannot be delegated")
        if(previous!=null)P.require(P.canonical(previous.pin.getJSONArray("purposes"))==P.canonical(purposes),"PERMISSION","Baseline purposes differ")
        val queryDigest=P.digest(query)
        val connection=if(scope.connectionEpoch==NexusCorpusConsent.LEGACY_CONNECTION)"" else ":"+scope.connectionEpoch
        val key=P.digest(scope.id+":"+queryDigest+":"+P.canonical(purposes)+(research?.let{":"+it.id}?:"")+connection)
        clean(c)
        val matches=states(c).filter{owner(it,p)&&it.optString("requestKey")==key&&
            it.optString("state") in setOf("PENDING","BUILDING","READY","FAILED")}
        val old=matches.maxByOrNull{it.getLong("created")}
        if(old!=null){
            authorized(c,old,p)
            when(old.getString("state")){
                "READY"->{
                    val pin=old.getJSONObject("pin")
                    if(pin.getLong("expiresAtEpochMs")>System.currentTimeMillis())
                        return JSONObject().put("snapshot",pin)
                    // begin can recover the same immutable preparation after
                    // a lost reply. Do not silently substitute latest.
                    return JSONObject().put("snapshot",renewInternal(c,old,scope))
                }
                "PENDING","BUILDING"->{
                    schedule(c)
                    throw NexusCorpusProtocol.Denied("PENDING","Snapshot preparation is pending; repeat the identical begin query")
                }
                "FAILED"->throw NexusCorpusProtocol.Denied(old.optString("errorCode","UNAVAILABLE"),
                    "Snapshot preparation failed; cancel this preparation before retrying")
            }
        }
        val active=states(c).filter{it.optString("state") in setOf("PENDING","BUILDING","READY")}
        P.require(active.size<MAX_SNAPSHOTS&&active.count{owner(it,p)}<MAX_OWNER_SNAPSHOTS,
            "RESOURCE","Release an existing snapshot before beginning another")
        val now=System.currentTimeMillis();val id=UUID.randomUUID().toString()
        val state=JSONObject().put("id",id).put("package",p.pkg).put("signer",p.signer)
            .put("collection",scope.id).put("connectionEpoch",scope.connectionEpoch).put("requestKey",key).put("query",query)
            .put("purposes",purposes).put("queryDigest",queryDigest).put("created",now)
            .put("cursorSecret",UUID.randomUUID().toString()+UUID.randomUUID().toString())
            .put("retainUntil",minOf(scope.expires,now+P.RETENTION,research?.expires?:Long.MAX_VALUE)).put("state","PENDING")
        if(research!=null)state.put("researchAuthorization",research.pin())
        save(c,state);schedule(c)
        throw NexusCorpusProtocol.Denied("PENDING","Snapshot preparation scheduled; repeat the identical begin query")
    }
    @Synchronized fun preparation(c:Context,p:NexusPartnerBridge.Partner):JSONObject{
        val result=JSONArray()
        for(s in states(c).filter{owner(it,p)&&it.optString("state")!="RELEASED"}){
            runCatching{authorized(c,s,p)}.onSuccess{
                result.put(JSONObject().put("id",s.getString("id")).put("collectionId",s.getString("collection"))
                    .put("queryDigest",s.getString("queryDigest")).put("state",s.getString("state"))
                    .put("errorCode",s.optString("errorCode")).put("created",s.getLong("created")))
            }
        }
        return JSONObject().put("preparations",result)
    }
    @Synchronized fun cancelPreparation(c:Context,p:NexusPartnerBridge.Partner,id:String):JSONObject{
        val s=load(c,id);requireOwner(c,s,p)
        val state=s.getString("state")
        P.require(state in setOf("PENDING","BUILDING","FAILED","RELEASED")&&!s.has("pin"),"STATE","Release a completed snapshot using its pin")
        s.put("state","RELEASED");save(c,s)
        // No source-use authorization is needed to discard one's own metadata.
        // A running builder owns its temporary file until it unwinds.
        if(state!="BUILDING"&&state!="RELEASED"||!running.get())deleteDb(c,id)
        return JSONObject().put("snapshotId",id)
    }
    private fun stopIfNeeded(c:Context,s:JSONObject,stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Snapshot worker stopped")
        val current=load(c,s.getString("id"))
        if(current.getString("state")!="BUILDING")throw NexusCorpusProtocol.Denied("REVOKED","Preparation cancelled")
        authorized(c,current,ownerOf(current))
        P.require(System.currentTimeMillis()<current.getLong("retainUntil"),"EXPIRED","Preparation retention ended")
    }
    /** Called only by the OS-scheduled local worker. An uncommitted build
     * is disposable: process death cannot publish a partial snapshot. */
    fun drain(c:Context,stop:()->Boolean):Boolean{
        if(!running.compareAndSet(false,true))return true
        try{
            for(candidate in states(c).filter{it.optString("state") in setOf("PENDING","BUILDING")}.sortedBy{it.getLong("created")}){
                if(stop())return true
                val id=candidate.getString("id")
                val s=synchronized(this){
                    val current=load(c,id)
                    if(current.getString("state") !in setOf("PENDING","BUILDING"))null
                    else current.put("state","BUILDING").also{save(c,it)}
                }?:continue
                try{
                    val scope=authorized(c,s,ownerOf(s))
                    build(c,s,scope,stop)
                }catch(e:Exception){
                    synchronized(this){
                        val current=runCatching{load(c,id)}.getOrNull()
                        if(current!=null&&current.optString("state")=="BUILDING"){
                            if(e is InterruptedIOException||stop()){
                                current.put("state","PENDING");save(c,current)
                            }else{
                                current.put("state","FAILED").put("errorCode",
                                    if(e is NexusCorpusProtocol.Denied)e.code else "UNAVAILABLE")
                                save(c,current)
                            }
                        }
                    }
                    SQLiteDatabase.deleteDatabase(buildingFile(c,id))
                    if(stop()||e is InterruptedIOException)return true
                }
            }
            return states(c).any{it.optString("state") in setOf("PENDING","BUILDING")}
        }finally{synchronized(this){
            running.set(false)
            for(s in states(c).filter{it.optString("state")=="RELEASED"})deleteDb(c,s.getString("id"))
        }}
    }
    private fun readTransaction(db:SQLiteDatabase){
        if(Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly()
        else db.beginTransactionNonExclusive()
    }
    private fun feed(md:MessageDigest,record:String){
        val bytes=P.utf8(record)
        md.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());md.update(bytes)
    }
    private fun createSnapshotDb(file:File):SQLiteDatabase{
        SQLiteDatabase.deleteDatabase(file)
        val db=SQLiteDatabase.openOrCreateDatabase(file,null)
        db.rawQuery("PRAGMA journal_mode=DELETE",null).use{it.moveToFirst()}
        db.execSQL("PRAGMA synchronous=FULL")
        db.execSQL("CREATE TABLE assets(ordinal INTEGER PRIMARY KEY,asset_id TEXT NOT NULL UNIQUE,payload TEXT NOT NULL,kind TEXT NOT NULL,account TEXT NOT NULL,fs_id INTEGER NOT NULL,path TEXT NOT NULL,md5 TEXT NOT NULL,location_id INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE taxonomy(ordinal INTEGER PRIMARY KEY,entry_id TEXT NOT NULL UNIQUE,payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE changes(ordinal INTEGER PRIMARY KEY,payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE migration(ordinal INTEGER PRIMARY KEY,payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE metadata(key TEXT PRIMARY KEY,value TEXT NOT NULL)")
        return db
    }
    private fun build(c:Context,state:JSONObject,scope:NexusCorpusConsent.Scope,stop:()->Boolean){
        val id=state.getString("id")
        val query=state.getJSONObject("query")
        validateQuery(scope,query)
        val migrationOnly=query.optBoolean("legacyMigration")
        stopIfNeeded(c,state,stop)
        val temporary=buildingFile(c,id)
        val sourceRegistry=NexusRegistry(c)
        val fusionFile=c.getDatabasePath("ailm_android.sqlite")
        val fusionAvailable=scope.allowsCanonicalRead()&&fusionFile.isFile
        var snapshot:SQLiteDatabase?=null
        var source:SQLiteDatabase?=null
        var fusionDb:SQLiteDatabase?=null
        var sourceEvidence:NexusCorpusEvidence.Reader?=null
        var assetCount=0L;var taxonomyCount=0L;var totalBytes=0L;var changeCount=0L;var migrationCount=0L
        var migrationRevision:String?=null
        val historical=baseline(c,ownerOf(state),scope,query)
        val assetDigest=MessageDigest.getInstance("SHA-256")
        val taxonomyDigest=MessageDigest.getInstance("SHA-256")
        // A Library snapshot is not the canonical taxonomy mirror.
        // Preserve the installed legacy associations and ratings as evidence,
        // but only the explicit migration stream exports canonical records.
        var taxonomyRevision=if(migrationOnly)"migration-source-only" else if(fusionAvailable)"legacy-observations-only" else "legacy-source-unavailable"
        try{
            val out=createSnapshotDb(temporary);snapshot=out
            val reg=sourceRegistry.corpusReadDatabase();source=reg
            readTransaction(reg)
            if(!migrationOnly)sourceEvidence=NexusCorpusEvidence.Reader(c)
            if(migrationOnly)P.require(fusionAvailable,"INCOMPLETE","Existing Fusion migration source unavailable")
            if(fusionAvailable){
                val flags=if(Build.VERSION.SDK_INT>=35)SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE
                val db=SQLiteDatabase.openDatabase(fusionFile.path,null,flags or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
                fusionDb=db;readTransaction(db)
            }
            val reviewedRegions=if(!migrationOnly)NexusReviewedVisualRegion.currentAuthority(c)else null
            val knowledge=if(!migrationOnly)fusionDb?.let{NexusCorpusFusion(it,reviewedRegions)} else null
            out.beginTransaction()
            try{
                fun charge(raw:String){
                    val n=P.utf8(raw).size
                    P.require(n<=256*1024-8192,"RESOURCE","An individual metadata record exceeds the v1 Binder page limit")
                    totalBytes=Math.addExact(totalBytes,n.toLong()+512)
                    // The aggregate metadata observation is streamed into
                    // the SQLite file. No arbitrary four-gigabyte population
                    // limit; checked counters and actual free-space checks
                    // prevent unbounded resource consumption. A compatible
                    // single v1 Binder row still has its genuine wire limit.
                    if((assetCount+taxonomyCount+migrationCount+changeCount)%128L==0L){
                        stopIfNeeded(c,state,stop)
                        P.require(temporary.parentFile!!.usableSpace>32L*1024*1024,"RESOURCE","Insufficient phone storage for pinned metadata")
                    }
                }
                // The old external compatibility leases may still need the
                // historical projection, never an embedded authority mirror.
                if(knowledge!=null&&!scope.inherited){
                    val header=knowledge.header()
                    val raw=P.canonical(header);charge(raw);feed(taxonomyDigest,raw)
                    out.execSQL("INSERT INTO metadata(key,value) VALUES('taxonomyHeader',?)",arrayOf(raw))
                    knowledge.forEachEntry{entry->
                        val encoded=P.canonical(entry);charge(encoded);feed(taxonomyDigest,encoded)
                        out.execSQL("INSERT INTO taxonomy(ordinal,entry_id,payload) VALUES(?,?,?)",arrayOf(taxonomyCount,entry.getString("canonicalNamespace")+":"+entry.getString("canonicalId"),encoded))
                        taxonomyCount++
                    }
                    taxonomyRevision=P.hex(taxonomyDigest.digest())
                }
                if(query.optBoolean("legacyMigration")){
                    val migrationDigest=MessageDigest.getInstance("SHA-256")
                    NexusLegacyKnowledgeSource.forEachRecord(c,checkNotNull(fusionDb),{stopIfNeeded(c,state,stop)}){entry->
                        val encoded=P.canonical(entry);charge(encoded);feed(migrationDigest,encoded)
                        out.execSQL("INSERT INTO migration VALUES(?,?)",arrayOf(migrationCount,encoded))
                        migrationCount++
                    }
                    migrationRevision=P.hex(migrationDigest.digest())
                }
                if(!migrationOnly){
                val reviews=NexusNativeReviewEvidence.Reader(reg)
                // Snapshot cursors project an explicit signed tombstone
                // together with the actual score and its timestamp. Older
                // read-only Registry files remain usable but old scores
                // are unavailable; never reinterpret their zero.
                val signed=NexusRegistry.signedRatings(reg)
                // Keep both real clocks rather than arbitrarily breaking an
                // equal-time contradiction in SQL. The same domain merger
                // used by the ordinary view handles effective rating/clear.
                val ratingColumns=if(signed)"f.score,f.updated_at,rc.score,rc.observed_at"else "NULL,NULL,NULL,NULL"
                fun ratingJoin(key:String)="LEFT JOIN file_ratings f ON f.sha256=$key "+if(signed)"LEFT JOIN preference_rating_clock rc ON rc.sha256=$key "else ""
                val rows=if(scope.kind=="terabox")reg.rawQuery(
                    "SELECT r.fs_id,r.path,r.remote_md5,r.sha256,r.bytes,o.mime,r.verified_at,$ratingColumns "+
                        "FROM remote_locations r JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id "+
                        "AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5 "+
                        "JOIN originals o ON o.sha256=r.sha256 AND o.byte_length=r.bytes "+
                        ratingJoin("r.sha256")+
                        "WHERE r.account=? AND (?='/' OR r.path=? OR substr(r.path,1,length(?)+1)=?||'/') ORDER BY r.fs_id",
                    arrayOf(scope.account,scope.root,scope.root,scope.root,scope.root))
                else if(scope.kind=="device-tree")reg.rawQuery(
                    "SELECT 0,d.document_id,d.display_name,d.sha256,d.bytes,d.mime,d.verified_at,$ratingColumns,d.modified "+
                        "FROM device_content_proofs d "+ratingJoin("d.sha256")+"WHERE d.tree_uri=? ORDER BY d.document_id",arrayOf(scope.root))
                else if(scope.kind=="registry-all")reg.rawQuery(
                    "SELECT l.id,l.display_name,l.source_kind,o.sha256,o.byte_length,o.mime,o.verified_at,$ratingColumns "+
                        "FROM locations l JOIN originals o ON o.sha256=l.sha256 "+
                        ratingJoin("o.sha256")+"WHERE l.source_kind<>'cloud-verified' "+
                        "AND NOT EXISTS(SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256) ORDER BY l.id",null)
                else reg.rawQuery(
                    "SELECT l.id,l.display_name,l.source_kind,o.sha256,o.byte_length,o.mime,o.verified_at,$ratingColumns "+
                        "FROM collection_members m JOIN originals o ON o.sha256=m.sha256 "+
                        // A cloud-only selection cannot lend authority to a local
                        // copy with the same bytes. Legacy read-only databases
                        // predate selected_location and are never upgraded here.
                        "JOIN locations l ON l.id=(SELECT min(l2.id) FROM locations l2 WHERE l2.sha256=o.sha256 AND l2.source_kind<>'cloud-verified' "+
                        (if(NexusCollectionRevision.hasSelectedLocation(reg))"AND (m.selected_location IS NULL OR m.selected_location=l2.id)" else "")+") "+
                        ratingJoin("o.sha256")+"WHERE m.collection_id=? "+
                        "AND NOT EXISTS(SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256) ORDER BY l.id",
                    arrayOf(scope.root))
                rows.use{cursor->
                    var scanned=0L
                    while(cursor.moveToNext()){
                        if((scanned++%64L)==0L)stopIfNeeded(c,state,stop)
                        val cloud=scope.kind=="terabox"
                        val device=scope.kind=="device-tree"
                        val location=if(cloud||device)0L else cursor.getLong(0)
                        val fsId=if(cloud)cursor.getLong(0) else 0L
                        val path=if(cloud||device)cursor.getString(1) else ""
                        val md5=if(cloud)cursor.getString(2) else ""
                        val sha=cursor.getString(3);val bytes=cursor.getLong(4)
                        val label=if(cloud)path.substringAfterLast('/') else if(device)cursor.getString(2) else cursor.getString(1)
                        val mime=NexusRegistry.canonicalComicMime(label,cursor.getString(5))
                        P.require(P.sha.matches(sha)&&bytes>0&&mime.matches(Regex("^[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+$")),
                            "INTEGRITY","Registered original metadata is invalid")
                        if(cloud)P.require(fsId>0&&P.inside(scope.root,path)&&md5.matches(Regex("^[0-9a-f]{32}$")),
                            "INTEGRITY","Verified provider identity is invalid")
                        val requestedMime=query.optString("mime")
                        if(requestedMime.isNotEmpty()&&requestedMime!=mime&&
                            !(requestedMime.endsWith("/*")&&mime.startsWith(requestedMime.substringBefore('/')+"/")))continue
                        val prior=if(!signed)emptyList()else buildList{
                            if(!cursor.isNull(7))add(NexusRegistry.RatingDecision(cursor.getInt(7),cursor.getLong(8)))
                            if(!cursor.isNull(9))add(NexusRegistry.RatingDecision(cursor.getInt(9),cursor.getLong(10)))
                        }
                        val rating=NexusRatingMetadata.merge(prior,null).score
                        val assetId=if(cloud)"terabox:"+P.digest(scope.account)+":"+fsId else if(device)NexusCorpusDevice.assetId(scope.root,path) else NexusRegisteredSource.id(location)
                        val revision=if(!cloud&&!device)NexusRegisteredSource.revision(location,sha,bytes)
                            else P.digest(assetId+":"+sha+":"+bytes+":"+md5+(if(device)":"+cursor.getLong(11) else ""))
                        val meta=JSONObject().put("displayName",label).put("sourceKind",if(cloud)"terabox" else if(device)"device-tree" else cursor.getString(2))
                            .put("verifiedAtEpochMs",cursor.getLong(6)).put("verificationStatus","registered-byte-verified")
                            .put("ratingStatus",if(rating==null)"unrated" else "owner-rated").put("ratingScale",com.ailm.android.runtime.PersonalRating.SCHEMA)
                            .put("locationIdentity",if(cloud)fsId.toString() else if(device)path else location.toString())
                        if(device)meta.put("sourceModifiedEpochMs",cursor.getLong(11))
                        if(cloud)meta.put("relativePath",path.removePrefix(scope.root).trimStart('/'))
                        val evidence=if(knowledge!=null&&mime.startsWith("image/"))knowledge.imageEvidence(
                            if(cloud)scope.account else "",fsId,path,md5,
                            if(cloud)"" else if(device)NexusCorpusDevice.document(c,scope.root,path).toString() else NexusLibraryProvider.uriFor(c,sha).buildUpon()
                                .appendQueryParameter("location",location.toString()).build().toString(),sha,bytes).let{found->
                                // Older registered artwork uses the exact
                                // content-addressed URI without a location
                                // query. No arbitrary equal-hash substitution.
                                if(!cloud&&!device&&found.optString("knowledgeStatus")=="unindexed-or-unverified-binding")
                                    knowledge.imageEvidence("",0,"","",NexusLibraryProvider.uriFor(c,sha).toString(),sha,bytes)
                                else found
                            }
                            else JSONObject().put("knowledgeStatus",if(knowledge==null)"not-authorized" else "not-image-indexed")
                                .put("canonicalAssociations",JSONArray()).put("observations",JSONArray()).put("corrections",JSONArray())
                        val decision=NexusRatingMetadata.merge(prior,evidence)
                        val effective=decision.score;val ratings=decision.ratings
                        meta.put("ownerRatingState",decision.state)
                        meta.put("ratingStatus",when{effective!=null->"owner-rated";evidence.optBoolean("artworkRatingAuthority")->"unrated";knowledge==null&&mime.startsWith("image/")->"legacy-rating-unavailable";else->"unrated"})
                        meta.put("effectiveOwnerRating",effective?:JSONObject.NULL)
                        if(query.has("minimumRating")&&(effective==null||effective<query.getInt("minimumRating")))continue
                        if(query.has("maximumRating")&&(effective==null||effective>query.getInt("maximumRating")))continue
                        meta.put("knowledgeStatus",evidence.getString("knowledgeStatus"))
                        evidence.optJSONObject("fingerprintMetadata")?.let{meta.put("fingerprintMetadata",it)}
                        val associations=evidence.getJSONArray("canonicalAssociations")
                        val observations=evidence.getJSONArray("observations")
                        if(query.has("canonicalId")&&!containsAssociation(associations,query.getString("canonicalId")))continue
                        if(query.has("tagId")&&!containsTag(observations,query.getString("tagId")))continue
                        val groups=JSONArray().put(JSONObject().put("collectionId",scope.id).put("kind",scope.kind)
                            .put("sourceIdentity",assetId))
                        val asset=JSONObject().put("assetId",assetId).put("assetRevision",revision)
                            .put("originalSha256",sha).put("originalBytes",bytes).put("mime",mime)
                            .put("metadata",meta).put("canonicalAssociations",associations).put("observations",observations)
                            .put("ratings",ratings).put("corrections",evidence.getJSONArray("corrections"))
                            .put("sourceGroups",groups).put("generatedCanonicalTruth",false)
                        val relations=NexusCorpusEvidence.relations(reg,sha)
                        if(relations.length()>0)meta.put("contentRelations",relations)
                        NexusCorpusEvidence.append(checkNotNull(sourceEvidence),asset,assetId,revision,sha)
                        val reviewLocation=if(cloud)NexusNativeReviewEvidence.cloud(scope.account,fsId)
                            else if(device)NexusNativeReviewEvidence.device(scope.root,path) else NexusNativeReviewEvidence.registered(location)
                        reviews.append(asset,reviewLocation,sha,bytes)
                        // Optional exact reviewed region runs must fit the
                        // existing Binder record grant; retain original
                        // observations and source custody otherwise.
                        asset.put("metadataRevision","0".repeat(64))
                        NexusReviewedVisualRegion.fitAsset(asset,256*1024-8192)
                        asset.remove("metadataRevision")
                        asset.put("metadataRevision",P.digest(asset))
                        val encoded=P.canonical(asset);charge(encoded);feed(assetDigest,encoded)
                        out.execSQL("INSERT INTO assets VALUES(?,?,?,?,?,?,?,?,?)",arrayOf(assetCount,assetId,encoded,
                            scope.kind,if(cloud)scope.account else if(device)scope.root else "",fsId,path,md5,location))
                        assetCount++
                    }
                }
                }
                if(historical!=null){
                    open(c,historical.pin.getString("id")).use{old->
                        changeCount=compareSnapshots(old,out,0L,{stopIfNeeded(c,state,stop)}){encoded,index->
                            charge(encoded)
                            if(index%128L==0L)stopIfNeeded(c,state,stop)
                            out.execSQL("INSERT INTO changes(ordinal,payload) VALUES(?,?)",arrayOf(index,encoded))
                        }
                    }
                    baseline(c,ownerOf(state),scope,query)
                }
                stopIfNeeded(c,state,stop)
                out.setTransactionSuccessful()
            }finally{out.endTransaction()}
            reg.setTransactionSuccessful()
            fusionDb?.setTransactionSuccessful()
        }finally{
            fusionDb?.let{if(it.inTransaction())it.endTransaction()}
            source?.let{if(it.inTransaction())it.endTransaction()}
            fusionDb?.close()
            try{sourceEvidence?.close()}finally{source?.close();snapshot?.close()}
        }
        stopIfNeeded(c,state,stop)
        val revision=P.digest(P.hex(assetDigest.digest())+":"+taxonomyRevision+(migrationRevision?.let{":"+it}?:""))
        val now=System.currentTimeMillis()
        val pin=JSONObject().put("id",id).put("revision",revision).put("taxonomyRevision",taxonomyRevision)
            .put("queryDigest",state.getString("queryDigest")).put("assetCount",assetCount)
            .put("canonicalAuthority",P.AUTHORITY).put("authorityEpoch",NexusCorpusConsent.epoch(c))
            .put("grant",UUID.randomUUID().toString()+UUID.randomUUID().toString())
            .put("purposes",state.getJSONArray("purposes"))
            .put("expiresAtEpochMs",minOf(scope.expires,state.getLong("retainUntil"),now+P.LEASE))
            .put("coverage",if(migrationOnly)"legacy-canonical-migration-records-only" else if(scope.kind=="device-tree")"verified-device-source-receipts" else "registered-verified-originals")
        state.optJSONObject("researchAuthorization")?.let{pin.put("researchAuthorization",P.copy(it))}
        if(migrationRevision!=null)pin.put("migrationRevision",migrationRevision).put("migrationCount",migrationCount)
        if(historical!=null)pin.put("baselineRevision",historical.pin.getString("revision"))
        synchronized(this){
            stopIfNeeded(c,state,stop)
            if(historical!=null)baseline(c,ownerOf(state),scope,query)
            Files.move(temporary.toPath(),databaseFile(c,id).toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            val next=load(c,id).put("state","READY").put("pin",pin).put("taxonomyCount",taxonomyCount).put("changeCount",changeCount)
            save(c,next)
        }
    }
    /** Bounded merge of two actual immutable metadata indexes. Only IDs
     * and revisions are returned for changes; full records remain pageable.
     * Removals are tombstones for this query, never global file deletions. */
    private fun compareSnapshots(old:SQLiteDatabase,current:SQLiteDatabase,first:Long,checkpoint:()->Unit,
                                 emit:(String,Long)->Unit):Long{
        var ordinal=first;var compared=0L
        for((table,key) in listOf("assets" to "asset_id","taxonomy" to "entry_id")){
            old.rawQuery("SELECT "+key+",payload FROM "+table+" ORDER BY "+key+" COLLATE BINARY",null).use{a->
                current.rawQuery("SELECT "+key+",payload FROM "+table+" ORDER BY "+key+" COLLATE BINARY",null).use{b->
                    var left=a.moveToFirst();var right=b.moveToFirst()
                    while(left||right){
                        if(compared++%128L==0L)checkpoint()
                        val aid=if(left)a.getString(0)else null
                        val bid=if(right)b.getString(0)else null
                        // IDs are ASCII for generated asset IDs and established
                        // canonical namespaces. Use UTF-8 byte order for any
                        // retained historical non-ASCII identifier.
                        val cmp=if(aid==null)1 else if(bid==null)-1 else utf8Compare(aid,bid)
                        val before=if(cmp<=0&&left)JSONObject(a.getString(1))else null
                        val after=if(cmp>=0&&right)JSONObject(b.getString(1))else null
                        if(before==null||after==null||!P.same(before,after)){
                            val id=aid?.takeIf{cmp<=0}?:bid!!
                            val revisionKey=if(table=="assets")"metadataRevision" else "revision"
                            val changed=JSONArray()
                            if(before!=null&&after!=null){
                                val keys=(before.keys().asSequence().toSet()+after.keys().asSequence().toSet()).sorted()
                                keys.forEach{k->if(P.canonical(before.opt(k))!=P.canonical(after.opt(k)))changed.put(k)}
                            }
                            val event=JSONObject().put("kind",if(table=="assets")"asset" else "canonical")
                                .put("id",id).put("state",if(before==null)"added" else if(after==null)"tombstone" else "updated")
                                .put("previousRevision",before?.getString(revisionKey)?:JSONObject.NULL)
                                .put("revision",after?.getString(revisionKey)?:JSONObject.NULL)
                                .put("changedFields",changed)
                                .put("scope","snapshot-query")
                            emit(P.canonical(event),ordinal++)
                        }
                        if(cmp<=0&&left)left=a.moveToNext()
                        if(cmp>=0&&right)right=b.moveToNext()
                    }
                }
            }
        }
        return ordinal
    }
    private fun utf8Compare(a:String,b:String):Int{
        val x=P.utf8(a);val y=P.utf8(b)
        for(i in 0 until minOf(x.size,y.size)){
            val n=(x[i].toInt() and 255)-(y[i].toInt() and 255)
            if(n!=0)return n
        }
        return x.size-y.size
    }
    private fun containsAssociation(rows:JSONArray,id:String):Boolean{
        val keys=listOf("series_code","character_id","outfit_id","weapon_id","artist_id")
        return (0 until rows.length()).any{i->
            val row=rows.getJSONObject(i).getJSONObject("record")
            keys.any{row.optString(it)==id}
        }
    }
    private fun containsTag(rows:JSONArray,id:String):Boolean=(0 until rows.length()).any{i->
        val row=rows.getJSONObject(i)
        row.optString("sourceTable") in setOf("fusion_image_tags","fusion_image_canonical_tags")&&row.getJSONObject("record").optString("tag_id")==id
    }
    private fun open(c:Context,id:String):SQLiteDatabase{
        val f=databaseFile(c,id)
        P.require(f.isFile,"UNAVAILABLE","Pinned metadata snapshot is unavailable")
        return SQLiteDatabase.openDatabase(f.absolutePath,null,SQLiteDatabase.OPEN_READONLY)
    }
    fun lease(c:Context,p:NexusPartnerBridge.Partner,pin:JSONObject,allowExpired:Boolean=false):Lease{
        val s=load(c,P.text(pin,"id",64));val scope=authorized(c,s,p)
        P.require(s.optString("state")=="READY","REVOKED","Snapshot released or not ready")
        val actual=s.getJSONObject("pin")
        P.require(P.same(actual,pin),"STALE","Snapshot fields or grant changed; renew the exact previous pin")
        P.require(actual.getString("authorityEpoch")==NexusCorpusConsent.epoch(c),"STALE","Canonical authority epoch changed")
        if(!allowExpired)P.require(actual.getLong("expiresAtEpochMs")>System.currentTimeMillis(),"EXPIRED","Renew this exact snapshot")
        P.require(s.getLong("retainUntil")>System.currentTimeMillis()&&databaseFile(c,actual.getString("id")).isFile,
            "UNAVAILABLE","Historical snapshot not retained")
        return Lease(s,actual,scope,p)
    }
    @Synchronized private fun renewInternal(c:Context,s:JSONObject,scope:NexusCorpusConsent.Scope):JSONObject{
        val now=System.currentTimeMillis()
        P.require(s.getLong("retainUntil")>now&&databaseFile(c,s.getString("id")).isFile,"UNAVAILABLE","Historical snapshot not retained")
        val prior=s.getJSONObject("pin")
        val next=P.copy(prior).put("expiresAtEpochMs",minOf(scope.expires,s.getLong("retainUntil"),now+P.LEASE))
        P.require(next.getLong("expiresAtEpochMs")>now,"EXPIRED","Owner collection approval ended")
        s.put("previousPin",prior).put("pin",next);save(c,s)
        return next
    }
    @Synchronized fun renew(c:Context,p:NexusPartnerBridge.Partner,pin:JSONObject):JSONObject{
        val s=load(c,P.text(pin,"id",64));val scope=authorized(c,s,p)
        P.require(s.optString("state")=="READY","REVOKED","Snapshot released or not ready")
        val actual=s.getJSONObject("pin")
        val previous=s.optJSONObject("previousPin")
        if(previous!=null&&P.same(previous,pin)&&actual.getLong("expiresAtEpochMs")>System.currentTimeMillis())
            return JSONObject().put("snapshot",actual)
        P.require(P.same(actual,pin),"STALE","Cannot retarget a historical snapshot")
        return JSONObject().put("snapshot",renewInternal(c,s,scope))
    }
    @Synchronized fun release(c:Context,p:NexusPartnerBridge.Partner,pin:JSONObject):JSONObject{
        val id=P.text(pin,"id",64)
        val s=load(c,id);requireOwner(c,s,p)
        P.require(s.optJSONObject("pin")?.let{P.same(it,pin)}==true,"STALE","Snapshot pin differs")
        s.put("state","RELEASED");save(c,s);deleteDb(c,id)
        return JSONObject().put("snapshotId",id)
    }
    fun page(c:Context,lease:Lease,body:JSONObject,kind:String,budget:Int):JSONObject{
        val pin=lease.pin;val id=pin.getString("id")
        val taxonomy=kind=="taxonomy";val migration=kind=="migration"
        if(taxonomy||migration)P.require(lease.scope.allowsCanonicalRead(),"PERMISSION","Canonical read access was not approved")
        if(migration)P.require(pin.has("migrationRevision"),"PERMISSION","This snapshot does not contain approved migration records")
        if(taxonomy)P.require(!pin.has("migrationRevision")&&pin.getString("taxonomyRevision")!="legacy-source-unavailable","UNAVAILABLE","Projected legacy taxonomy is not available in this snapshot")
        val count=when{taxonomy->lease.state.getLong("taxonomyCount");migration->pin.getLong("migrationCount");else->pin.getLong("assetCount")}
        val first=P.ordinal(pin,lease.state.getString("cursorSecret"),kind,body.opt("cursor"))
        val limit=P.integer(body,"limit",1,P.MAX_PAGE.toLong()).toInt()
        P.require(first<=count,"CURSOR","Cursor outside retained snapshot")
        val rows=JSONArray()
        val result=JSONObject().put("snapshot",pin).put("first",first)
            .put(if(taxonomy||migration)"entries" else "assets",rows)
        if(migration)result.put("migrationRevision",pin.getString("migrationRevision")).put("authorityTransfer",false)
        open(c,id).use{db->
            if(taxonomy){
                result.put("taxonomyRevision",pin.getString("taxonomyRevision"))
                if(first==0L){
                    val header=db.rawQuery("SELECT value FROM metadata WHERE key='taxonomyHeader'",null).use{
                        P.require(it.moveToFirst(),"INTEGRITY","Canonical header absent");JSONObject(it.getString(0))
                    }
                    for(key in listOf("namespaces","families","recognitionOrder"))result.put(key,header.getJSONArray(key))
                }
            }
            var used=P.utf8(result.toString()).size+1024
            db.rawQuery("SELECT ordinal,payload FROM "+(when{taxonomy->"taxonomy";migration->"migration";else->"assets"})+
                " WHERE ordinal>=? ORDER BY ordinal LIMIT ?",arrayOf(first.toString(),limit.toString())).use{cursor->
                while(cursor.moveToNext()){
                    P.require(cursor.getLong(0)==first+rows.length(),"INTEGRITY","Snapshot ordinal gap")
                    val encoded=cursor.getString(1);val size=P.utf8(encoded).size+1
                    if(used+size>budget)break
                    rows.put(JSONObject(encoded));used+=size
                }
            }
        }
        val next=first+rows.length()
        P.require(next==count||rows.length()>0,"RESOURCE","Reply budget cannot hold next complete record")
        P.require(next<=count,"INTEGRITY","Snapshot ordinal exceeds pinned count")
        result.put("complete",next==count).put("next",if(next==count)JSONObject.NULL else P.cursor(pin,lease.state.getString("cursorSecret"),kind,next))
        // Recheck local grant before the Binder reply leaves the app.
        lease(c,lease.partner,pin)
        return result
    }
    fun changes(c:Context,lease:Lease,body:JSONObject,budget:Int):JSONObject{
        val pin=lease.pin
        P.require(pin.has("baselineRevision"),"BASELINE_REQUIRED","Begin a new snapshot with an explicit same-scope baselineSnapshotId")
        val count=lease.state.getLong("changeCount")
        val first=P.ordinal(pin,lease.state.getString("cursorSecret"),"changes",body.opt("cursor"))
        val limit=P.integer(body,"limit",1,P.MAX_PAGE.toLong()).toInt()
        P.require(first<=count,"CURSOR","Change cursor outside retained snapshot")
        val rows=JSONArray();var used=P.utf8(pin.toString()).size+1024
        open(c,pin.getString("id")).use{db->
            db.rawQuery("SELECT ordinal,payload FROM changes WHERE ordinal>=? ORDER BY ordinal LIMIT ?",arrayOf(first.toString(),limit.toString())).use{r->
                while(r.moveToNext()){
                    P.require(r.getLong(0)==first+rows.length(),"INTEGRITY","Change ordinal gap")
                    val encoded=r.getString(1);val size=P.utf8(encoded).size+1
                    if(used+size>budget)break
                    rows.put(JSONObject(encoded));used+=size
                }
            }
        }
        val next=first+rows.length()
        P.require(next<=count&&(next==count||rows.length()>0),"RESOURCE","Change reply budget exceeded")
        lease(c,lease.partner,pin)
        return JSONObject().put("snapshot",pin).put("first",first).put("changes",rows)
            .put("baselineRevision",pin.getString("baselineRevision"))
            .put("next",if(next==count)JSONObject.NULL else P.cursor(pin,lease.state.getString("cursorSecret"),"changes",next))
            .put("complete",next==count)
    }
    private fun source(cursor:Cursor)=Source(cursor.getLong(0),JSONObject(cursor.getString(1)),
        cursor.getString(2),cursor.getString(3),cursor.getLong(4),cursor.getString(5),cursor.getString(6),cursor.getLong(7))
    fun sourceById(c:Context,lease:Lease,id:String):Source=open(c,lease.pin.getString("id")).use{db->
        db.rawQuery("SELECT ordinal,payload,kind,account,fs_id,path,md5,location_id FROM assets WHERE asset_id=?",
            arrayOf(id)).use{cursor->
            P.require(cursor.moveToFirst(),"PERMISSION","Asset is not in this authorized snapshot")
            source(cursor)
        }
    }
    fun sourceAt(c:Context,lease:Lease,ordinal:Long):Source=open(c,lease.pin.getString("id")).use{db->
        db.rawQuery("SELECT ordinal,payload,kind,account,fs_id,path,md5,location_id FROM assets WHERE ordinal=?",
            arrayOf(ordinal.toString())).use{cursor->
            P.require(cursor.moveToFirst(),"PERMISSION","Asset is not in this authorized snapshot")
            source(cursor)
        }
    }
    /** Original descriptor callbacks use the saved caller identity. Renewal
     * cannot extend an already issued descriptor beyond its own expiry. */
    fun live(c:Context,p:NexusPartnerBridge.Partner,id:String,secret:String,expiry:Long):Lease{
        val s=load(c,id);val scope=authorized(c,s,p)
        P.require(s.optString("state")=="READY","REVOKED","Snapshot authorization ended")
        val pin=s.getJSONObject("pin")
        P.require(P.equalSecret(pin.getString("grant"),secret)&&expiry<=pin.getLong("expiresAtEpochMs")&&
            expiry>System.currentTimeMillis(),"EXPIRED","Original descriptor authorization ended")
        return Lease(s,pin,scope,p)
    }
    fun currentLease(c:Context,p:NexusPartnerBridge.Partner,id:String):Lease{
        val s=load(c,id);val scope=authorized(c,s,p)
        P.require(s.optString("state")=="READY","REVOKED","Snapshot authorization ended")
        return Lease(s,s.getJSONObject("pin"),scope,p)
    }
}
