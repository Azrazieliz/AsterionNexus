package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusPersonalAcousticSummaryTest {
    private fun observed(variable:Boolean):JSONObject{
        val rate=1000;val frames=10000L
        val recurrence=NexusCreatorPulseObservation(rate,frames)
        for(i in 0 until frames)recurrence.frameEnergy(if(variable&&i%500L<100L)0.16 else 0.01)
        val intervals=JSONArray()
        repeat(20){i->
            val rms=if(variable&&i%2==0)0.3 else 0.1
            intervals.put(JSONObject().put("frames",500).put("rms",rms).put("peak",rms)
                .put("meanAbsoluteDifference",0.01).put("zeroCrossings",4)
                .put("observedOpeningSamples",JSONArray(listOf(i*0.0001))))
        }
        return JSONObject().put("schema","asterion.creator-acoustic-observation/1")
            .put("sampleRate",rate).put("channels",1).put("frames",frames)
            .put("temporalRecurrence",recurrence.finish()).put("intervals",intervals)
    }
    @Test fun nonReproducingDescriptorsRetainDynamicsNotSamples() {
        val fixed=observed(false);val variable=observed(true)
        val a=NexusPersonalAcousticSummary.summarize(fixed);val b=NexusPersonalAcousticSummary.summarize(variable)
        assertTrue(b[4]>a[4])
        assertTrue(b[5]>a[5])
        assertEquals(15,b.size)
        variable.getJSONArray("intervals").getJSONObject(0).put("observedOpeningSamples",JSONArray(listOf(0.9,-0.5,0.2)))
        assertEquals(b,NexusPersonalAcousticSummary.summarize(variable))
    }
}
