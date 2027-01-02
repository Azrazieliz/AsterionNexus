package com.asterion.nexus

import org.json.JSONObject

/** Number of observations needed to exercise the *already signed* native
 * per-original scale rotation. Both scales are complementary on the first
 * acquisition. No new semantic annotation, repeated owner evidence, fixed
 * training maximum, or alteration of an existing signed job. */
internal object NexusArtworkVisitCoverage {
    fun weights(roles:List<String>,originals:Long,initial:Boolean,packedFocus:Boolean):JSONObject{
        require(originals>0L&&roles.distinct()==roles&&roles.containsAll(listOf("codec","native-conditioning")))
        require(!packedFocus||!initial)
        return JSONObject().also{j->for(role in roles){
            val visits=when{
                packedFocus&&role!="codec"->1L
                initial&&role in setOf("codec","native-conditioning")->Math.multiplyExact(originals,2L)
                else->originals
            }
            j.put(role,visits)
        }}
    }
}
