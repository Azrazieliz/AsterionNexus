package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPersonalUnderstandingTest {
    private val u=NexusPersonalUnderstanding
    private fun measured(i:Int,high:Boolean,cohort:String="cohort-$i"):NexusPersonalUnderstanding.Work {
        val sha=i.toString(16).padStart(64,'0')
        return NexusPersonalUnderstanding.Work("artworks","sha:$sha",cohort,listOf(NexusPersonalUnderstanding.Facet("identity","character","unrelated-$i")),
            representations=listOf(NexusPersonalUnderstanding.Representation("actual-fixture-model","fixture-revision",sha,
                if(high)listOf(1.0,0.01*i)else listOf(0.01*i,1.0),"fixture:$sha")))
    }
    @Test fun compatibleVisualRepresentationTransfersToUnseenIdentity() {
        val examples=(1..16).map{i->NexusPersonalUnderstanding.Example(measured(i,i%2==0),if(i%2==0)92 else 14,"rated-$i")}
        val prediction=NexusPersonalUnderstanding.Transfer.predict(measured(25,true),examples,99L)
        assertNotNull(prediction)
        assertTrue(prediction!!.rating>80)
        assertTrue(prediction.reason.contains("representation"))
        assertTrue(prediction.support>=2)
        assertEquals(99L,prediction.revision)
    }
    @Test fun newUnratedEmbeddingInvalidatesOnlyExactWork() {
        val work=measured(1,true)
        assertEquals(setOf("work:"+work.identity),u.affectedTerms(work,false))
        val affected=u.affectedTerms(work,true)
        assertTrue(affected.any{it.startsWith("representation:")})
        assertTrue(affected.any{it.contains("character")})
        assertTrue(affected.contains("cohort:"+work.cohort))
    }
    @Test fun verifiedCohortSurvivesRatingCallback() {
        val sha="sha:"+"0".repeat(64)
        assertEquals("verified-set",u.preserveCohort(sha,sha,"verified-set"))
        assertEquals("verified-set",u.preserveCohort(sha,"verified-set",sha))
        assertEquals("visual:unlocalized",u.preserveCohort(sha,"visual:unlocalized",sha))
        assertEquals("publisher-work:verified",u.preserveCohort(sha,"visual:unlocalized","publisher-work:verified"))
        assertEquals("publisher-work:verified",u.preserveCohort(sha,"publisher-work:verified","visual:unlocalized"))
    }
    @Test fun copiedCohortAndUnknownEvidenceDoNotQualify() {
        val copies=(1..20).map{i->NexusPersonalUnderstanding.Example(measured(i,true,"same-set"),98,"copy-$i")}
        assertNull(NexusPersonalUnderstanding.Transfer.predict(measured(21,true),copies,1L))
        val real=(1..16).map{i->NexusPersonalUnderstanding.Example(measured(i,i%2==0),if(i%2==0)90 else 16,"real-$i")}
        val unfamiliar=measured(25,true).copy(representations=emptyList())
        assertNull(NexusPersonalUnderstanding.Transfer.predict(unfamiliar,real,1L))
    }
}
