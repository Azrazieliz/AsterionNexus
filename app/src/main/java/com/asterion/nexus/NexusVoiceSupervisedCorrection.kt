package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import android.content.Context
import android.os.CancellationSignal
import java.io.File

/** A newly reviewed original lesson may correct a measured deficiency of
 * the exact currently delivered incumbent. Generated audio is a witness,
 * never pronunciation, identity or waveform teaching truth. */
internal object NexusVoiceSupervisedCorrection {
    const val FIELD="voiceSupervisedCorrection"
    const val POLICY="asterion.voice-supervised-corrective-course/1"
    private val p=NexusCorpusProtocol
    private val groups=mapOf("performance" to listOf(1,2,6),"waveform-flow" to listOf(8))
    data class Schedule(val active:List<Int>,val weights:List<Int>,val steps:Int)
    // One measurement of actual saturation or requested pitch/dynamics can
    // direct an independent course. An acquired observer disagreement alone
    // is not independent proof of a pronunciation/identity defect.
    fun choose(deficiencies:JSONObject):String?{
        val performance=listOf("relative-dynamics","pitched-centre").count{deficiencies.optLong(it,0)>0}
        val waveform=if(deficiencies.optLong("saturation",0)>0)1 else 0
        return when{performance>waveform->"performance";waveform>performance->"waveform-flow";else->null}
    }
    fun schedule(group:String,witness:JSONObject):Schedule{
        require(choose(witness)==group)
        val active=groups.getValue(group)
        val distinct=if(group=="performance")listOf("relative-dynamics","pitched-centre").count{witness.optLong(it,0)>0}else 1
        // The authorized independent example supplies one initial visit per
        // stage and an additional role visit per distinct measured defect.
        // Round up to the exact durable four-step checkpoint cadence, not a
        // permanent training cap or repeated fixed sixteen-step full route.
        val requested=9+active.size*distinct;val steps=(requested+3)/4*4
        val weights=MutableList(9){1};repeat(steps-9){weights[active[it%active.size]]++}
        return Schedule(active,weights,steps)
    }
    private fun source(q:JSONObject)=q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
    fun marker(q:JSONObject):JSONObject?=q.optJSONObject("proposal")?.optJSONObject("architecture")?.optJSONObject("source")?.optJSONObject(FIELD)
    fun selected(q:JSONObject):Schedule?{
        val marker=marker(q)?:return null
        require(q.getString("profile")=="E06"&&marker.keys().asSequence().toSet()==setOf("policy","group","parentRequest","parentCheckpoint","producer","witnessId","witnessReceipt","witnessWave","deficiencies")&&marker.getString("policy")==POLICY)
        require(listOf("parentRequest","parentCheckpoint","producer","witnessReceipt","witnessWave").all{p.sha.matches(marker.getString(it))}&&p.uuid.matches(marker.getString("witnessId")))
        require(!source(q).has("acousticInitialization")&&!q.getJSONObject("authority").has("adapterFocus")&&!q.getJSONObject("authority").has("refinementFocus"))
        val deficiencies=marker.getJSONObject("deficiencies");require(deficiencies.keys().asSequence().all{deficiencies.getLong(it)>0})
        return schedule(marker.getString("group"),deficiencies)
    }
    private fun apply(q:JSONObject,marker:JSONObject){
        source(q).put(FIELD,p.copy(marker))
        val course=checkNotNull(selected(q));val plan=q.getJSONObject("proposal").getJSONObject("acquisition")
        plan.put("steps",course.steps)
        val stages=plan.getJSONArray("stages");require(stages.length()==course.weights.size)
        course.weights.forEachIndexed{i,w->stages.getJSONObject(i).put("weight",w)}
    }
    private fun roots(q:JSONObject):Set<String>{val a=q.getJSONObject("authority").getJSONArray("originals");return (0 until a.length()).map(a::getString).toSet()}
    private fun exactTeacher(q:JSONObject,parent:JSONObject,group:String):Boolean{
        val arch=q.getJSONObject("proposal").getJSONObject("architecture");val old=parent.getJSONObject("proposal").getJSONObject("architecture")
        if(NexusVoiceTopologyTransition.target(q)==null||NexusVoiceTopologyTransition.target(q)!=NexusVoiceTopologyTransition.target(parent)||
            !listOf("programs","parameters","boundaries","limits").all{p.canonical(arch.get(it))==p.canonical(old.get(it))})return false
        val catalog=source(q).getJSONObject("ownedAssets").getJSONObject("initialVoice").getJSONObject("observations")
        val samples=q.getJSONArray("samples");val stage=if(group=="performance")6 else 8
        val evidence=samples.getJSONObject(stage).getJSONArray("evidence");if(evidence.length()!=1)return false
        val label=evidence.getString(0);val raw=catalog.optString(label);if(raw.isBlank()||p.digest(raw)!=label)return false
        val doc=JSONObject(raw);val expected=if(group=="performance")"asterion.voice-performance-source/1" else "asterion.voice-flow-source/1"
        val audio=doc.optString("waveSha256");val prior=roots(parent)
        if(groups.getValue(group).any{i->val refs=samples.getJSONObject(i).getJSONArray("evidence");(0 until refs.length()).any{refs.getString(it) in prior}})return false
        return doc.optString("schema")==expected&&audio in roots(q)&&label !in prior&&audio !in prior
    }
    /** New enrollment only. Exact immutable output receipt is checked once;
     * the signed request pins the decision on every continuation. */
    fun bind(c:Context,q:JSONObject,signed:JSONObject?,parent:JSONObject?,signal:CancellationSignal){
        if(signed!=null){marker(signed)?.let{apply(q,it)};return}
        if(parent==null||source(q).has("acousticInitialization")||q.getJSONObject("authority").has("adapterFocus")||
            NexusIntegratedExecutables.focus(c,"E06")!=null||NexusIntegratedExecutables.expansion(c,"E06")!=null)return
        val incumbent=NexusIntegratedExecutables.architectureOrigin(c,"E06")?:return
        val learned=NexusIntegratedExecutables.acquisition(c,"E06")?:return
        if(!learned.optBoolean("complete")||learned.optString("requestSha256")!=incumbent.journal.optString("requestSha256")||
            learned.optString("checkpointSha256")!=incumbent.journal.optString("checkpointSha256")||parent.optString("job")!=learned.optString("job"))return
        // Only the newest actual delivered result of this exact producer.
        // Scan metadata, not media; verify and measure the single selected WAV.
        var newest:NexusIntegratedResults.Saved?=null;var folder:File?=null
        NexusIntegratedResults.visitReceipts(c){dir->signal.throwIfCanceled()
            val rows=try{NexusIntegratedResults.receiptRows(dir)}catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){emptyList()}
            rows.filter{it.profile=="E06"&&it.mime=="audio/wav"&&it.producer==incumbent.baselineSha256}.forEach{row->
                val old=newest;if(old==null||row.created>old.created||row.created==old.created&&row.id>old.id){newest=row;folder=dir}
            }
        }
        val result=newest?:return;val dir=checkNotNull(folder)
        val receipt=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(File(dir,"receipt.json").readBytes()))
        val feedback=try{
            // A feature-cache hit is not permission to use changed media.
            NexusIntegratedResults.evolutionReceipt(c,result.id,receipt,signal)
            NexusVoiceLabFeatures.observe(c,result,receipt,File(dir,result.file),signal).getJSONObject("delivery").getJSONObject("deficiencies")
        }
            catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();return}
        val group=choose(feedback)?:return
        if(!exactTeacher(q,parent,group))return
        val witness=JSONObject().put("policy",POLICY).put("group",group).put("parentRequest",learned.getString("requestSha256"))
            .put("parentCheckpoint",learned.getString("checkpointSha256")).put("producer",result.producer).put("witnessId",result.id)
            .put("witnessReceipt",receipt).put("witnessWave",result.sha).put("deficiencies",feedback)
        apply(q,witness)
    }
}
