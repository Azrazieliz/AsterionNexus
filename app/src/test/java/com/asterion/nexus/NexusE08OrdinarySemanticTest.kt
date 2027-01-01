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

    @Test fun pagedSourceRosterRetainsCustodyWithoutResidentProjectionAndBalancesActualResourceFallback(){
        val wire=pin(1,sha(999),"study")
            .put("projection",JSONObject().put("large", "a".repeat(1_000_000)))
            .put("topics",org.json.JSONArray(listOf("BG001")))
        val compact=NexusE08OrdinarySemantic.pagePin(wire)
        assertFalse(compact.has("projection"))
        assertFalse(compact.has("topics"))
        assertEquals(wire.getString("projectionDigest"),compact.getString("projectionDigest"))
        assertTrue(NexusE08OrdinarySemantic.descriptorExtent(compact)<4096)
        val lanes=(0..3).flatMap{lane->List(10){lane}}
        val retry=NexusE08OrdinarySemantic.retryIndices(lanes).map{lanes[it]}
        assertEquals(mapOf(0 to 5,1 to 5,2 to 5,3 to 5),retry.groupingBy{it}.eachCount())
        assertTrue(NexusE08OrdinarySemantic.retryIndices(listOf(0,0,1,1,2,2,3,3)).isEmpty())
    }

    @Test fun completedResourceWindowAdvancesButDoesNotExhaustTheLibrary(){
        val initial=NexusE08OrdinarySemantic.SweepCursor()
        val (cursor,advanced)=NexusE08OrdinarySemantic.advanceSweep(initial,NexusE08OrdinarySemantic.FitCursor(4120,2))
        assertTrue(advanced)
        assertEquals(4120,cursor.after)
        assertFalse(cursor.exhausted)
        val (unchanged,blocked)=NexusE08OrdinarySemantic.advanceSweep(cursor,NexusE08OrdinarySemantic.FitCursor(4120,2))
        assertFalse(blocked)
        assertEquals(cursor,unchanged)
        val (end,exhausted)=NexusE08OrdinarySemantic.advanceSweep(cursor,NexusE08OrdinarySemantic.FitCursor(9711,1))
        assertTrue(exhausted)
        assertEquals(NexusE08OrdinarySemantic.SweepCursor(0,true),end)
        val (wrapped,repeat)=NexusE08OrdinarySemantic.advanceSweep(end,NexusE08OrdinarySemantic.FitCursor(12,2))
        assertFalse(repeat)
        assertEquals(NexusE08OrdinarySemantic.SweepCursor(12,true),wrapped)
    }
}
