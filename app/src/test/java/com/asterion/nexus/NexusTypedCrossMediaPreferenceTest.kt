package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusTypedCrossMediaPreferenceTest {
    private fun work(domain:String,i:Int,preferred:Boolean,role:String="narrative")=
        NexusPersonalUnderstanding.Work(domain,"$domain-work-$i","$domain-cohort-$i",
            listOf(NexusPersonalUnderstanding.Facet(role,"continuity","continuous"),
                NexusPersonalUnderstanding.Facet(role,"pacing",if(preferred)"measured"else "rushed")))
    @Test fun nonvisualSharedTypedContrastsNeedIndependentTargetQualification(){
        val query=work("games",400,true)
        val target=(1..48).map{i->NexusPersonalUnderstanding.Example(work("games",i,i%2==0),
            if(i%2==0)92 else -76,"target-$i")}
        val source=(1..20).map{i->NexusPersonalUnderstanding.Example(work("books",i,i%2==0),
            if(i%2==0)92 else -76,"source-$i")}
        val base=checkNotNull(NexusPersonalUnderstanding.Transfer.predict(query,target,42))
        val shared=checkNotNull(NexusPersonalUnderstanding.Transfer.predict(query,target,42,crossMedia=source))
        assertTrue(shared.family!!.contains("cross-medium-calibrated"))
        assertTrue(shared.rating>base.rating)
        assertTrue(shared.evidenceReferences.any{it.startsWith("source-")})
        val contrary=checkNotNull(NexusPersonalUnderstanding.Transfer.predict(query,target,42,crossMedia=source.map{it.copy(score=-it.score)}))
        assertEquals(base.rating,contrary.rating)
        assertNull(NexusPersonalUnderstanding.Transfer.predict(query,emptyList(),42,crossMedia=source))
        assertTrue(NexusPersonalUnderstanding.dependencyTerms(query).any{it.startsWith("transfer:")&&it.contains("pacing")})
    }
    @Test fun genericWordsAndUnverifiedVisualSemanticsAreNotCrossDomainAxes(){
        for(role in listOf("observed","subject","treatment")){
            val query=work("books",400,true,role)
            assertFalse(NexusPersonalUnderstanding.dependencyTerms(query).any{it.startsWith("transfer:")})
        }
    }
}
