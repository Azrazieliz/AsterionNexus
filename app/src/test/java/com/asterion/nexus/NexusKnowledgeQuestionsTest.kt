package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusKnowledgeQuestionsTest {
    private fun record(id:String,kind:String,data:String)=JSONObject().put("id",id)
        .put("type",kind).put("payload",JSONObject(data))
    @Test fun characterQuestionMatchesSynonymsAndKeepsExactEvidence(){
        val query=NexusKnowledgeQuestionSearch.Collector("What is the character's race?")
        query.record(record("k01","character", """{"identity":{"species":"Elf","eyeColour":"Green"},"abilities":["Healing","Flight"]}"""))
        val best=query.facts().first()
        assertEquals("Elf",best.value);assertEquals("k01",best.source)
        assertEquals("/payload/identity/species",best.path)
        assertTrue(query.facts().none{it.value=="Green"})
    }
    @Test fun everySpecialityReturnsItsOwnStoredValues(){
        val examples=listOf(
            Triple("procedure steps","""{"procedure":{"steps":["Measure","Compare","Revise"]}}""","Measure, Compare, Revise"),
            Triple("spatial relationships","""{"spatialRelationships":"Character sits behind the table"}""","Character sits behind the table"),
            Triple("contour rules","""{"contourRules":"Taper on concave corners"}""","Taper on concave corners"),
            Triple("vocal techniques","""{"vocalTechniques":"Sustained chest resonance"}""","Sustained chest resonance"),
            Triple("motion duration","""{"duration":4.5,"phase":"recovery"}""","4.5")
        )
        for((i,example)in examples.withIndex()){
            val query=NexusKnowledgeQuestionSearch.Collector(example.first)
            query.record(record("k0"+(i+2),"profile",example.second))
            val first=query.facts().first()
            assertEquals(example.third,first.value)
            assertEquals("k0"+(i+2),first.source)
        }
    }
    @Test fun absentFactDoesNotInventAnswerOrMatchDifferentField(){
        val query=NexusKnowledgeQuestionSearch.Collector("What is this character's eye color?")
        query.record(record("k01","character", """{"species":"Elf","height":175}"""))
        assertTrue(query.facts().isEmpty())
    }
    @Test fun multiTermMatchingRanksRelevantFieldAbovePartial(){
        val query=NexusKnowledgeQuestionSearch.Collector("hair colour")
        query.record(record("a","profile", """{"eyeColour":"Green","hairColour":"Blue","hairLength":"Long"}"""))
        assertEquals("Blue",query.facts().first().value)
        assertTrue(query.facts().first().score>query.facts().last().score)
    }
    @Test fun relationKeepsOriginalSignedRecordAndPointer(){
        val query=NexusKnowledgeQuestionSearch.Collector("relationship")
        query.fact("relationship · subject","Alice (id-1)","relation-1","/ports/subject")
        val fact=query.facts().single()
        assertEquals("relation-1",fact.source);assertEquals("/ports/subject",fact.path)
    }
    @Test fun catalogNamesPreserveExactAliasAndUnicode(){
        assertEquals("Frieren",NexusKnowledgeQuestionSearch.catalogNames("Who is Frieren?").first())
        assertEquals("崩壊",NexusKnowledgeQuestionSearch.catalogNames("Find \"崩壊\"").first())
        assertEquals("Fate/stay night",NexusKnowledgeQuestionSearch.catalogNames("Find Fate/stay night").first())
        assertEquals("Frieren",NexusKnowledgeQuestionSearch.catalogNames("What is Frieren’s hair colour?").first())
        assertEquals("Frieren",NexusKnowledgeQuestionSearch.catalogNames("What series is Frieren from?").first())
    }
    @Test fun onlyWholeFamilyQuestionsCanUseUnfilteredCatalogCounts(){
        val labels=listOf("Character","CH")
        listOf("How many characters?","How many characters are there?","Count characters in K07",
            "What is the number of characters in this catalog?").forEach{
            assertTrue(it,NexusKnowledgeQuestionSearch.unqualifiedCount(it,labels))
        }
        listOf("How many characters are in Fate/stay night?","How many elf characters?",
            "How many characters with white hair?","Count retired characters",
            "How many characters are not associated with a K01?").forEach{
            assertFalse(it,NexusKnowledgeQuestionSearch.unqualifiedCount(it,labels))
        }
        assertEquals("Fate/stay night",NexusKnowledgeQuestionSearch.catalogCountQualifier("How many characters are in Fate/stay night?"))
        assertTrue("Fate/stay night" in NexusKnowledgeQuestionSearch.catalogNames("How many characters are in Fate/stay night?"))
    }
    @Test fun retrievalProjectsActualValuesWithoutRawNumericalArrays(){
        val query=NexusKnowledgeQuestionSearch.Collector("contour")
        query.record(record("k04","style","""{"contour":{"weights":[1,2,3,4,5,6,7,8,9],"rule":"Rounded","strength":0.8}}"""))
        assertTrue(query.facts().any{it.value=="Rounded"})
        assertTrue(query.facts().any{it.value=="0.8"})
        assertFalse(query.facts().any{it.path.contains("weights")})
    }
    @Test fun activeCatalogIsPreferredOnlyWhenUnambiguous(){
        val historic=JSONObject().put("revision","old")
        val current=JSONObject().put("revision","new").put("workingK07",true)
        val other=JSONObject().put("workingK07",true)
        assertSame(current,NexusKnowledgeQuestions.preferredCatalog(listOf(historic,current)))
        assertSame(historic,NexusKnowledgeQuestions.preferredCatalog(listOf(historic)))
        assertNull(NexusKnowledgeQuestions.preferredCatalog(listOf(historic,JSONObject())))
        assertNull(NexusKnowledgeQuestions.preferredCatalog(listOf(current,other)))
    }
    @Test fun characterLinkRequiresExactSignedActiveAssociation(){
        val ns="4a502d1e-2449-40d0-9c48-ebf95d098318"
        val revision="a".repeat(64);val manifest="b".repeat(64)
        val pointer=JSONObject().put("namespace",ns).put("revision",revision).put("manifestChunk",manifest)
        val row=JSONObject().put("canonicalNamespace","CH").put("associationStatus","associated")
            .put("lifecycle","active").put("character",pointer)
        assertEquals(NexusKnowledgeQuestions.CharacterLink(ns,revision,manifest),NexusKnowledgeQuestions.characterLink(row))
        for(status in listOf("unassociated","unknown","conflicted")){
            row.put("associationStatus",status);assertNull(NexusKnowledgeQuestions.characterLink(row))
        }
        row.put("associationStatus","associated").put("lifecycle","retired")
        assertNull(NexusKnowledgeQuestions.characterLink(row))
        row.put("lifecycle","active");pointer.put("manifestChunk","not-a-digest")
        assertNull(NexusKnowledgeQuestions.characterLink(row))
    }
    @Test fun seriesLinksComeOnlyFromExactCanonicalSeriesFields(){
        val row=JSONObject("""{"scope":"SE1000","series_code":"SE1000","series":"A title","relationships":[
            {"target":{"canonicalNamespace":"SE","canonicalId":"SE1001"}},
            {"target":{"canonicalNamespace":"CH","canonicalId":"SE9999"}},
            {"target":{"canonicalNamespace":"SE","canonicalId":"invalid"}}]}""")
        assertEquals(listOf("SE1000","SE1001"),NexusKnowledgeQuestions.seriesIds(row))
    }
    @Test fun writtenMethodologyUsesExactOriginalBytesAndNotCanonicalEquivalence(){
        val text="A\u0301da 雪\r\n"
        val hash=NexusCorpusProtocol.digest(text)
        assertEquals(text,NexusKnowledgeQuestions.verifyWrittenSource(text,listOf(hash),null))
        assertEquals(text,NexusKnowledgeQuestions.verifyWrittenSource(text,emptyList(),hash))
        listOf(listOf(hash,hash),listOf("a".repeat(64)),emptyList()).forEach{hashes->
            try{NexusKnowledgeQuestions.verifyWrittenSource(text,hashes,null);fail("Ambiguous or missing source fingerprint")}
            catch(_:IllegalArgumentException){}
        }
        try{NexusKnowledgeQuestions.verifyWrittenSource("Áda 雪\r\n",listOf(hash),null);fail("Canonical equivalent is not byte-exact")}
        catch(_:IllegalArgumentException){}
    }
}
