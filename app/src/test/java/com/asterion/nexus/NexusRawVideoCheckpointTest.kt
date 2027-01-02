package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusRawVideoCheckpointTest{
    val sha="a".repeat(64);val clock="b".repeat(64)
    val pixels=ByteArray(3*4096){(it*37).toByte()}
    private fun checkpoint(ordinal:Long=3,next:Long=8)=NexusRawVideoCheckpoint.create(
        sha,500_000_000L,clock,1,ordinal,20,next,1920,1080,
        JSONObject().put("numerator",371L).put("denominator",100L),pixels)
    @Test fun exactRasterAndClockReopenWithoutOriginal(){
        val a=checkpoint()
        val b=NexusRawVideoCheckpoint.restore(JSONObject(a.meta.toString()),pixels,a.digest)
        assertArrayEquals(pixels,b.rgb);assertEquals(a.pixel,b.pixel)
        assertEquals(371L,b.position.getLong("numerator"));assertEquals(8L,b.next)
        assertTrue(b.samePosition(500_000_000,3,sha,clock,1,20))
        assertTrue(b.samePosition(500_000_000,3,null,null,null,null))
        assertFalse(b.samePosition(500_000_001,3,sha,clock,1,20))
        assertFalse(b.samePosition(500_000_000,4,sha,clock,1,20))
        assertFalse(b.samePosition(500_000_000,3,sha,"c".repeat(64),1,20))
        assertFalse(b.samePosition(500_000_000,3,sha,clock,0,20))
        assertFalse(b.samePosition(500_000_000,3,sha,clock,1,19))
        assertFalse(b.finished)
    }
    @Test fun changedRasterOrReceiptNeverBecomesEvidence(){
        val a=checkpoint()
        val wrong=pixels.copyOf().also{it[120]=(it[120].toInt() xor 1).toByte()}
        assertThrows(IllegalArgumentException::class.java){NexusRawVideoCheckpoint.restore(a.meta,wrong,a.digest)}
        val changed=JSONObject(a.meta.toString()).put("ordinal",4)
        assertThrows(IllegalArgumentException::class.java){NexusRawVideoCheckpoint.restore(changed,pixels,a.digest)}
        val claimed=JSONObject(a.meta.toString()).put("canonicalWrite",true)
        assertThrows(IllegalArgumentException::class.java){NexusRawVideoCheckpoint.restore(claimed,pixels,NexusCorpusProtocol.digest(claimed))}
    }
    @Test fun finalFrameCannotSkipActualTail(){
        assertThrows(IllegalArgumentException::class.java){checkpoint(ordinal=3,next=20)}
        assertThrows(IllegalArgumentException::class.java){checkpoint(ordinal=3,next=3)}
        assertTrue(checkpoint(ordinal=19,next=20).finished)
    }
}
