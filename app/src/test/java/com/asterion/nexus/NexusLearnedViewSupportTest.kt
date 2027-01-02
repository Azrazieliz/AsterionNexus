package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class NexusLearnedViewSupportTest {
    private fun field(w:Int,h:Int,center:Int,radius:Int)=NexusLearnedViewSupport.field(BooleanArray(w*h){i->val x=i%w;val y=i/w;abs(x-center)<=radius&&abs(y-h/2)<=radius},w,h)
    @Test fun exactSignedDistanceAndSymmetricEndpoints(){
        val mask=BooleanArray(11*9){it==4*11+5};val actual=NexusLearnedViewSupport.field(mask,11,9)
        assertEquals(1.0/(9*10.0/48),actual.signed[4*11+5],1e-12)
        assertEquals(-sqrt(2.0)/(9*10.0/48),actual.signed[3*11+4],1e-12)
        val a=field(17,19,7,3);val b=field(17,19,10,5);val t=field(17,19,9,4)
        val stat=NexusLearnedViewSupport.observe(a,b,t)
        val mirrored=NexusLearnedViewSupport.observe(b,a,t)
        assertArrayEquals(stat.gram,mirrored.gram,0.0);assertArrayEquals(stat.rhs,mirrored.rhs,0.0)
        val model=NexusLearnedViewSupport.Model(17,19,DoubleArray(30){i->(i-15)*.01},1e-4,2,646L,0)
        val p=NexusLearnedViewSupport.predict(a,b,model);val q=NexusLearnedViewSupport.predict(b,a,NexusLearnedViewSupport.Model.open(model.wire()))
        assertArrayEquals(p.baseline,q.baseline,0.0);assertArrayEquals(p.learned,q.learned,0.0);assertArrayEquals(p.support,q.support)
        for(i in p.support.indices)if((a.signed[i]>0)==(b.signed[i]>0))assertEquals(a.signed[i]>0,p.support[i])
    }
    @Test fun measuredMomentTransportIsSymmetricAndCannotChangeUnanimousSupport(){
        val a=field(17,19,7,3);val b=field(17,19,10,5);val t=field(17,19,9,4)
        val sa=NexusLearnedViewSupport.observe(a,b,t,aligned=true);val sb=NexusLearnedViewSupport.observe(b,a,t,aligned=true)
        assertEquals(35,sa.dimension);assertArrayEquals(sa.gram,sb.gram,1e-12);assertArrayEquals(sa.rhs,sb.rhs,1e-12)
        val model=NexusLearnedViewSupport.Model(17,19,DoubleArray(35){i->(i-15)*.01},1e-4,2,646L,0)
        val reopened=NexusLearnedViewSupport.Model.open(model.wire())
        val p=NexusLearnedViewSupport.predict(a,b,reopened);val q=NexusLearnedViewSupport.predict(b,a,reopened)
        assertArrayEquals(p.learned,q.learned,1e-12);assertArrayEquals(p.support,q.support)
        for(i in p.support.indices)if((a.signed[i]>0)==(b.signed[i]>0))assertEquals(a.signed[i]>0,p.support[i])
        val same=NexusLearnedViewSupport.predict(a,a,reopened)
        assertArrayEquals(a.signed,same.learned,1e-12)
    }
    @Test fun calibrationCannotCompensateOneFamilyWithAnother(){
        val model=NexusLearnedViewSupport.Model(17,19,DoubleArray(30),1e-4,2,646L)
        val a=NexusLearnedViewSupport.Calibration();a.correct[500]=10;a.wrong[400]=5
        val b=NexusLearnedViewSupport.Calibration();b.correct[600]=2;b.wrong[500]=3
        val calibrated=NexusLearnedViewSupport.calibrated(model,listOf(a,b))
        assertEquals(600,calibrated.confidenceBin)
        val net=NexusLearnedViewSupport.Calibration();net.correct[500]=10;net.wrong[500]=1;net.correct[600]=2
        assertEquals(500,NexusLearnedViewSupport.calibrated(model,listOf(net)).confidenceBin)
        assertEquals(600,NexusLearnedViewSupport.calibrated(model,sequenceOf(net),requireZeroWrong=true).confidenceBin)
        val reopened=NexusLearnedViewSupport.Calibration.open(b.wire());assertArrayEquals(b.correct,reopened.correct);assertArrayEquals(b.wrong,reopened.wrong)
    }
    @Test fun transparentSupportAndHiddenRgbCannotEnterShapeLearning(){
        val rgba=ByteArray(12*12*4);for(y in 3..8)for(x in 3..8)rgba[(y*12+x)*4+3]=255.toByte()
        val alternate=rgba.copyOf();for(i in alternate.indices step 4)if(alternate[i+3]==0.toByte())alternate[i]=255.toByte()
        assertArrayEquals(NexusLearnedViewSupport.observedSupport(rgba,12,12),NexusLearnedViewSupport.observedSupport(alternate,12,12))
        val uniform=ByteArray(12*12*4){255.toByte()};assertNull(NexusLearnedViewSupport.observedSupport(uniform,12,12))
    }
}
