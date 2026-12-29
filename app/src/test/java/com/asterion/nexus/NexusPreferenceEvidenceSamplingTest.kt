package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPreferenceEvidenceSamplingTest {
    private fun row(id:String,cohort:String=id,score:Int=62)=
        NexusPreferenceEvidenceSampling.RatedOriginal(id,cohort,score,"rating-$id",10)

    @Test fun prolificCohortCannotDisplaceIndependentCoverage() {
        val main=(0 until 40).map{i->listOf(row("common-$i","common"),row("independent-$i"))}
        val sample=NexusPreferenceEvidenceSampling.select(main,emptyList(),12){it}
        assertEquals(12,sample.size)
        assertEquals(12,sample.map{it.cohort}.distinct().size)
        assertEquals(1,sample.count{it.cohort=="common"})
    }

    @Test fun retainsMeasuredAlternativeAndContextuallyUsableEvidence() {
        val contrast=listOf(listOf(row("unusable-contrast"),row("other-a","a"),row("other-b","b")))
        val main=listOf(listOf(row("unusable-main"),row("same-c","c"),row("same-d","d"),row("same-e","e"),row("same-f","f"),row("same-g","g")))
        val sample=NexusPreferenceEvidenceSampling.select(main,contrast,6){it.takeUnless{r->r.id.startsWith("unusable")}}
        assertEquals(setOf("other-a","other-b","same-c","same-d","same-e","same-f"),sample.map{it.id}.toSet())
    }

    @Test fun retainsLimitedWithinCohortContrastOnlyAfterIndependentCoverage() {
        val main=listOf(listOf(row("a-1","a"),row("b-1","b"),row("a-2","a"),row("b-2","b"),row("a-3","a"),row("a-1","a")))
        val contrast=listOf(listOf(row("a-other","a"),row("b-other","b")))
        val sample=NexusPreferenceEvidenceSampling.select(main,contrast,8){it}
        assertEquals(4,sample.size)
        assertEquals(4,sample.map{it.id}.distinct().size)
        assertTrue(sample.groupBy{it.cohort}.values.all{it.size<=2})
    }

    @Test fun admissionDoesNotUseScoreAndDoesNotConvertUnknownToVote() {
        val original=listOf(row("zero",score=0),row("hundred",score=100),row("unknown"))
        val changed=original.map{it.copy(score=100-it.score)}
        fun sampled(rows:List<NexusPreferenceEvidenceSampling.RatedOriginal>)=
            NexusPreferenceEvidenceSampling.select(listOf(rows),emptyList(),4){it.takeUnless{r->r.id=="unknown"}}
        assertEquals(listOf("zero","hundred"),sampled(original).map{it.id})
        assertEquals(sampled(original).map{it.id},sampled(changed).map{it.id})
        assertEquals(0,sampled(original).first().score)
    }
}
