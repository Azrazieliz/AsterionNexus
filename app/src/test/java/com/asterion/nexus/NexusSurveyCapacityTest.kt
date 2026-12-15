package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class NexusSurveyCapacityTest {
    @Test fun nativeCanonicalProjectionKeepsTheReaderShareAndIsNotAFixedMegapixelLimit(){
        assertEquals(4_096L,NexusSurveyCapacity.canonicalPixels(8_191L))
        assertEquals(23_000_000L,NexusSurveyCapacity.canonicalPixels(46_000_000L))
        assertEquals(1L shl 62,NexusSurveyCapacity.canonicalPixels(Long.MAX_VALUE))
        assertTrue(runCatching{NexusSurveyCapacity.canonicalPixels(8_190)}.isFailure)
        assertTrue(runCatching{NexusSurveyCapacity.canonicalPixels(-1)}.isFailure)
    }

    @Test fun wholeStudyIncludesEarlierEvidenceAndRespectsIndependentLimits(){
        val free=1L shl 30
        fun room(type:String="K03",heap:Long=free,mem:Long=free,work:Long=free,reads:Long=free,
                 output:Long=free,space:Long=free)=
            NexusSurveyCapacity.capacity(type,heap,mem,work,reads,output,space)
        for(type in listOf("K01","K02","K03","K04"))assertTrue(room(type)>512)
        assertEquals(0L,room("K06"))
        assertEquals(0L,room(heap=8L shl 20))
        assertEquals(0L,room(mem=24L shl 20))
        assertEquals(0L,room(reads=0))
        assertEquals(0L,room(work=1))
        assertEquals(0L,room(output=1))
        assertEquals(0L,room(space=4L shl 20))
        assertTrue(room("K01",heap=64L shl 20)<room("K03",heap=64L shl 20))
    }

    @Test fun largerSelectionPreservesArithmeticOrderAndTheTerminalProjection(){
        val n=777
        val rows=List(n){i->DoubleArray(160){k->((i%31)*(k+7)%17)/17.0}}
        val nearest=DoubleArray(n){Double.POSITIVE_INFINITY}
        val old=mutableListOf<Int>()
        var current=n-1
        repeat(8){
            old.add(current)
            for(j in rows.indices){
                val d=rows[j].indices.sumOf{k->
                    val v=rows[j][k]-rows[current][k];v*v
                }
                nearest[j]=minOf(nearest[j],d)
            }
            nearest[current]= -1.0
            current=nearest.indices.maxByOrNull{nearest[it]}?:0
        }
        val order=NexusSurveyCapacity.selection(n,8,{rows[it]}){}
        assertArrayEquals(old.reversed().toIntArray(),order)
        assertEquals(n-1,order.last())
        assertEquals(8,order.distinct().size)
        assertEquals(0,NexusSurveyCapacity.selection(n,0,{error("no free slots")}){}.size)
    }

    @Test(expected=CancellationException::class)
    fun interruptedBankDoesNotBecomeAnApprovedSubset(){
        var checks=0
        NexusSurveyCapacity.selection(640,16,{doubleArrayOf(it.toDouble())}){
            if(++checks==12)throw CancellationException()
        }
    }
}
