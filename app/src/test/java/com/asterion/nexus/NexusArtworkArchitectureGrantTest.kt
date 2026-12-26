package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkArchitectureGrantTest {
    private val base=JSONObject().put("maximum_nodes",15000).put("maximum_parameters",12000)
        .put("maximum_tensor_elements",64L shl 20).put("maximum_total_elements",512L shl 20)
    private val wide=JSONObject().also{out->base.keys().forEach{out.put(it,(1L shl 53)-1)}}
    @Test fun historicalProvidersRetainTheirSignedExactLimits(){
        val got=NexusArtworkArchitectureGrant.admitted(base,base,16L shl 30,500L shl 30)
        base.keys().forEach{assertEquals(base.getLong(it),got.getLong(it))}
    }
    @Test fun scalableOfferIsBoundByActualResourcesNotByInitialSeedOrAnArbitraryTarget(){
        val memory=4L shl 30;val privateStore=500L shl 30
        val got=NexusArtworkArchitectureGrant.admitted(base,wide,memory,privateStore)
        assertEquals(memory/4096L,got.getLong("maximum_nodes"))
        assertEquals(privateStore/4L,got.getLong("maximum_total_elements"))
        assertTrue(got.getLong("maximum_total_elements")>50_000_000_000L)
        assertTrue(got.getLong("maximum_total_elements")<wide.getLong("maximum_total_elements"))
        val reduced=NexusArtworkArchitectureGrant.admitted(base,wide,memory,5L shl 30)
        assertEquals((5L shl 30)/4L,reduced.getLong("maximum_total_elements"))
        assertEquals(base.getLong("maximum_total_elements"),NexusArtworkArchitectureGrant.admitted(base,wide,32L shl 20,64L shl 20).getLong("maximum_total_elements"))
    }
}
