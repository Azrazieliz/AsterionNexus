package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.AtomicFile
import androidx.work.*
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusAcquisition
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NexusCorpusStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.InflaterInputStream

/** Optional independent construction-localization study after the real
 * ordinary codec finishes. Metadata scan is resumable, no image opens for
 * unreviewed rows, and protected evaluator pixels/labels never enter here. */
internal object NexusArtworkLocalizerConstruction {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.artwork-subject-localizer-construction/1"
    // This is the actual Rust Android request0 transport limit, not a
    // permanent population or architecture ceiling.
    private const val WIRE=4*1024*1024
    private class Index(c:Context):SQLiteOpenHelper(c,"nexus-artwork-localizer-construction.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE scans(pin TEXT PRIMARY KEY,next INTEGER NOT NULL,complete INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE candidates(pin TEXT NOT NULL,ordinal INTEGER NOT NULL,sha TEXT NOT NULL,identity TEXT NOT NULL,asset TEXT NOT NULL,metadata TEXT NOT NULL,x INTEGER NOT NULL,y INTEGER NOT NULL,pixels INTEGER NOT NULL,groups TEXT NOT NULL,attempted INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(pin,ordinal,identity))")
            db.execSQL("CREATE INDEX localizer_identity ON candidates(pin,identity,attempted,ordinal)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int)=error("Unsupported localizer index schema")
    }
    fun requestPin(g:NexusNativeAcquisition.Grant)=p.digest(JSONObject().put("request",g.request).put("bindings",g.bindings).put("evaluationBindings",g.evaluationBindings))
    private fun directory(c:Context,job:String):File {
        require(job.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        return File(c.noBackupFilesDir,"nexus-artwork-localizer-construction/$job").canonicalFile.also{require(it.isDirectory||it.mkdirs()||it.isDirectory)}
    }
    private fun file(c:Context,job:String,name:String)=AtomicFile(File(directory(c,job),name))
    @Synchronized fun frozen(c:Context,job:String):JSONObject? =
        NexusPhoneReview.load(file(c,job,"frozen.signed"))?.also{
            require(it.getString("schema")==SCHEMA&&it.getString("job")==job&&
                it.getString("profile") in setOf("E01","E02")&&p.sha.matches(it.getString("requestPin"))&&
                it.getString("frozenReceipt").isNotBlank())
        }

    // Actual owner-reviewed compressed source run. Only choose which native
    // original window to request; native verifies every complete run and
    // label, so this never supplies supervision or an invented rectangle.
    private fun chooseOrigin(s:JSONObject,gw:Long,gh:Long):Triple<Long,Long,Long>{
        require(s.getString("schema")==NexusReviewedVisualRegion.SCHEMA&&s.getString("encoding")==NexusReviewedVisualRegion.ENCODING)
        val extent=s.getJSONArray("sourceExtent");val h=extent.getLong(0);val w=extent.getLong(1)
        val pixels=Math.multiplyExact(w,h);require(w>0&&h>0&&s.getLong("sourcePixelCount") in 1..pixels)
        val raw=s.getString("runsZlibHex");require(raw.isNotBlank()&&raw.length%2==0)
        val bytes=ByteArray(raw.length/2){raw.substring(it*2,it*2+2).toInt(16).toByte()}
        fun number(input:InflaterInputStream):Long{
            var n=0L;var shift=0
            while(shift<63){val k=input.read();require(k>=0);n=n or ((k and 127).toLong() shl shift);if(k<128)return n;shift+=7}
            error("Invalid reviewed region run")
        }
        val center=InflaterInputStream(ByteArrayInputStream(bytes)).use{input->
            var previous=0L;var left=s.getLong("sourcePixelCount")/2;var center=-1L
            var count=0L
            while(center<0&&count<s.getLong("runCount")){
                val start=Math.addExact(previous,number(input));val length=number(input);val end=Math.addExact(start,length)
                require(length>0&&end<=pixels);previous=end;count++
                if(left<length)center=start+left else left-=length
            }
            require(center>=0);center
        }
        val x=(center%w-gw/2).coerceIn(0L,(w-gw).coerceAtLeast(0L))
        val y=(center/w-gh/2).coerceIn(0L,(h-gh).coerceAtLeast(0L))
        return Triple(x,y,pixels)
    }
    private fun reviewRows(asset:JSONObject):List<Pair<String,JSONObject>>{
        if(asset.optJSONObject("metadata")?.optString("knowledgeStatus")!="exact-source-and-digest-bound")return emptyList()
        val rights=asset.optJSONObject("memoryRights")?:return emptyList()
        if(!rights.optBoolean("learn")||!rights.optBoolean("remember")||rights.optString("rightsReceipt").isBlank())return emptyList()
        val sha=asset.getString("originalSha256");val ids=linkedSetOf<String>()
        val canonical=asset.optJSONArray("canonicalAssociations")?:JSONArray()
        for(i in 0 until canonical.length()){val row=canonical.optJSONObject(i)?:continue
            if(row.optString("scope")=="image"&&row.optString("sourceTable")=="fusion_image_characters")
                row.optJSONObject("record")?.optString("character_id")?.takeIf{it.isNotBlank()}?.let(ids::add)}
        val observed=asset.optJSONArray("observations")?:JSONArray()
        for(i in 0 until observed.length()){val row=observed.optJSONObject(i)?:continue;val r=row.optJSONObject("record")?:continue
            if(row.optString("scope")=="image"&&row.optString("sourceTable")=="fusion_image_subjects"&&r.optString("status") in setOf("resolved","confirmed"))
                r.optString("resolved_character_id").takeIf{it.isNotBlank()}?.let(ids::add)}
        return buildList{for(i in 0 until observed.length()){val row=observed.optJSONObject(i)?:continue
            if(!NexusReviewedVisualRegion.isObservation(row))continue
            val r=row.optJSONObject("record")?:continue
            val support=r.optJSONObject("source_support_json")?:continue
            val id=r.optString("term")
            if(id in ids&&r.optInt("positive")==1&&r.optString("source_sha")==sha&&support.optString("sourceSha256")==sha&&
                support.optBoolean("actualOriginalSupport")&&p.sha.matches(support.optString("runDigest")))add(id to support)
        }}.distinctBy{it.first}
    }
    private fun strings(a:JSONArray)= (0 until a.length()).map{a.getString(it)}.toSet()
    private fun transaction(db:SQLiteDatabase,action:()->Unit){db.beginTransactionNonExclusive();try{action();db.setTransactionSuccessful()}finally{db.endTransaction()}}
    private data class Candidate(val ordinal:Long,val sha:String,val identity:String,val asset:String,val metadata:String,val x:Long,val y:Long,val pixels:Long,val groups:Set<String>)
    private fun corpusGroups(asset:JSONObject)=NexusCorpusEvidence.groupingKeys(asset)+("native-measurement-root:"+asset.getString("originalSha256"))
    private fun course(raw:String)=JSONObject(raw).getJSONObject("course")
    private fun corpusRoots(rows:List<String>)=rows.map{course(it).getString("originalSha256")}.toSet()
    private fun courseGroups(rows:List<String>)=rows.flatMap{strings(course(it).getJSONObject("admission").getJSONArray("groups"))}.toSet()
    private fun labels(rows:List<String>):Set<String> = rows.flatMap{raw->val a=course(raw).getJSONArray("reviewedLabels")
        (0 until a.length()).mapNotNull{i->(a.opt(i) as? String)?.takeIf{it.isNotBlank()}}}.toSet()

    /** Finish one bounded device activation. Only exact construction
     * admission/ordinal selection is used. No evaluator source is opened. */
    @Synchronized fun advance(c:Context,g:NexusNativeAcquisition.Grant,runtime:NativePackage,client:NexusCorpusClient,
        store:NexusCorpusStore,signal:CancellationSignal,live:()->Unit):JSONObject{
        val profile=g.request.getString("derivative");require(profile in setOf("E01","E02"))
        val pin=requestPin(g);val dir=directory(c,g.job);val stateFile=file(c,g.job,"state.signed")
        fun call(q:JSONObject):JSONObject{live();signal.throwIfCanceled()
            val text=q.put("method","nativeAcquisition").put("job",g.job).toString()
            require(p.utf8(text).size<=WIRE){"E_RESOURCE_EXHAUSTED: actual localizer native request wire"}
            return JSONObject(runtime.request(text)).also{live()}}
        frozen(c,g.job)?.let{require(it.getString("requestPin")==pin);return JSONObject().put("state","complete")}
        val old=NexusPhoneReview.load(stateFile)
        if(old!=null)require(old.getString("requestPin")==pin&&old.getString("grantPin")==NexusNativeAcquisitionJobs.grantPin(g))
        val state=old?:JSONObject().put("requestPin",pin).put("grantPin",NexusNativeAcquisitionJobs.grantPin(g))
            .put("reference",JSONArray()).put("fit",JSONArray()).put("state","working")
        if(state.getString("state")=="unavailable")return JSONObject().put("state","unavailable").put("reason",state.optString("reason"))
        fun save(){NexusPhoneReview.save(stateFile,state)}
        fun unavailable(reason:String):JSONObject{state.put("state","unavailable").put("reason",reason);save();return JSONObject().put("state","unavailable").put("reason",reason)}
        val deadline=SystemClock.elapsedRealtime()+70_000L
        val plan=call(JSONObject().put("operation","subject-localizer-plan"))
        require(plan.getString("schema")=="asterion.artwork-identity-localizer-construction-plan/1"&&plan.getString("job")==g.job&&
            plan.getString("sourceRevision")==g.revision&&plan.getString("derivative")==profile&&plan.getBoolean("checkpointUnchanged"))
        val codec=plan.getString("codec");require(p.sha.matches(codec))
        if(state.has("codec"))require(state.getString("codec")==codec) else {state.put("codec",codec);save()}
        val grid=plan.getJSONArray("grid");val gw=grid.getLong(0);val gh=grid.getLong(1)
        val corpus=plan.getString("corpus");val binding=g.bindings.getJSONObject(corpus)
        val inventory=binding.getString("inventoryId");val snapshot=binding.getString("snapshotId")
        val admission=store.requireObservedAdmission(client,inventory,snapshot)
        require(admission.getString("digest")==binding.getString("selectionDigest")&&admission.getString("revision")==binding.getString("snapshotRevision")&&
            admission.getLong("count")==binding.getLong("selectionCount")&&admission.getJSONObject("artworkPartition").getString("role")=="construction")
        val count=admission.getLong("count")
        val indexKey=p.digest("$pin/$codec/$corpus")
        // Stored owner Review count is evidence discovery only, never an
        // E08 runtime requirement. A missing/empty review index does not
        // justify enumerating a million originals for an optional study.
        val reviewCount=runCatching{
            com.ailm.android.runtime.StandaloneRuntime.initialize(c)
            com.ailm.android.runtime.StandaloneRuntime.e08ReviewedApertureOriginalCount()
        }.getOrNull()
        if(reviewCount!=null&&reviewCount<2)return unavailable("No independent reviewed original cohorts are currently recorded")
        Index(c).use{helper->
            val db=helper.writableDatabase
            db.execSQL("INSERT OR IGNORE INTO scans(pin,next,complete) VALUES(?,0,0)",arrayOf(indexKey))
            val cursor=db.rawQuery("SELECT next,complete FROM scans WHERE pin=?",arrayOf(indexKey)).use{r->check(r.moveToFirst());r.getLong(0) to (r.getInt(1)==1)}
            var next=cursor.first
            // Paged metadata only; retained cursors avoid repeating Library
            // enumeration on retries or subsequent course extraction.
            while(next<count&&SystemClock.elapsedRealtime()<deadline){
                live();val pageCount=minOf(g.pageSize.toLong(),count-next).toInt()
                val rows=store.selectedReviewedConstructionAssets(inventory,snapshot,next,pageCount)
                transaction(db){
                    for(i in 0 until rows.length()){
                        val member=rows.getJSONObject(i);val asset=member.getJSONObject("asset");val ordinal=member.getLong("ordinal");val sha=asset.getString("originalSha256")
                        require(ordinal in next until next+pageCount)
                        val candidates=reviewRows(asset)
                        if(candidates.isEmpty())continue
                        val groups=corpusGroups(asset)
                        if(groups.size<2)continue
                        for((identity,support) in candidates){
                            val at=runCatching{chooseOrigin(support,gw,gh)}.getOrNull()?:continue
                            db.execSQL("INSERT OR IGNORE INTO candidates(pin,ordinal,sha,identity,asset,metadata,x,y,pixels,groups) VALUES(?,?,?,?,?,?,?,?,?,?)",
                                arrayOf(indexKey,ordinal,sha,identity,asset.getString("assetId"),asset.getString("metadataRevision"),at.first,at.second,at.third,JSONArray(groups.sorted()).toString()))
                        }
                    }
                    next+=pageCount
                    db.execSQL("UPDATE scans SET next=?,complete=? WHERE pin=?",arrayOf(next,if(next==count)1 else 0,indexKey))
                }
            }
            if(next<count)return JSONObject().put("state","working").put("metadataChecked",next).put("metadataCount",count)
            fun list(role:String)=state.getJSONArray(role).let{a->(0 until a.length()).map(a::getString)}
            while(SystemClock.elapsedRealtime()<deadline){
                live();val reference=list("reference");val fit=list("fit")
                val known=labels(reference);val refRoots=corpusRoots(reference);val fitRoots=corpusRoots(fit)
                val used=refRoots+fitRoots;val refGroups=courseGroups(reference);val fitGroups=courseGroups(fit)
                val usedBytes=p.utf8(state.toString()).size
                // Actual previously observed receipt size controls the next
                // request admission, not an artificial original/identity cap.
                val estimate=(reference+fit).maxOfOrNull{p.utf8(it).size}?:0
                if(usedBytes.toLong()+estimate*2L+65536>=WIRE&&reference.isNotEmpty()&&fit.isNotEmpty())break
                val target=db.rawQuery("""SELECT a.ordinal,a.sha,a.identity,a.asset,a.metadata,a.x,a.y,a.pixels,a.groups
                    FROM candidates a JOIN (SELECT identity,COUNT(DISTINCT sha) AS n FROM candidates WHERE pin=? GROUP BY identity HAVING n>1) b ON a.identity=b.identity
                    WHERE a.pin=? AND a.attempted=0 ORDER BY b.n DESC,a.ordinal,a.identity""",arrayOf(indexKey,indexKey)).use{r->
                    var found:Pair<Candidate,String>?=null
                    while(r.moveToNext()&&found==null){
                        val candidate=Candidate(r.getLong(0),r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getLong(5),r.getLong(6),r.getLong(7),strings(JSONArray(r.getString(8))))
                        if(candidate.sha in used)continue
                        val role=if(candidate.identity in known)"fit" else "reference"
                        if(candidate.groups.any{it in (if(role=="fit")refGroups else fitGroups)})continue
                        found=candidate to role
                    };found}
                if(target==null)break
                val(candidate,role)=target
                val asset=store.selectedAssets(inventory,snapshot,candidate.ordinal,1).getJSONObject(0)
                require(asset.getString("assetId")==candidate.asset&&asset.getString("originalSha256")==candidate.sha&&asset.getString("metadataRevision")==candidate.metadata)
                NexusCorpusEvidence.checkPinned(c,asset)
                val maximum=minOf(g.cacheBytes,NexusPhoneBudget.spendable(dir),g.trust.resources.getLong("read_bytes"))
                if(asset.getLong("originalBytes")>maximum) return JSONObject().put("state","waiting").put("reason","actual original read/storage grant")
                // Do not read the original if the upcoming source is already
                // outside the fit wire capacity. One direct read at a time.
                val reply=NexusAcquisition.openArtworkPreferenceOriginal(client,store,inventory,snapshot,candidate.ordinal,signal).use{original->
                    val input=original.prepareInput(runtime,maximum)
                    try{call(JSONObject().put("operation","subject-localizer-course").put("corpus",corpus).put("ordinal",candidate.ordinal)
                        .put("input",input).put("origin",JSONArray(listOf(candidate.x,candidate.y))).put("maximumPixels",candidate.pixels))}
                    finally{runtime.request(JSONObject().put("method","nativeReleaseInput").put("namespace",input.getString("namespace")).put("revision",input.getString("revision")).toString())}
                }
                require(reply.getString("job")==g.job&&reply.getString("sourceRevision")==g.revision&&reply.getString("derivative")==profile&&reply.getString("authorizedPartition")=="construction")
                if(!reply.isNull("course")){
                    val raw=reply.getString("receiptJson");val actual=course(raw)
                    require(actual.getString("codec")==codec&&actual.getString("originalSha256")==candidate.sha)
                    val ar=state.getJSONArray(role);ar.put(raw)
                    if(p.utf8(state.toString()).size+65536>=WIRE){
                        ar.remove(ar.length()-1)
                        break
                    }
                    save()
                }
                db.execSQL("UPDATE candidates SET attempted=1 WHERE pin=? AND ordinal=?",arrayOf(indexKey,candidate.ordinal))
            }
            val reference=list("reference");val fit=list("fit")
            if(labels(reference).size<2||fit.isEmpty()||labels(fit).intersect(labels(reference)).size<2){
                if(SystemClock.elapsedRealtime()>=deadline)return JSONObject().put("state","working")
                return unavailable("No independently reviewed multi-identity reference and fit originals within actual source and wire grants")
            }
            val roots=JSONObject().put("reference",JSONArray(corpusRoots(reference).sorted())).put("fit",JSONArray(corpusRoots(fit).sorted()))
            val audit=try{NexusCorpusPartition.auditLocalizerConstruction(c,corpusRoots(reference),corpusRoots(fit),signal)}
            catch(e:Exception){signal.throwIfCanceled();return unavailable(e.message?:"Independent related-source groups overlap")}
            require(audit.getBoolean("complete")&&!audit.getBoolean("labelsExposed"))
            // One complete pass over actual compact original features. No
            // repeated remote image pass. The independent evaluator decides
            // whether the acquired head deserves a generation candidate.
            val rate=g.configuration.getJSONObject("graphAcquisition").getJSONArray("learningRateRange").getDouble(1)
            val result=call(JSONObject().put("operation","subject-localizer-fit").put("reference",JSONArray(reference)).put("fit",JSONArray(fit))
                .put("rate",rate).put("epochs",1))
            require(result.getString("schema")=="asterion.artwork-identity-localizer-construction-fit/1"&&result.getString("job")==g.job&&
                result.getString("sourceRevision")==g.revision&&result.getString("derivative")==profile&&!result.getBoolean("evaluationAccessed")&&!result.getBoolean("accepted"))
            if(result.isNull("frozen"))return unavailable("Actual reviewed source course had no learnable selected-reference support")
            val envelope=JSONObject().put("schema",SCHEMA).put("job",g.job).put("profile",profile).put("requestPin",pin)
                .put("grantPin",NexusNativeAcquisitionJobs.grantPin(g)).put("frozenReceipt",result.getString("receiptJson"))
                .put("sourceRoots",roots).put("constructionAudit",audit)
            NexusPhoneReview.save(file(c,g.job,"frozen.signed"),envelope)
            state.put("state","complete");save()
            return JSONObject().put("state","complete")
        }
    }
    @Synchronized fun unavailable(c:Context,job:String):Boolean=
        NexusPhoneReview.load(file(c,job,"state.signed"))?.optString("state")=="unavailable"
    fun enqueue(c:Context,hostJob:String){
        val row=NexusNativeAcquisitionJobs.read(c,hostJob)?:return
        val profile=row.optString("targetDerivative")
        if(profile !in setOf("E01","E02")||!NexusArtworkLearning.enabled(c,profile))return
        val work=OneTimeWorkRequestBuilder<NexusArtworkLocalizerConstructionWorker>()
            .setInputData(workDataOf("job" to hostJob)).addTag("nexus-artwork-localizer-profile:$profile")
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true)
                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("artwork-localizer-construction-$hostJob",ExistingWorkPolicy.KEEP,work)
    }
}

class NexusArtworkLocalizerConstructionWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val id=inputData.getString("job")?:return Result.failure()
        return try{
            val row=NexusNativeAcquisitionJobs.read(c,id)?:return Result.success()
            if(row.optString("kind")!="acquisition"||row.optString("mode")=="cancel"||row.optString("targetDerivative") !in setOf("E01","E02"))return Result.success()
            val profile=row.getString("targetDerivative")
            if(!NexusArtworkLearning.enabled(c,profile))return Result.success()
            val opening=NexusNativeAcquisitionJobs.opening(c,row,signal)
            if(NexusArtworkLocalizerConstruction.frozen(c,opening.grant.job)!=null)return Result.success()
            val watch=NexusBackgroundLearningDemand.observe(c,signal)
            try{
                val result=NexusIntegratedExecutables.learningLease(c,profile){
                    NexusNativeAcquisition.operation(c,opening.file,opening.grant,opening.key,opening.dependencies,"subject-localizer",signal)
                }
                if(result.optString("state") in setOf("complete","unavailable"))Result.success()else Result.retry()
            }finally{val reason=watch.reason();watch.close();NexusBackgroundLearningDemand.afterDetached(c,reason)}
        }catch(e:Exception){
            if(signal.isCanceled||NexusResidentBudget.retryablePressure(e)||e.message.orEmpty().startsWith("E_PENDING:"))Result.retry()else Result.failure()
        }
    }
}
