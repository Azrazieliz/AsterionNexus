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
}
