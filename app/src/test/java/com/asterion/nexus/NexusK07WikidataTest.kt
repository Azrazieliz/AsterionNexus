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
    @Test fun directWorkStatementsDoNotWaitForReverseIndex(){
        val hash="b".repeat(64)
        fun claim(id:String,rank:String,property:String="P674")=JSONObject().put("rank",rank)
            .put("mainsnak",JSONObject().put("property",property).put("snaktype","value")
                .put("datavalue",JSONObject().put("type","wikibase-entityid")
                    .put("value",JSONObject().put("entity-type","item").put("id",id))))
        val row=JSONObject().put("claims",JSONObject().put("P674",org.json.JSONArray()
            .put(claim("Q1","normal")).put(claim("Q2","preferred")).put(claim("Q3","deprecated"))
            .put(claim("Q4","normal","P179")).put(claim("Q1","preferred"))))
        val found=NexusK07Wikidata.directMemberships(row,hash)
        assertEquals(listOf("Q1","Q2"),found.map{it.id})
        assertTrue(found.all{it.sha==hash&&it.relation=="P674"})
    }
    @Test fun signedLegacyWorkPinSurvivesNameChanges(){
        val legacy=JSONObject().put("canonicalName","New title").put("provenance",JSONObject()
            .put("evidence",org.json.JSONArray(listOf("https://www.wikidata.org/wiki/Q9","sha256:example"))))
        assertEquals("Q9",NexusK07Wikidata.signedWork(legacy))
        legacy.getJSONObject("provenance").getJSONArray("evidence").put("https://www.wikidata.org/wiki/Q10")
        assertTrue(runCatching{NexusK07Wikidata.signedWork(legacy)}.isFailure)
    }
    @Test fun completeResearchRequiresOneIndependentExactWorkAndCharacterPair(){
        fun work(id:String,title:String)=NexusK07Wikidata.Work(id,title,emptyList(),JSONObject())
        fun member(work:String,id:String,name:String)=NexusK07Wikidata.Member(id,name,emptyList(),JSONObject()
            .put("provider","wikidata").put("work",work).put("character",id).put("relationship","P674")
            .put("responseSha256","a".repeat(64)).put("labelSha256","b".repeat(64)))
        val a=work("Q1","Shared title");val b=work("Q2","Shared title")
        val selected=NexusK07Wikidata.ResearchSelection(setOf("Shared title"),setOf("Character"),null)
        selected.offer(a,member("Q9","Q3","Character")) // unrelated claimed work
        selected.offer(a,member("Q1","Q4","Different Character"))
        assertNull(selected.unique())
        selected.offer(a,member("Q1","Q3","Character"))
        selected.offer(a,member("Q1","Q3","Character"))
        assertEquals("Q1" to "Q3",selected.unique())
        selected.offer(b,member("Q2","Q3","Character"))
        assertNull(selected.unique()) // same Character in two namesake works
        val pinned=NexusK07Wikidata.ResearchSelection(setOf("Shared title"),setOf("Character"),"Q1")
        pinned.offer(b,member("Q2","Q3","Character"))
        pinned.offer(a,member("Q1","Q3","Character"))
        assertEquals("Q1" to "Q3",pinned.unique())
        pinned.offer(a,member("Q1","Q5","Character"))
        assertNull(pinned.unique()) // namesake in the same exact work
    }
}
