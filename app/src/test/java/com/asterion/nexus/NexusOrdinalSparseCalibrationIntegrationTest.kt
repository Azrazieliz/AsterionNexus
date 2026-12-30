package com.asterion.nexus

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class NexusOrdinalSparseCalibrationIntegrationTest {
    private fun work(i:Int,x:Double,revision:String="producer-revision"):NexusPersonalUnderstanding.Work{
        val digest=i.toString(16).padStart(64,'0')
        return NexusPersonalUnderstanding.Work("audio","sha:$digest","cohort-$i",
            representations=listOf(NexusPersonalUnderstanding.Representation("ordinal-native-space",revision,digest,listOf(x),"fixture:$digest")))
    }
    @Test fun sparseOrdinaryPredictionUsesActualPairEvidenceAndSealedRatings(){
        val choices=(0..7).map{i->NexusPersonalUnderstanding.OrdinalExample(work(i+1,.70+.02*i),work(i+20,.12+.02*i),"pair-$i")}
        val target=(0..5).map{i->val x=.15+.70*i/5;NexusPersonalUnderstanding.Example(work(i+100,x),(140*x-100).roundToInt(),"rating-$i")}
        val query=work(999,.25)
        val actual=checkNotNull(NexusPersonalUnderstanding.Transfer.predict(query,target,42L,pairs=choices))
        assertEquals("native-ordinal-sealed-calibration",actual.family)
        assertTrue(actual.rating< -50&&actual.confidence>.5)
        assertTrue(actual.evidenceReferences.any{it.startsWith("pair-")})
        val mismatched=choices.map{it.copy(preferred=it.preferred.copy(representations=it.preferred.representations.map{r->r.copy(revision="wrong")}))}
        val other=NexusPersonalUnderstanding.Transfer.predict(query,target,42L,pairs=mismatched)
        assertFalse(other?.family=="native-ordinal-sealed-calibration")
        assertNull(NexusPersonalUnderstanding.Transfer.predict(query,emptyList(),42L,pairs=choices))
    }
}
