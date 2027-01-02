package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** Authentic local exercise originals, independently readable and grouped
 * by whole authored work. No arbitrary unverified E04 output is a lesson. */
internal object NexusAnimationLabDataset {
    private val p=NexusCorpusProtocol
    const val KIND="nexus-animation-laboratory"
    const val VERSION=2
    internal fun version(approval:JSONObject)=if(approval.optString(NexusNeutralAnimationDataset.APPROVAL)==NexusNeutralAnimationDataset.SHA)VERSION else 1
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-animation-lab-exercises").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    private fun proof(c:Context,family:String)=AtomicFile(File(root(c),"exercise-"+family+".signed"))
    private fun sha(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun rest(c:Context,family:String)=File(root(c),"rest-"+family+".glb")
    fun restFile(c:Context,row:JSONObject,signal:CancellationSignal):File{
        if(row.optString("source")=="independent-public-animation-original")return NexusNeutralAnimationDataset.restFile(c,row,signal)
        val family=row.getString("family");require(family in NexusGeometryLabModels.families)
        val saved=checkNotNull(NexusPhoneReview.load(proof(c,family)));require(saved.getString("originalSha256")==row.getString("originalSha256"))
        val file=rest(c,family);require(file.isFile&&file.length()==saved.getLong("restBytes"))
        signal.throwIfCanceled();require(sha(file.readBytes())==saved.getString("restSha256"));return file
    }
    internal fun matchesExact(c:Context,population:JSONObject):Boolean{
        if(population.optString("schema")!="nexus.animation-lab-population/1"||population.optInt("curriculumVersion")!=VERSION||!p.sha.matches(population.optString("approval")))return false
        val rows=population.getJSONArray("items");val sources=NexusNeutralAnimationDataset.sources(c).associateBy{it.model.sha}
        val locations=hashSetOf<Long>();val seen=hashSetOf<String>();val public=hashSetOf<String>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val sha=row.getString("sha256");val location=row.getLong("location")
            if(!p.sha.matches(sha)||!seen.add(sha)||location<=0||!locations.add(location)||row.getLong("bytes")<=0||
                row.getString("mime")!=NexusGeometryRetained.MIME||!p.sha.matches(row.getString("test"))||row.getString("work").isBlank())return false
            when(row.getString("source")){
                "authored-independent-exercise","verified-own-output"->if(row.getString("sourceKind")!=KIND)return false
                "independent-public-animation-original"->{val source=sources[sha]?:return false
                    if(row.getString("sourceKind")!=NexusNeutralAnimationDataset.KIND||row.getLong("bytes")!=source.model.bytes||
                        row.getString("work")!=source.workGroup()||row.getString("family")!=source.familyGroup()||!p.same(row.getJSONObject("descriptor"),source.wire)||
                        row.optBoolean("personalPreferenceObserved",true)||!public.add(sha))return false}
                else->return false
            }
        }
        return public==sources.keys
    }
    fun prepare(c:Context,approval:JSONObject,signal:CancellationSignal):JSONObject{
        require(approval.getString("profile")=="E04"&&approval.getString("source")=="local-self-laboratory")
        val rights=p.digest(approval);val registry=NexusRegistry(c);val items=JSONArray()
        for(family in NexusGeometryLabModels.families){
            signal.throwIfCanceled()
            val cached=NexusPhoneReview.load(proof(c,family))
            val retained=cached?.let{r->registry.findSourceIdentity(KIND,"device",r.getString("sourceKey"))?.let{item->
                require(item.sha256==r.getString("originalSha256")&&item.length==r.getLong("bytes")&&registry.verifyOriginal(item))
                restFile(c,r,signal);item to r
            }}
            val (item,witness)=retained?:run{
                val model=NexusAnimationLabModels.build(family,signal::throwIfCanceled);val observed=NexusAnimationLabModels.observe(model.animated)
                require(observed.action==model.action&&observed.channels.size==model.channels&&kotlin.math.abs(observed.duration-model.seconds)<1e-5&&
                    observed.channels.any{it.path=="translation"}&&observed.channels.any{it.path=="rotation"})
                val srcSha=sha(model.animated);val key="authored-animation/1/$family/$srcSha"
                val item=registry.findSourceIdentity(KIND,"device",key)?:model.animated.inputStream().use{
                    registry.ingest(it,"Training animation · $family.glb",NexusGeometryRetained.MIME,KIND,"device",key,model.animated.size.toLong(),srcSha)}
                val original=registry.original(item);require(registry.verifyOriginal(item))
                NexusGeometryRetained.checkGlb(original,item.length,signal::throwIfCanceled)
                val surface=RandomAccessFile(original,"r").use{r->NexusGeometryTrialObservation.inspect(r.channel.map(FileChannel.MapMode.READ_ONLY,0,r.length()),
                    signal::throwIfCanceled,item.length,minOf(item.length,NexusJournalWire.residentLimit(8).toLong()))}
                require(NexusGeometryLabDataset.structurallySound(surface)&&surface.getInt("riggedPrimitives")>0)
                val rest=rest(c,family);val file=AtomicFile(rest);val out=file.startWrite()
                // The held-out predictor receives this exact unanimated
                // independent rest source, never future source key bytes.
                try{out.write(model.rest);file.finishWrite(out)}catch(e:Throwable){file.failWrite(out);throw e}
                val r=JSONObject().put("family",family).put("action",model.action).put("seconds",observed.duration)
                    .put("sourceKey",key).put("originalSha256",srcSha).put("bytes",item.length).put("restSha256",sha(model.rest)).put("restBytes",model.rest.size)
                    .put("independentStructuralObservation",surface).put("actualIndependentKeyReadback",true).put("channels",observed.channels.size)
                NexusPhoneReview.save(proof(c,family),r);item to r
            }
            val work="analytic-animation-family:$family";val test=p.digest(witness)
            NexusCorpusEvidence.retainLaboratoryAnimation(c,item,work,test,rights,"authored-independent-exercise",signal)
            items.put(JSONObject().put("sha256",item.sha256).put("work",work).put("test",test).put("location",item.locationId)
                .put("source","authored-independent-exercise").put("family",family).put("sourceKey",witness.getString("sourceKey"))
                .put("originalSha256",item.sha256).put("action",witness.getString("action")).put("seconds",witness.getDouble("seconds"))
                .put("bytes",item.length).put("mime",item.mime).put("sourceKind",item.sourceKind))
        }
        // Only a previously evaluated construction output with exact source
        // binding is reused. No development/sealed exercise output can enter.
        for(file in root(c).listFiles().orEmpty().filter{it.name.startsWith("own-")&&it.name.endsWith(".signed")}){
            signal.throwIfCanceled();val witness=NexusPhoneReview.load(AtomicFile(file))?:continue
            require(witness.getString("origin")=="verified-own-output"&&witness.getJSONObject("trial").getString("partition")=="construction")
            val source=(0 until items.length()).map{items.getJSONObject(it)}.firstOrNull{it.getString("sha256")==witness.getString("sourceSha256")}?:continue
            val item=registry.findSourceIdentity(KIND,"device",witness.getString("sourceKey"))?:continue
            require(item.sha256==witness.getString("outputSha256")&&item.length==witness.getLong("bytes")&&registry.verifyOriginal(item))
            val test=p.digest(witness);val work=source.getString("work")
            NexusCorpusEvidence.retainLaboratoryAnimation(c,item,work,test,rights,"verified-own-output",signal)
            items.put(JSONObject().put("sha256",item.sha256).put("work",work).put("test",test).put("location",item.locationId)
                .put("source","verified-own-output").put("family",source.getString("family")).put("sourceKey",witness.getString("sourceKey"))
                .put("action",source.getString("action")).put("seconds",source.getDouble("seconds"))
                .put("bytes",item.length).put("mime",item.mime).put("sourceKind",item.sourceKind))
        }
        if(version(approval)==VERSION){
            val exact=NexusNeutralAnimationDataset.prepare(c,approval,signal)
            val bySha=(0 until items.length()).associate{items.getJSONObject(it).getString("sha256") to items.getJSONObject(it)}.toMutableMap()
            for(row in exact)bySha[row.getString("sha256")]=row
            return JSONObject().put("schema","nexus.animation-lab-population/1").put("curriculumVersion",VERSION).put("approval",rights)
                .put("items",JSONArray(bySha.values))
        }
        return JSONObject().put("schema","nexus.animation-lab-population/1").put("curriculumVersion",1).put("approval",rights).put("items",items)
    }
    /** A new generated construction example must meet its exact independently
     * authored target within a tight measured reconstruction tolerance;
     * broad artistic acceptance is never inferred. Keep only the best known
     * verified self-output per source work, without removing prior bytes. */
    fun retainOwnOutput(c:Context,result:NexusAnimationLabTrial.Result,population:JSONObject,approval:JSONObject,signal:CancellationSignal):Boolean{
        val trial=result.proof;val file=result.output?:return false
        if(trial.optString("partition")!="construction"||!trial.optBoolean("actualExecution")||!trial.optBoolean("qualifiedLocalMotionImprovement"))return false
        val metrics=trial.getJSONObject("metrics");val error=metrics.getDouble("motionError")
        if(error>minOf(1e-4,metrics.getDouble("stillRestError")*.01))return false
        val rows=population.getJSONArray("items");val source=(0 until rows.length()).map{rows.getJSONObject(it)}.singleOrNull{
            it.getString("sha256")==trial.getString("sourceSha256")&&it.getString("source")=="authored-independent-exercise"}?:return false
        val family=source.getString("family");require(family in NexusGeometryLabModels.families)
        val record=AtomicFile(File(root(c),"own-$family.signed"));val previous=NexusPhoneReview.load(record)
        if(previous!=null&&previous.getJSONObject("trial").getJSONObject("metrics").getDouble("motionError")<=error)return false
        val raw=file.readBytes();require(sha(raw)==trial.getString("outputSha256")&&raw.size.toLong()==trial.getLong("outputBytes"))
        val bound=NexusAnimationLabModels.bindVerifiedAction(raw,source.getString("action"));val digest=sha(bound)
        if(digest==source.getString("sha256"))return false
        val key="verified-animation/1/$family/$digest";val registry=NexusRegistry(c)
        val item=registry.findSourceIdentity(KIND,"device",key)?:bound.inputStream().use{
            registry.ingest(it,"Verified local Animation · $family.glb",NexusGeometryRetained.MIME,KIND,"device",key,bound.size.toLong(),digest)}
        require(item.sha256==digest&&registry.verifyOriginal(item))
        val witness=JSONObject().put("origin","verified-own-output").put("sourceSha256",source.getString("sha256"))
            .put("outputSha256",digest).put("sourceKey",key).put("bytes",item.length).put("trial",trial)
        val rights=p.digest(approval);NexusCorpusEvidence.retainLaboratoryAnimation(c,item,source.getString("work"),p.digest(witness),rights,"verified-own-output",signal)
        NexusPhoneReview.save(record,witness);return true
    }

    /** True only for a newly enrolled independently checked work, including
     * recovery after storing the actual output but before the next round.
     * Better versions of work already in this training population are
     * retained but do not automatically spend a second course on it. */
    fun freshVerifiedOwnWork(c:Context,result:NexusAnimationLabTrial.Result,population:JSONObject):Boolean{
        val trial=result.proof
        if(trial.optString("partition")!="construction"||!trial.optBoolean("actualExecution")||!trial.optBoolean("qualifiedLocalMotionImprovement"))return false
        val items=population.getJSONArray("items")
        val rows=(0 until items.length()).map(items::getJSONObject)
        val original=rows.singleOrNull{it.getString("sha256")==trial.optString("sourceSha256")&&it.getString("source")=="authored-independent-exercise"}?:return false
        if(rows.any{it.getString("work")==original.getString("work")&&it.getString("source")=="verified-own-output"})return false
        val family=original.getString("family");require(family in NexusGeometryLabModels.families)
        val stored=NexusPhoneReview.load(AtomicFile(File(root(c),"own-$family.signed")))?:return false
        return stored.optString("origin")=="verified-own-output"&&stored.optString("sourceSha256")==original.getString("sha256")&&
            stored.optJSONObject("trial")?.let{p.same(it,trial)}==true
    }

}
