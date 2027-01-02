package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAdaptiveLearningWorkTest {
    private fun request(role:String,bytes:Long)=JSONObject()
        .put("schema",NexusCreatorSpans.SCHEMA)
        .put("profile",role)
        .put("authority",JSONObject().put("maximumStorageBytes",bytes))

    @Test fun everyNewSpecialistUsesActualApprovedStorageWorkEnvelope() {
        for(i in 1..9){
            val role="E0$i"
            val small=64L shl 20
            val large=512L shl 20
            val a=request(role,small)
            val b=request(role,large)
            NexusLearningExperiment.ensureTextCapacityWork(a,false)
            NexusLearningExperiment.ensureTextCapacityWork(b,false)
            assertEquals(16_000_000_000L+64L*small,a.getJSONObject("authority").getLong("maximumSliceWork"))
            assertEquals(16_000_000_000L+64L*large,b.getJSONObject("authority").getLong("maximumSliceWork"))
        }
    }

    @Test fun studioVoiceUsesTheActualTwoGiBGrantWithoutReauthorizingOlderJobs() {
        val maximum=2L shl 30
        val fresh=request("E06",maximum)
        NexusLearningExperiment.ensureTextCapacityWork(fresh,false)
        assertEquals(153_438_953_472L,fresh.getJSONObject("authority").getLong("maximumSliceWork"))
        val explicit=request("E06",maximum)
        explicit.getJSONObject("authority").put("maximumSliceWork",17_000_000_000L)
        val before=explicit.toString()
        NexusLearningExperiment.ensureTextCapacityWork(explicit,false)
        assertEquals(before,explicit.toString())
        val frozen=request("E06",maximum)
        val frozenBefore=frozen.toString()
        NexusLearningExperiment.ensureTextCapacityWork(frozen,true)
        assertEquals(frozenBefore,frozen.toString())
    }

    @Test fun signedAndDeliberatelyChosenCapsRemainImmutable() {
        val frozen=request("E01",128L shl 20)
        NexusLearningExperiment.ensureTextCapacityWork(frozen,true)
        assertFalse(frozen.getJSONObject("authority").has("maximumSliceWork"))
        val explicit=request("E04",128L shl 20)
        explicit.getJSONObject("authority").put("maximumSliceWork",17_000_000_000L)
        NexusLearningExperiment.ensureTextCapacityWork(explicit,false)
        assertEquals(17_000_000_000L,explicit.getJSONObject("authority").getLong("maximumSliceWork"))
    }
}
