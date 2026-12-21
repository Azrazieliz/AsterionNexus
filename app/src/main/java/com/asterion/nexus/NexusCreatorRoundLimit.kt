package com.asterion.nexus

import org.json.JSONObject

/** Repetition is orchestration, not a renewed lesson or evaluator grant.
 * Preserve every old bounded campaign. Only a new monitored Creator policy
 * explicitly signed without a numerical trial allowance may continue. */
internal object NexusCreatorRoundLimit {
    const val LEGACY_MAX=8
    const val FIELD="creatorRoundPolicy"
    const val CONTINUE_REVIEWED="nexus.continue-reviewed-creator/1"
    private const val SUCCESSION_FIELD="creatorSuccession"
    private const val SUCCESSION_POLICY="nexus.creator-monitored-succession/1"

    fun bindNew(state:JSONObject,follow:Boolean,maximumTrials:Int?,monitoredCreator:Boolean):JSONObject{
        state.put("follow",follow).put("round",1)
        if(maximumTrials==null){
            require(follow&&monitoredCreator&&state.get("profile")=="E09"&&
                state.get("schema")==NexusCampaignTiming.CURRENT&&state.get(SUCCESSION_FIELD)==SUCCESSION_POLICY&&
                !state.has("maximumTrials"))
            state.put(FIELD,CONTINUE_REVIEWED)
        }else{
            require(!state.has(FIELD)&&(if(follow)maximumTrials in 2..LEGACY_MAX else maximumTrials==1))
            state.put("maximumTrials",maximumTrials)
        }
        remaining(state)
        return state
    }

    /** The result is only ever used to test whether another round is
     * representable. It conveys no permission to reuse prior material. */
    fun remaining(state:JSONObject):Int{
        val follow=state.get("follow") as? Boolean?:error("Invalid signed follow-up policy")
        val round=state.get("round") as? Int?:error("Invalid signed round")
        require(round>=1)
        if(state.has(FIELD)){
            require(state.get(FIELD)==CONTINUE_REVIEWED&&state.get("schema")==NexusCampaignTiming.CURRENT&&
                state.get("profile")=="E09"&&follow&&!state.has("maximumTrials")&&
                state.get(SUCCESSION_FIELD)==SUCCESSION_POLICY)
            NexusCampaignTiming.orchestrationWindow(state)
            return Int.MAX_VALUE-round
        }
        val limit=if(state.has("maximumTrials"))state.get("maximumTrials") as? Int?:error("Invalid signed trial limit") else if(follow)2 else 1
        require((if(follow)limit in 2..LEGACY_MAX else limit==1)&&round<=limit)
        return limit-round
    }
}
