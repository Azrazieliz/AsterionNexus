package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Relative, exact-view measured construction evidence selects an actual
 * coupled Sound role bank. Codec changes require its dependent roles and
 * therefore deliberately keep the ordinary full course. This is a learning
 * scheduling heuristic, never an independent assessment of audible quality. */
internal object NexusSoundReplayFocus {
    const val FIELD="soundReplayFocus"
    const val POLICY="asterion.sound-coupled-role-replay/1"
    private val groups=linkedMapOf("structure-form" to listOf(0,1),"codec" to listOf(2),"acoustic-render" to listOf(3,4,5))
    data class Evidence(val stage:Int,val priority:Double,val paired:Long,val originals:Long,val objective:String)
    internal fun choose(rows:List<Evidence>):String?{
        if(rows.size!=6||rows.map{it.stage}.toSet()!= (0..5).toSet()||rows.any{!it.priority.isFinite()||it.priority<0||it.paired<=0||it.originals<=0})return null
        val byStage=rows.associateBy{it.stage}
        val ranked=groups.map{(name,stages)->name to stages.map{byStage.getValue(it).priority}.average()}.sortedByDescending{it.second}
        return ranked.first().first.takeIf{it!="codec"&&ranked[0].second>ranked[1].second}
    }
    fun stages(group:String)=groups[group]?.filter{group!="codec"}?.map{"stage-$it"}.orEmpty()
    fun marker(group:String,rows:List<Evidence>):JSONObject{
        require(stages(group).isNotEmpty()&&choose(rows)==group)
        val evidence=JSONArray(rows.sortedBy{it.stage}.map{r->JSONObject().put("stage","stage-${r.stage}")
            .put("normalizedPriority",r.priority).put("pairedViews",r.paired).put("originals",r.originals).put("objective",r.objective)})
        return JSONObject().put("policy",POLICY).put("group",group).put("evidenceDigest",NexusCorpusProtocol.digest(JSONObject().put("roles",evidence)))
    }
    fun steps(replay:Long,group:String):Long{
        val active=stages(group).size.toLong();require(replay>0&&active>0)
        return Math.addExact(Math.multiplyExact(replay,active),6-active)
    }
}
