package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusLiteraryContextRepresentationTest {
    private val pin=NexusPrivateReviewSource.Binding("integrated","k","namespace","E07","a".repeat(64),"b".repeat(64),100)
    private val sha="d".repeat(64)
    private fun observation(literal:String,closure:String="c".repeat(64))=JSONObject()
        .put("schema","asterion.writing-context-representation/1").put("namespace",pin.namespace).put("revision",pin.revision)
        .put("literalSha256",literal).put("acquiredContextActivations",true).put("semanticIdentityEstablished",false)
        .put("independentAcceptance",false).put("canonicalWrite",false).put("encoderClosure",closure)
        .put("width",4).put("tokenCount",8).put("observedTokens",6).put("executedEncoderRows",8).put("admittedEncoderRows",256)
        .put("usable",true).put("content",JSONArray(listOf(0.5,-0.1,0.2,0.3)))
        .put("transition",JSONArray(listOf(-0.2,0.3,0.1,-0.6)))
    private fun study()=JSONObject().put("study","e".repeat(64)).put("producerSha",pin.sha).put("producerRevision",pin.revision)
        .put("location",4L).put("indexStamp",100L).put("chapterCount",2).put("covered",1)
        .put("observedWindows",0L).put("unresolvedWindows",2L)
    @Test fun unresolvedParserDoesNotInvalidateMeasuredCompleteCoverage(){
        val literal=NexusCorpusProtocol.digest("Ordinary original prose")
        val window=NexusLiteraryContextRepresentation.window(pin,literal,observation(literal))
        val study=study()
        NexusLiteraryContextRepresentation.add(study,window,13)
        assertNull(NexusLiteraryContextRepresentation.receipt(sha,study))
        NexusLiteraryContextRepresentation.add(study,window,21)
        assertNull(NexusLiteraryContextRepresentation.receipt(sha,study))
        study.put("covered",2)
        val receipt=checkNotNull(NexusLiteraryContextRepresentation.receipt(sha,study))
        assertEquals(34L,receipt.getLong("coveredScalars"))
        assertTrue(receipt.getBoolean("wholeLiteralCoverage"))
        assertFalse(receipt.getBoolean("ownerAccepted"))
        assertFalse(receipt.getBoolean("semanticIdentityEstablished"))
        assertEquals(2,NexusLiteraryContextRepresentation.vectors(receipt).size)
        assertFalse(receipt.has("rating"))
    }
    @Test fun evidenceIsExactAndEncoderSpacesDoNotMix(){
        val literal=NexusCorpusProtocol.digest("An original passage")
        val exact=observation(literal)
        assertTrue(runCatching{NexusLiteraryContextRepresentation.window(pin,sha,exact)}.isFailure)
        val a=NexusLiteraryContextRepresentation.window(pin,literal,exact)
        val b=NexusLiteraryContextRepresentation.window(pin,literal,observation(literal,"f".repeat(64)))
        val first=study().put("unresolvedWindows",1L).put("covered",2)
        NexusLiteraryContextRepresentation.add(first,a,10)
        assertTrue(runCatching{NexusLiteraryContextRepresentation.add(first,b,10)}.isFailure)
        val second=study().put("unresolvedWindows",1L).put("covered",2)
        NexusLiteraryContextRepresentation.add(second,b,10)
        val x=NexusLiteraryContextRepresentation.vectors(checkNotNull(NexusLiteraryContextRepresentation.receipt(sha,first)))
        val y=NexusLiteraryContextRepresentation.vectors(checkNotNull(NexusLiteraryContextRepresentation.receipt(sha,second)))
        assertNotEquals(x.first().revision,y.first().revision)
        assertTrue(runCatching{NexusLiteraryContextRepresentation.window(pin,literal,exact.put("independentAcceptance",true))}.isFailure)
    }
}
