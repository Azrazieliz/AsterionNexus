package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NexusCreatorPersonalSourceTest {
    private fun source(count:Int,left:(Int)->Int)=ByteBuffer.allocate(count*4).order(ByteOrder.LITTLE_ENDIAN).apply {
        repeat(count) { i-> putShort(left(i).toShort());putShort((-i).toShort()) }
    }.array()

    @Test fun capturedStereoIsPlanarAndBitExactOnTheNativeClock() {
        val pcm=source(256){ if(it==0)-32768 else it }
        val bytes=NexusCreatorPersonalSource.projectPcm(pcm,8000,0)
        assertEquals(NexusCreatorIntake.bytes(1),bytes.size)
        val data=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(-1.0f,data.float,0f)
        assertEquals(255/32768f,data.getFloat(255*4),0f)
        assertEquals(-255/32768f,data.getFloat(511*4),0f)
    }

    @Test fun aFractionalIntervalHasNoSyntheticTailOrDiscardedFirstSample() {
        val pcm=source(513){if(it==0 || it==512) 16384 else 0}
        val output=NexusCreatorPersonalSource.projectPcm(pcm,16000,4000)
        val data=ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.125f,data.getFloat(0),0f)
        assertEquals(0.125f,data.getFloat(255*4),0f)
        assertTrue(runCatching { NexusCreatorPersonalSource.projectPcm(pcm.copyOf(512*4),16000,4000) }.isFailure)
        assertTrue(runCatching { NexusCreatorPersonalSource.projectPcm(pcm,16000,0) }.isFailure)
    }

    @Test fun suggestionsUseBothChannelsAndNeverClaimAnUnmeasuredPosition() {
        val source=NexusCreatorPersonalSource
        val silent=ByteArray(NexusCreatorIntake.bytes(1))
        fun detail(at:Int,v:Float)=ByteBuffer.allocate(silent.size).order(ByteOrder.LITTLE_ENDIAN).putFloat(at*4,v).array()
        val once=source.guide(0L){silent}
        assertEquals(1,once.positions)
        assertNull(once.suggestedMs)
        val guide=source.guide(96L){when(it){
            32L->detail(0,0.25f)
            64L,96L->detail(511,-0.5f)
            else->silent
        }}
        assertEquals(4,guide.positions)
        assertEquals(64L,checkNotNull(guide.suggestedMs))
        val last=134217694L
        val visited=mutableListOf<Long>()
        val large=source.guide(last){time->
            visited.add(time)
            if(time==last)detail(0,1f) else silent
        }
        assertEquals(128,visited.size)
        assertEquals(visited.distinct().sorted(),visited)
        assertEquals(0L,visited.first())
        assertEquals(last,checkNotNull(large.suggestedMs))
        assertTrue(runCatching{source.guide(32L){detail(0,Float.NaN)}}.isFailure)
    }
}
