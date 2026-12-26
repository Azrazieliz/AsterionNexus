package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkPackedRouteTest {
    private val raw="1".repeat(64);private val final="2".repeat(64)
    private fun catalog(bytes:Long)=JSONObject().put("schema","asterion.artwork-packed-specialist-catalog/1")
        .put("declared",JSONArray(listOf("one","two","three"))).put("totalParameterElements",1000000).put("baseParameterElements",10000)
        .put("availableWorkingBytes",bytes).put("competenceVerified",false).put("grid",JSONArray(listOf(512,512)))
        .put("baseFactors",JSONArray(listOf(4,2))).put("specialistFactors",JSONObject().put("one",16).put("two",8).put("three",4))
    private fun receipt(active:Set<String>)=JSONObject().put("schema","asterion.explicit-specialist-route/1")
        .put("declared",JSONArray(listOf("one","two","three"))).put("active",JSONArray(active.sorted())).put("totalParameterElements",1000000)
        .put("activeParameterElements",10000).put("omittedParameterElements",990000).put("totalNodes",100).put("activeNodes",25).put("omittedNodes",75)
        .put("competenceVerified",false)
    @Test fun residentAndSparseUseOneExactRouteAcrossAllWindows(){
        val sparse=checkNotNull(NexusArtworkPackedRoute.Selection.from(catalog(2000000),raw))
        assertEquals(1,sparse.active.size)
        assertEquals(sparse.active,NexusArtworkPackedRoute.Selection.from(catalog(2000000),raw)?.active)
        val resident=checkNotNull(NexusArtworkPackedRoute.Selection.from(catalog(4000000),raw))
        assertEquals(setOf("one","two","three"),resident.active)
        assertEquals(sparse.active,NexusArtworkPackedRoute.Selection.from(catalog(4000000),raw,sparse.plan())?.active)
        assertTrue(runCatching{NexusArtworkPackedRoute.Selection.from(catalog(4000000),"3".repeat(64),sparse.plan())}.isFailure)
        repeat(5){sparse.observe(receipt(sparse.active))}
        val actual=sparse.receipt(final,5)
        assertTrue(actual.getBoolean("allWindowsObserved"))
        assertEquals(5L,actual.getLong("actualNativeReceipts"))
        assertTrue(runCatching{sparse.observe(receipt(setOf("another")))}.isFailure)
    }
    @Test fun cachedPixelsOnlyRecoverExactPreviousCompleteRoute(){
        val first=checkNotNull(NexusArtworkPackedRoute.Selection.from(catalog(2000000),raw));repeat(5){first.observe(receipt(first.active))}
        val complete=first.receipt(final,5)
        val resumed=checkNotNull(NexusArtworkPackedRoute.Selection.from(catalog(2000000),raw));resumed.observe(receipt(resumed.active))
        assertFalse(resumed.recover(null,final,5).getBoolean("allWindowsObserved"))
        assertTrue(resumed.recover(complete,final,5).getBoolean("allWindowsObserved"))
        assertFalse(resumed.recover(complete,"3".repeat(64),5).getBoolean("allWindowsObserved"))
        assertFalse(resumed.recover(complete,final,6).getBoolean("allWindowsObserved"))
    }
}
