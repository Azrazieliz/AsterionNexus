package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceLabArticulatorTest {
    private fun samples(family:String,round:String="independent-test"):DoubleArray{
        val bytes=NexusVoiceLabSignals.waveform(family,round)
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(48000,b.getInt(24));assertEquals(96000,b.getInt(40))
        b.position(44)
        return DoubleArray(48000){b.short/32768.0}
    }
    private fun power(a:DoubleArray,first:Int,count:Int,hz:Double):Double{
        var x=0.0;var y=0.0
        for(i in 0 until count){
            val w=.5-.5*cos(2*PI*i/(count-1));val angle=2*PI*hz*i/48000.0
            x+=w*a[first+i]*cos(angle);y+=w*a[first+i]*sin(angle)
        }
        return x*x+y*y
    }
    private fun centroid(a:DoubleArray,t:Double):Double{
        val start=(t*48000).toInt();val n=4800
        var p=0.0;var weighted=0.0
        for(hz in 100..5000 step 50){val energy=power(a,start,n,hz.toDouble());p+=energy;weighted+=energy*hz}
        return weighted/p
    }
    private fun periodicity(a:DoubleArray,t:Double):Double{
        val start=(t*48000).toInt();val count=4800
        var best=0.0
        for(lag in 130..550 step 2){
            var x=0.0;var y=0.0;var xy=0.0
            for(i in 0 until count-lag){val u=a[start+i];val v=a[start+i+lag];x+=u*u;y+=v*v;xy+=u*v}
            best=max(best,xy/sqrt(x*y))
        }
        return best
    }
    @Test fun independentChangingTractAndExcitationAreActualObservedPcm(){
        val a=samples("tract-transition-v1")
        val b=samples("voiced-release-v1")
        val initial=centroid(a,.04);val middle=centroid(a,.23)
        val periodic=periodicity(b,.04);val turbulence=periodicity(b,.43)
        // No direct access to the construction's trajectories here: measure
        // actual emitted PCM on distinct spectral and periodicity axes.
        println("centroid $initial -> $middle; periodicity $periodic -> $turbulence")
        assertTrue(abs(initial-middle)>150)
        assertTrue(periodic>turbulence+.15)
    }
    @Test fun actualPopulationHasIndependentPhysicalHoldoutsAndReproducibility(){
        val train=NexusVoiceLabArticulator.learningFamilies
        val held=NexusVoiceLabArticulator.testingFamilies
        assertTrue(NexusVoiceLabSignals.constructionFamilies.containsAll(train))
        assertTrue(NexusVoiceLabSignals.sealedFamilies.containsAll(held))
        assertTrue(train.toSet().intersect(held.toSet()).isEmpty())
        val digests=HashSet<Int>()
        for(f in train+held){
            val a=samples(f)
            assertTrue(a.all{it.isFinite()&&abs(it)<.90})
            assertTrue(a.count{it!=0.0}>40000)
            assertTrue(a.contentEquals(samples(f)))
            assertFalse(a.contentEquals(samples(f,"fresh-round")))
            assertTrue(digests.add(a.contentHashCode()))
        }
    }
}
