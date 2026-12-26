package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class NexusArtworkGlobalFieldTest {
    @Test fun exactWholeProjectionKeepsThinEnergyAndExcludesHiddenColor() {
        val raw=ByteArray(8*4*4)
        for(p in 0 until 8*4)raw[p*4+3]=255.toByte()
        raw[0]=255.toByte();raw[1]=255.toByte();raw[2]=255.toByte()
        // Hidden red on the right half cannot be interpreted as a subject.
        raw[4*4]=255.toByte();raw[4*4+3]=0
        val file=File.createTempFile("whole-artwork",".rgba")
        try{
            file.writeBytes(raw)
            val hash=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(raw))
            val view=NexusArtworkGlobalField.project(file,8,4,2,2,hash){}
            assertEquals("[0,0,2,1]",view.getJSONArray("fitted").toString())
            val rgba=view.getString("rgba").chunked(2).map{it.toInt(16)}
            assertTrue(rgba[0] in 65..75);assertEquals(rgba[0],rgba[1]);assertEquals(rgba[0],rgba[2])
            assertEquals(255,rgba[3]);assertEquals(0,rgba[4]);assertEquals(0,rgba[5]);assertEquals(0,rgba[6])
            assertEquals(239,rgba[7]);assertTrue(rgba.drop(8).all{it==0})
            val receipt=JSONObject().put("schema","asterion.artwork-whole-parent-field/1").put("parentRasterSha256",hash)
                .put("projectionSha256",view.getString("projectionSha256")).put("fitted",view.getJSONArray("fitted"))
                .put("projectionResolution",JSONArray(listOf(2,2))).put("encoderKey","a".repeat(64)).put("latentSha256","b".repeat(64))
                .put("latentWireEncoding","f32le-hex").put("reusedEncoder",true)
            assertEquals("a".repeat(64) to "b".repeat(64),NexusArtworkGlobalField.verify(view,receipt,null,null))
            assertTrue(runCatching{NexusArtworkGlobalField.verify(view,receipt,"c".repeat(64),null)}.isFailure)
            assertTrue(runCatching{NexusArtworkGlobalField.project(file,8,4,2,2,"0".repeat(64)){} }.isFailure)
        }finally{file.delete()}
    }
}
