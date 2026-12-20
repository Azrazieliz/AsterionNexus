package com.asterion.nexus

import org.json.JSONObject

/** Scheduling policy only; the native runtime alone owns job state and
 * numerical execution. Never interpret a pending index as acquired competence. */
internal object NexusNativeAdvancePolicy {
    private const val INDEX="asterion.nexus-acquisition-index-frontier/1"
    private const val ACQUISITION="asterion.native-corpus-acquisition/1"
    fun acquisitionContinues(value:JSONObject):Boolean=when(value.getString("protocol")){
        INDEX->!value.getBoolean("complete")
        ACQUISITION->{
            val phase=value.getString("phase")
            val status=value.opt("status")
            val numerical=phase in setOf("proposal","acquisition","fitting","assembly")
            require(if(numerical)status=="active"||status=="paused"
                else phase in setOf("complete","cancelled","rejected")&&status==phase){
                "Native acquisition phase and lifecycle status do not agree"
            }
            // Files preserves the current numerical phase while paused. A
            // host retry cannot supply a new native resume authorization.
            numerical&&status=="active"
        }
        else->false
    }
    fun acquisitionPaused(value:JSONObject):Boolean=
        value.optString("protocol")==ACQUISITION&&value.opt("status")=="paused"&&
            value.optString("phase") in setOf("proposal","acquisition","fitting","assembly")

    private data class Cursor(val count:Long,val next:Long,val complete:Boolean)
    private fun cursors(value:JSONObject):Map<String,Cursor>{
        val rows=value.getJSONArray("indexes")
        return (0 until rows.length()).associate{index->
            val row=rows.getJSONObject(index)
            row.getString("corpus") to Cursor(row.getLong("count"),row.getLong("nextOrdinal"),row.getBoolean("complete"))
        }
    }
    fun acquisitionProgress(previous:JSONObject,next:JSONObject):Boolean{
        val from=previous.getString("protocol");val to=next.getString("protocol")
        if(to==INDEX){
            if(from!=INDEX)return next.getLong("pagesAdvanced")>0
            val old=cursors(previous);val current=cursors(next)
            require(old.keys==current.keys){"Native index populations changed"}
            for(name in old.keys){
                val a=old.getValue(name);val b=current.getValue(name)
                require(a.count==b.count&&b.next>=a.next&&(!a.complete||b.complete)){"Native index frontier regressed"}
            }
            return old!=current
        }
        require(to==ACQUISITION){"Unexpected native acquisition result"}
        if(from==INDEX)return true
        val before=previous.getLong("sequence");val after=next.getLong("sequence")
        require(after>=before){"Native acquisition sequence regressed"}
        return after>before
    }
    fun creatorContinues(value:JSONObject):Boolean=
        value.getString("protocol")=="asterion.native-creator/1"&&when{
            value.getBoolean("published")->value.getString("phase") in setOf("registration","memory-enrollment")
            else->value.getString("phase") in setOf("retained","construction","fitting","assembly","materialization","inspection",
                "verification","succession","review")
        }
    fun creatorProgress(previous:JSONObject,next:JSONObject):Boolean{
        val old=previous.getLong("sequence");val current=next.getLong("sequence")
        require(current>=old&&(current!=old||next.getString("phase")==previous.getString("phase"))){"Native Creator checkpoint regressed"}
        return current>old
    }
}
