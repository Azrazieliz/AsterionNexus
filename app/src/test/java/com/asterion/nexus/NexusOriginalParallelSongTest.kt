package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOriginalParallelSongTest {
    private fun observation(target:Double,first:Long=0,end:Long=40,extent:Long=80):NexusSingingDeliverySelection.Evidence{
        val p=NexusSingingDeliverySelection.Pitch(0,0,first,end,target,target,first,end)
        val note=NexusSingingDeliverySelection.Pcm(NexusSingingDeliverySelection.Span("fixture",first,end),1,0)
        return NexusSingingDeliverySelection.Evidence(listOf(note),listOf(p),emptyList(),8000,1,extent)
    }
    @Test fun exactObservedParallelRelationRequiresBothPerformedRolesAndClock(){
        val a=observation(200.0);val b=observation(300.0)
        assertEquals(1,NexusOriginalParallelSong.actualIntervals(a,b,longArrayOf(80)).length())
        assertThrows(IllegalArgumentException::class.java){NexusOriginalParallelSong.actualIntervals(a,observation(200.0),longArrayOf(80))}
        assertThrows(IllegalArgumentException::class.java){NexusOriginalParallelSong.actualIntervals(a,observation(300.0,40,80),longArrayOf(80))}
        assertThrows(IllegalArgumentException::class.java){NexusOriginalParallelSong.actualIntervals(a,observation(300.0,extent=79),longArrayOf(80))}
        assertThrows(IllegalArgumentException::class.java){NexusOriginalParallelSong.actualIntervals(a,b,longArrayOf(40,80))}
    }
    @Test fun acquiredEnsembleIntervalsAreContinuousRatherThanTemperedAdmission(){
        val a=observation(200.0);val b=observation(212.7)
        assertThrows(IllegalArgumentException::class.java){NexusOriginalParallelSong.actualIntervals(a,b,longArrayOf(80))}
        assertEquals(1,NexusOriginalParallelSong.actualIntervals(a,b,longArrayOf(80),booleanArrayOf(true)).length())
        assertThrows(IllegalArgumentException::class.java){NexusOriginalParallelSong.actualIntervals(a,observation(200.0),longArrayOf(80),booleanArrayOf(true))}
    }
}
