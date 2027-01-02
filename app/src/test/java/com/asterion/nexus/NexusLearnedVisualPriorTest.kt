package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
class NexusLearnedVisualPriorTest{
    private fun example(w:Int,h:Int,seed:Int):ByteArray=ByteArray(w*h*4){i->val x=(i/4)%w;val y=i/(4*w);val k=i%4
        (if(k==3)255 else ((x*13+y*7+(x*y*seed)%97+k*11) and 255)).toByte()}
    @Test fun fittedRepresentationConsumesOnlyCoarseAndConservesObservedMass(){
        val a=example(33,31,3);val b=example(37,29,5)
        val sa=NexusLearnedVisualPrior.observe(a,33,31);val sb=NexusLearnedVisualPrior.observe(b,37,29)
        val model=checkNotNull(NexusLearnedVisualPrior.fit(listOf(sa,sb)))
        assertEquals(sa.observations+sb.observations,model.observations)
        val restored=NexusLearnedVisualPrior.Model.open(model.wire())
        val target=example(31,35,7);val coarse=NexusLearnedVisualPrior.coarse(target,31,35)
        assertArrayEquals(NexusLearnedVisualPrior.rgba(coarse,model),NexusLearnedVisualPrior.rgba(coarse,restored))
        val e=NexusLearnedVisualPrior.evaluate(target,31,35,model)
        assertTrue(e.baseline.conservation<=1e-10&&e.learned.conservation<=1e-10)
    }
    @Test fun hiddenRgbCannotTeachAndUniformSourcesDoNotInventCoefficients(){
        val a=ByteArray(12*12*4);val changed=a.copyOf();for(i in changed.indices step 4)changed[i]=255.toByte()
        val x=NexusLearnedVisualPrior.observe(a,12,12);val y=NexusLearnedVisualPrior.observe(changed,12,12)
        assertEquals(x.wire().toString(),y.wire().toString());assertNull(NexusLearnedVisualPrior.fit(listOf(x,y)))
        val rgba=example(11,13,9);val stats=NexusLearnedVisualPrior.observe(rgba,11,13,2)
        assertArrayEquals(stats.gram,NexusLearnedVisualPrior.Stats.open(stats.wire()).gram,0.0)
        assertArrayEquals(stats.rhs,NexusLearnedVisualPrior.Stats.open(stats.wire()).rhs,0.0)
    }
}
