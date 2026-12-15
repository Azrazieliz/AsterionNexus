package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusEpisodeStoragePhasesTest {
    @Test fun selectedTracksDoNotInflatePublicationOrIntroduceTheFormerEightGiBLimit(){
        val video=5L shl 30
        val selected=12L shl 30
        val index=1L shl 20
        assertEquals(video+selected+index,NexusVideoExport.phaseBytes(video,selected,index))
        assertEquals(video+index,NexusVideoExport.phaseBytes(video,0L,index))
        assertThrows(ArithmeticException::class.java){NexusVideoExport.phaseBytes(Long.MAX_VALUE,1L)}
        assertThrows(IllegalArgumentException::class.java){NexusVideoExport.phaseBytes(0L,-1L)}
    }
    @Test fun identicalVideoBytesDoNotTransferAnExactLocationHold(){
        val sha="a".repeat(64)
        val left=NexusRegistry.Item(16L,sha,"episode.mp4","video/mp4","device","one",4096L)
        val right=NexusRegistry.Item(28L,sha,"episode.mp4","video/mp4","device","two",4096L)
        val a=NexusVideoExport.locationPin(left,null)
        val b=NexusVideoExport.locationPin(right,null)
        assertEquals(sha,a.getString("sha256"))
        assertEquals(sha,b.getString("sha256"))
        assertNotEquals(NexusCorpusProtocol.digest(a),NexusCorpusProtocol.digest(b))
        assertFalse(a.toString().contains("episode.mp4"))
    }
    @Test fun untouchedLegacyManifestRetainsItsKeyAndExactAliasesGetDistinctKeys(){
        val ids=listOf("a".repeat(64),"b".repeat(64))
        val old=NexusEpisodeAssembly.identity("Season",ids,null)
        val first=org.json.JSONArray().put(org.json.JSONObject().put("sha256",ids[0]).put("location",2L))
        val other=org.json.JSONArray().put(org.json.JSONObject().put("sha256",ids[0]).put("location",3L))
        assertEquals("assembly-v2:Season:"+ids.joinToString(","),old)
        assertNotEquals(old,NexusEpisodeAssembly.identity("Season",ids,first))
        assertNotEquals(NexusEpisodeAssembly.identity("Season",ids,first),NexusEpisodeAssembly.identity("Season",ids,other))
    }
}
