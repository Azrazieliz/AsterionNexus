package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMethodologyDerivativeTest {
    private val source=JSONObject().put("namespace","1c3e3ad7-3958-4c72-a056-5cbdee3a510f")
        .put("revision","a".repeat(64)).put("object","profile-object")
    private val parent=JSONObject().put("source",source).put("profile","K01")
        .put("character",JSONObject().put("identity",JSONObject().put("canonicalForm","source-identity").put("series","Source series")))
    private fun intent(slot:Any):JSONObject=JSONObject().put("outputPolicy",JSONObject().put("kind","arbitrary-authored-board")
        .put("boardsPerIndividual",1).put("retention",JSONObject().put("profile","K01")
            .put("classification","Derivative").put("primarySourceSlot","retained-parent")))
        .put("sourceEvidence",JSONObject().put("retained-parent",slot).put("other",parent))
    @Test fun onlyExactDeclaredSingleParentMayIssueDerivedCharacter(){
        assertEquals(parent.toString(),NexusMethodologyDerivative.primary(intent(parent))?.toString())
        assertNotNull(NexusMethodologyDerivative.primary(intent(JSONArray().put(parent))))
        assertNull(NexusMethodologyDerivative.primary(intent(JSONArray().put(parent).put(parent))))
        assertNull(NexusMethodologyDerivative.primary(intent(JSONObject.NULL)))
        val malformed=JSONObject(parent.toString()).put("source",JSONObject(source.toString()).put("revision","latest"))
        assertNull(NexusMethodologyDerivative.primary(intent(malformed)))
        val art=intent(parent)
        art.getJSONObject("outputPolicy").getJSONObject("retention").put("profile","Gallery").put("classification","VisualAsset")
        assertNull(NexusMethodologyDerivative.primary(art))
    }
    @Test fun signedBoardPolicyRetainsAssetsWithoutInventingCanonicalIdentity(){
        val output=intent(parent).getJSONObject("outputPolicy")
        assertEquals("Derivative",NexusMethodologyCharacterRetention.boardClassification(output))
        val arbitrary=JSONObject(output.toString()).put("kind","future-method")
        arbitrary.getJSONObject("retention").put("classification","Original")
        assertEquals("Original",NexusMethodologyCharacterRetention.boardClassification(arbitrary))
        arbitrary.getJSONObject("retention").put("classification","Canonical")
        assertNull(NexusMethodologyCharacterRetention.boardClassification(arbitrary))
        arbitrary.getJSONObject("retention").put("profile","Gallery").put("classification","VisualAsset")
        assertEquals("VisualAsset",NexusMethodologyCharacterRetention.boardClassification(arbitrary))
        arbitrary.put("boardsPerIndividual",2)
        assertNull(NexusMethodologyCharacterRetention.boardClassification(arbitrary))
    }
}
