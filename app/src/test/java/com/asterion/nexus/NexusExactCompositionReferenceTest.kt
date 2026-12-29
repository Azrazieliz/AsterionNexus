package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusExactCompositionReferenceTest {
    @Test fun themeMetadataAloneCannotEstablishReferenceConsumption(){
        val theme=JSONObject().put("sha256","a".repeat(64)).put("revision","b".repeat(64)).put("namespace","theme")
        val law=JSONObject().put("from","vessel").put("to","arch").put("kind","inside-bounds").put("minimum",0.0)
        val proof=JSONObject().put("theme",theme).put("version","v").put("laws",JSONArray().put(law))
        val authority=JSONObject(theme.toString()).put("version","v")
        val relation=JSONObject(law.toString()).put("id","relation-key").put("sourceEvidence","conditionally-supported-independent-original-layout")
        val observed=JSONObject().put("state","registered").put("source",authority).put("actualGeometry",
            JSONArray().put(JSONObject().put("key","relation/theme/relation-key").put("before",0.3).put("after",0.1)))
        val candidate=JSONObject().put("seed","s").put("globalParentField",JSONObject().put("actualSceneRegistration",observed))
        val phase=JSONObject().put("selection","candidate").put("winnerSeed","s").put("candidates",JSONArray().put(candidate))
        val record=JSONObject().put("artworkConstruction",JSONObject().put("themeAuthority",authority).put("themeRasterSource",
            JSONObject().put("relations",JSONArray().put(relation)))).put("artworkPhases",JSONArray().put(phase))
        assertTrue(NexusCompositionProof.consumed(record,proof))
        phase.put("selection","retained-parent")
        assertFalse(NexusCompositionProof.consumed(record,proof))
        phase.put("selection","candidate");observed.put("state","no-independent-registration")
        assertFalse(NexusCompositionProof.consumed(record,proof))
        observed.put("state","registered");relation.remove("sourceEvidence")
        assertFalse(NexusCompositionProof.consumed(record,proof))
    }
}
