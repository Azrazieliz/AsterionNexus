package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Tests actual Android-side semantic readback integrity and qualification.
 * Fixture receipts are not evidence of learned native parser competence. */
class NexusDocumentComprehensionNativeTest {
    private val source="雨🦉。B said the valve was not open."
    private val pin="owner";private val rev="revision";private val parser="a".repeat(64)
    private val anchor=NexusDocumentComprehensionCore.Anchor(4,"Page 5",source,18,18L+source.codePointCount(0,source.length),"native_text")
    private val p=NexusCorpusProtocol
    private fun receipt():JSONObject{
        val start=3;val end=source.codePointCount(0,source.length);val exact=source.substring(source.offsetByCodePoints(0,start))
        val claim=JSONObject().put("atom",JSONObject().put("predicate","open").put("scope","scene").put("negative",true)
            .put("arguments",JSONArray().put(JSONObject().put("type","object").put("entity","valve"))))
            .put("commitment","quoted").put("speaker","B").put("span",JSONArray(listOf(start,end))).put("spanSha256",p.digest(exact))
        return JSONObject().put("schema","asterion.personal-literary-observation/1").put("namespace",pin).put("revision",rev)
            .put("literalSha256",p.digest(source)).put("parserProgramDigest",parser).put("state","observed").put("claimCount",1)
            .put("independentAcceptance",false).put("canonicalWrite",false).put("literalObservationPolicy","source-bound-acquired-consensus/1")
            .put("literalObservation",JSONObject().put("schema","asterion.writing-narrative-observation/1").put("literalSha256",p.digest(source))
                .put("parserProgramDigest",parser).put("independentAcceptance",false).put("canonicalWrite",false).put("claims",JSONArray().put(claim)))
    }
    @Test fun exactGlobalScalarSpanPreservesNegationQuoteAndSpeaker(){
        val result=NexusDocumentComprehensionNative.claims(pin,rev,anchor,receipt()).single()
        assertEquals(21L,result.anchor().startCodePoint());assertEquals("B said the valve was not open.",result.anchor().source())
        assertTrue(result.negative());assertEquals("quoted",result.commitment());assertEquals("B",result.speaker())
        assertEquals("object",result.arguments().single().role());assertEquals("valve",result.arguments().single().value())
    }
    @Test fun changedSpanOrNonintegralCoordinatesAbstain(){
        val changed=receipt();changed.getJSONObject("literalObservation").getJSONArray("claims").getJSONObject(0).put("spanSha256","b".repeat(64))
        assertTrue(runCatching{NexusDocumentComprehensionNative.claims(pin,rev,anchor,changed)}.isFailure)
        val fractional=receipt();fractional.getJSONObject("literalObservation").getJSONArray("claims").getJSONObject(0).put("span",JSONArray(listOf(3.2,source.codePointCount(0,source.length))))
        assertTrue(runCatching{NexusDocumentComprehensionNative.claims(pin,rev,anchor,fractional)}.isFailure)
    }
    @Test fun historicalProfileCannotBecomeAClaimAndUnknownContinuityPersists(){
        val historical=receipt();historical.remove("literalObservationPolicy");historical.remove("literalObservation")
        assertTrue(NexusDocumentComprehensionNative.claims(pin,rev,anchor,historical).isEmpty())
        val local=receipt();local.getJSONObject("literalObservation").put("crossWindowSemanticContinuityUnverified",true)
        assertTrue(NexusDocumentComprehensionNative.claims(pin,rev,anchor,local).single().crossWindowUnknown())
        val invalid=receipt().put("canonicalWrite",true);assertTrue(runCatching{NexusDocumentComprehensionNative.claims(pin,rev,anchor,invalid)}.isFailure)
    }
    @Test fun applicationWindowBoundaryCannotPromoteAFragmentedClaim(){
        val claim=NexusDocumentComprehensionNative.claims(pin,rev,anchor,receipt()).single()
        val forcedEnd=NexusDocumentComprehensionCore.SourceWindow(anchor,true,false)
        assertTrue(NexusDocumentComprehensionNative.windowClaims(forcedEnd,listOf(claim)).isEmpty())
        val forcedStart=NexusDocumentComprehensionCore.SourceWindow(anchor,false,true)
        val interior=NexusDocumentComprehensionNative.windowClaims(forcedStart,listOf(claim)).single()
        assertEquals(claim.anchor(),interior.anchor());assertTrue(interior.crossWindowUnknown());assertTrue(interior.negative());assertEquals("quoted",interior.commitment())
        assertEquals(claim,NexusDocumentComprehensionNative.windowClaims(NexusDocumentComprehensionCore.SourceWindow(anchor,true,true),listOf(claim)).single())
    }
}
