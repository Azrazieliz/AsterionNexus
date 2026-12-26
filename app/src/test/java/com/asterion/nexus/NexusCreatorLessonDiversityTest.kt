package com.asterion.nexus

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorLessonDiversityTest {
    private fun tree(op:String,title:String):JsonObject=Json.parseToJsonElement("""{
        "root":0,"nodes":[
        {"id":0,"kind":"object","entries":[{"key":"title","value":1},{"key":"predicate","value":2}]},
        {"id":1,"kind":"string","value":"$title"},
        {"id":2,"kind":"object","entries":[{"key":"op","value":3},{"key":"operator","value":4}]},
        {"id":3,"kind":"string","value":"compare"},
        {"id":4,"kind":"string","value":"$op"}]}""").jsonObject
    @Test fun prefersUnexposedOperativeLawOverCosmeticVariation(){
        val first=NexusCreatorLessonDiversity.mechanics(tree("lt","First"))
        val cosmetic=NexusCreatorLessonDiversity.mechanics(tree("lt","Other name"))
        val novel=NexusCreatorLessonDiversity.mechanics(tree("ge","Third"))
        assertEquals(first,cosmetic)
        assertNotEquals(first,novel)
        val rows=listOf(NexusCreatorLessonDiversity.Lesson("first","a",first),
            NexusCreatorLessonDiversity.Lesson("cosmetic","b",cosmetic),
            NexusCreatorLessonDiversity.Lesson("novel","c",novel))
        assertEquals("novel",NexusCreatorLessonDiversity.choose(rows,setOf("a")){it})
    }
    @Test fun rechosenSourceNeverDisplacesFreshExactEvidence(){
        val rows=listOf(NexusCreatorLessonDiversity.Lesson("learned","a",setOf("rare")),
            NexusCreatorLessonDiversity.Lesson("fresh","b",setOf("common")))
        assertEquals("fresh",NexusCreatorLessonDiversity.choose(rows,setOf("a")){"z"})
    }
    @Test fun crossSpecialtyExposureDoesNotWasteAnotherLessonOnTheSameLaw(){
        val known=NexusCreatorLessonDiversity.mechanics(tree("lt","Other domain"))
        val rows=listOf(NexusCreatorLessonDiversity.Lesson("repeat","b",known),
            NexusCreatorLessonDiversity.Lesson("new-law","c",NexusCreatorLessonDiversity.mechanics(tree("ge","This domain"))))
        val external=listOf(NexusCreatorLessonDiversity.Lesson("earlier-domain","a",known))
        assertEquals("new-law",NexusCreatorLessonDiversity.choose(rows,setOf("a"),external){it})
    }

}
