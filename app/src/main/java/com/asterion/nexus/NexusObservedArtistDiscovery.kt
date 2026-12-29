package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.azrael.pixivdumpsync.NduSettings
import org.json.JSONArray
import org.json.JSONObject

/** Attributed recordings already verified in Library. A provider title,
 * album name or mere ownership is not enough to assign a vocal identity.
 * No acquisition, generation of a recording, or personal judgement occurs. */
internal object NexusObservedArtistDiscovery {
    private val p=NexusCorpusProtocol
    internal data class Credit(val identity:String,val name:String,val role:String)
    private data class Evidence(val group:String,val name:String,val recording:String,val source:String,
                                val receipt:NexusDownloadV11Contract.Receipt,val credit:JSONObject)
    private val vocalRoles=setOf("vocal","vocals","vocalist","singer","singing","lead vocals","lead vocal")
    private fun normalize(s:String)=java.text.Normalizer.normalize(s.trim(),java.text.Normalizer.Form.NFKC)
        .lowercase(java.util.Locale.ROOT)
    /** A stable publisher-scoped performer and an independent file-tag
     * attribution must agree; multiple credited vocalists stay unresolved. */
    internal fun credit(raw:JSONObject,sourceId:String):Credit?{
        val actual=raw.optJSONObject("recordingReadback")?:return null
        val publisher=raw.optJSONObject("preferenceContext")?.optJSONObject("metadata")?:raw
        // A release-wide or unscoped credit is not an individual recording
        // attribution. Keep historical unresolved metadata as a gap.
        if(publisher.optString("audioCreditScope")!="recording")return null
        val evidence=publisher.optJSONArray("credits")?:return null
        if(sourceId.isBlank())return null
        val vocals=(0 until evidence.length()).mapNotNull{evidence.optJSONObject(it)}.filter{
            normalize(it.optString("role")) in vocalRoles
        }
        val performer=vocals.singleOrNull()?:return null
        val id=performer.optString("artistId").ifBlank{performer.optString("id")}.trim()
        val name=performer.optString("name").ifBlank{performer.optString("artist")}.trim()
        val tagged=actual.optString("artist").trim()
        if(id.isBlank()||name.isBlank()||tagged.isBlank()||normalize(name)!=normalize(tagged))return null
        return Credit(p.digest(JSONObject().put("source",sourceId).put("performer",id)),name,normalize(performer.optString("role")))
    }
    internal fun recordingIdentity(raw:JSONObject):String?{
        val context=raw.optJSONObject("preferenceContext")?.optJSONObject("metadata")?:raw
        if(context.optString("audioCreditScope")!="recording"||
            context.optString("recordingIdentityEvidence")!="publisher-declared")return null
        val declared=context.optString("recordingId").trim().takeIf{it.isNotBlank()}?:return null
        val effective=raw.optString("recordingId").trim()
        return declared.takeIf{effective.isBlank()||effective==declared}
    }
    /** Transient discovery sources may be item-scoped. Resolve the actual
     * registered publisher URL, not a URL mentioned in media metadata. */
    private fun publisherScope(c:Context,sourceId:String):String{
        if(sourceId.isBlank())return ""
        val urls=NexusDownloadV11Store(c).use{download->
            download.readableDatabase.rawQuery("SELECT DISTINCT url FROM sources WHERE id=? AND module='Audio'",arrayOf(sourceId)).use{r->
                buildList{while(r.moveToNext())add(r.getString(0))}
            }}
        val hosts=urls.mapNotNull{url->runCatching{java.net.URI(url)}.getOrNull()?.takeIf{
            it.scheme in setOf("http","https")&&it.host!=null&&it.userInfo==null
        }?.host?.lowercase(java.util.Locale.ROOT)}.distinct()
        return if(hosts.size==1)"publisher:"+hosts.single() else "source:"+sourceId
    }
    fun enroll(c:Context,receipt:NexusDownloadV11Contract.Receipt,metadata:String,sourceId:String=""){
        if(!p.sha.matches(receipt.sha256)||!NduSettings.hasAccount(c,receipt.account))return
        val raw=runCatching{JSONObject(metadata)}.getOrNull()?:return
        val actual=raw.optJSONObject("recordingReadback")?:return
        if(actual.optLong("durationMs")<=0L)return
        val context=raw.optJSONObject("preferenceContext")?.optJSONObject("metadata")?:raw
        val fallback=raw.optString("recordingId").ifBlank{context.optString("recordingId")}.trim()
        if(fallback.isBlank())return
        val recording=recordingIdentity(raw)
        val scope=publisherScope(c,sourceId)
        val proof=credit(raw,scope)
        Store(c).use{store->
            if(proof==null||recording==null){
                // Record unresolved real attribution but never combine
                // namesakes, ensemble vocals or unidentified performers.
                store.gap(receipt,actual.optString("artist"),sourceId,fallback)
                return
            }
            val witness=JSONObject().put("artist",proof.name).put("role",proof.role).put("identity",proof.identity)
                .put("recording",recording).put("publisher",scope).put("readback",actual)
            store.offer(Evidence(proof.identity,proof.name,recording,sourceId,receipt,witness))
        }
    }
    private data class Group(val key:String,val name:String,val namespace:String?,val rows:List<Evidence>)
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus-observed-artist-discovery.db",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE artists(identity TEXT PRIMARY KEY,name TEXT NOT NULL,namespace TEXT,
                state TEXT NOT NULL,not_before INTEGER NOT NULL DEFAULT 0,detail TEXT NOT NULL DEFAULT '')""")
            db.execSQL("""CREATE TABLE recordings(identity TEXT NOT NULL,recording TEXT NOT NULL,source TEXT NOT NULL,
                account TEXT NOT NULL,path TEXT NOT NULL,remote_id INTEGER NOT NULL,bytes INTEGER NOT NULL,sha TEXT NOT NULL,
                checksum TEXT NOT NULL,attribution TEXT NOT NULL,observed INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(identity,recording,sha))""")
            db.execSQL("CREATE INDEX artist_recordings ON recordings(identity,recording)")
            db.execSQL("""CREATE TABLE gaps(account TEXT NOT NULL,remote_id INTEGER NOT NULL,sha TEXT NOT NULL,
                label TEXT NOT NULL,publisher TEXT NOT NULL,recording TEXT NOT NULL,reason TEXT NOT NULL,PRIMARY KEY(account,remote_id,sha))""")
            db.execSQL("CREATE TABLE frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),object_id INTEGER NOT NULL)")
            db.execSQL("INSERT INTO frontier VALUES(1,0)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion==1&&newVersion==2)
            db.execSQL("ALTER TABLE recordings ADD COLUMN observed INTEGER NOT NULL DEFAULT 0")
            // Existing files must reopen their actual signed roots before
            // any historical observation can count as a new recording.
            db.execSQL("UPDATE artists SET state='candidate',not_before=0 WHERE state='retained'")
        }
        fun gap(receipt:NexusDownloadV11Contract.Receipt,label:String,publisher:String,recording:String){
            writableDatabase.execSQL("INSERT OR REPLACE INTO gaps VALUES(?,?,?,?,?,?,'unresolved-exact-performer-attribution')",
                arrayOf<Any>(receipt.account,receipt.remoteId,receipt.sha256,label,publisher,recording))
        }
        fun offer(e:Evidence){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                db.execSQL("INSERT OR IGNORE INTO artists(identity,name,state) VALUES(?,?,'candidate')",arrayOf(e.group,e.name))
                val r=e.receipt
                val added=db.insertWithOnConflict("recordings",null,ContentValues().apply{
                    put("identity",e.group);put("recording",e.recording);put("source",e.source);put("account",r.account)
                    put("path",r.path);put("remote_id",r.remoteId);put("bytes",r.bytes);put("sha",r.sha256)
                    put("checksum",r.checksum);put("attribution",e.credit.toString())
                },SQLiteDatabase.CONFLICT_IGNORE)
                if(added>=0){
                    // An alternate encoding of the same recording is not
                    // independent evidence. Wake only for a genuinely new
                    // recording and original, preserving every prior role.
                    val old=db.rawQuery("SELECT 1 FROM recordings WHERE identity=? AND observed=1 AND (recording=? OR sha=?) LIMIT 1",
                        arrayOf(e.group,e.recording,r.sha256)).use{it.moveToFirst()}
                    if(old)db.execSQL("UPDATE recordings SET observed=1 WHERE identity=? AND recording=? AND sha=?",arrayOf(e.group,e.recording,r.sha256))
                    else db.execSQL("UPDATE artists SET state='candidate',not_before=0 WHERE identity=?",arrayOf(e.group))
                }
                db.delete("gaps","account=? AND remote_id=? AND sha=?",arrayOf(r.account,r.remoteId.toString(),r.sha256))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun cursor()=readableDatabase.rawQuery("SELECT object_id FROM frontier WHERE slot=1",null).use{check(it.moveToFirst());it.getLong(0)}
        fun cursor(id:Long){writableDatabase.execSQL("UPDATE frontier SET object_id=? WHERE slot=1",arrayOf(id))}
        fun group(c:Context):Group?{
            val row=readableDatabase.rawQuery("""SELECT a.identity,a.name,a.namespace FROM artists a
                WHERE a.state IN ('candidate','waiting') AND a.not_before<=? AND
                (SELECT count(DISTINCT r.recording) FROM recordings r WHERE r.identity=a.identity AND r.observed=0)>=3 AND
                (SELECT count(DISTINCT r.sha) FROM recordings r WHERE r.identity=a.identity AND r.observed=0)>=3
                ORDER BY a.not_before,a.identity LIMIT 1""",arrayOf(System.currentTimeMillis().toString())).use{c->
                if(c.moveToFirst())Triple(c.getString(0),c.getString(1),if(c.isNull(2))null else c.getString(2))else return null
            }
            val rows=readableDatabase.rawQuery("""SELECT recording,source,account,path,remote_id,bytes,sha,checksum,attribution
                FROM recordings WHERE identity=? AND observed=0 ORDER BY rowid""",arrayOf(row.first)).use{r->buildList{
                val wanted=mutableSetOf<String>();val hashes=mutableSetOf<String>()
                while(size<3&&r.moveToNext()){
                    if(r.getString(0) in wanted||r.getString(6) in hashes)continue
                    val evidence=Evidence(row.first,row.second,r.getString(0),r.getString(1),
                        NexusDownloadV11Contract.Receipt(r.getString(2),r.getString(3),r.getLong(4),r.getLong(5),r.getString(6),r.getString(7)),
                        JSONObject(r.getString(8)))
                    if(!runCatching{uri(c,evidence)!=null}.getOrDefault(false))continue
                    wanted.add(r.getString(0));hashes.add(r.getString(6))
                    add(evidence)
                }
            }}
            return Group(row.first,row.second,row.third,rows)
        }
        fun mark(group:String,roots:Set<String>){
            if(roots.isEmpty())return
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                for(sha in roots){
                    require(p.sha.matches(sha))
                    db.execSQL("""UPDATE recordings SET observed=1 WHERE identity=? AND (sha=? OR recording IN
                        (SELECT recording FROM recordings WHERE identity=? AND sha=?))""",arrayOf(group,sha,group,sha))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun markRecordings(group:String,recordings:Set<String>){
            if(recordings.isEmpty())return
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                for(recording in recordings){require(recording.isNotBlank())
                    db.execSQL("UPDATE recordings SET observed=1 WHERE identity=? AND recording=?",arrayOf(group,recording))}
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun wake(namespace:String){writableDatabase.execSQL("UPDATE artists SET state='candidate',not_before=0 WHERE namespace=? AND state IN ('awaiting-signer','awaiting-compatible-law')",arrayOf(namespace))}
        fun finish(group:String,state:String,namespace:String?,detail:String,delay:Long){
            writableDatabase.execSQL("UPDATE artists SET state=?,namespace=coalesce(?,namespace),detail=?,not_before=? WHERE identity=?",
                arrayOf<Any?>(state,namespace,detail,System.currentTimeMillis()+delay,group))
        }
    }
    fun signerAvailable(c:Context,namespace:String)=Store(c).use{it.wake(namespace)}
    /** Initial owned Audio publication scan by object id. Later successful
     * commits can also enroll directly; no repeated media decoding. */
    fun discover(c:Context,signal:CancellationSignal):Boolean=Store(c).use{store->
        val after=store.cursor()
        val objects=NexusDownloadV11Store(c).use{download->
            download.readableDatabase.rawQuery("""SELECT id,account,path,remote_id,bytes,sha,checksum FROM objects
                WHERE valid=1 AND module='Audio' AND id>? ORDER BY id LIMIT 16""",arrayOf(after.toString()),signal).use{r->buildList{
                while(r.moveToNext())add(r.getLong(0) to NexusDownloadV11Contract.Receipt(r.getString(1),r.getString(2),r.getLong(3),
                    r.getLong(4),r.getString(5),r.getString(6)))
            }}
        }
        for((id,receipt) in objects){
            signal.throwIfCanceled()
            val metadata=NexusDownloadV11Store(c).use{download->
                download.readableDatabase.rawQuery("""SELECT DISTINCT w.source_id,b.metadata FROM bindings b
                    JOIN works w ON w.id=b.work_id JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                    WHERE b.object_id=? AND w.removed=0 AND m.active=1 AND m.removed=0""",arrayOf(id.toString()),signal).use{r->
                    buildList{while(r.moveToNext())add(r.getString(0) to r.getString(1))}
                }
            }
            // Conflicting canonical claims are not multiple independent
            // performers. Leave their actual bytes available to other uses.
            val supported=metadata.mapNotNull{(source,raw)->runCatching{credit(JSONObject(raw),publisherScope(c,source))}.getOrNull()}
            if(supported.map{it.identity}.distinct().size<=1){
                val qualified=if(supported.isEmpty())metadata else metadata.filter{(source,raw)->
                    runCatching{credit(JSONObject(raw),publisherScope(c,source))!=null}.getOrDefault(false)
                }
                for((source,raw) in qualified)runCatching{enroll(c,receipt,raw,source)}
            }else store.gap(receipt,"Conflicting performer claims","","")
            store.cursor(id)
        }
        objects.isNotEmpty()
    }
    private fun uri(c:Context,e:Evidence):Uri?{
        val r=e.receipt
        if(!NduSettings.hasAccount(c,r.account))return null
        val currentRows=NexusDownloadV11Store(c).use{download->
            download.readableDatabase.rawQuery("""SELECT DISTINCT w.source_id,b.metadata FROM objects o
                JOIN bindings b ON b.object_id=o.id JOIN works w ON w.id=b.work_id
                JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                WHERE o.account=? AND o.remote_id=? AND o.sha=? AND o.bytes=? AND o.valid=1
                  AND w.removed=0 AND m.active=1 AND m.removed=0""",
                arrayOf(r.account,r.remoteId.toString(),r.sha256,r.bytes.toString())).use{rows->
                buildList{while(rows.moveToNext())add(rows.getString(0) to rows.getString(1))}
            }}
        val currentCredits=currentRows.mapNotNull{(source,raw)->
            val metadata=runCatching{JSONObject(raw)}.getOrNull()?:return@mapNotNull null
            val readback=metadata.optJSONObject("recordingReadback")?:return@mapNotNull null
            val recording=recordingIdentity(metadata)?:return@mapNotNull null
            val credit=credit(metadata,publisherScope(c,source))?:return@mapNotNull null
            Triple(credit,recording,readback)
        }
        if(currentCredits.none{(credit,recording,readback)->credit.identity==e.group&&recording==e.recording&&
                p.same(readback,e.credit.getJSONObject("readback"))}||
            currentCredits.any{it.first.identity!=e.group})return null
        val registry=NexusRegistry(c);val current=registry.remote(r.account,r.remoteId)?:return null
        if(current.sha256!=r.sha256||current.length!=r.bytes||!current.md5.equals(r.checksum,true))return null
        val exact=registry.voiceStudySources(r.sha256,r.account).firstOrNull{row->
            row.sourceKind=="cloud-verified"&&registry.exactVerifiedCloudLocation(row)?.let{
                it.account==r.account&&it.fsId==r.remoteId&&it.sha256==r.sha256&&it.length==r.bytes
            }==true
        }?:return null
        return NexusLibraryProvider.uriForItem(c,exact)
    }
    private data class Authority(val roots:Set<String>,val control:Any)
    private fun studyAuthority(c:Context,row:JSONObject,signal:CancellationSignal):Authority{
        val pin=NexusKnowledgeFiles.binding(row)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K05")
            val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            fun value(pointer:String):Any{
                val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("pointer",pointer).put("limit",1).toString()))
                val entries=result.getJSONArray("records")
                require(result.getBoolean("complete")&&entries.length()==1&&entries.getJSONObject(0).getString("id")==id)
                val entry=entries.getJSONObject(0)
                return if(entry.getBoolean("present"))entry.get("value") else JSONObject.NULL
            }
            val roster=value("/payload/data/referenceCustody") as JSONArray
            Authority((0 until roster.length()).map{roster.getJSONObject(it).getString("source")}.toSet(),
                value("/payload/data/artistReferenceDynamics"))
        }
    }
    private fun evolve(c:Context,store:Store,group:Group,retained:JSONObject,signal:CancellationSignal):Boolean{
        val ns=retained.getString("namespace")
        val own=studyAuthority(c,retained,signal)
        store.mark(group.key,own.roots)
        val retainedRecordings=linkedSetOf<String>()
        (own.control as? JSONObject)?.optJSONObject("recordingFitEvidence")?.let{proof->
            if(proof.optString("artistIdentity")==group.key&&proof.optBoolean("fitExcludedHoldout")){
                proof.optJSONArray("fitMeasurements")?.let{rows->for(i in 0 until rows.length())
                    rows.getJSONObject(i).optString("recording").takeIf{it.isNotBlank()}?.let(retainedRecordings::add)}
                proof.optJSONObject("heldMeasurement")?.optString("recording")?.takeIf{it.isNotBlank()}?.let(retainedRecordings::add)
            }
        }
        store.markRecordings(group.key,retainedRecordings)
        // Migration and interruption can rediscover existing signed roots
        // or a different encoding of the same originally credited work.
        if(group.rows.any{it.receipt.sha256 in own.roots||it.recording in retainedRecordings}){
            store.finish(group.key,"candidate",ns,"Recovered exact signed original coverage",0);return true
        }
        val descriptor=NexusKnowledgeEvolution.describe(c,retained,signal)
        val fields=descriptor.optJSONObject("fields")
        val studied=linkedSetOf<String>()
        fields?.keys()?.asSequence()?.forEach{field->
            val value=fields.getJSONObject(field).optJSONObject("value")?:return@forEach
            value.optJSONArray("measurements")?.let{rows->for(i in 0 until rows.length()){
                val measure=rows.getJSONObject(i)
                measure.optString("recording").takeIf{it.isNotBlank()}?.let(retainedRecordings::add)
                val measured=measure.optJSONArray("sourceRoots")?:continue
                for(j in 0 until measured.length())measured.getString(j).takeIf(p.sha::matches)?.let(studied::add)
            }}
            value.optJSONArray("independentOriginalComparisons")?.let{rows->for(i in 0 until rows.length()){
                val control=rows.getJSONObject(i)
                control.optString("heldOriginal").takeIf(p.sha::matches)?.let(studied::add)
                control.optString("recording").takeIf{it.isNotBlank()}?.let(retainedRecordings::add)
            }}
        }
        store.mark(group.key,studied)
        store.markRecordings(group.key,retainedRecordings)
        if(group.rows.any{it.receipt.sha256 in studied||it.recording in retainedRecordings}){
            store.finish(group.key,"candidate",ns,"Recovered exact signed acquired recording evidence",0);return true
        }
        val available=descriptor.optJSONObject("evolutionOperations")?.has("measured-domain")==true&&fields!=null&&
            fields.keys().asSequence().any{key->fields.getJSONObject(key).optJSONObject("measurementLearning")?.let{rule->
                rule.optString("kind")=="artist-acoustics"&&rule.optString("units")=="relative-rms"&&
                    rule.optString("reportPointer").let{it.startsWith("/artistReferenceDynamics/")||it.startsWith("/artist/")}&&
                    rule.optString("reportPointer").substringAfterLast('/') in setOf("quietRelativeRms","medianRelativeRms","strongRelativeRms")&&
                    fields.getJSONObject(key).optJSONObject("schema")?.optJSONObject("properties")?.has("independentOriginalComparisons")==true
            }==true}
        if(!available){
            store.finish(group.key,"awaiting-compatible-law",ns,"Retained Artist has no signed ordinary relative-acoustic update field; older identity and controls preserved",0)
            return false
        }
        if(!NexusKnowledgeFiles.canEvolveLocally(c,retained)&&NexusKnowledgeEvolution.key(c,ns)==null){
            store.finish(group.key,"awaiting-signer",ns,"The exact retained owner signer is unavailable",0);return false
        }
        val sources=group.rows.map{e->checkNotNull(uri(c,e)) to e}
        require(sources.size==3&&sources.map{it.second.receipt.sha256}.distinct().size==3)
        fun current(){
            signal.throwIfCanceled()
            require(NexusKnowledgeFiles.current(c,ns)?.getString("sha256")==retained.getString("sha256"))
            for((source,e) in sources)require(uri(c,e)==source)
        }
        val recordings=JSONArray()
        // Predetermine fit and held recording from persistent source order,
        // never from which observed result would look best.
        val held=sources.last().second.receipt.sha256
        NexusPhoneBudget.exclusive(c,signal){
            for((source,e) in sources){
                current();NexusVisualKnowledge.studyOriginal(c,source,signal,true){original,sha->
                    require(sha==e.receipt.sha256&&original.length()==e.receipt.bytes)
                    val wav=java.io.File.createTempFile("artist-observed-",".wav",c.cacheDir)
                    try{
                        NexusAnimationOriginalAudio.convertExistingToWav(original,wav,signal,true)
                        val observation=NexusDirectReferenceCreator.acoustic(wav,signal,retainOpeningSamples=false)
                        val intervals=observation.getJSONArray("intervals")
                        // Only noninvertible level distributions are retained.
                        recordings.put(JSONObject().put("sha256",sha).put("identity",e.group).put("recording",e.recording)
                            .put("frames",observation.getLong("frames")).put("intervals",JSONArray((0 until intervals.length()).map{index->
                                val item=intervals.getJSONObject(index)
                                JSONObject().put("frames",item.getLong("frames")).put("rms",item.getDouble("rms"))
                            })))
                    }finally{wav.delete()}
                }
            }
        }
        val roots=sources.map{it.second.receipt.sha256}
        val observations=JSONObject().put("schema","asterion.k05-independent-recording-dynamics/1")
            .put("knowledgeNamespace",ns).put("knowledgeRevision",retained.getString("revision"))
            .put("artistIdentity",group.key).put("priorControl",own.control).put("heldOriginal",held).put("recordings",recordings)
        val request=JSONObject().put("operation","learn").put("law","measured-domain").put("observations",observations)
            .put("evidence",JSONArray(roots)).put("intakeBatch",p.digest(observations))
        current()
        val result=NexusKnowledgeEvolution.apply(c,retained,request,signal,::current)
        require(result.optString("state") in setOf("evolved","no-change"))
        store.mark(group.key,roots.toSet())
        store.finish(group.key,"candidate",ns,if(result.optString("state")=="evolved")"New native acoustic field improved on an independent attributed original; vocal identity unchanged"
            else "No supported independently improved acoustic field; retained prior Artist",0)
        return true
    }

    fun runSlice(c:Context,signal:CancellationSignal):Boolean=Store(c).use{store->
        val group=store.group(c)?:return@use false
        try{
            group.namespace?.let{ns->NexusKnowledgeFiles.current(c,ns)?.takeIf{it.optString("directReferenceIdentity")==group.key}?.let{retained->
                return@use evolve(c,store,group,retained,signal)
            }}
            val filter=NexusResultIndex.Filter(profile="K05",knowledgeOnly=true,query=group.name)
            var cursor:NexusResultIndex.Cursor?=null
            do{
                val page=NexusResultIndex.page(c,filter,cursor,16)
                for(item in page.items){
                    val retained=NexusKnowledgeFiles.current(c,item.ref.id)?:continue
                    if(retained.optString("directReferenceIdentity")==group.key){
                        return@use evolve(c,store,group,retained,signal)
                    }
                }
                cursor=page.next
                if(cursor==null)require(!page.incomplete)
            }while(cursor!=null)
            val originals=group.rows.map{e->checkNotNull(uri(c,e)){"Exact attributed recording unavailable"} to e}
            require(originals.size==3&&originals.map{it.second.receipt.sha256}.distinct().size==3)
            fun current(){
                signal.throwIfCanceled()
                for((source,e) in originals)require(uri(c,e)==source){"Exact attributed recording changed"}
            }
            current()
            val brief=JSONObject().put("kind","observed individual credited vocal performer")
                .put("performer",group.name).put("publisherScopedIdentity",group.key)
                .put("recordingEvidence",JSONArray(group.rows.map{it.credit})).toString()
            // Distinct publisher recording IDs already agreed with the
            // verified recording-level attribution; byte differences or
            // filenames alone cannot establish independent acoustic works.
            val recordings=JSONObject().put("schema","nexus.attributed-recording-fit-roster/1")
                .put("artistIdentity",group.key).put("independentlyAccepted",false)
                .put("recordings",JSONArray(originals.map{(_,e)->
                    JSONObject().put("sourceSha256",e.receipt.sha256).put("recording",e.recording)
                        .put("identity",e.group).put("publisherScope",e.credit.getString("publisher"))
                        .put("attributionProof",p.digest(e.credit)).put("work",p.digest(JSONObject()
                            .put("identity",e.group).put("recording",e.recording)))
                }))
            val row=NexusDirectReferenceCreator.run(c,"K05",group.name,brief,null,group.key,originals.map{it.first},
                null,null,"",signal,originals.associate{it.first to it.second.receipt.sha256},
                artistRecordingEvidence=recordings,recheck=::current)
            require(row.optString("profile")=="K05"&&row.optString("directReferenceIdentity")==group.key)
            store.mark(group.key,originals.map{it.second.receipt.sha256}.toSet())
            store.finish(group.key,"candidate",row.getString("namespace"),"Native signed Artist closure; actual vocal utility not independently established",0)
            true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(e:Exception){
            signal.throwIfCanceled()
            store.finish(group.key,"waiting",null,e.javaClass.simpleName,60L*60*1000)
            false
        }
    }
}
