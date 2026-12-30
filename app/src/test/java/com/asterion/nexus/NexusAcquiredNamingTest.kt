package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAcquiredNamingTest {
    private fun facts(source:JSONObject)=JSONObject().put("publisherNaming",NexusAcquiredNaming.extract(source))
    @Test fun unorderedExactCombinationIndependentOfSinglesAndOtherGroups(){
        val a=facts(JSONObject().put("actresses",JSONArray(listOf("Alice","Béatrice"))))
        val b=facts(JSONObject().put("actresses",JSONArray(listOf("Béatrice","Alice"))))
        val first=NexusAcquiredNaming.actresses(a)!!
        assertEquals(first,NexusAcquiredNaming.actresses(b))
        val group=NexusAcquiredNaming.combination(first)
        assertEquals(group,NexusAcquiredNaming.combination(listOf("Béatrice","Alice")))
        assertNotEquals(group,NexusAcquiredNaming.combination(listOf("Alice")))
        assertNotEquals(group,NexusAcquiredNaming.combination(listOf("Alice","Claire")))
        assertEquals("Alice - Béatrice 7.mp4",NexusAcquiredNaming.filename(first.joinToString(" - "),"mp4",7))
    }
    @Test fun creatorCreditsDoNotManufacturePersonOrCompleteRoster(){
        assertNull(NexusAcquiredNaming.performer(facts(JSONObject().put("creator","Uploader"))))
        assertNull(NexusAcquiredNaming.actresses(facts(JSONObject().put("actor",JSONArray(listOf("Alice","Bob"))))))
        val complete=JSONArray().put(JSONObject().put("name","Alice").put("gender","Female"))
            .put(JSONObject().put("name","Bob").put("gender","Male"))
        assertEquals(listOf("Alice"),NexusAcquiredNaming.actresses(facts(JSONObject().put("actor",complete))))
        complete.put(JSONObject().put("name","Claire"))
        assertNull(NexusAcquiredNaming.actresses(facts(JSONObject().put("actor",complete))))
        assertEquals("Cosplayer",NexusAcquiredNaming.performer(facts(JSONObject().put("cosplayer","Cosplayer"))))
    }
    @Test fun actualEpisodeOnly(){
        assertEquals("Series" to 3L,NexusAcquiredNaming.episode(JSONObject().put("series","Series").put("episode","3")))
        assertNull(NexusAcquiredNaming.episode(JSONObject().put("series","Series").put("episode","Latest")))
        assertEquals("Series" to 7L,NexusAcquiredNaming.episode(JSONObject(),"Series - Episode 07"))
        assertNull(NexusAcquiredNaming.episode(JSONObject().put("series","Other"),"Series - Episode 07"))
        assertNull(NexusAcquiredNaming.episode(JSONObject(),"Series 07"))
        assertEquals(listOf("Alice"),NexusAcquiredNaming.actresses(JSONObject().put("actress","Alice")))
        assertNull(NexusAcquiredNaming.performer(JSONObject().put("creator","Uploader")))
        assertEquals(NexusAcquiredNaming.Model("Character",null,"Form"),
            NexusAcquiredNaming.model(JSONObject().put("character","Character").put("transformation","Form")))
        assertNull(NexusAcquiredNaming.model(JSONObject().put("character",JSONArray(listOf("Character","Other")))))
        assertNull(NexusAcquiredNaming.model(JSONObject().put("character","Character").put("objectName","Object")))
        assertNull(NexusAcquiredNaming.performer(JSONObject().put("model","Camera Model")))
        assertNull(NexusAcquiredNaming.filename("Wrong/Path","mp4",1))
    }
    @Test fun stableTypedPersonIdentityDoesNotFollowDisplayName(){
        fun person(name:String,id:String)=JSONObject().put("@type","Person").put("name",name).put("identifier",id).put("gender","Female")
        fun roster(page:String,vararg people:JSONObject)=NexusAcquiredNaming.actressRoster(JSONObject()
            .put("publisherNaming",NexusAcquiredNaming.extract(JSONObject().put("actor",JSONArray(people.toList())),page)))!!
        val a=roster("https://one.example/work/1",person("Name A","123"))
        val alias=roster("https://one.example/work/2",person("New Label","123"))
        val sameLabel=roster("https://one.example/work/3",person("Name A","456"))
        val otherDomain=roster("https://two.example/work/1",person("Name A","123"))
        assertEquals(NexusAcquiredNaming.rosterCombination(a),NexusAcquiredNaming.rosterCombination(alias))
        assertNotEquals(NexusAcquiredNaming.rosterCombination(a),NexusAcquiredNaming.rosterCombination(sameLabel))
        assertNotEquals(NexusAcquiredNaming.rosterCombination(a),NexusAcquiredNaming.rosterCombination(otherDomain))
        val pair=roster("https://one.example/work/4",person("Name A","123"),person("Name A","456"))
        assertEquals(2,pair.size)
        assertEquals(listOf("Name A","Name A"),NexusAcquiredNaming.displayNames(pair))
        assertNotEquals(NexusAcquiredNaming.rosterCombination(a),NexusAcquiredNaming.rosterCombination(pair))
        assertEquals(NexusAcquiredNaming.rosterCombination(pair),NexusAcquiredNaming.rosterCombination(pair.reversed()))
        val legacy=listOf(NexusAcquiredNaming.Actress("Name A",null))
        assertTrue(NexusAcquiredNaming.retainedContinuity(a,legacy))
        assertFalse(NexusAcquiredNaming.retainedContinuity(pair,legacy))
        assertFalse(NexusAcquiredNaming.retainedContinuity(alias,legacy))
    }
    @Test fun explicitProfileUriCanBeSharedAcrossSiteReferencesNotWorkAnchors(){
        fun roster(page:String,profile:String)=NexusAcquiredNaming.actressRoster(JSONObject()
            .put("publisherNaming",NexusAcquiredNaming.extract(JSONObject().put("actress",JSONObject()
                .put("name","Name").put("@type","Person").put("@id",profile)),page)))!!
        val a=roster("https://one.example/work/1","https://people.example/profile/123")
        val b=roster("https://two.example/work/2","https://people.example/profile/123")
        assertEquals(NexusAcquiredNaming.rosterCombination(a),NexusAcquiredNaming.rosterCombination(b))
        assertNull(roster("https://one.example/work/1","#person").single().identity)
    }
}
