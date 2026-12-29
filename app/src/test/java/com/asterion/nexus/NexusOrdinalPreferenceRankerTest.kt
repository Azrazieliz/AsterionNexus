package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOrdinalPreferenceRankerTest {
    private val rank=NexusOrdinalPreferenceRanker
    private fun work(id:String,high:Boolean,cohort:String=id)=NexusOrdinalPreferenceRanker.Point(id,cohort,
        setOf("composition-${if(high)"wide"else "close"}","material-ink","unfamiliar-identity-$id"))
    private val examples=(1..30).map{i->NexusOrdinalPreferenceRanker.Choice("owner-$i",work("positive-$i",true),work("negative-$i",false))}
    private val preferred=work("never-rated-positive",true)
    private val other=work("never-rated-negative",false)

    @Test fun comparisonOnlyLearnsUnfamiliarOrderWithoutAnyAbsoluteRatings(){
        val unseen=NexusOrdinalPreferenceRanker.Point("unknown","unknown",setOf("unrelated"))
        val result=rank.rank(listOf(other,unseen,preferred),examples)!!
        assertEquals(30,result.qualificationPairs)
        assertEquals(result.heldOutTested,result.heldOutCorrect)
        assertEquals(setOf(other.id,preferred.id),result.ranks.map{it.id}.toSet())
        assertEquals(listOf(preferred.id,unseen.id,other.id),rank.order(listOf(other.id,unseen.id,preferred.id),result))
        assertEquals(30,result.evidenceReferences.distinct().size)
    }

    @Test fun comparisonCohortRepetitionAndNoDiscriminatingEvidenceDoNotQualify(){
        val copy=examples.map{it.copy(preferred=it.preferred.copy(cohort="one-positive"),other=it.other.copy(cohort="one-negative"))}
        assertNull(rank.rank(listOf(other,preferred),copy))
        val indistinguishable=examples.map{it.copy(preferred=it.preferred.copy(facets=setOf("same")),other=it.other.copy(facets=setOf("same")))}
        assertNull(rank.rank(listOf(other,preferred),indistinguishable))
        assertNull(rank.rank(listOf(other,preferred),examples.take(6)))
        assertEquals(listOf(other.id,preferred.id),rank.order(listOf(other.id,preferred.id),null))
    }

    @Test fun measuredNativeRepresentationTransfersButIncompatibleSpaceDoesNot(){
        fun vector(id:String,high:Boolean,space:String="exact-model-revision")=NexusOrdinalPreferenceRanker.Point(id,id,emptySet(),
            mapOf(space to if(high)listOf(1.0,0.0,0.4)else listOf(0.0,1.0,0.4)))
        val observed=(1..30).map{i->NexusOrdinalPreferenceRanker.Choice("native-choice-$i",vector("native-a-$i",true),vector("native-b-$i",false))}
        val a=vector("query-a",true);val b=vector("query-b",false)
        val result=rank.rank(listOf(b,a),observed)!!
        assertEquals(listOf(a.id,b.id),rank.order(listOf(b.id,a.id),result))
        assertNull(rank.rank(listOf(a.copy(vectors=mapOf("different" to listOf(1.0,0.0,0.4))),b.copy(vectors=mapOf("different" to listOf(0.0,1.0,0.4)))),observed))
    }
}
