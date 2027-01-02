package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import org.asterion.runtime.NexusCorpusClient
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.ceil

/** Actual private E04 producer evaluated against independently authored
 * local motion. No future source animation bytes are passed to the producer. */
internal object NexusAnimationLabTrial {
    private val p=NexusCorpusProtocol
    private fun sha(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun directory(c:Context,job:String)=File(c.noBackupFilesDir.canonicalFile,"nexus-animation-lab-tests").also{
        require(p.sha.matches(job)&&it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    private fun receipt(c:Context,job:String,source:String,role:String)=AtomicFile(File(directory(c,job),p.digest("$job:$source:$role")+".signed"))
    data class Result(val proof:JSONObject,val output:File?)
    private fun exactOriginal(c:Context,g:NexusNativeAcquisition.Grant,population:JSONObject,role:String,signal:CancellationSignal):Pair<JSONObject,File>{
        require(role in setOf("construction","development","sealed"))
        val binding=if(role=="construction")g.bindings.getJSONObject("animation")else g.evaluationBindings.getJSONObject(role).getJSONObject("animation")
        val job=checkNotNull(NexusNativePreparation.read(c,binding.getString("jobId")))
        require(job.getJSONObject("animationLabPopulation").let{p.same(it,population)})
        require(NexusNativePreparation.requireLiveConnection(c,job,true).kind=="registry-all")
        return NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            val inventory=binding.getString("inventoryId");val snapshot=binding.getString("snapshotId")
            val observed=store.requireObservedAdmission(client,inventory,snapshot)
            require(observed.getString("digest")==binding.getString("selectionDigest")&&observed.getString("revision")==binding.getString("snapshotRevision")&&
                observed.getLong("count")==binding.getLong("selectionCount")&&observed.getJSONObject("artworkPartition").getString("role")==role)
            val count=binding.getLong("selectionCount");require(count>0)
            // A stable authored exercise, rather than a different random
            // example every candidate. Prior is compared on the same target.
            val start=p.digest(binding.getString("selectionDigest")+role).take(15).toLong(16)%count
            val rows=population.getJSONArray("items");val allowed=(0 until rows.length()).map{rows.getJSONObject(it)}.associateBy{it.getString("sha256")}
            var selected:Triple<Long,JSONObject,JSONObject>?=null;var offset=0L
            // Prefer a real independently authored named public target in
            // its reserved arm. Unnamed tracks remain numerical evidence.
            var publicSelected:Triple<Long,JSONObject,JSONObject>?=null
            while(offset<count&&publicSelected==null){signal.throwIfCanceled();val ordinal=(start+offset)%count
                val asset=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0)
                val source=checkNotNull(allowed[asset.getString("originalSha256")])
                require(asset.getString("mime")==NexusGeometryRetained.MIME)
                when(source.getString("source")){
                    "authored-independent-exercise"->if(selected==null)selected=Triple(ordinal,asset,source)
                    "independent-public-animation-original"->if(source.optBoolean("authoredActionAvailable"))publicSelected=Triple(ordinal,asset,source)
                    else->require(role=="construction"){"A generated exercise cannot enter an independent development or sealed population"}
                }
                offset++
            }
            val (ordinal,asset,source)=checkNotNull(publicSelected?:selected){"No independent authored action exercise in the exact selected population"}
            val registry=NexusRegistry(c);val kind=if(source.getString("source")=="independent-public-animation-original")NexusNeutralAnimationDataset.KIND else NexusAnimationLabDataset.KIND
            val item=checkNotNull(registry.findSourceIdentity(kind,"device",source.getString("sourceKey")))
            require(item.sha256==source.getString("sha256")&&item.length==asset.getLong("originalBytes")&&registry.verifyOriginal(item))
            p.copy(source).put("selectionDigest",binding.getString("selectionDigest")).put("partition",role).put("ordinal",ordinal) to registry.original(item)
        }}
    }
    fun evaluate(c:Context,candidate:String,g:NexusNativeAcquisition.Grant,population:JSONObject,role:String,signal:CancellationSignal):Result{
        val (source,original)=exactOriginal(c,g,population,role,signal)
        val key=source.getString("sha256");val record=receipt(c,candidate,key,role)
        val output=File(directory(c,candidate),p.digest("$candidate:$key:$role")+".glb")
        NexusPhoneReview.load(record)?.let{cached->
            require(cached.getString("sourceSha256")==key&&cached.getString("partition")==role&&cached.getString("candidateJob")==candidate)
            if(!cached.optBoolean("actualExecution"))return Result(cached,null)
            require(output.isFile&&output.length()==cached.getLong("outputBytes")&&sha(output.readBytes())==cached.getString("outputSha256"))
            return Result(cached,output)
        }
        val expected=NexusAnimationLabModels.observe(original.readBytes(),normalizeAuthoredSource=source.getString("source")=="independent-public-animation-original")
        require(expected.action==source.getString("action")&&expected.action.isNotBlank())
        val rest=NexusAnimationLabDataset.restFile(c,source,signal);val restRaw=rest.readBytes()
        val parsed=NexusAnimationLabModels.reopen(restRaw);require(!parsed.document.has("animations"))
        val restSha=sha(restRaw)
        val opening=NexusArtworkPrivateReview.open(c,candidate,signal);require(opening.pin.profile=="E04")
        val fps=24;val frames=Math.addExact(ceil(expected.duration*fps).toInt(),1)
        val proof=JSONObject().put("schema","nexus.e04-independent-spatial-lab-trial/1").put("candidateJob",candidate)
            .put("candidateRevision",opening.pin.revision).put("sourceSha256",key).put("sourceWork",source.getString("work"))
            .put("selectionDigest",source.getString("selectionDigest")).put("partition",role).put("restSha256",restSha)
            .put("authoredInstruction",expected.action).put("futureSourceAnimationBytesProvided",false).put("artisticAcceptance",false)
        signal.throwIfCanceled()
        if(output.exists())require(output.delete())
        try{
            fun invoke(q:JSONObject,destination:File?=null):JSONObject=NexusArtworkPrivateReview.read(c,opening,signal){native->
                ParcelFileDescriptor.open(rest,ParcelFileDescriptor.MODE_READ_ONLY).use{fd->
                    q.put("method","nativeAnimationSequence").put("expected",opening.pin.revision).put("sourceFd",fd.fd)
                        .put("sourceSha256",restSha).put("sourceBytes",rest.length())
                    if(destination==null)JSONObject(native.request(q.toString()))
                    else ParcelFileDescriptor.open(destination,ParcelFileDescriptor.MODE_READ_WRITE).use{out->JSONObject(native.request(q.put("destinationFd",out.fd).toString()))}
                }
            }
            val plan=invoke(JSONObject().put("mode","general-rig-learned-motion").put("instruction",expected.action).put("loop",false))
            require(!plan.getBoolean("rasterIkUsed")&&plan.getString("sourceSha256")==restSha)
            require(output.createNewFile())
            val produced=invoke(JSONObject().put("mode","general-rig-build").put("motionRules",JSONArray()).put("frames",frames).put("fps",fps)
                .put("loop",false).put("generatedReflectedCycle",false).put("directLearnedMotion",plan),output)
            require(produced.getBoolean("sourceUnchanged")&&!produced.getBoolean("qualityAccepted")&&produced.getLong("bytes")==output.length())
            val actualRaw=output.readBytes();require(sha(actualRaw)==produced.getString("sha256"))
            val actual=NexusAnimationLabModels.observe(actualRaw,last=true)
            val metrics=NexusAnimationLabModels.compare(expected,actual,parsed)
            val motion=produced.getJSONObject("witness").getJSONObject("motion")
            val correct=metrics.getBoolean("motionImprovesOnRest")&&abs(metrics.getDouble("actualDuration")-expected.duration)<=1.0/fps+1e-6&&
                motion.optBoolean("sourceBoundDirectLearnedLocalRotations")&&motion.optBoolean("sourceBoundDirectLearnedLocalTranslations")&&
                motion.optInt("actualCheckedSkinSamples")==frames&&motion.optBoolean("originalGeometryMaterialAndBindPreserved")
            proof.put("actualExecution",true).put("qualifiedLocalMotionImprovement",correct).put("metrics",metrics).put("motionWitness",motion)
                .put("outputSha256",produced.getString("sha256")).put("outputBytes",output.length())
            NexusPhoneReview.save(record,proof);return Result(proof,output)
        }catch(e:android.os.OperationCanceledException){if(output.exists())output.delete();throw e}
        catch(e:Exception){
            if(output.exists())output.delete()
            val detail=generateSequence<Throwable>(e){it.cause}.mapNotNull{it.message}.joinToString(" | ")
            if(!detail.contains("E_EVIDENCE:")&&!detail.contains("E_CAPABILITY:"))throw e
            proof.put("actualExecution",false).put("qualifiedLocalMotionImprovement",false).put("reason",detail.take(1000))
            NexusPhoneReview.save(record,proof);return Result(proof,null)
        }
    }
}
