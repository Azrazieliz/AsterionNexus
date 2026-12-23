package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCharacterReceiptTest {
    private fun character(name:String,series:String,id:String)=JSONObject()
        .put("title",name).put("seriesCode",series).put("canonicalIdentity",id)

    @Test fun namesakesRemainDistinguishableByRetainedSeriesAndIdentity(){
        val first=character("Mina","SE000001","CH000001")
        val next=character("Mina","SE000002","CH000002")
        assertTrue(NexusCharacterReceipt.matches(first,"mina"))
        assertTrue(NexusCharacterReceipt.matches(next,"MINA"))
        assertTrue(NexusCharacterReceipt.matches(first,"mina  se000001"))
        assertFalse(NexusCharacterReceipt.matches(next,"mina  se000001"))
        assertTrue(NexusCharacterReceipt.matches(next,"CH000002"))
        assertFalse(NexusCharacterReceipt.matches(first,"CH000002"))
        assertFalse(NexusCharacterReceipt.matches(first,"CH000009"))
    }

    @Test fun legacyAndPartialReceiptsAreNeverPresentedAsCompleted(){
        val row=character("Mina","SE000001","CH000001")
            .put("collectionIndependentlyAdmitted",true)
        assertEquals(NexusCharacterReceipt.Status.UNKNOWN,NexusCharacterReceipt.status(row))
        row.put("incomplete",false).put("knowledgeStatus","independently_admitted")
        assertEquals(NexusCharacterReceipt.Status.UNKNOWN,NexusCharacterReceipt.status(row))
        row.put("missingObligations",JSONArray().put("independent evidence"))
        assertEquals(NexusCharacterReceipt.Status.PARTIAL,NexusCharacterReceipt.status(row))
        assertEquals(1,NexusCharacterReceipt.missingCount(row))
        row.put("missingObligations",JSONArray())
        assertEquals(NexusCharacterReceipt.Status.ADMITTED,NexusCharacterReceipt.status(row))
        row.put("incomplete",true)
        assertEquals(NexusCharacterReceipt.Status.PARTIAL,NexusCharacterReceipt.status(row))
        row.put("incomplete","false")
        assertEquals(NexusCharacterReceipt.Status.UNKNOWN,NexusCharacterReceipt.status(row))
    }

    @Test fun absentIdentityDoesNotBecomeANameOrSeries(){
        val row=JSONObject().put("title","Mina").put("seriesCode",JSONObject.NULL).put("canonicalIdentity",22)
        assertNull(NexusCharacterReceipt.identity(row))
        assertNull(NexusCharacterReceipt.series(row))
        assertFalse(NexusCharacterReceipt.matches(row,"null"))
        assertFalse(NexusCharacterReceipt.matches(row,"22"))
        assertTrue(NexusCharacterReceipt.matches(row,"Mina"))
    }

    @Test fun reAdmissionOnlySupplementsMissingMetadataForTheExactFile(){
        val row=character("Mina","SE000001","CH000001").put("profile","K01")
            .put("collectionIndependentlyAdmitted",true).put("sha256","digest").put("bytes",70L)
            .put("namespace","identity-namespace").put("revision","revision-1").put("manifestChunk","root-1")
            .put("created",19L).put("previousSha","earlier-digest")
        val receipt=JSONObject().put("independentlyAdmitted",true).put("identity","CH000001")
            .put("candidateSha256","digest").put("candidateBytes",70L)
            .put("targetFile",JSONObject().put("namespace","identity-namespace").put("revision","revision-1").put("manifestChunk","root-1"))
            .put("knowledgeStatus","independently_admitted").put("obligationsComplete",true)
            .put("missingObligations",JSONArray())
        val verified=NexusCharacterReceipt.withAdmission(row,receipt)
        assertEquals(NexusCharacterReceipt.Status.UNKNOWN,NexusCharacterReceipt.status(row))
        assertEquals(NexusCharacterReceipt.Status.ADMITTED,NexusCharacterReceipt.status(verified))
        assertEquals(19L,verified.getLong("created"))
        assertEquals("earlier-digest",verified.getString("previousSha"))
        assertSame(verified,NexusCharacterReceipt.withAdmission(verified,receipt.put("obligationsComplete",false)))
        receipt.put("canonicalAliases",JSONArray().put("ミナ").put(JSONObject().put("text","Scout").put("locale","en").put("scope","SE000001")))
            .put("canonicalAssociation",JSONObject().put("taxonomyNamespace","taxonomy").put("taxonomyRevision","tax-rev")
                .put("entryObject","entry").put("entryRevision","entry-rev").put("sourceDigest","source"))
            .put("canonicalSeries",JSONObject().put("code","SE000001").put("name","First Chronicle")
                .put("object","series-entry").put("entryDigest","series-digest").put("taxonomyRevision","tax-rev"))
        val enriched=NexusCharacterReceipt.withAdmission(verified,receipt)
        assertTrue(NexusCharacterReceipt.matches(enriched,"ミナ"))
        assertTrue(NexusCharacterReceipt.matches(enriched,"scout SE000001"))
        assertTrue(NexusCharacterReceipt.matches(enriched,"First Chronicle Mina"))
        assertEquals("First Chronicle · SE000001",NexusCharacterReceipt.seriesLabel(enriched))
        assertEquals(NexusCharacterReceipt.Status.ADMITTED,NexusCharacterReceipt.status(enriched))
        assertEquals("tax-rev",enriched.getJSONObject("canonicalAssociation").getString("taxonomyRevision"))
        assertSame(enriched,NexusCharacterReceipt.withAdmission(enriched,receipt.put("canonicalAliases",JSONArray().put("Wrong Alias"))))
        assertFalse(NexusCharacterReceipt.matches(enriched,"Wrong Alias"))
        try {
            NexusCharacterReceipt.withAdmission(row,receipt.put("candidateSha256","another-digest"))
            fail("A different revision must not supplement this row")
        }catch(_:IllegalArgumentException){}
    }
}
