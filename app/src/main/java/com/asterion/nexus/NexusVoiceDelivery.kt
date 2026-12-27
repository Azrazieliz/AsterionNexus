package com.asterion.nexus

import org.json.JSONObject

/** Direct learned speech timing control, independent of identity. Speed is
 * relative to the individually predicted phrase, not a fixed phone clock. */
internal data class NexusVoiceDelivery(val pace:Double,val emphasis:Double){
    init{require(pace.isFinite()&&pace>0.0&&emphasis.isFinite()&&emphasis in 0.0..1.0)}
    fun wire()=JSONObject().put("policy",POLICY).put("pace",pace).put("emphasis",emphasis)
    fun active()=pace!=1.0||emphasis!=0.0
    companion object{
        const val POLICY="asterion.voice-learned-delivery-control/1"
        fun from(row:JSONObject):NexusVoiceDelivery{
            require(row.getString("policy")==POLICY&&row.length()==3)
            return NexusVoiceDelivery(row.getDouble("pace"),row.getDouble("emphasis"))
        }
    }
}
