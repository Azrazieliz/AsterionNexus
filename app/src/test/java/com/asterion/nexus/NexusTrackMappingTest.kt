package com.asterion.nexus
import org.junit.Test
import org.junit.Assert.*
import java.nio.ByteBuffer
class NexusTrackMappingTest {
    @Test fun noSilentDefaultForMultipleTracks(){
        assertThrows(IllegalArgumentException::class.java){NexusTrackMapping.resolve(listOf(1,2),-2,false)}
        assertEquals(2,NexusTrackMapping.resolve(listOf(1,2),2,false))
        assertEquals(-1,NexusTrackMapping.resolve(listOf(1,2),-2,true))
        assertEquals(3,NexusTrackMapping.resolve(listOf(3),-2,false))
        assertEquals(-1,NexusTrackMapping.resolve(emptyList(),-2,false))
        assertThrows(IllegalArgumentException::class.java){NexusTrackMapping.resolve(emptyList(),3,false)}
    }

    @Test fun packetInterleavingMayChangeButClockPayloadAndKeyframesMayNot(){
        val sample=ByteBuffer.allocateDirect(6)
        fun put(proof:NexusTrackMapping.Packets,k:Int,i:Int,changed:String=""){
            sample.clear()
            sample.put(byteArrayOf(71,72,k.toByte(),i.toByte(),if(changed=="bytes")1 else 0,73))
            sample.position(2);sample.limit(5)
            val time=40_000L*i+if(changed=="clock")1_500L else 0L
            proof.observe(k,time,i==0 || changed=="sync",sample)
            assertEquals(2,sample.position())
            assertEquals(5,sample.limit())
        }
        fun verify(change:String){
            val input=NexusTrackMapping.Packets()
            for(i in 0..600){put(input,0,i);put(input,1,i)}
            val read=NexusTrackMapping.Packets(input)
            for(i in 0..600){
                if(change!="missing" || i!=600)put(read,1,i)
                put(read,0,i,if(i==256)change else "")
            }
            read.verify()
        }
        verify("")
        for(change in listOf("clock","sync","bytes","missing"))check(runCatching{verify(change)}.isFailure)
    }
}
