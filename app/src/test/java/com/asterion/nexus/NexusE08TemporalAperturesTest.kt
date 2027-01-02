package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE08TemporalAperturesTest{
    val source="a".repeat(64);val clock="b".repeat(64);val basis="c".repeat(64)
    private fun projection(vararg dirs:String)=JSONObject().put("schema","asterion.e08-ordinary-region-projection/1")
        .put("encoding","relative-symmetric-int8/1").put("dimension",2).put("sourceRegionRows",dirs.size)
        .put("sourceExtent",JSONArray(listOf(8,dirs.size*8))).put("canonicalWrite",false).put("semanticLabelEstablished",false)
        .put("regions",JSONArray(dirs.mapIndexed{i,v->JSONObject().put("region",i).put("direction",v)
            .put("sourceBounds",JSONArray(listOf(i*8,0,8,8)))}))
    private fun anchor(ordinal:Long,pixel:String,projection:JSONObject,sha:String=source,time:Long=ordinal)=
        NexusE08TemporalApertures.anchor(sha,1000,clock,0,ordinal,
            JSONObject().put("numerator",time).put("denominator",30),pixel,basis,projection)
    @Test fun exactReciprocalAperturesCanCrossPositionsWithoutClaimingIdentity(){
        val left=anchor(1,"1".repeat(64),projection("7f00","007f"))
        val right=anchor(2,"2".repeat(64),projection("007f","7f00"))
        val restored=NexusE08TemporalApertures.restore(JSONObject(left.body.toString()),left.digest)
        assertEquals(left.digest,restored.digest)
        val actual=NexusE08TemporalApertures.observe(restored,right,1_000_000,1_000_000){true}
        assertEquals("measured-reciprocal-appearance",actual.getString("state"))
        val pairs=actual.getJSONArray("pairs");assertEquals(2,pairs.length())
        assertEquals(1,pairs.getJSONObject(0).getInt("rightRegion"))
        assertEquals(0,pairs.getJSONObject(1).getInt("rightRegion"))
        assertFalse(actual.getBoolean("semanticIdentityEstablished"))
        assertFalse(actual.getBoolean("physicalCorrespondenceEstablished"))
        assertFalse(actual.getBoolean("canonicalWrite"))
    }
    @Test fun repeatedAppearanceAndInsufficientResourcesRemainUnqualified(){
        val left=anchor(1,"1".repeat(64),projection("7f00","7f00"))
        val right=anchor(2,"2".repeat(64),projection("7f00","7f00"))
        val actual=NexusE08TemporalApertures.observe(left,right,1_000_000,1_000_000){true}
        assertEquals(0,actual.getJSONArray("pairs").length())
        val deferred=NexusE08TemporalApertures.observe(left,right,32,1){true}
        assertEquals("resource-deferred",deferred.getString("state"))
        val sameClock=anchor(2,"2".repeat(64),projection("7f00","7f00"),time=1)
        assertEquals("no-strictly-advancing-presentation-clock",NexusE08TemporalApertures.observe(left,sameClock,1_000_000,1_000_000){true}.getString("state"))
        val other=anchor(2,"2".repeat(64),projection("7f00","007f"),sha="f".repeat(64))
        assertThrows(IllegalArgumentException::class.java){NexusE08TemporalApertures.observe(left,other,1_000_000,1_000_000){true}}
        assertThrows(IllegalArgumentException::class.java){NexusE08TemporalApertures.restore(left.body,"0".repeat(64))}
    }
}
