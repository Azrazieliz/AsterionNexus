package com.asterion.nexus

import com.ailm.android.runtime.StandaloneRuntime
import org.junit.Assert.*
import org.junit.Test

class NexusGalleryProjectionTest {
    private fun term(kind:String,id:String,mode:NexusGalleryCondition)=NexusGalleryTerm(kind,id,id,mode)
    private val a=NexusGalleryCondition.AND
    private val o=NexusGalleryCondition.OR
    private val n=NexusGalleryCondition.NOT
    private val facts=StandaloneRuntime.GalleryFacts(setOf("alice","bob"),setOf("series"),setOf("red","tall","beach"),
        listOf(setOf("red"),setOf("tall")),listOf("alice","bob"),subjectAttributeTags=setOf("red","tall"))
    @Test fun naturalNumericOrderSupportsAnyDigitRunLength(){
        val names=listOf("page 1000000000000000000000000000000","page 10","page 2","page 999999999999999999999999999999")
        assertEquals(listOf(names[2],names[1],names[3],names[0]),names.sortedBy(NexusGalleryProjection::naturalKey))
    }
    @Test fun randomSequenceRetainsSeedAndChangesWithNewSeed(){
        val rows=(1..30).map(Int::toString)
        fun shuffle(seed:Long)=rows.sortedBy{NexusGalleryProjection.shuffle(seed,it)}
        assertEquals(shuffle(4),shuffle(4));assertNotEquals(shuffle(4),shuffle(5))
        assertEquals(rows.toSet(),shuffle(4).toSet())
    }
    @Test fun cumulativeAlternativeAndExclusiveConditionsRespectWholeFile(){
        assertTrue(NexusGalleryFilter(listOf(term("character","alice",a),term("character","bob",a),
            term("tag","missing",o),term("tag","beach",o),term("tag","other",n))).accepts(facts))
        assertFalse(NexusGalleryFilter(listOf(term("series","series",a),term("tag","beach",n))).accepts(facts))
        assertFalse(NexusGalleryFilter(listOf(term("tag","red",a))).accepts(null))
    }
    @Test fun sameSubjectDoesNotConfuseTwoCharactersOrRejectSceneTags(){
        val query=listOf(term("tag","red",a),term("tag","tall",a))
        assertTrue(NexusGalleryFilter(query).accepts(facts))
        assertFalse(NexusGalleryFilter(query,true).accepts(facts))
        assertTrue(NexusGalleryFilter(listOf(term("character","alice",a),term("tag","red",a),term("tag","beach",a)),true).accepts(facts))
        assertFalse(NexusGalleryFilter(listOf(term("character","bob",a),term("tag","red",a)),true).accepts(facts))
    }
}
