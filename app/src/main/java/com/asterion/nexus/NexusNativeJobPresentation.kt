package com.asterion.nexus

import org.json.JSONObject

/** Presentation categories, never authority or a synthetic progress model. */
internal object NexusNativeJobPresentation {
    const val CURRENT="Current"
    const val HISTORY="History"
    const val ALL="All"
    val filters=listOf(CURRENT,HISTORY,ALL)
    fun title(row:JSONObject)=when{
        row.optBoolean("unreadable")->"Unavailable operation"
        else->when(row.optString("kind")){
            "creator"->"Construction"
            "research"->"Research"
            "collection"->"Character construction"
            "production"->"Production"
            "acquisition"->"Acquisition"
            else->"Retained operation"
        }
    }

    /** A boundary belongs to Current only on evidence accepted by the
     * existing retained research reader. A label never authorizes action. */
    fun followUp(observation:JSONObject?):String?=when{
        observation==null->null
        observation.opt("reviewReady")==true->"Review recorded"
        NexusNativeResearchContinuation.reviewedAction(observation)=="learn"->"Submission retained"
        NexusNativeResearchContinuation.reviewedAction(observation)=="admit"->"Admission pending"
        observation.optBoolean("constructionQueueRetained")&&observation.optString("phase")=="admitted"->
            "Construction queue retained"
        else->null
    }
    data class Shortcut(val id:String,val title:String,val detail:String,val updated:Long)
    data class Shelf(val count:Int=0,val entries:List<Shortcut> = emptyList())
    /** One record at a time: Home needs labels, not the complete list of
     * retained journal observations, evidence locations or document URIs. */
    fun shelf(records:Sequence<JSONObject>):Shelf{
        val latest=ArrayList<Shortcut>(4)
        var count=0
        for(row in records){
            val state=row.optString("state")
            val unreadable=row.optBoolean("unreadable")
            val followUp=if(state=="boundary"&&!unreadable)
                followUp(NexusNativeResearchContinuation.retainedSummary(row)) else null
            if(!matches(CURRENT,state,unreadable,followUp!=null))continue
            count++
            val updated=row.optLong("updated")
            val id=row.getString("id")
            val position=latest.indexOfFirst{it.updated<updated||it.updated==updated&&it.id>id}
                .let{if(it<0)latest.size else it}
            if(position>=3)continue
            val target=row.optString("targetNamespace").ifBlank{row.optString("namespace")}.take(128)
            val label=if(unreadable||target.isBlank())title(row) else title(row)+" · "+target
            val detail=when{
                unreadable->"Could not read the retained job"
                followUp!=null->followUp
                row.optString("mode")=="cancel"->"Cancellation requested · "+state
                row.optString("mode")=="start"->"Start pending · "+state
                state=="running"->"Last reported running"
                state=="paused"->"Paused"
                state=="blocked"->"Needs attention"
                state=="waiting"->"Waiting"
                state=="queued"->"Queued"
                else->"Check status"
            }
            latest.add(position,Shortcut(id,label,detail,updated))
            if(latest.size>3)latest.removeAt(3)
        }
        return Shelf(count,latest)
    }
    fun matches(filter:String,state:String,unreadable:Boolean,reviewReady:Boolean=false):Boolean {
        val historical=!unreadable&&state in setOf("boundary","cancelled","withdrawn")&&!(state=="boundary"&&reviewReady)
        return when(filter){
            CURRENT->!historical
            HISTORY->historical
            ALL->true
            else->false
        }
    }
}
