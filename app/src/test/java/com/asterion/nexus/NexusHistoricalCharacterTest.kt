package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusHistoricalCharacterTest {
    @Test fun historicalLookupRequiresTheSameSignedSpellingAndOrdinal() {
        val id="CH001234-A_2.1"
        val row=JSONObject().put("canonicalId",id).put("identity",id)
        assertTrue(NexusVisualKnowledge.characterLookup(id))
        assertFalse(NexusVisualKnowledge.exactCharacter(id,row))
        for(wrong in listOf(1235,"1234",1234.0)){
            assertFalse(NexusVisualKnowledge.exactCharacter(id,row.put("historicalIdentityOrdinal",wrong)))
        }
        assertTrue(NexusVisualKnowledge.exactCharacter(id,row.put("historicalIdentityOrdinal",1234)))
        assertFalse(NexusVisualKnowledge.exactCharacter(id,row.put("identity","CH001234")))
        assertFalse(NexusVisualKnowledge.exactCharacter("CH001234",row))
        assertTrue(NexusVisualKnowledge.exactCharacter("CH001234",
            JSONObject().put("canonicalId","CH001234").put("identity","CH001234")))
    }
    @Test fun noRelaxedPrefixOrPathInterpretation() {
        for(id in listOf("CH123","CH000000-A","CH000001-","ch000001-A","CH000001-A/x","CH000001- A","CH000001-A\n")){
            assertFalse(id,NexusVisualKnowledge.characterLookup(id))
        }
    }
}
