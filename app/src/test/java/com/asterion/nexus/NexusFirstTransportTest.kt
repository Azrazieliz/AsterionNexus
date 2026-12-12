package com.asterion.nexus

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusFirstTransportTest {
    private val source=File("/private/selected.pack")
    private val selected=JSONArray().put(JSONObject().put("kind",6).put("offset",0)
        .put("length",3).put("expectedSha256","a".repeat(64)).put("expectedDigest","b".repeat(64)))

    @Test fun genesisUsesTheOnePrivatePackAndPreservesExactSignedExtents(){
        val wire=NexusFirstFiles.sourceTransport(selected,source,3,true)
        assertEquals(source.path,wire.getJSONObject("sourcePack").getString("path"))
        assertEquals(3L,wire.getJSONObject("sourcePack").getLong("bytes"))
        assertEquals(selected.toString(),wire.getJSONArray("chunks").toString())
        assertFalse(wire.getJSONArray("chunks").getJSONObject(0).has("path"))
        assertThrows(IllegalArgumentException::class.java){
            NexusFirstFiles.sourceTransport(selected,File("relative.pack"),3,true)
        }
    }

    @Test fun manualReaderUsesLegacySourceWithoutMutatingThePlan(){
        val wire=NexusFirstFiles.sourceTransport(selected,source,3,false)
        assertFalse(wire.has("sourcePack"))
        assertEquals(source.path,wire.getJSONArray("chunks").getJSONObject(0).getString("path"))
        assertFalse(selected.getJSONObject(0).has("path"))
    }
}
