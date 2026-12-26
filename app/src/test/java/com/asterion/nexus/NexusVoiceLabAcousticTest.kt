package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceLabAcousticTest {
    @Test fun nonzeroOppositeChannelDcIsNotAcousticEvidence(){
        val detector=NexusVoiceLabDataset.AcousticAccumulator(2)
        repeat(128){
            detector.sample(0,200L,.2)
            detector.sample(1,-200L,-.2)
        }
        assertEquals(0.0,detector.acRms(),1e-12)
        assertEquals(0L,detector.changes)
        assertEquals(.2,detector.maximumDc(),1e-12)
    }
    @Test fun trueWaveVariationSurvivesDcOffsets(){
        val detector=NexusVoiceLabDataset.AcousticAccumulator(2)
        repeat(128){i->
            val alternating=if(i%2==0)1 else -1
            detector.sample(0,(200+100*alternating).toLong(),.2+.1*alternating)
            detector.sample(1,(-200+100*alternating).toLong(),-.2+.1*alternating)
        }
        assertEquals(.1,detector.acRms(),1e-12)
        assertEquals(254L,detector.changes)
    }
}
