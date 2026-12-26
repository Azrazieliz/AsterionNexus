package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ln1p
import kotlin.math.sqrt

class NexusCreatorPulseObservationTest{
    private fun observed(fit:Int,held:Int,tail:Int=0):JSONObject{
        val frames=20000L+tail
        val observation=NexusCreatorPulseObservation(1000,frames)
        for(i in 0 until frames){
            val local=if(i<10000)i else i-10000
            val period=if(i<10000)fit else held
            observation.frameEnergy(if(local%period in 20L..29L)0.81 else 0.0)
        }
        return observation.finish()
    }
    private fun peak(report:JSONObject,lag:Int):JSONObject{
        val rows=report.getJSONArray("fitSelectedLocalPeaks")
        return (0 until rows.length()).map(rows::getJSONObject).single{it.getInt("lagBlocks")==lag}
    }
    private fun recurrence(stats:JSONObject):Double{
        val norm=sqrt(stats.getDouble("priorPower")*stats.getDouble("currentPower"))
        return if(norm>0.0)stats.getDouble("crossProduct")/norm else 0.0
    }
    @Test fun independentlyWithheldPulseChangesRatherThanInfluencesFit(){
        val same=observed(500,500)
        val changed=observed(500,700)
        val fit=peak(changed,50)
        assertEquals(1.0,recurrence(fit.getJSONObject("fit")),1e-12)
        assertEquals(1.0,recurrence(peak(same,50).getJSONObject("withheld")),1e-12)
        assertEquals(0.0,recurrence(fit.getJSONObject("withheld")),1e-12)
        assertEquals(peak(same,50).getJSONObject("fit").toString(),fit.getJSONObject("fit").toString())
        assertEquals(0,changed.getInt("crossSplitPairs"))
        assertEquals(10000L,changed.getLong("fitEndFrame"))
        assertFalse(changed.getBoolean("tempoEstablished"))
    }
    @Test fun sparsePairsAndCumulativePowersMatchIndependentDenseReadback(){
        val report=observed(500,500,3)
        val row=peak(report,50).getJSONObject("fit")
        val flux=DoubleArray(1000){i->if(i%50==2)ln1p(sqrt(.81)*1000)else 0.0}
        var product=0.0;var a=0.0;var z=0.0
        for(i in 50 until flux.size){product+=flux[i-50]*flux[i];a+=flux[i-50]*flux[i-50];z+=flux[i]*flux[i]}
        assertEquals(950L,row.getLong("pairs"))
        assertEquals(product,row.getDouble("crossProduct"),1e-9)
        assertEquals(a,row.getDouble("priorPower"),1e-9)
        assertEquals(z,row.getDouble("currentPower"),1e-9)
        val fit=report.getJSONObject("fit")
        // Actual onset products rather than a 333 × 1000 dense grid.
        assertTrue(fit.getLong("nonzeroProducts")<1000)
        assertEquals(3L,report.getLong("partialTailFrames"))
        assertTrue(report.getBoolean("wholeFrameCoverage"))
    }
}
