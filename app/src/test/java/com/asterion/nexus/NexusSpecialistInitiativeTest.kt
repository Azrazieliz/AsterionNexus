package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSpecialistInitiativeTest {
    private val producer="9".repeat(64)
    private fun row(kind:String,n:String)=JSONObject().put("profile",kind).put("namespace",n)
        .put("revision","a".repeat(64)).put("sha256","b".repeat(64)).put("manifestChunk","c".repeat(64))

    @Test fun noWritingOrKnowledgeIsRequiredForNativeExploration(){
        assertEquals(emptyList<JSONObject>(),NexusSpecialistInitiative.select("E01",producer,emptyList(),emptyList(),null,"fresh"))
        assertTrue(NexusSpecialistInitiative.supports("E05"))
        assertFalse(NexusSpecialistInitiative.supports("E06")) // no invented spoken text
    }

    @Test fun unusedReusableConditionsAreExploredWithoutReusingOldDirection(){
        val theme=row("K03","a")
        val style=row("K04","b")
        val source=listOf(theme,style)
        val earlier=NexusSpecialistInitiative.historyKey("E01",producer,source,null)
        val next=checkNotNull(NexusSpecialistInitiative.select("E01",producer,source,
            listOf(NexusSpecialistInitiative.Previous(earlier,true,setOf("a","b"))),null,"fresh"))
        assertNotEquals(earlier,NexusSpecialistInitiative.historyKey("E01",producer,next,null))
    }

    @Test fun independentControlsUseOnlyAcquiredVocabularyAndRotateUnderusedValues(){
        val observed=listOf("composition exposure dark","composition exposure light","composition palette cool","unknown control high")
        val proposed=NexusSpecialistInitiative.chooseControls(observed,
            listOf(NexusSpecialistInitiative.Previous("previous",false,emptySet(),setOf("composition exposure dark"))),"fresh")
        assertEquals(listOf("composition exposure light","composition palette cool"),proposed)
    }

    @Test fun contextualPreferencesAreNotFlattenedIntoIndependentDirection(){
        val contrast=JSONObject().put("key","mood").put("value","specific combination").put("kind","matched-context-contrast")
            .put("support",50).put("confidence",0.99).put("strength",90)
        val ordinary=JSONObject().put("key","material").put("value","glass").put("kind","single")
            .put("support",3).put("contradiction",1).put("confidence",0.7).put("strength",30)
        val snap=JSONObject().put("features",JSONArray().put(contrast).put(ordinary))
        assertEquals("material: glass",NexusSpecialistInitiative.preferenceDirection("E01",snap))
        assertNull(NexusSpecialistInitiative.preferenceDirection("E05",snap))
    }
}
