package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusLiterarySemanticsTest {
    @Test fun exactUnicodeWindowsCanContinueWithoutLosingWhitespace(){
        val text="雪。 This is a sentence. 😀 More exact prose with a gap.\n"
        val first=NexusLiterarySemantics.window(text.substring(0,text.offsetByCodePoints(0,22)),22)
        val rest=text.substring(text.offsetByCodePoints(0,first.scalars))
        assertEquals(text,first.literal+rest)
        assertFalse(first.atEnd)
        val end=NexusLiterarySemantics.window(rest,100)
        assertEquals(rest,end.literal);assertTrue(end.atEnd)
    }
    @Test fun observerReportBindsExactEditionAndLiteralAndRejectsUnsupportedClaims(){
        val pin=NexusPrivateReviewSource.Binding("integrated","k","namespace","E07","a".repeat(64),"b".repeat(64),100)
        val literal=NexusCorpusProtocol.digest("Exact observed words.")
        val category=JSONObject().put("predicate","before").put("argumentRoles",JSONArray(listOf("event","event")))
            .put("commitment","asserted").put("negative",false).put("count",1)
        val good=JSONObject().put("schema","asterion.personal-literary-observation/1").put("namespace",pin.namespace)
            .put("revision",pin.revision).put("literalSha256",literal).put("parserProgramDigest","c".repeat(64))
            .put("state","observed").put("claimCount",1).put("profile",JSONArray(listOf(category)))
            .put("independentAcceptance",false).put("canonicalWrite",false).put("crossWindowSemanticContinuityUnverified",true)
        val result=NexusLiterarySemantics.report(pin,literal,good)
        assertEquals(1L,result.count);assertEquals("before",result.patterns.single().first.getString("predicate"))
        assertTrue(runCatching{NexusLiterarySemantics.report(pin,"d".repeat(64),good)}.isFailure)
        assertTrue(runCatching{NexusLiterarySemantics.report(pin,literal,NexusCorpusProtocol.copy(good).put("state","unresolved"))}.isFailure)
        assertTrue(runCatching{NexusLiterarySemantics.report(pin,literal,NexusCorpusProtocol.copy(good).put("claimCount",2))}.isFailure)
    }
    @Test fun relationEvidenceRequiresExactSourceAndTypedParentCategory(){
        val pin=NexusPrivateReviewSource.Binding("integrated","k","namespace","E07","a".repeat(64),"b".repeat(64),100)
        val literal=NexusCorpusProtocol.digest("Exact observed words.")
        val book="d".repeat(64)
        val category=JSONObject().put("predicate","before").put("argumentRoles",JSONArray(listOf("event","event")))
            .put("commitment","asserted").put("negative",false).put("count",1)
        val relation=NexusCorpusProtocol.copy(category).put("entities",JSONArray(listOf("e".repeat(64),"f".repeat(64))))
            .put("scopeDigest","0".repeat(64))
        val response=JSONObject().put("schema","asterion.personal-literary-observation/1").put("namespace",pin.namespace)
            .put("revision",pin.revision).put("literalSha256",literal).put("parserProgramDigest","c".repeat(64))
            .put("state","observed").put("claimCount",1).put("profile",JSONArray(listOf(category)))
            .put("independentAcceptance",false).put("canonicalWrite",false).put("crossWindowSemanticContinuityUnverified",true)
            .put("bookSha256",book).put("relationshipSemantics","exact-opaque-entity-recurrence/1").put("relationships",JSONArray(listOf(relation)))
        assertEquals(1,NexusLiterarySemantics.report(pin,literal,response,book).relationships?.size)
        assertTrue(runCatching{NexusLiterarySemantics.report(pin,literal,response,"1".repeat(64))}.isFailure)
        val wrong=NexusCorpusProtocol.copy(response).put("relationships",JSONArray(listOf(NexusCorpusProtocol.copy(relation).put("predicate","unobserved"))))
        assertTrue(runCatching{NexusLiterarySemantics.report(pin,literal,wrong,book)}.isFailure)
        val plain=NexusCorpusProtocol.copy(response).put("relationships",JSONArray(listOf(NexusCorpusProtocol.copy(relation).put("entities",JSONArray(listOf("plaintext",JSONObject.NULL))))))
        assertTrue(runCatching{NexusLiterarySemantics.report(pin,literal,plain,book)}.isFailure)
        val legacy=NexusCorpusProtocol.copy(response).also{it.remove("relationships");it.remove("bookSha256")}
        assertNull(NexusLiterarySemantics.report(pin,literal,legacy,book).relationships)
    }
    @Test fun partialPresencePreservesOnlyObservedTypedFactsNotWholeBookShares(){
        val pattern=JSONObject().put("predicate","before").put("argumentRoles",JSONArray(listOf("event","event")))
            .put("commitment","asserted").put("negative",false).put("count",3)
        val unsupported=NexusCorpusProtocol.copy(pattern).put("predicate","unobserved").put("count",0)
        val facets=NexusLiterarySemantics.partialFacets(listOf(pattern,unsupported,NexusCorpusProtocol.copy(pattern)))
        assertEquals(1,facets.size)
        assertEquals("narrative-observed",facets.single().role)
        assertTrue(facets.single().key.startsWith("native_partial_claim_presence:"))
        assertTrue(facets.single().key.contains("before"))
        assertFalse(facets.single().key.contains("unobserved"))
        assertFalse(facets.single().value.contains("percent"))
        assertTrue(NexusLiterarySemantics.partialFacets(emptyList()).isEmpty())
    }
}
