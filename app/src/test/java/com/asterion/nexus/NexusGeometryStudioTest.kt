package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusGeometryStudioTest {
    private val operation="produce/spatial-owned"
    private fun card()=JSONObject()
        .put("actions",JSONObject().put("produce",JSONObject().put("operation",operation).put("mode","creative")))
        .put("nativeStateRetained",true)
        .put("inputDefaults",JSONObject().put("nativeConstruction",JSONObject.NULL).put("referenceCameras",org.json.JSONArray()))
        .put("resourceProfile",JSONObject().put("surface_preparation",JSONObject()).put("construction",JSONObject().put("nodes",4096))
            .put("surface_limits",JSONObject().put("vertices",8192).put("faces",16384)))

    @Test fun fullOwnedGeometryIsDiscoveredFromItsActualExportAndCard(){
        val admitted=NexusGeometryProduction.productionCard(card(),setOf(operation))
        assertEquals(operation,admitted!!.operation)
        assertEquals(8192L,admitted.vertices)
        assertEquals(16384L,admitted.faces)
        assertEquals(4096L,admitted.constructionNodes)
        assertEquals(5L,NexusGeometryProduction.constructionNodes(JSONObject().put("a",org.json.JSONArray().put(1).put(2)).put("b",true)))
        assertTrue(admitted.defaults.has("nativeConstruction"))
        assertNull(NexusGeometryProduction.productionCard(card(),emptySet()))
    }
    @Test fun retainedStripAndOtherSpecialistOperationsAreNotGeneralModeling(){
        assertNull(NexusGeometryProduction.productionCard(card().apply{remove("resourceProfile")},setOf(operation)))
        assertNull(NexusGeometryProduction.productionCard(card().apply{remove("inputDefaults")},setOf(operation)))
        val specialised="produce/from-character/spatial-owned"
        val incoming=card().apply{getJSONObject("actions").getJSONObject("produce").put("operation",specialised)}
        assertNull(NexusGeometryProduction.productionCard(incoming,setOf(specialised)))
    }
}
