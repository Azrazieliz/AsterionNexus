package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable

/** Ordinary visual work comes only from the dual-approved native readback of
 * the held exact Knowledge. Manual and reviewed workspaces are separate. */
internal object NexusSignedVisualTask {
    private val p=NexusCorpusProtocol
    private val files=NexusKnowledgeFiles
    private val pinFields=listOf("profile","namespace","revision","sha256","bytes","manifestChunk")
    private fun pin(row:JSONObject)=JSONObject().also{v->pinFields.forEach{v.put(it,row.get(it))}}
    private fun receiver(binding:NexusPrivateReviewSource.Binding)=JSONObject()
        .put("profile",binding.profile).put("namespace",binding.namespace)
        .put("revision",binding.revision).put("sha256",binding.sha)
    internal fun profiles(profile:String)=when(profile){
        "E01","E02"->setOf("K01","K02","K03","K04")
        "E03"->setOf("K02","K03","K04")
        else->error("Unsupported visual tool")
    }

    internal data class Approval(val identity:JSONObject,val input:JSONObject,val sources:JSONArray)

    /** Check the identity of a genuine native readback, not in lieu of it. */
    internal fun readback(result:JSONObject,carrier:JSONObject,receiver:JSONObject,project:String?):Approval{
        require(result.get("schema")=="nexus.signed-task-readback/1"&&p.same(result.getJSONObject("carrier"),carrier))
        val digest=result.getString("taskDigest")
        val task=result.getString("task")
        val body=result.getJSONObject("body")
        val carrierRole=body.getJSONObject("carrier")
        val issuer=body.getString("issuer")
        require(p.sha.matches(digest)&&p.uuid.matches(issuer)&&issuer!=carrier.get("namespace")&&issuer!=receiver.get("namespace")&&
            body.get("schema")=="nexus.signed-task/1"&&body.get("purpose")=="run"&&body.get("project")==project.orEmpty()&&
            p.same(body.getJSONObject("receiver"),receiver)&&task.startsWith(carrier.getString("namespace")+":")&&
            carrierRole.get("object")==task&&carrierRole.get("namespace")==carrier.get("namespace")&&carrierRole.get("profile")==carrier.get("profile"))
        val sources=body.getJSONArray("sources")
        return Approval(JSONObject().put("schema","nexus.retained-signed-task/1").put("task",task)
            .put("taskDigest",digest).put("carrier",carrier).put("receiver",receiver).put("project",project.orEmpty())
            .put("issuer",issuer).put("sources",sources),body.getJSONObject("request"),sources)
    }

    internal fun checkConditioning(signed:JSONArray,actual:JSONArray){
        require(signed.length()==actual.length()){"The resolved Knowledge includes an unsigned reference."}
        for(i in 0 until signed.length()){
            val expected=signed.getJSONObject(i)
            val actualRow=actual.getJSONObject(i)
            require(expected.get("role")=="conditioning"&&pinFields.filterNot{it=="bytes"}.all{expected.get(it)==actualRow.get(it)}){
                "The resolved Knowledge differs from the signed references."
            }
        }
    }

    private fun current(c:Context,pin:NexusPrivateReviewSource.Binding):String{
        require(NexusControlAssetWork.general(c,pin.profile)==pin)
        NexusMeasuredProduction.current(c,pin,null)
        return p.digest(NexusIntegratedExecutables.retained(c,pin).admission.trust)
    }
    private fun request(pin:NexusPrivateReviewSource.Binding,project:String?,carrier:JSONObject)=
        JSONObject().put("method","nexusSignedTask").put("expected",pin.revision)
            .put("project",project.orEmpty()).put("carrier",carrier)

    internal class ReferencesUnavailable : IllegalStateException("The task’s approved Knowledge references are not available.")

    private fun references(c:Context,binding:NexusPrivateReviewSource.Binding,approval:Approval,
                           signal:CancellationSignal):List<JSONObject>{
        return (0 until approval.sources.length()).map{i->
            signal.throwIfCanceled()
            val exact=approval.sources.getJSONObject(i)
            val row=files.resolve(c,exact.getString("namespace"),exact.getString("sha256"))
            if(exact.get("role")!="conditioning"||!p.same(pin(row),pin(exact))||!NexusVisualKnowledge.accepts(row,binding.profile))
                throw ReferencesUnavailable()
            if(binding.profile!="E03")files.requireStudySelection(c,row)
            row
        }
    }

    class Ready internal constructor(private val stage:NexusSignedCarrierStage, private val binding:NexusPrivateReviewSource.Binding,
                                     private val project:String?,private val trust:String,private val approved:Approval):Closeable{
        val revision:String get()=approved.identity.getJSONObject("carrier").getString("revision")
        private val locator=stage.descriptor()
        private val wire=request(binding,project,locator)
        override fun close(){stage.close()}
        private fun checkCurrent(c:Context,signal:CancellationSignal){
            signal.throwIfCanceled()
            stage.requireCurrent(c)
            require(current(c,binding)==trust){"The approved tool changed. Reopen this workspace."}
        }
        private fun recheck(c:Context,signal:CancellationSignal,held:NativePackage?=null):Approval{
            checkCurrent(c,signal)
            fun observe(native:NativePackage)=readback(JSONObject(native.request(wire.toString())),pin(locator),receiver(binding),project)
            val latest=if(held==null)NexusVisualKnowledge.read(c,binding,signal,::observe)else observe(held)
            require(p.same(latest.identity,approved.identity)&&p.same(latest.input,approved.input)){
                "The signed task changed. Choose Knowledge again."
            }
            return latest
        }
        fun run(c:Context,signal:CancellationSignal,progress:(String)->Unit):NexusIntegratedResults.Saved =
            NexusIntegratedExecutables.learningLease(c,binding.profile){
                progress("Checking the chosen Knowledge…")
                val approval=recheck(c,signal)
                val input=approval.input
                val sources=references(c,binding,approval,signal)
                if(binding.profile=="E03"){
                    // A signed task can narrow the request, but cannot quietly
                    // discard the active producer's approved Knowledge mix.
                    val activeMix=NexusIntegratedExecutables.productionKnowledge(c,binding)
                    if(activeMix!=null&&activeMix.keys().asSequence().any{key->
                        sources.none{NexusJointActivation.key(it)==key&&it.getString("sha256")==activeMix.getString(key)}
                    })throw ReferencesUnavailable()
                    val locations=JSONArray()
                    for(row in sources){
                        require(row.optString("project").let{it.isEmpty()||it==project.orEmpty()}){"A signed Geometry source belongs to another project."}
                        val exact=files.binding(row)
                        locations.put(JSONObject().put("namespace",exact.namespace).put("path",files.file(c,exact).path))
                    }
                    NexusPhoneBudget.ready(c,signal)
                    progress("Building the model with the signed Knowledge…")
                    val q=p.copy(wire).put("method","nexusRunSignedGeometry").put("taskDigest",approval.identity.getString("taskDigest"))
                    if(locations.length()>0)q.put("sourceFiles",locations)
                    return@learningLease NexusVisualKnowledge.read(c,binding,signal){native->
                        val response=JSONObject(native.request(q.toString()))
                        checkCurrent(c,signal)
                        sources.forEach{row->files.file(c,files.binding(row))}
                        val latestMix=NexusIntegratedExecutables.productionKnowledge(c,binding)
                        require((activeMix==null)==(latestMix==null)&&p.same(activeMix?:JSONObject(),latestMix?:JSONObject())&&
                            p.same(response.getJSONObject("signedTask"),approval.identity))
                        val consumed=response.getString("signedKnowledgeDigest").also{require(p.sha.matches(it))}
                        val instruction=JSONObject().put("brief",input.getString("instruction")).put("argument",input.getString("construction"))
                        response.put("geometryRequest",JSONObject().put("schema","nexus.direct-geometry/1")
                            .put("instructionDigest",p.digest(instruction)).put("knowledgeDigest",consumed)
                            .put("zeroSeed",true).put("producer",binding.sha).put("revision",binding.revision))
                        NexusIntegratedResults.retainMeasuredGeometry(c,binding,native,response,signal,
                            NexusIntegratedResults.Delivery(binding,project))
                    }
                }
                val width=input.getInt("width")
                val height=input.getInt("height")
                NexusCanvasCapacity.pixels(width,height)
                val plan=if(width>4096||height>4096)
                    NexusCanvasCapacity.Plan(NexusCanvasCapacity.inspect(c,binding,signal),width,height,false)else null
                checkCurrent(c,signal)
                var saved:NexusIntegratedResults.Saved?=null
                NexusProgressiveCanvas.run(c,binding,input.getString("instruction"),width,height,input.getString("seed"),
                    sources,null,null,signal,approved=plan,project=project,signedTask=approval.identity,
                    checkSignedConditioning={checkConditioning(approval.sources,it)},checkSignedTask={native->
                        sources.forEach{files.requireStudySelection(c,it)}
                        recheck(c,signal,native)
                    },onSaved={saved=it},progress=progress)
                checkNotNull(saved){"The verified image was not retained."}
            }
    }

    fun prepare(c:Context,binding:NexusPrivateReviewSource.Binding,project:String?,uri:Uri,signal:CancellationSignal):Ready=
        prepare(c,binding,project,signal){NexusSignedCarrierStage.stage(c,uri,binding,profiles(binding.profile),signal)}

    fun prepare(c:Context,binding:NexusPrivateReviewSource.Binding,project:String?,
                choice:NexusSignedCarrierStage.RetainedChoice,signal:CancellationSignal):Ready=
        prepare(c,binding,project,signal){
            NexusSignedCarrierStage.fromRetained(c,choice,binding,project.orEmpty(),profiles(binding.profile),signal)
        }

    private fun prepare(c:Context,binding:NexusPrivateReviewSource.Binding,project:String?,signal:CancellationSignal,
                        acquire:()->NexusSignedCarrierStage):Ready{
        require(binding.kind=="integrated")
        val trust=current(c,binding)
        val stage=acquire()
        return try{
            stage.requireCurrent(c)
            val locator=stage.descriptor()
            val wire=request(binding,project,locator)
            val approved=NexusVisualKnowledge.read(c,binding,signal){native->
                readback(JSONObject(native.request(wire.toString())),pin(locator),receiver(binding),project)
            }
            stage.requireCurrent(c)
            require(current(c,binding)==trust)
            references(c,binding,approved,signal)
            signal.throwIfCanceled()
            Ready(stage,binding,project,trust,approved)
        }catch(failure:Throwable){
            try{stage.close()}catch(cleanup:Throwable){failure.addSuppressed(cleanup)}
            throw failure
        }
    }
}
