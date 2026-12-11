package com.asterion.nexus

import org.json.JSONObject

/** Host lifecycle decisions only. Numerical state and progress come exclusively
 * from the existing validated native return, including after a lost response. */
internal object NexusNativeContinuation {
    enum class End { PAUSED, BOUNDARY, WAITING, CONTINUE, CANCELLED }
    data class Outcome(val end:End,val receipt:JSONObject)
    fun run(creator:Boolean,cancel:Boolean,hasTime:()->Boolean,invoke:(String)->JSONObject,
            persist:(JSONObject)->Boolean):Outcome{
        fun continues(r:JSONObject)=if(creator)NexusNativeAdvancePolicy.creatorContinues(r)
            else NexusNativeAdvancePolicy.acquisitionContinues(r)
        var latest=invoke("inspect")
        if(!persist(latest))return Outcome(End.PAUSED,latest)
        if(cancel){
            latest=invoke("cancel")
            if(!persist(latest))return Outcome(End.PAUSED,latest)
            // A returned cancel request is not sufficient if a committed
            // publication or another native boundary prevented cancellation.
            return Outcome(if(latest.optString("phase")=="cancelled")End.CANCELLED else End.BOUNDARY,latest)
        }
        while(continues(latest)&&hasTime()){
            val next=invoke("advance")
            val progressed=if(creator)NexusNativeAdvancePolicy.creatorProgress(latest,next)
                else NexusNativeAdvancePolicy.acquisitionProgress(latest,next)
            latest=next
            if(!persist(latest))return Outcome(End.PAUSED,latest)
            if(!progressed&&continues(latest))return Outcome(End.WAITING,latest)
        }
        return Outcome(if(continues(latest))End.CONTINUE else End.BOUNDARY,latest)
    }
}
