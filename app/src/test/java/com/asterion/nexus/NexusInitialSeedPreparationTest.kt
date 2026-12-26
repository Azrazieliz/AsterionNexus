package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusInitialSeedPreparationTest{
    @Test fun exactNewIndependentSourcesResumeStepZeroWithoutOptingOlderOrInheritedRequestsIn(){
        val domain="asterion.initial-native-acquisition/2"
        fun source()=JSONObject().put("purpose","initial-owned-acquisition").put("ownedArchitecture",JSONObject())
        val voice=source().put("voiceCapacityEdition","nexus.voice.orchestral48k.v1")
        val recognition=source().put("recognitionCapacityTier","studio")
        val writer=source().put("ownedArchitecture",JSONObject().put("width",2048).put("depth",44).put("context_width",1024))
        val creator=source().put("creatorProfile",JSONObject().put("id","nexus.creator.native-studio-construction.v10"))
        for((profile,row) in listOf("E06" to voice,"E07" to writer,"E08" to recognition,"E09" to creator)){
            assertTrue(NexusInitialSeedPreparation.selected(domain,profile,row))
            assertFalse(NexusInitialSeedPreparation.selected("asterion.initial-native-acquisition/1",profile,row))
            assertFalse(NexusInitialSeedPreparation.selected(domain,profile,JSONObject(row.toString()).put("nativeEvolution",JSONObject())))
            assertFalse(NexusInitialSeedPreparation.selected(domain,profile,JSONObject(row.toString()).put("purpose","private-component-study")))
            assertFalse(NexusInitialSeedPreparation.selected(domain,"E01",row))
        }
        assertTrue(NexusInitialSeedPreparation.selected(domain,"E06",source().put("voiceCapacityEdition","nexus.voice.orchestral48k.v2")))
        assertFalse(NexusInitialSeedPreparation.selected(domain,"E06",source().put("voiceCapacityEdition","nexus.voice.symphonic48k.v8")))
        assertFalse(NexusInitialSeedPreparation.selected(domain,"E08",source().put("recognitionCapacityTier","frontier")))
    }
}
