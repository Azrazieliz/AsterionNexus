package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCharacterVariationStudyTest {
    private fun row(exports:List<String>,dependencies:JSONArray=JSONArray()):JSONObject{
        val value=JSONObject().put("namespace","example").put("revision","revision").put("profile","K01")
            .put("sha256","digest").put("manifestChunk","manifest").put("visual",true)
        val exact=JSONObject().put("schema","nexus.knowledge-capabilities/1").put("namespace","example")
            .put("revision","revision").put("profile","K01").put("sha256","digest").put("manifestChunk","manifest")
            .put("exports",JSONArray(exports)).put("signedDependencies",dependencies)
        return value.put("signedCapabilities",exact)
    }
    private val sparse=listOf("character.appearance","character.compare","character.observations")
    @Test fun independentAppearanceCanRemainSubordinateToRichProfile(){
        assertTrue(NexusCharacterVariationStudy.eligible(row(sparse+listOf("knowledge.reconcile","character.project-graph","character.voice"))))
        assertTrue(NexusCharacterVariationStudy.eligible(row(sparse)))
        assertFalse(NexusCharacterVariationStudy.eligible(row(sparse,JSONArray(listOf("dependency")))))
        assertFalse(NexusCharacterVariationStudy.eligible(row(sparse.dropLast(1)+listOf("knowledge.reconcile"))))
        val stale=row(sparse).put("revision","new revision")
        assertFalse(NexusCharacterVariationStudy.eligible(stale))
    }
}
