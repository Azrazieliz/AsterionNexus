package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean

/** Ordinary authenticated Core video sampling. The selected E08 edition
 * must actually export the separate signed frame observer. Older editions
 * do not consume video originals, and no still-image result is fabricated.
 * One bounded stratified sample set per original/producer revision is
 * retained as compact uncalibrated evidence, never as a filing/Junk case. */
internal object NexusVideoFrameAutomation {
    private val p=NexusCorpusProtocol
    private const val POLICY="three-stratified-presented-frame-ordinals/1"
    data class Slice(val more:Boolean,val retryAt:Long=0)
    private data class Observer(val pin:NexusPrivateReviewSource.Binding,val operation:String,val manifest:String){
        val key get()=p.digest(listOf(pin.namespace,pin.revision,pin.sha,manifest,operation,POLICY).joinToString("\u0000"))
    }
    private data class Capability(val pin:NexusPrivateReviewSource.Binding,val manifest:String,val observer:Observer?)
    @Volatile private var capability:Capability?=null
    private data class Edge(val generation:Int,val revision:Long,val path:String,val policy:String,val producer:String)
    private data class Member(val path:String,val id:Long,val bytes:Long,val modified:Long,val md5:String){
        fun json()=JSONObject().put("path",path).put("id",id).put("bytes",bytes).put("modified",modified).put("md5",md5)
        fun uri(account:String)=FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,id.toString(),modified,md5)
        fun matches(value:NexusCloudOperations.Remote)=value.fsId==id&&value.path==path&&value.bytes==bytes&&value.md5==md5
        companion object{
            fun from(row:FgTeraboxSearchIndex.HomeMedia)=Member(row.path,row.objectId.toLong(),row.size,row.modified,row.checksum)
            fun from(row:JSONObject)=Member(row.getString("path"),row.getLong("id"),row.getLong("bytes"),row.getLong("modified"),row.getString("md5"))
        }
    }
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_e08_video_frame_automation.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(account TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL,policy TEXT NOT NULL,producer TEXT NOT NULL)")
            db.execSQL("CREATE TABLE work(account TEXT NOT NULL,fs_id INTEGER NOT NULL,member TEXT NOT NULL,source_key TEXT NOT NULL,producer TEXT NOT NULL,state TEXT NOT NULL,retry INTEGER NOT NULL DEFAULT 0,evidence TEXT,PRIMARY KEY(account,fs_id))")
            db.execSQL("CREATE INDEX work_ready ON work(account,producer,state,retry,fs_id)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unknown sampled frame evidence schema")
        fun edge(account:String,generation:Int,policy:String,producer:String)=readableDatabase.rawQuery(
            "SELECT generation,revision,path,policy,producer FROM frontier WHERE account=?",arrayOf(account)).use{
            if(it.moveToFirst()&&it.getInt(0)==generation&&it.getString(3)==policy&&it.getString(4)==producer)
                Edge(generation,it.getLong(1),it.getString(2),policy,producer) else Edge(generation,0,"",policy,producer)
        }
        fun advance(account:String,edge:Edge,members:List<Member>,current:()->Boolean){
            val db=writableDatabase;db.beginTransaction()
            try{
                for(member in members){
                    val sourceKey=p.digest(member.json())
                    val previous=db.rawQuery("SELECT source_key,producer,state FROM work WHERE account=? AND fs_id=?",
                        arrayOf(account,member.id.toString())).use{if(it.moveToFirst())Triple(it.getString(0),it.getString(1),it.getString(2))else null}
                    if(previous==null||previous.first!=sourceKey||previous.second!=edge.producer||previous.third=="retired"){
                        val row=ContentValues().apply{put("account",account);put("fs_id",member.id);put("member",member.json().toString())
                            put("source_key",sourceKey);put("producer",edge.producer);put("state","pending")}
                        db.insertWithOnConflict("work",null,row,SQLiteDatabase.CONFLICT_REPLACE)
                    }
                }
                check(current())
                val row=ContentValues().apply{put("account",account);put("generation",edge.generation);put("revision",edge.revision)
                    put("path",edge.path);put("policy",edge.policy);put("producer",edge.producer)}
                db.insertWithOnConflict("frontier",null,row,SQLiteDatabase.CONFLICT_REPLACE)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun next(account:String,producer:String,now:Long)=readableDatabase.rawQuery(
            "SELECT member FROM work WHERE account=? AND producer=? AND state IN ('pending','partial') AND retry<=? ORDER BY retry,fs_id LIMIT 1",
            arrayOf(account,producer,now.toString())).use{if(it.moveToFirst())Member.from(JSONObject(it.getString(0)))else null}
        fun previous(account:String,member:Member,producer:String):JSONObject?=readableDatabase.rawQuery(
            "SELECT evidence FROM work WHERE account=? AND fs_id=? AND source_key=? AND producer=?",
            arrayOf(account,member.id.toString(),p.digest(member.json()),producer)).use{
            if(it.moveToFirst()&&!it.isNull(0))JSONObject(it.getString(0))else null
        }
        fun finish(account:String,member:Member,producer:String,state:String,retry:Long=0,evidence:JSONObject?=null){
            val row=ContentValues().apply{put("state",state);put("retry",retry);if(evidence!=null)put("evidence",evidence.toString())}
            check(writableDatabase.update("work",row,"account=? AND fs_id=? AND source_key=? AND producer=?",
                arrayOf(account,member.id.toString(),p.digest(member.json()),producer))==1)
        }
        fun earliest(account:String,producer:String):Long?=readableDatabase.rawQuery(
            "SELECT MIN(retry) FROM work WHERE account=? AND producer=? AND state IN ('pending','partial')",arrayOf(account,producer)).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null
        }
    }

    private fun suitable(contract:JSONObject):Boolean{
        val inputs=contract.optJSONObject("inputs")?:return false
        val outputs=contract.optJSONObject("outputs")?:return false
        return setOf("nativeInputs","frame","resourceLimits","instruction","regionMeasurement").all(inputs::has)&&
            outputs.optJSONObject("frameWitness")?.optString("semantic_id")=="asterion:recognition/authenticated-video-frame"&&
            setOf("rawPerception","measuredRegions","calibration","semanticSceneAcceptance","wholeVideoClassification","identityClaim","canonicalWrite").all(outputs::has)
    }
    private fun retained(c:Context,signal:CancellationSignal):Observer?{
        val store=NexusIntegratedExecutables
        val pin=store.coreRecognitionPin(c)?:return null
        val edition=try{store.retained(c,pin)}catch(failure:Exception){
            signal.throwIfCanceled()
            store.reopenSavedGeneralEdition(c,"E08",signal)?.takeIf{it.binding==pin&&!it.candidate}?:return null
        }
        if(edition.candidate||edition.binding!=pin)return null
        store.ordinaryOpening(c,pin,signal)
        capability?.takeIf{it.pin==pin&&it.manifest==edition.manifest}?.let{return it.observer}
        val observer=NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",edition.manifest).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("namespace")==pin.namespace&&manifest.getString("revision")==pin.revision&&
                manifest.getString("profile")=="E08"&&manifest.getString("manifestChunk")==edition.manifest)
            val exports=manifest.getJSONObject("exports")
            val candidates=exports.keys().asSequence().filter{it.startsWith("observe/video-frame/")}.filter{name->
                val id=exports.getJSONObject(name).getString("object")
                val answer=JSONObject(native.request(query("get").put("kind","mechanisms").put("id",id).put("limit",1).toString()))
                val rows=answer.getJSONArray("records");require(answer.getBoolean("complete")&&rows.length()==1)
                val entry=rows.getJSONObject(0);require(entry.getString("id")==id)
                suitable(entry.getJSONObject("payload").getJSONObject("contract"))
            }.toList()
            // Explicit main acquired topology if present; never guess among
            // otherwise ambiguous alternative resource profiles.
            (candidates.singleOrNull()?:candidates.singleOrNull{it=="observe/video-frame/main"})?.let{Observer(pin,it,edition.manifest)}
        }
        capability=Capability(pin,edition.manifest,observer)
        c.getSharedPreferences("nexus_e08_frame_capability_v1",Context.MODE_PRIVATE).edit()
            .putString("edition",pin.sha).putString("revision",pin.revision)
            .putString("state",if(observer==null)"signed-frame-export-unavailable" else "signed-frame-export-present")
            .putString("operation",observer?.operation.orEmpty()).apply()
        return observer
    }

    private fun current(c:Context,observer:Observer,signal:CancellationSignal){
        signal.throwIfCanceled()
        check(NexusIntegratedExecutables.coreRecognitionPin(c)==observer.pin){"Selected E08 edition changed"}
        NexusIntegratedExecutables.ordinaryOpening(c,observer.pin,signal)
    }
    private fun resourceLimits(admission:NexusNativeTaskOptions.Admission,bytes:Long):JSONObject{
        val memory=admission.resources.getLong("memory_bytes")
        val scratch=admission.maximumScratchStorageBytes
        require(bytes>0&&bytes<=scratch&&bytes<=admission.resources.getLong("read_bytes"))
        // These are actual current owner-memory and Android ABI
        // admissions, not a permanent source length or resolution ceiling.
        val frames=minOf(Int.MAX_VALUE.toLong(),memory/384L)
        val framePixels=minOf(Int.MAX_VALUE.toLong()/4,memory/48L)
        val metadata=minOf(Int.MAX_VALUE.toLong(),memory/8L)
        require(frames>0&&framePixels>0&&metadata>0)
        return JSONObject().put("maximumSourceBytes",bytes).put("maximumFrames",frames)
            .put("maximumFramePixels",framePixels).put("maximumPixels",Math.multiplyExact(frames,framePixels))
            .put("maximumMetadataBytes",metadata).put("maximumEncodedFrameBytes",metadata)
    }
    private fun importRead(c:Context,observer:Observer,member:Member,account:String,source:File,sha:String,
                           signal:CancellationSignal,active:()->Boolean,record:(JSONObject)->Unit,prior:JSONObject?){
        current(c,observer,signal)
        val edition=NexusIntegratedExecutables.retained(c,observer.pin);require(!edition.candidate)
        val pin=observer.pin
        val admission=edition.admission
        val limits=resourceLimits(admission,member.bytes)
        val scratch=minOf(admission.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.noBackupFilesDir)/2L)
        require(scratch>=member.bytes){"Free space required for the authorized temporary native decoder"}
        val options=p.copy(admission.trust).put("compute",true).put("edit",false).put("revision",pin.revision)
            .put("preservedBaselineSha256",pin.sha).put("mediaScratchBytes",scratch)
            .put("budget",NexusNativeTaskOptions.acquisitionBudget(admission))
        NexusNativeHost.initialize(c);NexusNativeHost.configureTrustedCompute(c,options,admission)
        val mime=FgTeraboxClient.mime(member.path)
        NativePackage.openEmbedded(NexusIntegratedExecutables.file(c,pin,signal),options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
                val cap=JSONObject(native.request("""{"method":"capabilities"}"""))
                require(cap.getString("authority")=="Authorized"&&cap.getBoolean("compute")&&cap.getString("profile")=="E08")
                val imported=JSONObject(native.request(JSONObject().put("method","nativeImport").put("path",source.path)
                    .put("mime",mime).put("filename","original-video-observation").put("purpose","Core exact scoped sampled video observation")
                    .put("maximumBytes",member.bytes).put("expectedBytes",member.bytes).put("expectedSha256",sha).toString()))
                require(imported.getString("state")=="observed_input"&&imported.getString("sha256")==sha&&imported.getLong("size")==member.bytes)
                try{
                    val handle=p.copy(imported)
                    fun nativeQuery(operation:String)=p.copy(limits).put("method","nativeQuery").put("operation",operation)
                        .put("namespace",imported.getString("namespace")).put("revision",imported.getString("revision"))
                        .put("id",imported.getString("object")).also{q->
                            for(field in listOf("lease","lease_epoch","generation","selector","binding"))
                                if(imported.has(field)&&!imported.isNull(field))q.put(field,imported.get(field))
                        }
                    val describe=JSONObject(native.request(nativeQuery("conditionVideo").put("mode","describe")
                        .put("platformVideoDecode",true).toString()))
                    require(describe.getString("sourceSha256")==sha)
                    val graph=describe.getJSONObject("native")
                    require(graph.getString("implementation")=="android-platform-video-presentation-window")
                    val track=graph.getJSONObject("source").getInt("track")
                    val count=graph.getLong("frameCount")
                    val clock=graph.getString("frameClockDigest")
                    val positions=describe.getJSONArray("positions")
                    val extent=JSONArray(listOf(graph.getInt("height"),graph.getInt("width")))
                    require(count>0&&count==positions.length().toLong()&&p.sha.matches(clock))
                    // A fixed *initial sample policy*, not a whole-video
                    // coverage claim. One source's small exact evidence set
                    // survives interruption and never grows with frame count.
                    val ordinals=listOf(count/4,count/2,count-count/4-1).distinct().sorted()
                    val identity=JSONObject().put("schema","nexus.e08-video-sample-set/1").put("source",member.json())
                        .put("account",account).put("originalSha256",sha).put("originalBytes",member.bytes)
                        .put("producer",observer.key).put("producerRevision",pin.revision).put("operation",observer.operation)
                        .put("frameClockDigest",clock).put("track",track).put("frameCount",count)
                        .put("sourceExtent",extent).put("sampleOrdinals",JSONArray(ordinals))
                        .put("samplingPolicy",POLICY).put("wholeVideoClassification",false).put("independentlyCalibrated",false)
                    val samples=if(prior!=null&&p.same(prior.getJSONObject("identity"),identity))prior.getJSONArray("samples")else JSONArray()
                    val done=(0 until samples.length()).map{samples.getJSONObject(it).getJSONObject("frameWitness").getLong("ordinal")}.toSet()
                    for(ordinal in ordinals){
                        if(ordinal in done)continue
                        if(!active())throw InterruptedIOException("Video frame observation paused")
                        current(c,observer,signal)
                        val frame=JSONObject().put("originalSha256",sha).put("originalBytes",member.bytes)
                            .put("frameCount",count).put("frameClockDigest",clock).put("track",track)
                            .put("ordinal",ordinal).put("extent",extent).put("presentationTime",positions.getJSONObject(ordinal.toInt()))
                        val input=JSONObject().put("nativeInputs",JSONObject().put("source",JSONArray().put(handle)))
                            .put("frame",frame).put("resourceLimits",limits)
                            .put("instruction","Observe the selected video presentation frame without asserting whole-video identity or classification.")
                            .put("regionMeasurement",JSONObject.NULL)
                        val reply=JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",observer.operation)
                            .put("revision",pin.revision).put("inputs",input).toString()))
                        require(reply.getString("namespace")==pin.namespace&&reply.getString("revision")==pin.revision)
                        val value=reply.getJSONObject("result")
                        samples.put(compact(value,frame))
                        current(c,observer,signal)
                        val selected=NexusCloudIdentity.selected(c,member.uri(account))
                        check(member.matches(selected)&&selected.account==account&&active())
                        record(JSONObject().put("identity",identity).put("samples",samples)
                            .put("completeSamplePolicy",samples.length()==ordinals.size))
                    }
                }finally{
                    val released=JSONObject(native.request(JSONObject().put("method","nativeReleaseInput")
                        .put("namespace",imported.getString("namespace")).put("revision",imported.getString("revision")).toString()))
                    require(released.getBoolean("released")&&!released.getBoolean("originalLibraryBytesDeleted"))
                }
            }finally{signal.setOnCancelListener(null)}
        }
    }

    /** Preserve authentic per-sample witness and a compact pooled latent
     * descriptor. Raw numerical outputs are uncalibrated; no labels, scores,
     * identity, quality, preference or automatic deletion are inferred. */
    private fun compact(value:JSONObject,frame:JSONObject):JSONObject{
        require(value.getString("state")=="uncalibrated-sampled-frame-observation"&&
            !value.getBoolean("wholeVideoClassification")&&!value.getBoolean("semanticSceneAcceptance")&&
            !value.getBoolean("identityClaim")&&!value.getBoolean("canonicalWrite"))
        val witness=value.getJSONObject("frameWitness")
        require(witness.getString("schema")=="asterion.authenticated-video-frame/1"&&witness.getBoolean("completeSelectedFrameCoverage")&&
            witness.getBoolean("completeOriginalClockObserved")&&!witness.getBoolean("wholeVideoCoverage")&&!witness.getBoolean("deletionAuthority"))
        for(key in listOf("originalSha256","originalBytes","track","ordinal","frameCount","frameClockDigest","extent","presentationTime"))
            require(p.canonical(witness.get(key))==p.canonical(frame.get(key))){"Actual native frame witness differs"}
        require(p.sha.matches(witness.getString("frameRasterSha256")))
        val features=value.getJSONObject("rawPerception").getJSONObject("features")
        val shape=features.getJSONArray("shape");require(shape.length()==3&&shape.getLong(0)==1L)
        val rows=shape.getInt(1);val width=shape.getInt(2);val values=features.getJSONArray("values")
        require(rows>0&&width>0&&Math.multiplyExact(rows,width)==values.length())
        val means=DoubleArray(width)
        for(i in 0 until values.length()){
            val v=values.getDouble(i);require(v.isFinite());means[i%width]+=v/rows
        }
        require(means.all(Double::isFinite))
        return JSONObject().put("frameWitness",witness).put("projectionCoordinates",value.getJSONObject("projectionCoordinates"))
            .put("rawFeatureShape",shape).put("pooledFeatureMean",JSONArray(means.toList()))
            .put("featureProjection","mean-of-actual-uncalibrated-region-features/1").put("semanticSceneAcceptance",false)
    }

    /** Existing exact cloud selection may read the current producer's
     * compact sampled evidence. No re-observation, raw video, or semantic
     * rating is triggered by this metadata lookup. */
    fun retainedEvidence(c:Context,uri:android.net.Uri,signal:CancellationSignal):JSONObject?{
        val revision=FgTeraboxDocumentsProvider.revisionForUri(uri)?:return null
        val observer=retained(c,signal)?:return null
        val selected=NexusCloudIdentity.selected(c,uri)
        if(revision.md5==null||revision.objectId!=selected.fsId||revision.size!=selected.bytes||
            revision.path!=selected.path||revision.md5!=selected.md5)return null
        current(c,observer,signal)
        val member=Member(selected.path,selected.fsId,selected.bytes,revision.modified,selected.md5)
        return Store(c).use{store->store.previous(selected.account,member,observer.key)}
    }
    @Synchronized fun run(c:Context,accounts:List<String>,keepGoing:()->Boolean,excluded:(String)->List<String>):Slice{
        val owner=Thread.currentThread()
        val finished=AtomicBoolean(false)
        val signal=CancellationSignal()
        val power=com.azrael.pixivdumpsync.AppPower.ticket(c)
        fun active()=!signal.isCanceled&&!owner.isInterrupted&&keepGoing()&&com.azrael.pixivdumpsync.AppPower.current(c,power)
        val watcher=kotlin.concurrent.thread(name="e08-frame-stop",isDaemon=true){
            while(!finished.get()){
                if(!runCatching{active()}.getOrDefault(false)){signal.cancel();break}
                try{Thread.sleep(150L)}catch(_:InterruptedException){break}
            }
        }
        try{
            if(!active())return Slice(false)
            val observer=try{retained(c,signal)}catch(e:OperationCanceledException){return Slice(false)}
                catch(_:Exception){return Slice(false,System.currentTimeMillis()+15*60_000L)}
            if(observer==null)return Slice(false)
            val registry=NexusRegistry(c);var more=false;var retryAt=0L
            fun retry(time:Long){if(time>0)retryAt=if(retryAt==0L)time else minOf(retryAt,time)}
            Store(c).use{store->
                for(account in accounts){
                    if(!active())break
                    try{
                        current(c,observer,signal)
                        val provider=FgTeraboxClient.forScope(c,account);provider.requireScope(account)
                        val blocked=excluded(account)
                        fun allowed(member:Member,roots:List<String>)=roots.none{root->
                            root=="/"||member.path==root||member.path.startsWith(root.trimEnd('/')+"/")
                        }&&!member.path.startsWith("/Asterion Learning/")&&member.path.split('/').none{it=="Nexus publishing"}
                        val policy=JSONArray(blocked).toString()
                        FgTeraboxSearchIndex(c,provider,account,null).use{index->
                            val frontier=index.artworkIntakeFrontier()
                            if(frontier.generation<=0)return@use
                            var work=store.next(account,observer.key,System.currentTimeMillis())
                            if(work==null){
                                val edge=store.edge(account,frontier.generation,policy,observer.key)
                                val page=index.videoObservationMetadataPage(frontier.generation,edge.revision,edge.path,64)
                                if(page.isNotEmpty()){
                                    val tail=page.last()
                                    val members=page.map{Member.from(it.media)}.filter{allowed(it,blocked)}
                                    store.advance(account,Edge(frontier.generation,tail.revision,tail.media.path,policy,observer.key),members,::active)
                                    more=more||page.size==64
                                }
                                work=store.next(account,observer.key,System.currentTimeMillis())
                            }
                            if(work!=null&&active()){
                                val member=work
                                try{
                                    if(!allowed(member,excluded(account))){store.finish(account,member,observer.key,"retired")}
                                    else if(!index.duplicateMemberCurrent(frontier.generation,member.path,member.id,member.bytes,member.modified,member.md5)){
                                        if(frontier.complete)store.finish(account,member,observer.key,"retired")
                                        else store.finish(account,member,observer.key,"pending",System.currentTimeMillis()+15*60_000L)
                                    }else NexusPhoneBudget.exclusive(c,signal){
                                        val live=NexusCloudIdentity.selected(c,member.uri(account))
                                        check(member.matches(live)&&live.account==account)
                                        val admission=NexusIntegratedExecutables.retained(c,observer.pin).admission
                                        require(member.bytes<=admission.maximumScratchStorageBytes&&member.bytes<=NexusPhoneBudget.spendable(c.cacheDir)/3)
                                        val existing=NexusCloudIdentity.verifiedRegistration(c,live)
                                        val prior=store.previous(account,member,observer.key)
                                        fun observe(file:File,sha:String){
                                            importRead(c,observer,member,account,file,sha,signal,::active,{evidence->
                                                check(active()&&allowed(member,excluded(account)))
                                                current(c,observer,signal)
                                                store.finish(account,member,observer.key,if(evidence.getBoolean("completeSamplePolicy"))"observed" else "partial",evidence=evidence)
                                            },prior)
                                        }
                                        if(existing!=null){
                                            NexusCloudRetention.processingFile(c,existing){!active()}.use{source->observe(source.file,existing.sha256)}
                                        }else{
                                            NexusProcessingScratch.obtain(c,{!active()}){
                                                require(member.bytes<=NexusPhoneBudget.spendable(c.cacheDir)/3)
                                            }.use{lease->
                                                val verified=FileOutputStream(lease.file).use{out->
                                                    NexusCloudIdentity.verifySelectedTo(c,member.uri(account),member.path.substringAfterLast('/'),
                                                        FgTeraboxClient.mime(member.path),live,out,{!active()}){_,_->}.also{out.fd.sync()}
                                                }
                                                observe(lease.file,verified.sha256)
                                            }
                                        }
                                    }
                                }catch(failure:Exception){
                                    if(!active()||failure is OperationCanceledException||failure is InterruptedException)throw failure
                                    val until=(failure as? com.openlocal.office.core.FgProviderRateGate.RateLimitedException)?.retryAtMs
                                    val prior=store.previous(account,member,observer.key)
                                    // Compact completed samples are preserved; later attempts
                                    // resume at the remaining ordinals of the same source clock.
                                    if(prior?.optBoolean("completeSamplePolicy")!=true)
                                        store.finish(account,member,observer.key,if(prior==null)"pending" else "partial",
                                            maxOf(System.currentTimeMillis()+15*60_000L,until?:0L))
                                }
                            }
                            store.earliest(account,observer.key)?.let{next->if(next<=System.currentTimeMillis())more=true else retry(next)}
                        }
                    }catch(failure:Exception){
                        if(!active()||failure is OperationCanceledException||failure is InterruptedException)break
                        retry(System.currentTimeMillis()+15*60_000L)
                    }
                }
            }
            return Slice(active()&&more,if(active())retryAt else 0)
        }finally{finished.set(true);watcher.interrupt()}
    }
}
