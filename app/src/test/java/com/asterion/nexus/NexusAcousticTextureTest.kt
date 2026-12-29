package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class NexusAcousticTextureTest {
    @Test fun actualNeutralTextureIsFiniteAndNonOrdered(){
        val quiet=NexusAcousticTexture(16000)
        val noise=NexusAcousticTexture(16000)
        val pulsed=NexusAcousticTexture(16000)
        val random=Random(43)
        repeat(48000){i->
            val v=random.nextDouble(-0.2,0.2)
            val pulse=if(i%8000<1600)v else 0.0
            quiet.frame(0.0,0.0,0.0)
            noise.frame(v,v,v*v)
            pulsed.frame(pulse,pulse,pulse*pulse)
        }
        val z=quiet.finish();val n=noise.finish();val p=pulsed.finish()
        assertEquals(15,n.size)
        assertTrue((z+n+p).all{it.isFinite()&&it in 0.0..1.0})
        assertEquals(0.0,z[9],0.0)
        assertTrue(n[9]>p[9])
        assertTrue(p[11]>n[11])
        assertTrue(n[7]>0)
    }
}
