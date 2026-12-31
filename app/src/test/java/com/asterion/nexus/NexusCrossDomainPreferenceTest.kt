package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCrossDomainPreferenceTest {
    private fun values(high:Boolean)=if(high)listOf(1.0,0.02) else listOf(0.02,1.0)
    private fun example(domain:String,i:Int,high:Boolean,score:Int=if(high)90 else -90,cohort:String="$domain-$i",
                        revision:String="exact-issued-motion-v1"):NexusPersonalUnderstanding.Example {
        val hash=i.toString(16).padStart(64,'0')
        return NexusPersonalUnderstanding.Example(NexusPersonalUnderstanding.Work(domain,"sha:$hash",cohort,representations=listOf(
            NexusPersonalUnderstanding.Representation("actual-shared-motion",revision,hash,values(high),"retained-$hash"))),
            score,"owner-$domain-$i")
    }
    private fun donor(domain:String,base:Int,reverse:Boolean=false)=(1..8).map{i->
        val high=i%2==0
        example(domain,base+i,high,if(high!=reverse)90 else -90)
    }
    @Test fun unseenDomainReceivesGenuineWholeDomainQualifiedSuggestion(){
        val foreign=donor("artworks",100)+donor("cosplays",200)
        val query=example("video",300,true).work
        val prediction=NexusPersonalUnderstanding.Transfer.predict(query,emptyList(),17,sharedMedia=foreign)
        assertNotNull(prediction)
        val p=prediction!!
        assertEquals("native-cross-domain-heldout-response",p.family)
        assertTrue(p.rating>65)
        assertTrue(p.confidence>=0.5)
        assertEquals(17L,p.revision)
        assertTrue(p.evidenceReferences.isNotEmpty())
        assertTrue(p.evidenceReferences.all{receipt->foreign.any{it.event==receipt}})
        val lower=NexusPersonalUnderstanding.Transfer.predict(example("video",301,false).work,emptyList(),17,
            sharedMedia=foreign)
        assertNotNull(lower)
        assertTrue(lower!!.rating < -65)
    }
    @Test fun contradictingDomainsAndActualTargetJudgmentDoNotTransfer(){
        val a=donor("artworks",100)
        val b=donor("cosplays",200)
        val query=example("video",300,true).work
        assertNull(NexusPersonalUnderstanding.Transfer.predict(query,emptyList(),1,sharedMedia=a))
        assertNull(NexusPersonalUnderstanding.Transfer.predict(query,emptyList(),1,sharedMedia=a+donor("cosplays",200,reverse=true)))
        val contradicting=example("video",301,true,-90)
        assertNull(NexusPersonalUnderstanding.Transfer.predict(query,listOf(contradicting),1,sharedMedia=a+b))
    }
    @Test fun exactRepresentationAndIndependentWorkCohortsAreRequired(){
        val a=donor("artworks",100)
        val b=donor("cosplays",200)
        val query=example("video",300,true,revision="different-generation").work
        assertNull(NexusPersonalUnderstanding.Transfer.predict(query,emptyList(),1,sharedMedia=a+b))
        val aliases=b.mapIndexed{i,e->e.copy(work=e.work.copy(cohort=a[i].work.cohort))}
        assertNull(NexusPersonalUnderstanding.Transfer.predict(example("video",301,true).work,emptyList(),1,sharedMedia=a+aliases))
    }
}
