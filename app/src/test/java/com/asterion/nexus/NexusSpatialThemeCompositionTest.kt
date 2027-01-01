package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSpatialThemeCompositionTest {
    @Test fun compatibleIndependentSourcesRetainEveryFactWithoutMutation(){
        val a=JSONObject("""{"subjects":[{"id":"a","characterIdentity":"one","bounds":[0,0,0.3,1]}],"lighting":{"ambient":"cold"},"tags":["water"]}""")
        val b=JSONObject("""{"subjects":[{"id":"a","costume":"coat"},{"id":"b","characterIdentity":"two"}],"lighting":{"sun":"low"},"tags":["water","rain"]}""")
        val beforeA=a.toString();val beforeB=b.toString()
        val scene=NexusSpatialThemeComposition.combine(a,b)
        assertEquals(2,scene.getJSONArray("subjects").length())
        assertEquals("coat",scene.getJSONArray("subjects").getJSONObject(0).getString("costume"))
        assertEquals("one",scene.getJSONArray("subjects").getJSONObject(0).getString("characterIdentity"))
        assertEquals("two",scene.getJSONArray("subjects").getJSONObject(1).getString("characterIdentity"))
        assertEquals("cold",scene.getJSONObject("lighting").getString("ambient"))
        assertEquals("low",scene.getJSONObject("lighting").getString("sun"))
        assertEquals(2,scene.getJSONArray("tags").length())
        assertEquals(beforeA,a.toString());assertEquals(beforeB,b.toString())
        val reopened=JSONObject(scene.toString())
        assertEquals(NexusCorpusProtocol.canonical(scene),NexusCorpusProtocol.canonical(NexusSpatialThemeComposition.combine(reopened,a)))
    }
    @Test fun conflictingHardFactsAndIndexedSourcesFailInsteadOfOverwriting(){
        for((a,b) in listOf(
            """{"subjects":[{"id":"a","bounds":[0,0,1,1]}]}""" to """{"subjects":[{"id":"a","bounds":[0.1,0,1,1]}]}""",
            """{"physicalScene":{"materials":[1]}}""" to """{"physicalScene":{"triangles":[1]}}""",
            """{"relations":[{"id":"r","from":"a","to":"b"}]}""" to """{"relations":[{"id":"r","from":"a","to":"c"}]}""",
            """{"coordinates":[0,1]}""" to """{"coordinates":[1,2]}""")) {
            assertTrue(runCatching{NexusSpatialThemeComposition.combine(JSONObject(a),JSONObject(b))}.isFailure)
        }
    }
}
