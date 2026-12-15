package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NexusCanvasEditEvidenceTest{
    @Test fun changingOneInsideAlphaByteDoesNotChangeProtectedBytes(){
        fun partition(data:ByteArray,blocks:Int):Pair<String,String>{
            val proof=NexusCanvasEditEvidence.Partition(4,3,NexusCanvasCrop(1,1,3,2))
            var cursor=0
            while(cursor<data.size){
                val n=minOf(blocks,data.size-cursor)
                proof.add(data,cursor,n)
                cursor+=n
            }
            return proof.result()
        }
        val original=ByteArray(48){it.toByte()}
        val inside=original.copyOf().apply{this[23]=42}
        val outside=original.copyOf().apply{this[31]=42}
        val expected=partition(original,7)
        assertEquals(expected,partition(original,16))
        assertEquals(expected.first,partition(inside,5).first)
        assertNotEquals(expected.second,partition(inside,5).second)
        assertNotEquals(expected.first,partition(outside,9).first)
        assertEquals(expected.second,partition(outside,9).second)
    }
}
