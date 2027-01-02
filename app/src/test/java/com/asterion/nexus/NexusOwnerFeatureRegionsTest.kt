package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusOwnerFeatureRegionsTest {
    private fun observation(key:Int,mean:Double):JSONObject {
        val row=JSONObject().put("key",key).put("cells",4).put("mean",JSONArray(listOf(mean)))
            .put("squareMean",JSONArray(listOf(mean*mean+0.25)))
        return JSONObject().put("schema","asterion.artwork-owner-feature-regions/1").put("bits",1).put("rows",JSONArray().put(row))
    }
    @Test fun featureRegionAggregationPreservesSourceSupportAndContradiction() {
        val bank=NexusArtworkOwnerReferences.RegionMoments(1)
        bank.add(observation(0,1.0));bank.add(observation(0,5.0));bank.add(observation(1,-2.0))
        val r=bank.bank()
        assertEquals(3L,r.getLong("sourceCount"))
        val row=r.getJSONArray("rows").getJSONObject(0)
        assertEquals(2L,row.getLong("sources"))
        assertEquals(3.0,row.getJSONArray("mean").getDouble(0),0.0)
        assertEquals(1.0,row.getJSONArray("minimumMean").getDouble(0),0.0)
        assertEquals(5.0,row.getJSONArray("maximumMean").getDouble(0),0.0)
        val other=r.getJSONArray("rows").getJSONObject(1)
        assertEquals(1L,other.getLong("sources"))
        assertEquals(-2.0,other.getJSONArray("mean").getDouble(0),0.0)
    }
    @Test fun supportedAndHistoricalObservationsCannotBeMixed(){
        val bank=NexusArtworkOwnerReferences.RegionMoments(1)
        val supported=observation(0,1.0).put("schema",NexusArtworkOwnerReferences.REGION_SUPPORTED)
        bank.add(supported)
        assertEquals(NexusArtworkOwnerReferences.REGION_SUPPORTED,bank.bank().getString("schema"))
        try{bank.add(observation(0,3.0));fail("Incompatible region support accepted")}
        catch(_:IllegalArgumentException){}
    }

}
