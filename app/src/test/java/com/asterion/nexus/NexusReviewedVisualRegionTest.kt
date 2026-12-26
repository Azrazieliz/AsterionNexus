package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.InflaterInputStream

class NexusReviewedVisualRegionTest {
    private val source="a".repeat(64)
    private fun capture()=NexusReviewedVisualRegion.capture(source,JSONArray(listOf(5,8)),
        JSONArray().put(JSONArray(listOf(9,13))).put(JSONArray(listOf(20,24))).put(JSONArray(listOf(27,29))),10,0,"actual-aperture")
    @Test fun exactOriginalRunsHaveLosslessNativeCompatibleCompactRepresentation(){
        val actual=capture();val bytes=actual.getString("runsZlibHex").chunked(2).map{it.toInt(16).toByte()}.toByteArray()
        val raw=InflaterInputStream(ByteArrayInputStream(bytes)).use{it.readBytes()}
        assertArrayEquals(byteArrayOf(9,4,7,4,3,2),raw)
        assertEquals(NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw)),actual.getString("runDigest"))
        assertEquals(source,actual.getString("sourceSha256"));assertEquals(10,actual.getInt("sourcePixelCount"))
        assertFalse(actual.getBoolean("claimsCanonicalTruth"))
    }
    @Test fun missingOrNonExactRegionSupportCannotInventNewCoordinates(){
        assertTrue(runCatching{NexusReviewedVisualRegion.capture(source,JSONArray(listOf(5,8)),JSONArray(),0,0,"actual-aperture")}.isFailure)
        assertTrue(runCatching{NexusReviewedVisualRegion.capture(source,JSONArray(listOf(5,8)),JSONArray().put(JSONArray(listOf(9,41))),32,0,"actual-aperture")}.isFailure)
        assertTrue(runCatching{NexusReviewedVisualRegion.capture(source,JSONArray(listOf(5,8)),JSONArray().put(JSONArray(listOf(9,13))).put(JSONArray(listOf(12,14))),6,0,"actual-aperture")}.isFailure)
    }
    @Test fun actualWireGrantCanDeferOptionalReviewedSupportWithoutDroppingOtherMetadata(){
        val ordinary=JSONObject().put("scope","image").put("sourceTable","fusion_image_canonical_tags")
            .put("record",JSONObject().put("tag_name","owner-retained"))
        val review=JSONObject().put("scope","reviewed-region").put("sourceTable","fusion_e08_region_teaching")
            .put("record",JSONObject().put("source_support_json",capture()))
        val asset=JSONObject().put("metadata",JSONObject()).put("observations",JSONArray().put(ordinary).put(review))
        val base=JSONObject().put("metadata",JSONObject()).put("observations",JSONArray().put(ordinary))
        val grant=NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(base)).size+100
        NexusReviewedVisualRegion.fitAsset(asset,grant)
        assertEquals(1,asset.getJSONArray("observations").length())
        assertEquals("owner-retained",asset.getJSONArray("observations").getJSONObject(0).getJSONObject("record").getString("tag_name"))
        assertEquals(1,asset.getJSONObject("metadata").getInt("reviewedRegionSupportDeferred"))
    }
}
