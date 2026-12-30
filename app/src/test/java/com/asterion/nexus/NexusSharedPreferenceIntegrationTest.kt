package com.asterion.nexus

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class NexusSharedPreferenceIntegrationTest {
    private fun work(domain:String,i:Int,x:Double,revision:String="exact-shared-revision"):NexusPersonalUnderstanding.Work{
        val digest=i.toString(16).padStart(64,'0')
        return NexusPersonalUnderstanding.Work(domain,"sha:$digest","cohort-$i",
            representations=listOf(NexusPersonalUnderstanding.Representation("shared-native-acoustic",revision,
                digest,listOf(x),"fixture:$digest")))
    }
    @Test fun ordinaryPredictionAcceptsQualifiedCrossDomainNativeResponseAndRejectsMismatchedSpace(){
        val src=(0..23).map{i->val x=i/23.0;NexusPersonalUnderstanding.Example(work("audio",i+1,x),(180*x-90).roundToInt(),"src-$i")}
        val target=(0..5).map{i->val x=.15+.70*i/5;NexusPersonalUnderstanding.Example(work("video",i+100,x),(140*x-100).roundToInt(),"target-$i")}
        val query=work("video",999,.25)
        val actual=checkNotNull(NexusPersonalUnderstanding.Transfer.predict(query,target,42L,sharedMedia=src))
        assertEquals("native-shared-space-calibrated",actual.family)
        assertTrue(actual.rating< -50&&actual.confidence>.5)
        assertEquals(42L,actual.revision)
        assertTrue(actual.evidenceReferences.any{it.startsWith("src-")})
        val other=src.map{it.copy(work=it.work.copy(representations=it.work.representations.map{r->r.copy(revision="different")}))}
        val rejected=NexusPersonalUnderstanding.Transfer.predict(query,target,42L,sharedMedia=other)
        assertFalse(rejected?.family=="native-shared-space-calibrated")
        assertNull(NexusPersonalUnderstanding.Transfer.predict(query,emptyList(),42L,sharedMedia=src))
        assertTrue(NexusPersonalUnderstanding.dependencyTerms(query).any{it.startsWith("shared-native:representation:")})
    }
}
