package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class NexusReviewStatementsTest {
    private val wire=NexusReviewStatements
    private fun value()=JSONObject().put("old",JSONArray().put(1000.0).put(-0.0).put(1000))
        .put("name","義".repeat(23000)).put("proof",JSONObject().put("bytes","00"))

    @Test fun signedPagesMatchHistoricalEncodingAndAreClearedAfterTransfer(){
        val row=value()
        val original=NexusSymbolicRequest.signed(row)
        var transferred=arrayOf<ByteArray>()
        NexusReviewStatements.Pages(original.size){}.use{pages->
            NexusSymbolicRequest.stream(row,pages)
            pages.send{blocks,n,sha->
                transferred=blocks
                assertTrue(blocks.size>1)
                assertEquals(original.size,n)
                assertEquals(NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(original)),sha)
                val out=ByteArrayOutputStream()
                for(block in blocks)out.write(block,0,minOf(block.size,n-out.size()))
                assertArrayEquals(original,out.toByteArray())
            }
            assertTrue(runCatching{pages.send{_,_,_->Unit}}.isFailure)
        }
        assertTrue(transferred.all{block->block.all{it==0.toByte()}})
        val stored=ByteArrayOutputStream()
        NexusIntegratedControl.write(stored,row,original.size.toLong())
        assertArrayEquals(original,stored.toByteArray())
    }

    @Test fun overflowCancellationAndIncorrectNumericKindsCannotSubstituteForEvidence(){
        val row=value()
        val size=NexusSymbolicRequest.signed(row).size
        assertTrue(runCatching{NexusReviewStatements.Pages(size-1){}.use{NexusSymbolicRequest.stream(row,it)}}.isFailure)
        assertTrue(runCatching{NexusIntegratedControl.write(ByteArrayOutputStream(),row,size.toLong()-1)}.isFailure)
        var polls=0
        assertTrue(runCatching{NexusReviewStatements.Pages(size){check(++polls<3)}
            .use{NexusSymbolicRequest.stream(row,it)}}.isFailure)
        assertTrue(wire.same(row,value()))
        assertFalse(wire.same(0.0,-0.0))
        assertFalse(wire.same(1000.0,1000))
        assertTrue(wire.same(1000,1000L))
    }

    @Test fun regionIsHeapDerivedAndKeepsThePriorFormat(){
        assertEquals(8 shl 20,wire.recordWindow(96L shl 20))
        assertEquals(32 shl 20,wire.recordWindow(512L shl 20))
        assertEquals(64 shl 20,wire.recordWindow(4L shl 30))
    }
}
