package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMethodologyOutputAuthorityTest{
    @Test fun exactFileOwnedOriginalBoardPolicyNotMethodologyNameDeterminesRetention(){
        val declaration=JSONObject("""{"kind":"integrated-character-board","boardsPerIndividual":1,
            "retention":{"profile":"K01","classification":"Original"}}""")
        assertTrue(NexusMethodologyCharacterRetention.originalBoardPolicy(declaration))
        assertTrue(NexusMethodologyCharacterRetention.originalBoardPolicy(JSONObject(declaration.toString()).put("title","Independent authored method")))
        assertFalse(NexusMethodologyCharacterRetention.originalBoardPolicy(JSONObject("""{"title":"Character Creation"}""")))
        assertFalse(NexusMethodologyCharacterRetention.originalBoardPolicy(JSONObject(declaration.toString()).put("boardsPerIndividual",2)))
        assertFalse(NexusMethodologyCharacterRetention.originalBoardPolicy(JSONObject(declaration.toString()).put("retention",JSONObject("""{"profile":"K01","classification":"Canonical"}"""))))
        assertFalse(NexusMethodologyCharacterRetention.originalBoardPolicy(null))
    }
}
