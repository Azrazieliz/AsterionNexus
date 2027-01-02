package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Owner-attested source evidence, separate from canonical classifications.
 * Records bind an actual original location, exact byte digest and revision.
 * Neither a rating, a successful read, a filename nor an acquisition grant
 * establishes source-work identity or permission to retain/learn.
 */
internal object NexusCorpusEvidence {
    private val P = NexusCorpusProtocol
    private const val DB = "nexus_source_evidence_v1.sqlite"
    private const val MAX_ROW = 48 * 1024
    private const val MAX_IMPORT = 512L * 1024 * 1024
    private val generation=java.util.concurrent.atomic.AtomicLong()
    fun generation()=generation.get()
    internal val fields = listOf("provenance", "groups", "memoryRights")

    private class Store(c: Context): SQLiteOpenHelper(c, DB, null, 4) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE evidence(asset_id TEXT NOT NULL, asset_revision TEXT NOT NULL, sha TEXT NOT NULL, payload TEXT NOT NULL, updated INTEGER NOT NULL, assertion_revision INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(asset_id,asset_revision,sha))")
            db.execSQL("CREATE INDEX evidence_sha ON evidence(sha)")
            history(db)
            keyIndex(db)
            db.execSQL("CREATE INDEX evidence_asset_change ON evidence(asset_id,assertion_revision)")
        }
        private fun keyIndex(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE evidence_epoch(epoch TEXT NOT NULL,revision INTEGER NOT NULL)")
            db.execSQL("INSERT INTO evidence_epoch VALUES(?,0)",arrayOf(java.util.UUID.randomUUID().toString()))
            db.execSQL("CREATE TABLE evidence_keys(asset_id TEXT NOT NULL,asset_revision TEXT NOT NULL,sha TEXT NOT NULL,key TEXT NOT NULL,PRIMARY KEY(asset_id,asset_revision,sha,key))")
            db.execSQL("CREATE INDEX evidence_key_sha ON evidence_keys(key,sha)")
            db.execSQL("CREATE INDEX evidence_sha_key ON evidence_keys(sha,key)")
        }
        private fun history(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE evidence_imports(id TEXT PRIMARY KEY,manifest_sha TEXT,bytes INTEGER NOT NULL,rows INTEGER NOT NULL,imported INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE evidence_history(import_id TEXT NOT NULL,asset_id TEXT NOT NULL,asset_revision TEXT NOT NULL,sha TEXT NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(import_id,asset_id,asset_revision,sha))")
            db.execSQL("CREATE INDEX evidence_history_pin ON evidence_history(asset_id,asset_revision,sha)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int){
            require(oldVersion in 1..3&&newVersion==4)
            if(oldVersion<2){
                history(db)
                // No fabricated checksum for previously imported assertions.
                val id=java.util.UUID.randomUUID().toString()
                db.execSQL("INSERT INTO evidence_imports SELECT ?,NULL,0,COUNT(*),? FROM evidence",arrayOf(id,System.currentTimeMillis()))
                db.execSQL("INSERT INTO evidence_history SELECT ?,asset_id,asset_revision,sha,payload FROM evidence",arrayOf(id))
            }
            if(oldVersion<3){
                keyIndex(db)
                db.rawQuery("SELECT asset_id,asset_revision,sha,payload FROM evidence",null).use{rows->
                    while(rows.moveToNext())indexKeys(db,rows.getString(0),rows.getString(1),rows.getString(2),JSONObject(rows.getString(3)))
                }
            }
            db.execSQL("ALTER TABLE evidence ADD COLUMN assertion_revision INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE evidence SET assertion_revision=(SELECT revision FROM evidence_epoch)")
            db.execSQL("CREATE INDEX evidence_asset_change ON evidence(asset_id,assertion_revision)")
        }
    }

    internal fun groupingKeys(value:JSONObject):Set<String>{
        val keys=linkedSetOf<String>()
        value.optJSONObject("provenance")?.optString("sourceWork")?.takeIf{it.isNotBlank()}?.let(keys::add)
        val groups=value.optJSONArray("groups")
        if(groups!=null)for(i in 0 until groups.length()){
            val group=groups.opt(i)
            if(group is String&&group.isNotBlank())keys.add(group)
        }
        return keys
    }
    private fun indexKeys(db:SQLiteDatabase,id:String,rev:String,sha:String,value:JSONObject){
        db.execSQL("DELETE FROM evidence_keys WHERE asset_id=? AND asset_revision=? AND sha=?",arrayOf(id,rev,sha))
        for(key in groupingKeys(value))
            db.execSQL("INSERT OR IGNORE INTO evidence_keys VALUES(?,?,?,?)",arrayOf(id,rev,sha,key))
    }
    @Volatile private var schemaReady:String?=null
    @Synchronized private fun prepareSchema(c:Context){
        val file=c.getDatabasePath(DB)
        if(!file.isFile)return
        if(schemaReady==file.absolutePath)return
        Store(c).use{it.writableDatabase}
        schemaReady=file.absolutePath
    }
    /** Validate without altering any evidence string or synthesizing a grant. */
    internal fun validate(row: JSONObject): JSONObject {
        P.keys(row, setOf("assetId","assetRevision","originalSha256") + fields)
        P.text(row,"assetId",256)
        P.require(P.sha.matches(P.text(row,"assetRevision",64)) &&
            P.sha.matches(P.text(row,"originalSha256",64)), "SCHEMA", "Exact source revision and SHA-256 required")
        val evidence = JSONObject()
        if (row.has("provenance")) {
            val value = row.getJSONObject("provenance")
            if(value.has("sourceWork")) P.text(value,"sourceWork",4096)
            evidence.put("provenance", P.copy(value))
        }
        if (row.has("groups")) {
            val value = row.getJSONArray("groups")
            P.require(value.length() in 1..512, "SCHEMA", "Supply the actual source grouping evidence")
            for (i in 0 until value.length()) {
                val group = value.get(i)
                P.require(group is String && group.isNotBlank() && group.length <= 4096,
                    "SCHEMA","Invalid source group")
            }
            evidence.put("groups", JSONArray(value.toString()))
        }
        evidence.optJSONObject("provenance")?.let{prov->
            if(prov.has("stemRole")||prov.has(NexusSoundEnsembleEvidence.DECLARATION)||prov.has(NexusSoundEnsembleEvidence.OBSERVATION)){
                val actual=checkNotNull(evidence.optJSONArray("groups")){"An original ensemble stem requires explicit source-work grouping"}
                evidence.put("groups",NexusSoundEnsembleEvidence.groups(row,prov,actual))
            }
        }
        if (row.has("memoryRights")) {
            val value = row.getJSONObject("memoryRights")
            P.keys(value,setOf("remember","learn","rightsReceipt"))
            P.require(value.opt("remember") is Boolean && value.opt("learn") is Boolean,
                "SCHEMA","Explicit Boolean memory rights required")
            P.text(value,"rightsReceipt",8192)
            P.require(!value.getBoolean("learn") || value.getBoolean("remember"),
                "PERMISSION","Learning requires retention authorization")
            if(value.getBoolean("remember")) {
                P.require(evidence.optJSONObject("provenance")?.optString("sourceWork")?.isNotBlank()==true &&
                    (evidence.optJSONArray("groups")?.length() ?: 0)>0,
                    "INCOMPLETE","Learning/retention rights require original work and actual grouping evidence")
            }
            evidence.put("memoryRights",P.copy(value))
        }
        P.require(evidence.length()>0 && P.utf8(P.canonical(evidence)).size<=MAX_ROW,
            "RESOURCE","Evidence record is empty or exceeds its bound")
        return evidence
    }

    /** Owner explicitly imports a UTF-8 JSON Lines manifest, with actual
     * source/work/subject/session/derivative evidence and authorization
     * receipts. No provider, embedded executable or automation may call this
     * path. A cancelled or invalid import leaves the existing store intact.
     * Omission replaces no fields: each row is the full assertion for a pin. */
    @Synchronized fun importOwnerManifest(c: Context, input: InputStream, cancelled: ()->Boolean): Long {
        Store(c).use { store ->
            val db=store.writableDatabase
            db.beginTransaction()
            var changed=false
            try {
                // A temporary unique key detects conflicting duplicate pins
                // within the same owner-selected manifest, not just last-wins.
                db.execSQL("CREATE TEMP TABLE IF NOT EXISTS imported_evidence(asset_id TEXT, asset_revision TEXT, sha TEXT, PRIMARY KEY(asset_id,asset_revision,sha))")
                db.execSQL("DELETE FROM imported_evidence")
                db.execSQL("CREATE TEMP TABLE IF NOT EXISTS imported_sound_stems(asset_id TEXT, asset_revision TEXT, sha TEXT, PRIMARY KEY(asset_id,asset_revision,sha))")
                db.execSQL("DELETE FROM imported_sound_stems")
                var count=0L
                var bytes=0L
                val importId=java.util.UUID.randomUUID().toString()
                val assertionRevision=db.rawQuery("SELECT revision FROM evidence_epoch",null).use{
                    check(it.moveToFirst());Math.addExact(it.getLong(0),1L)
                }
                val manifestDigest=java.security.MessageDigest.getInstance("SHA-256")
                val line=ByteArrayOutputStream()
                fun admit() {
                    if(line.size()==0)return
                    val raw=line.toByteArray()
                    line.reset()
                    val decoded=Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString().trimEnd('\r')
                    if(decoded.isBlank())return
                    val row=JSONObject(decoded)
                    val value=validate(row)
                    val id=row.getString("assetId")
                    val rev=row.getString("assetRevision")
                    val sha=row.getString("originalSha256")
                    db.execSQL("INSERT INTO imported_evidence VALUES(?,?,?)",arrayOf(id,rev,sha))
                    if(value.optJSONObject("provenance")?.has(NexusSoundEnsembleEvidence.DECLARATION)==true)
                        db.execSQL("INSERT INTO imported_sound_stems VALUES(?,?,?)",arrayOf(id,rev,sha))
                    db.execSQL("INSERT OR REPLACE INTO evidence(asset_id,asset_revision,sha,payload,updated,assertion_revision) VALUES(?,?,?,?,?,?)",
                        arrayOf(id,rev,sha,P.canonical(value),System.currentTimeMillis(),assertionRevision))
                    db.execSQL("INSERT INTO evidence_history VALUES(?,?,?,?,?)",arrayOf(importId,id,rev,sha,P.canonical(value)))
                    indexKeys(db,id,rev,sha,value)
                    count++
                    P.require(count<=1_000_000L,"RESOURCE","Manifest row budget exceeded")
                }
                input.buffered(64*1024).use { stream ->
                    val buffer=ByteArray(64*1024)
                    while(true) {
                        if(cancelled())throw java.io.InterruptedIOException("Evidence import cancelled")
                        val n=stream.read(buffer)
                        if(n<0)break
                        if(n==0)throw java.io.IOException("Manifest stream made no progress")
                        bytes=Math.addExact(bytes,n.toLong())
                        manifestDigest.update(buffer,0,n)
                        P.require(bytes<=MAX_IMPORT && c.filesDir.usableSpace>64L*1024*1024,
                            "RESOURCE","Evidence import storage bound exceeded")
                        for(i in 0 until n) {
                            if(buffer[i]==10.toByte()) admit()
                            else {
                                P.require(line.size()<MAX_ROW,"RESOURCE","Manifest line exceeds extent")
                                line.write(buffer[i].toInt() and 255)
                            }
                        }
                    }
                    admit()
                }
                P.require(count>0 && !cancelled(),"SCHEMA","No complete owner evidence imported")
                // All source grants in this atomically imported manifest are
                // now available, regardless of row ordering. Stream verified
                // actual companion and target stems; never accept supplied
                // measurement vectors or let a partial lesson escape.
                fun retainPin(pin:NexusSoundEnsembleEvidence.Pin):JSONObject?=
                    db.rawQuery("SELECT payload FROM evidence WHERE asset_id=? AND asset_revision=? AND sha=?",
                        arrayOf(pin.id,pin.revision,pin.sha)).use{r->if(r.moveToFirst())JSONObject(r.getString(0)) else null}
                db.rawQuery("SELECT asset_id,asset_revision,sha FROM imported_sound_stems ORDER BY asset_id,asset_revision,sha",null).use{rows->
                    while(rows.moveToNext()){
                        if(cancelled())throw java.io.InterruptedIOException("Aligned stem import cancelled")
                        val pin=NexusSoundEnsembleEvidence.Pin(rows.getString(0),rows.getString(1),rows.getString(2))
                        val value=checkNotNull(retainPin(pin))
                        val measured=checkNotNull(NexusSoundEnsembleEvidence.acquire(c,pin,value,::retainPin,cancelled))
                        value.getJSONObject("provenance").put(NexusSoundEnsembleEvidence.OBSERVATION,measured)
                        val wire=P.canonical(value)
                        P.require(P.utf8(wire).size<=MAX_ROW,"RESOURCE","Complete aligned stem observation exceeds the source evidence grant")
                        db.execSQL("UPDATE evidence SET payload=? WHERE asset_id=? AND asset_revision=? AND sha=?",arrayOf(wire,pin.id,pin.revision,pin.sha))
                        db.execSQL("UPDATE evidence_history SET payload=? WHERE import_id=? AND asset_id=? AND asset_revision=? AND sha=?",arrayOf(wire,importId,pin.id,pin.revision,pin.sha))
                    }
                }
                db.execSQL("INSERT INTO evidence_imports VALUES(?,?,?,?,?)",
                    arrayOf(importId,P.hex(manifestDigest.digest()),bytes,count,System.currentTimeMillis()))
                db.execSQL("UPDATE evidence_epoch SET revision=?",arrayOf(assertionRevision))
                db.setTransactionSuccessful()
                changed=true
                return count
            } finally {
                db.endTransaction()
                if(changed)generation.incrementAndGet()
            }
        }
    }

    /** Separate derivation from an actual local self-training exercise or
     * verified Nexus Geometry output and the user's Train authorization.
     * This never enters the owner-manifest import path or replaces an
     * existing owner's asserted facts. */
    @Synchronized internal fun retainLaboratoryGeometry(c:Context,item:NexusRegistry.Item,work:String,test:String,
        approval:String,origin:String,signal:android.os.CancellationSignal){
        require(item.sourceKind in setOf("nexus-geometry",NexusGeometryLabDataset.KIND)&&P.sha.matches(test)&&P.sha.matches(approval))
        require((item.sourceKind==NexusGeometryLabDataset.KIND)==(origin=="authored-independent-exercise"))
        require(origin in setOf("authored-independent-exercise","verified-own-output"))
        retainLaboratoryOriginal(c,item,work,test,approval,origin,signal)
    }
    @Synchronized internal fun retainLaboratoryPublicGeometry(c:Context,item:NexusRegistry.Item,work:String,family:String,descriptor:JSONObject,test:String,
        approval:String,signal:android.os.CancellationSignal){
        require(item.sourceKind==NexusNeutralGeometryDataset.KIND&&P.sha.matches(test)&&P.sha.matches(approval))
        val expected=NexusNeutralGeometryDataset.sources(c).single{it.sha==item.sha256}
        require(P.same(expected.wire(),descriptor)&&work==expected.workGroup()&&family==expected.familyGroup()&&item.length==expected.bytes)
        retainLaboratoryOriginal(c,item,work,test,approval,"independent-public-geometry-original",signal,
            listOf(family),JSONObject().put("publicOriginal",descriptor).put("personalPreferenceObserved",false).put("independentDecodeExtent",test))
    }
    @Synchronized internal fun retainLaboratoryAnimation(c:Context,item:NexusRegistry.Item,work:String,test:String,
        approval:String,origin:String,signal:android.os.CancellationSignal){
        require(item.sourceKind==NexusAnimationLabDataset.KIND&&origin in setOf("authored-independent-exercise","verified-own-output")&&
            P.sha.matches(test)&&P.sha.matches(approval))
        retainLaboratoryOriginal(c,item,work,test,approval,origin,signal)
    }
    @Synchronized internal fun retainLaboratoryPublicAnimation(c:Context,item:NexusRegistry.Item,work:String,family:String,descriptor:JSONObject,test:String,
        approval:String,signal:android.os.CancellationSignal){
        require(item.sourceKind==NexusNeutralAnimationDataset.KIND&&P.sha.matches(test)&&P.sha.matches(approval))
        val expected=NexusNeutralAnimationDataset.sources(c).single{it.model.sha==item.sha256}
        require(P.same(expected.wire,descriptor)&&work==expected.workGroup()&&family==expected.familyGroup()&&item.length==expected.model.bytes)
        retainLaboratoryOriginal(c,item,work,test,approval,"independent-public-animation-original",signal,
            listOf(family),JSONObject().put("publicOriginal",descriptor).put("personalPreferenceObserved",false).put("independentDecodeExtent",test))
    }
    @Synchronized internal fun retainLaboratoryVisual(c:Context,item:NexusRegistry.Item,work:String,family:String,descriptor:JSONObject,test:String,
        approval:String,signal:android.os.CancellationSignal){
        require(item.sourceKind==NexusNeutralVisualDataset.KIND&&P.sha.matches(test)&&P.sha.matches(approval))
        val expected=NexusNeutralVisualDataset.sources(c,descriptor.getString("profile")).single{it.sha==item.sha256}
        require(P.same(expected.wire(),descriptor)&&work==expected.workGroup()&&family==expected.familyGroup()&&item.length==expected.bytes)
        retainLaboratoryOriginal(c,item,work,test,approval,"independent-public-visual-original",signal,
            listOf(family),JSONObject().put("publicOriginal",descriptor).put("independentDecodeExtent",test))
    }
    @Synchronized internal fun retainLaboratorySound(c:Context,item:NexusRegistry.Item,work:String,family:String,descriptor:JSONObject,test:String,
        approval:String,signal:android.os.CancellationSignal){
        require(item.sourceKind==NexusNeutralSoundDataset.KIND&&P.sha.matches(test)&&P.sha.matches(approval))
        val expected=NexusNeutralSoundDataset.sources(c).single{it.sha==item.sha256}
        require(P.same(expected.wire(),descriptor)&&work==expected.workGroup()&&family==expected.familyGroup()&&item.length==expected.bytes)
        retainLaboratoryOriginal(c,item,work,test,approval,"independent-public-sound-original",signal,
            listOf(family),JSONObject().put("publicOriginal",descriptor).put("independentDecodeExtent",test))
    }
    private fun retainLaboratoryOriginal(c:Context,item:NexusRegistry.Item,work:String,test:String,
        approval:String,origin:String,signal:android.os.CancellationSignal,extraGroups:List<String> = emptyList(),extraProvenance:JSONObject?=null){
        signal.throwIfCanceled()
        require(NexusRegistry(c).verifyOriginal(item))
        val id=NexusRegisteredSource.id(item.locationId);val rev=NexusRegisteredSource.revision(item.locationId,item.sha256,item.length)
        val row=JSONObject().put("assetId",id).put("assetRevision",rev).put("originalSha256",item.sha256)
            .put("provenance",JSONObject().put("sourceWork",work).put("origin",origin).put("independentStructuralTest",test)
                .put("artisticAcceptance",false).also{value->extraProvenance?.keys()?.forEach{field->value.put(field,extraProvenance.get(field))}})
            .put("groups",JSONArray(listOf(work)+extraGroups))
            .put("memoryRights",JSONObject().put("remember",true).put("learn",true).put("rightsReceipt",approval))
        val value=validate(row)
        Store(c).use{store->
            val db=store.writableDatabase;db.beginTransaction()
            var changed=false
            try{
                val prior=db.rawQuery("SELECT payload FROM evidence WHERE asset_id=? AND asset_revision=? AND sha=?",
                    arrayOf(id,rev,item.sha256)).use{r->if(r.moveToFirst())JSONObject(r.getString(0)) else null}
                if(prior!=null){
                    // Respect previously admitted evidence and any withdrawal;
                    // a later Train does not silently replace such a record.
                    require(prior.optJSONObject("memoryRights")?.optBoolean("learn")==true){
                        "This original does not have learning authority in its retained evidence."
                    }
                    if(extraProvenance!=null)require(P.same(prior.getJSONObject("provenance"),value.getJSONObject("provenance"))&&
                        P.canonical(prior.getJSONArray("groups"))==P.canonical(value.getJSONArray("groups"))){"The public source provenance changed; retained evidence was not replaced."}
                }else{
                    val assertion=db.rawQuery("SELECT revision FROM evidence_epoch",null).use{r->require(r.moveToFirst());Math.addExact(r.getLong(0),1)}
                    val importId="lab-"+P.digest(row)
                    db.execSQL("INSERT INTO evidence(asset_id,asset_revision,sha,payload,updated,assertion_revision) VALUES(?,?,?,?,?,?)",
                        arrayOf(id,rev,item.sha256,P.canonical(value),System.currentTimeMillis(),assertion))
                    db.execSQL("INSERT OR IGNORE INTO evidence_imports VALUES(?,?,?,?,?)",arrayOf(importId,P.digest(row),P.utf8(P.canonical(row)).size,1,System.currentTimeMillis()))
                    db.execSQL("INSERT INTO evidence_history VALUES(?,?,?,?,?)",arrayOf(importId,id,rev,item.sha256,P.canonical(value)))
                    indexKeys(db,id,rev,item.sha256,value)
                    db.execSQL("UPDATE evidence_epoch SET revision=?",arrayOf(assertion));changed=true
                }
                signal.throwIfCanceled();db.setTransactionSuccessful()
            }finally{db.endTransaction();if(changed)generation.incrementAndGet()}
        }
    }

    /** One read transaction pins all assertions across an immutable snapshot. */
    internal class Reader(c: Context): java.io.Closeable {
        private val db:SQLiteDatabase? = c.getDatabasePath(DB).takeIf{it.isFile}?.let {
            prepareSchema(c)
            SQLiteDatabase.openDatabase(it.path,null,
                (if(android.os.Build.VERSION.SDK_INT>=35) SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE) or
                    SQLiteDatabase.NO_LOCALIZED_COLLATORS).also { source ->
                try {
                    if(android.os.Build.VERSION.SDK_INT>=35)source.beginTransactionReadOnly()
                    else source.beginTransactionNonExclusive()
                } catch(error:Throwable){source.close();throw error}
            }
        }
        // A coherent read transaction over the actual registered source
        // observations. Owner-provided assertions are still authoritative.
        private val observedRegistry=lazy {
            NexusRegistry(c).corpusReadDatabase().also { source ->
                // Older Android cannot take a second read transaction without
                // a writer lock. Read queries are still exact and the pinned
                // observation is independently reopened before acquisition.
                try{if(android.os.Build.VERSION.SDK_INT>=35)source.beginTransactionReadOnly()}
                catch(t:Throwable){source.close();throw t}
            }
        }
        // A one-time local fact-schema refresh admits observed source groups;
        // never re-enumerate the remote Library just because the app opens.
        val revision:String=db?.rawQuery("SELECT epoch,revision FROM evidence_epoch",null)?.use{
            check(it.moveToFirst());"observed-image-v1-"+it.getString(0)+":"+it.getLong(1)
        }?:"observed-image-v1-none:0"
        fun changedAssets(afterRevision:Long,throughRevision:Long,afterAsset:String,limit:Int):List<String>{
            if(db==null)return emptyList()
            return db.rawQuery("SELECT DISTINCT asset_id FROM evidence WHERE asset_id>? AND assertion_revision>? AND assertion_revision<=? ORDER BY asset_id LIMIT ?",
                arrayOf(afterAsset,afterRevision.toString(),throughRevision.toString(),limit.coerceIn(1,256).toString())).use{rows->
                buildList{while(rows.moveToNext())add(rows.getString(0))}
            }
        }
        // The observed registry supplies source-work/folder edges as well
        // as owner assertions. Its independent proof frontier is part of
        // any durable graph-closure reuse.
        fun observedSourceRevision():String=NexusCorpusProofRevision.stamp(observedRegistry.value)
        fun keysForShas(shas:List<String>,observedGroups:((String,Set<String>)->Unit)?=null,block:(String)->Unit){
            if(shas.isEmpty())return
            db?.rawQuery("SELECT DISTINCT key FROM evidence_keys WHERE sha IN ("+shas.joinToString(","){"?"}+")",shas.toTypedArray())?.use{
                while(it.moveToNext())block(it.getString(0))
            }
            for(sha in shas){
                val keys=NexusArtworkObservedEvidence.get(observedRegistry.value,sha)?.let{row->groupingKeys(row)}.orEmpty()
                observedGroups?.invoke(sha,keys)
                keys.forEach(block)
            }
        }
        fun shasForKeys(keys:List<String>,block:(String)->Unit){
            if(keys.isEmpty())return
            db?.rawQuery("SELECT DISTINCT sha FROM evidence_keys WHERE key IN ("+keys.joinToString(","){"?"}+")",keys.toTypedArray())?.use{
                while(it.moveToNext())block(it.getString(0))
            }
            for(key in keys)if(NexusArtworkObservedEvidence.isObserved(key))NexusArtworkObservedEvidence.shas(observedRegistry.value,key,block)
        }
        fun get(id:String,revision:String,sha:String):JSONObject? =
            db?.rawQuery("SELECT payload FROM evidence WHERE asset_id=? AND asset_revision=? AND sha=?",
                arrayOf(id,revision,sha))?.use { if(it.moveToFirst())JSONObject(it.getString(0)) else null }
                ?:NexusArtworkObservedEvidence.get(observedRegistry.value,sha)
        /** Stream the active exact assertions, never historical/revoked
         * permissions, for the independent source partition gate. */
        fun forEach(block:(String,JSONObject)->Unit){
            db?.rawQuery("SELECT sha,payload FROM evidence ORDER BY sha,asset_id,asset_revision",null)?.use{rows->
                while(rows.moveToNext())block(rows.getString(0),JSONObject(rows.getString(1)))
            }
        }
        override fun close(){try{db?.let{try{it.endTransaction()}finally{it.close()}}}finally{
            if(observedRegistry.isInitialized())observedRegistry.value.let{try{if(it.inTransaction())it.endTransaction()}finally{it.close()}}
        }}
    }
    fun revision(c:Context):String=Reader(c).use{it.revision}
    internal fun pdfReceiptsAvailable(db:SQLiteDatabase):Boolean=
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='pdf_source_receipts'",null).use{it.moveToFirst()}
    fun hasSoundEnsembleEvidence(c:Context):Boolean =
        c.getDatabasePath(DB).takeIf{it.isFile}?.let{file->
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY).use{db->
                db.rawQuery("SELECT 1 FROM evidence WHERE instr(payload, ?) > 0 LIMIT 1",arrayOf(NexusSoundEnsembleEvidence.OBSERVATION)).use{it.moveToFirst()}
            }
        }?:false
    private fun currentRoleObservation(reader:Reader,row:JSONObject):JSONObject {
        try{NexusSoundEnsembleEvidence.check(row){peer->reader.get(peer.id,peer.revision,peer.sha)}}
        catch(e:IllegalStateException){return P.copy(row).also{it.optJSONObject("provenance")?.remove(NexusSoundEnsembleEvidence.OBSERVATION)}}
        catch(e:IllegalArgumentException){return P.copy(row).also{it.optJSONObject("provenance")?.remove(NexusSoundEnsembleEvidence.OBSERVATION)}}
        return row
    }
    fun append(reader:Reader, target:JSONObject, id:String, revision:String, sha:String) {
        val record=reader.get(id,revision,sha)?.let{currentRoleObservation(reader,it)} ?: return
        for(key in fields)if(record.has(key))target.put(key,record.get(key))
    }
    /** The immutable snapshot's exact source grant cannot be silently renewed
     * after the owner changes or withdraws its source-bound assertion. Normal
     * non-snapshot Library browsing does not require these rights. */
    fun checkPinned(c:Context, asset:JSONObject) {
        if(fields.none{asset.has(it)})return
        Reader(c).use { reader ->checkPinned(reader,asset) }
    }
    fun checkPinned(reader:Reader,asset:JSONObject){
        if(fields.none{asset.has(it)})return
        val actual=reader.get(asset.getString("assetId"),asset.getString("assetRevision"),asset.getString("originalSha256"))?.let{currentRoleObservation(reader,it)}
        val expected=JSONObject()
        for(key in fields)if(asset.has(key))expected.put(key,asset.get(key))
        P.require(actual!=null && P.same(actual,expected),"REVOKED","Source evidence or memory rights changed; prepare a new snapshot")
    }
    /** Relationships are exact retained registry records, not inferred labels.
     * They stay separate from the owner-supplied grouping strings. */
    fun relations(db:SQLiteDatabase, sha:String):JSONArray {
        val out=JSONArray()
        db.rawQuery("SELECT output_sha,source_sha,kind,operation,created_at FROM content_relations WHERE output_sha=? UNION SELECT output_sha,source_sha,kind,operation,created_at FROM content_relations WHERE source_sha=? ORDER BY 1,2,3,4,5",arrayOf(sha,sha)).use {
            while(it.moveToNext()){
                P.require(out.length()<4096,"RESOURCE","Source has too many relationship records for one metadata page")
                out.put(JSONObject().put("outputSha256",it.getString(0)).put("sourceSha256",it.getString(1))
                    .put("kind",it.getString(2)).put("operation",it.getString(3)).put("createdAtEpochMs",it.getLong(4)))
            }
        }
        if(pdfReceiptsAvailable(db))db.rawQuery(
            "SELECT output_sha,source_sha,source_bytes,format,created_at FROM pdf_source_receipts WHERE output_sha=? UNION SELECT output_sha,source_sha,source_bytes,format,created_at FROM pdf_source_receipts WHERE source_sha=? ORDER BY 1,2,3,4,5",
            arrayOf(sha,sha)).use{rows->
            while(rows.moveToNext()){
                P.require(out.length()<4096,"RESOURCE","Source has too many relationship records for one metadata page")
                out.put(JSONObject().put("outputSha256",rows.getString(0)).put("sourceSha256",rows.getString(1))
                    .put("sourceBytes",rows.getLong(2)).put("sourceMime","application/pdf")
                    .put("kind","derived_from").put("operation","pdf-edition-v1:"+rows.getString(3))
                    .put("createdAtEpochMs",rows.getLong(4)).put("sourceReceiptOnly",true))
            }
        }
        return out
    }
}
