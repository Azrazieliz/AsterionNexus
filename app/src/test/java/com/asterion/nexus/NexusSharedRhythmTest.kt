package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSharedRhythmTest{
    @Test fun exactCompatibleMasterPhaseOffsetsDoNotRewriteIndependentLayers(){
        val tracks=listOf(NexusSharedRhythm.Track(0,120),NexusSharedRhythm.Track(125_000,120),
            NexusSharedRhythm.Track(500_000,90),NexusSharedRhythm.Track(125_000,null),
            NexusSharedRhythm.Track(375_000,120))
        assertEquals(listOf(0L,6000L,null,null,18000L),NexusSharedRhythm.origins(tracks,48000,true))
        assertEquals(List(5){null},NexusSharedRhythm.origins(tracks,48000,false))
        assertEquals(5513L,NexusSharedRhythm.origins(tracks,44100,true)[1])
    }
}
