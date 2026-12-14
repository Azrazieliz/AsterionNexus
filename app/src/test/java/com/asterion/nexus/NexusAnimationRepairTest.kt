package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationRepairTest{
    private val p=NexusCorpusProtocol
    private val scope=E04Repair(4,2,1,3,1,0,3,1)
    private val parent=p.digest("parent")
    private fun input(n:Int)=ByteArray(32){(it+n).toByte()}
    @Test fun rectangleAndTimePreserveEveryOtherRgbaByte(){
        val repair=NexusAnimationRepair(scope,4)
        repeat(4){frame->
            val source=input(frame)
            val proposed=ByteArray(32){101}
            repair.enforce(frame,source,proposed,null){}
            for(i in proposed.indices){
                val editable=frame in 1..2&&i in 4..11
                assertEquals(if(editable)101 else source[i].toInt(),proposed[i].toInt())
            }
        }
        val row=repair.evidence(parent)
        assertEquals(4L,row.getLong("changed"))
        assertEquals(28L,row.getLong("protected"))
        assertEquals(4L,row.getLong("editable"))
        assertTrue(p.same(row,NexusAnimationRepair.summary(row,4)))
        assertTrue(runCatching{NexusAnimationRepair.summary(row.put("protected",1),4)}.isFailure)
    }
    @Test fun learnedSelectionCanOnlyReduceTheEditableSetAndIsRequiredOnEveryPermittedFrame(){
        val guarded=scope.copy(threshold=128)
        val repair=NexusAnimationRepair(guarded,3)
        repair.enforce(0,input(0),ByteArray(32),null){}
        assertTrue(runCatching{repair.enforce(1,input(1),ByteArray(32),null){}}.isFailure)
        for(frame in 1..2){
            val proposal=ByteArray(32){42}
            val source=input(frame)
            repair.enforce(frame,source,proposal,ByteArray(8){if(it==1)127 else (-1).toByte()}){}
            assertArrayEquals(source.copyOf(8),proposal.copyOf(8))
            assertArrayEquals(ByteArray(4){42},proposal.copyOfRange(8,12))
            assertArrayEquals(source.copyOfRange(12,32),proposal.copyOfRange(12,32))
        }
        val result=repair.evidence(parent)
        assertEquals(2L,result.getLong("changed"))
        assertTrue(p.sha.matches(result.getString("probabilitySha256")))
    }
    @Test fun rejectInvalidBoundsAndFalseCompletion(){
        for(bad in listOf(scope.copy(first=-1),scope.copy(until=1),scope.copy(left=3),scope.copy(bottom=3),
            scope.copy(threshold=0),scope.copy(first=0,until=3,left=0,right=4,bottom=2)))
            assertTrue(runCatching{bad.check(3)}.isFailure)
        assertEquals(scope,E04Repair.read(JSONObject(p.canonical(scope.json()))))
        assertTrue(runCatching{E04Repair.read(scope.json().put("file","local"))}.isFailure)
        val same=NexusAnimationRepair(scope,3)
        for(i in 0..2)same.enforce(i,input(i),input(i),null){}
        assertTrue(runCatching{same.evidence(parent)}.isFailure)
    }
}
