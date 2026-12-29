package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusOriginalInitiativeSchedulingTest {
    @Test fun delayedSourceRequirementDoesNotOccupyAnIdleProducer(){
        val parked=JSONObject().put("phase","await-reference").put("objective","explicit-ref").put("due",2000L)
        assertFalse(NexusOriginalInitiative.occupiesSpecialist(parked,1000L))
        assertTrue(NexusOriginalInitiative.occupiesSpecialist(parked,2500L))
        assertTrue(NexusOriginalInitiative.occupiesSpecialist(NexusCorpusProtocol.copy(parked).put("phase","native-worker"),1000L))
        assertTrue(NexusOriginalInitiative.occupiesSpecialist(NexusCorpusProtocol.copy(parked).apply{remove("objective")},1000L))
    }
}
