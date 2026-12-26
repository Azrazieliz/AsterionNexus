package com.asterion.nexus

import android.content.Context
import org.asterion.runtime.InitialAcquisition
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Domain anchors use actual acquired, normalized sequence features at a
 * head's interior, rather than a coincidentally same-shaped tensor. The
 * shared score/performance branches must evolve in every production mirror. */
internal object NexusAudioSpecialistGrowth {
    data class Member(val id:String,val title:String,val profile:String,val parameter:String,
                      val graphs:List<String>,val causal:Boolean)
    val members=listOf(
        Member("sound-form","Long-form musical development","E05","long_form.norm.weight",listOf("long-form-sound"),true),
        Member("sound-score","Shared score and arrangement","E05","structure.norm.weight",
            listOf("sound-structure","audio-flow","audio-continuation","native-conditioning"),true),
        Member("voice-expression","Vocal performance and expression","E06","linguistic.norm.weight",
            listOf("performance","waveform-flow"),false),
        Member("voice-phonology","Phonetic construction","E06","frontend.norm.weight",listOf("phonology"),true),
        Member("voice-singing","Singing and melodic phrasing","E06","voice_score.norm.weight",listOf("singing-score"),true)
    )
    private val p=NexusCorpusProtocol
    private fun anchor(graph:JSONObject,parameter:String):JSONObject {
        val nodes=graph.getJSONArray("nodes")
        val key="parameter/"+parameter
        val found=(0 until nodes.length()).map(nodes::getJSONObject).filter{row->
            row.getString("op")=="rms_norm"&&row.getJSONArray("inputs").optString(1)==key
        }.singleOrNull()?:error("The acquired specialist feature is unavailable.")
        require(found.getJSONArray("shape").length()==3&&graph.getJSONObject("parameters").has(key))
        return found
    }
    fun plan(parent:JSONObject,member:Member,width:Int,depth:Int,heads:Int,id:String=UUID.randomUUID().toString()):JSONObject{
        require(parent.getString("profile")==member.profile&&member in members)
        require(width>0&&depth>=2&&heads>=0&&(heads==0||width%heads==0)&&p.uuid.matches(id))
        val graph=parent.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("programs")
        val stage=parent.getJSONObject("proposal").getJSONObject("acquisition").getJSONArray("stages")
        require((0 until stage.length()).any{stage.getJSONObject(it).getString("entry")==member.graphs.first()})
        val anchors=member.graphs.map{anchor(graph.getJSONObject(it),member.parameter)}
        val channels=anchors.first().getJSONArray("shape").getInt(2)
        require(anchors.all{it.getJSONArray("shape").getInt(2)==channels})
        val shared=(graph.keys().asSequence().filter{graph.getJSONObject(it).getJSONObject("parameters").has("parameter/"+member.parameter)}).toSet()
        require(shared==member.graphs.toSet()){"Shared specialty ports changed; rediscover the complete serving mirror set."}
        val component=JSONObject().put("id",id).put("graph",member.graphs.first()).put("edge",anchors.first().getString("id"))
            .put("width",width).put("depth",depth).put("attentionHeads",heads).put("causal",member.causal)
            .put("deepResidual",true).put("optionalSpecialist",true)
        if(heads>0)component.put("attentionRank",NexusCapacityGrowthPlanner.attentionRank(width.toLong(),heads))
            .put("hiddenRank",NexusCapacityGrowthPlanner.compactHiddenRank(width.toLong()))
        if(anchors.size>1)component.put("mirrors",JSONArray().apply{
            for(i in 1 until anchors.size)put(JSONObject().put("graph",member.graphs[i]).put("edge",anchors[i].getString("id")))
        })
        return JSONObject().put("schema","asterion.native-component-expansion-plan/1")
            .put("components",JSONArray().put(component))
    }
    /** Exact declarations after native reconstruction; excludes activations
     * and storage metadata. Mirrors count one shared learned tensor only. */
    fun resourceEstimate(proposal:JSONObject,expanded:JSONObject):JSONObject {
        val before=proposal.getJSONObject("architecture").getJSONObject("parameters")
        val after=expanded.getJSONObject("architecture").getJSONObject("parameters")
        fun elements(row:JSONObject):Long{
            val shape=row.getJSONArray("shape")
            var n=1L
            for(i in 0 until shape.length())n=Math.multiplyExact(n,shape.getLong(i))
            return n
        }
        var fresh=0L;var largest=0L
        for(name in after.keys()){
            if(before.has(name)){require(p.same(before.getJSONObject(name),after.getJSONObject(name)));continue}
            val n=elements(after.getJSONObject(name));fresh=Math.addExact(fresh,n);largest=maxOf(largest,n)
        }
        require(before.keys().asSequence().all(after::has)&&fresh>0)
        return JSONObject().put("newParameters",fresh).put("newF32MasterBytes",Math.multiplyExact(fresh,4L))
            .put("newNativeCheckpointBytes",Math.multiplyExact(fresh,20L))
            .put("additionalNewRollbackBytes",Math.multiplyExact(fresh,20L))
            .put("largestNewParameterBytes",Math.multiplyExact(largest,4L)).put("activationAndWorkspaceExcluded",true)
    }
    fun select(c:Context,origin:NexusCreatorTraining.ArchitectureSource,member:Member,width:Int,depth:Int,heads:Int){
        val proposal=origin.request.getJSONObject("proposal")
        val plan=plan(origin.request,member,width,depth,heads)
        val expanded=JSONObject(InitialAcquisition.expandArchitecture(NexusSymbolicRequest.value(proposal),
            NexusSymbolicRequest.value(plan)).toString(Charsets.UTF_8))
        val estimate=resourceEstimate(proposal,expanded)
        require(estimate.getLong("newParameters")==expanded.getJSONObject("architecture").getJSONObject("source")
            .getJSONObject("nativeEvolution").getLong("newLearnedParameters"))
        NexusIntegratedExecutables.selectExpansion(c,member.profile,JSONObject().put("plan",plan)
            .put("parentRequest",origin.requestSha256).put("baselineSha256",origin.baselineSha256)
            .put("parametersAdded",estimate.getLong("newParameters")).put("resourceEstimate",estimate)
            .put("description",member.title+" · "+estimate.getLong("newParameters")+" new learned parameters"))
    }
}
