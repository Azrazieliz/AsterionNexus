package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE08HeldExposureTest{
    val a="a".repeat(64);val b="b".repeat(64);val z="c".repeat(64)
    @Test fun physicalCustodySurvivesRenamingAndEncoderBasisChanges(){
        val historic=JSONObject().put("source",a).put("group",b).put("duplicateGroup",z)
            .put("artistGroup","d".repeat(64)).put("projectionDigest","e".repeat(64))
        val new=JSONObject().put("source","f".repeat(64)).put("group","0".repeat(64)).put("duplicateGroup",z)
            .put("artistGroup","1".repeat(64)).put("projectionDigest","2".repeat(64))
        assertTrue(NexusE08HeldExposure.keys(historic).intersect(NexusE08HeldExposure.keys(new)).isNotEmpty())
        val disputed=JSONObject().put("source","3".repeat(64))
            .put("unresolvedArtistGroups",JSONArray(listOf("d".repeat(64),"f".repeat(64))))
        assertTrue(NexusE08HeldExposure.keys(historic).intersect(NexusE08HeldExposure.keys(disputed)).isNotEmpty())
        assertTrue(NexusE08HeldExposure.keys(historic).intersect(NexusE08HeldExposure.keys(JSONObject().put("source","4".repeat(64)))).isEmpty())
    }
    @Test fun indexedFingerprintBandsNeverMissFourBitBridge(){
        val reference="0".repeat(32)
        val bridge="f"+"0".repeat(31)
        assertTrue(NexusE08HeldExposure.near(reference,bridge))
        assertTrue(NexusE08HeldExposure.bands(reference).intersect(NexusE08HeldExposure.bands(bridge).toSet()).isNotEmpty())
        assertFalse(NexusE08HeldExposure.near(reference,"ff"+"0".repeat(30)))
        assertFalse(NexusE08HeldExposure.near(reference,"0"))
    }
}
