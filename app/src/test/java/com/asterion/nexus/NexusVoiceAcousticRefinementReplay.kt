package com.asterion.nexus

import org.json.JSONObject
import org.asterion.runtime.InitialAcquisition
import java.io.File
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/** Host-only numerical optimizer regression. Inputs are scalar test
 * observations, never a vocal or musical recording and never a rendered
 * artifact. Two exact signed batches verify all inherited native moments. */
object NexusVoiceAcousticRefinementReplay {
    private val p=NexusCorpusProtocol
    private fun hash(bytes:ByteArray)=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
    private data class Result(val request:ByteArray,val requestSignature:ByteArray,val checkpoint:ByteArray,
                              val checkpointSignature:ByteArray,val root:File,val topology:String,val job:String)
    @JvmStatic fun main(args:Array<String>){
        require(args.contentEquals(arrayOf("--numeric-component-jni")))
        val keys=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        fun sign(raw:ByteArray)=Signature.getInstance("SHA256withECDSA").run{initSign(keys.private);update(raw);sign()}
        val temp=Files.createTempDirectory("e06-acoustic-numerical-refinement").toFile().canonicalFile
        try{
            fun run(label:String,parent:Result?):Result{
                val job=UUID.randomUUID().toString();val original=p.digest("numerical-test-observations:$label")
                val course=NexusCreatorCurriculum(job,"E06",p.digest("test:$label"),1)
                val frames=if(parent==null)520L else 48000L
                val projection=JSONObject().put("originalSha256",original).put("observedFrames",frames).put("observedRate",48000)
                    .put("sourceFrames",frames).put("sourceRate",48000).put("decodedSha256",original)
                // Nonconstant scalar observations make the regression check
                // real gradient updates. No audio encoder or artifact is run.
                course.add(original){count,emit->course.voiceObserved(original,frames,projection,count,{},
                    { i->((i%31).toFloat()-15f)/(if(label=="first")32f else 40f) },emit)}
                val request=course.request();val topology=NexusCreatorTraining.acousticTopology(request)
                if(parent!=null){require(topology!=parent.topology)
                    request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                        .put("componentAcousticParent",JSONObject().put("job",parent.job).put("requestSha256",hash(parent.request))
                            .put("checkpointSha256",hash(parent.checkpoint)))}
                val root=File(temp,"nexus-creator-components/$job/spans");require(root.mkdirs())
                val spans=NexusCreatorSpans(root);val stored=spans.stage(request){}
                val wire=p.utf8(p.canonical(stored));val signature=sign(wire)
                var previous:ByteArray?=null;var priorSignature:ByteArray?=null
                for(step in 4..16 step 4){
                    spans.recheck(stored)
                    val raw=if(parent==null)InitialAcquisition.advanceStored(wire,signature,previous,priorSignature,keys.public,root,NexusCreatorSpans.MAX_BYTES)
                        else InitialAcquisition.advanceRefinedStored(wire,signature,previous,priorSignature,keys.public,root,NexusCreatorSpans.MAX_BYTES,
                            parent.request,parent.requestSignature,parent.checkpoint,parent.checkpointSignature,parent.root)
                    val received=JSONObject(raw.toString(Charsets.UTF_8));NexusCreatorTraining.checkProgress(stored,received,hash(wire),hash(keys.public.encoded),previous?.let{hash(it)},step)
                    previous=raw;priorSignature=sign(raw)
                    InitialAcquisition.verifyStored(wire,signature,previous,priorSignature,keys.public,root,NexusCreatorSpans.MAX_BYTES)
                }
                return Result(wire,signature,checkNotNull(previous),checkNotNull(priorSignature),root,topology,job)
            }
            val first=run("first",null);val second=run("second",first)
            val original=JSONObject(first.checkpoint.toString(Charsets.UTF_8));val refined=JSONObject(second.checkpoint.toString(Charsets.UTF_8))
            val name="parameter/transcription_context.weight"
            val earlier=original.getJSONObject("checkpoint").getJSONObject("parameters").getJSONObject(name)
            val later=refined.getJSONObject("checkpoint").getJSONObject("parameters").getJSONObject(name)
            require(later.getInt("step")>earlier.getInt("step"))
            val base=refined.getJSONObject("refinementBase")
            require(base.getString("checkpointSha256")==hash(first.checkpoint))
            val migration=base.getJSONObject("capacityMigration")
            require(migration.getString("schema")=="asterion.e06-acoustic-codec-window-migration/1"&&
                migration.getJSONArray("previous").toString()=="[256,256]"&&migration.getJSONArray("next").toString()=="[4096,4096]"&&migration.getInt("newLearnedParameters")==0)
            require(refined.getBoolean("complete")&&!refined.getBoolean("packageCreated")&&!refined.getBoolean("qualityVerified"))
            println("Verified two native acoustic optimizer batches across 256 → 4096 measured context and codec frames; exact parent retained and parameter update clock advanced from ${earlier.getInt("step")} to ${later.getInt("step")}.")
        }finally{require(temp.deleteRecursively())}
    }
}
