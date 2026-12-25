package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusK07WikidataTest {
    @Test fun resolvesExactTitleOrAliasWithoutFuzzyGuess(){
        val response=JSONObject("""{"search":[
            {"id":"Q123","label":"Asterion: One","match":{"text":"アステリオン"}},
            {"id":"Q124","label":"Asterion: Two","match":{"text":"Asterion"}},
            {"id":"Q125","label":"Asterion: Three","match":{"text":"Asterion: Three"}}]}""")
        assertEquals(listOf("Q123"),NexusK07Wikidata.exactSearch(response,setOf("アステリオン")).map{it.first})
        assertEquals(listOf("Q124"),NexusK07Wikidata.exactSearch(response,setOf("Asterion")).map{it.first})
        assertTrue(NexusK07Wikidata.exactSearch(response,setOf("Asterion: Four")).isEmpty())
    }
    @Test fun rosterOnlyUsesExplicitCharacterMembership(){
        val hash="a".repeat(64)
        val rows=JSONObject("""{"results":{"bindings":[
            {"character":{"value":"http://www.wikidata.org/entity/Q111"},"claim":{"value":"P674"}},
            {"character":{"value":"https://www.wikidata.org/entity/Q222"},"claim":{"value":"P1441"}}
        ]}}""")
        val found=NexusK07Wikidata.membershipPage(rows,hash)
        assertEquals(listOf("Q111","Q222"),found.map{it.id})
        assertTrue(found.all{it.sha==hash})
        val invalid=JSONObject("""{"results":{"bindings":[{"character":{"value":"https://example.com/Q333"},"claim":{"value":"P674"}}]}}""")
        assertTrue(runCatching{NexusK07Wikidata.membershipPage(invalid,hash)}.isFailure)
    }
    @Test fun labelsPreserveIndependentSourceIdentityAndMultilingualAliases(){
        val row=JSONObject("""{"labels":{"ja":{"value":"フリーレン"},"en":{"value":"Frieren"}},"aliases":{"en":[{"value":"Frieren the Mage"}]}}""")
        val (name,aliases)=checkNotNull(NexusK07Wikidata.names(row,"ja"))
        assertEquals("フリーレン",name)
        assertEquals(setOf("Frieren","Frieren the Mage"),aliases.toSet())
    }
}
