package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE08OrdinarySemanticTest {
    private fun sha(n:Int)=NexusCorpusProtocol.digest("fixture:$n")
    private fun pin(n:Int,artist:String,partition:String)=JSONObject().put("source",sha(n)).put("group",sha(n+100))
        .put("raster",sha(n+200)).put("location",sha(n+300)).put("projectionDigest",sha(n+400))
        .put("duplicateGroup",sha(n+500)).put("artistGroup",artist).put("partition",partition)
    @Test fun artistPartitionStableAndDuplicateOrCrossArtistLeakageIsRejected(){
        val a=pin(1,sha(999),"study")
        val b=pin(2,sha(999),"study")
        assertEquals(NexusE08OrdinarySemantic.partition(a),NexusE08OrdinarySemantic.partition(b))
        assertTrue(NexusE08OrdinarySemantic.independent(a,b))
        b.put("partition","held")
        assertFalse(NexusE08OrdinarySemantic.independent(a,b))
        b.put("artistGroup",sha(998))
        assertTrue(NexusE08OrdinarySemantic.independent(a,b))
        b.put("duplicateGroup",a.getString("duplicateGroup"))
        assertFalse(NexusE08OrdinarySemantic.independent(a,b))
    }
}
