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
    @Test fun novelExtentAndAuthoredNameUseExactReceiptsWithoutEnglishOrAsciiRequirements(){
        fun receipt(text:String,complete:Boolean=true)=JSONObject().put("text",text).put("complete",complete)
            .put("literalSha256",NexusCorpusProtocol.digest(text))
        assertEquals(24,NexusOriginalInitiative.positiveExtent(receipt("٢٤")))
        assertEquals(120,NexusOriginalInitiative.positiveExtent(receipt("१२๐")))
        assertEquals(40000,NexusOriginalInitiative.positiveExtent(receipt("40000")))
        assertNull(NexusOriginalInitiative.positiveExtent(receipt("0")))
        assertNull(NexusOriginalInitiative.positiveExtent(receipt("Chapters: 12")))
        assertNull(NexusOriginalInitiative.positiveExtent(receipt("42",false)))
        val concept=receipt("静かな街で、新しい人物 澪 を描く。")
        assertEquals("澪",NexusOriginalInitiative.authoredName(concept,receipt("澪")))
        assertNull(NexusOriginalInitiative.authoredName(concept,receipt("別人")))
        assertNull(NexusOriginalInitiative.authoredName(concept,receipt("澪",false)))
    }
}
