package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusLiteraryRepresentationTest {
    private fun category(predicate:String,roles:List<String>,commitment:String,negative:Boolean,count:Long)=JSONObject()
        .put("predicate",predicate).put("argumentRoles",JSONArray(roles)).put("commitment",commitment)
        .put("negative",negative).put("count",count)
    private fun receipt(first:Long=50,chaptered:Boolean=true):JSONObject{
        val a=category("motivates",listOf("event","decision"),"asserted",false,first)
        val b=category("report",listOf("speaker","event"),"quoted",false,100-first)
        return JSONObject().put("schema","nexus.native-literary-profile/1").put("authority","nexus-native-literary-observation/1")
            .put("source","a".repeat(64)).put("producer","b".repeat(64)).put("producerRevision","native-edition")
            .put("parserProgramDigest","c".repeat(64)).put("observedWindows",11).put("unresolvedWindows",0)
            .put("wholeBookObservationAvailable",true).put("ownerAccepted",false).put("observationState","whole-book")
            .put("claimCount",100).put("profile",JSONArray(listOf(a,b))).also{
                if(chaptered)it.put("coveredChapters",7).put("expectedChapters",7)
                else it.put("coveredSections",5).put("expectedSections",5)
            }
    }
    private fun relations()=JSONObject().put("recurrenceIsIdentityWitnessOnly",true).put("causalContinuityUnverified",true)
        .put("entities",20).put("distinctRelations",10).put("relationshipClaims",40)
        .put("recurringEntities",8).put("recurringRelations",2).put("crossChapterEntities",5).put("crossChapterRelations",1)
        .put("quotedSpeakerPseudonyms",0)
    @Test fun exactTypedDistributionsAreContinuousOrderIndependentAndNotCoarseTags(){
        val a=receipt(52);val b=receipt(58)
        val va=NexusLiteraryRepresentation.from(a).single()
        val vb=NexusLiteraryRepresentation.from(b).single()
        assertEquals(va.space,vb.space);assertEquals(va.revision,vb.revision)
        assertFalse(va.values==vb.values) // same 20%-or-more factual bins, different observed shares
        assertEquals(0.52,va.values[0],1e-10)
        assertEquals(0.48,va.values[2],1e-10)
        val list=a.getJSONArray("profile")
        a.put("profile",JSONArray(listOf(list.getJSONObject(1),list.getJSONObject(0))))
        assertEquals(va,NexusLiteraryRepresentation.from(a).single())
        assertFalse(va.values.toString().contains("motivates"))
    }
    @Test fun onlyCompleteCurrentParserReceiptCanSupplyAnObservedSpace(){
        val a=receipt()
        val original=NexusLiteraryRepresentation.from(a).single()
        assertNotEquals(original.revision,NexusLiteraryRepresentation.from(receipt()
            .put("producerRevision","other-actual-native-edition")).single().revision)
        assertTrue(NexusLiteraryRepresentation.from(receipt().put("wholeBookObservationAvailable",false)).isEmpty())
        assertTrue(NexusLiteraryRepresentation.from(receipt().put("unresolvedWindows",1)).isEmpty())
        assertTrue(NexusLiteraryRepresentation.from(receipt().put("coveredChapters",6)).isEmpty())
        assertTrue(NexusLiteraryRepresentation.from(receipt().put("claimCount",99)).isEmpty())
        assertTrue(NexusLiteraryRepresentation.from(receipt().put("parserProgramDigest","unverified")).isEmpty())
    }
    @Test fun absentOrPartialRelationshipEvidenceDoesNotBecomeAZeroVector(){
        val book=receipt().put("relationshipSummary",relations()).put("relationshipWindowCoverage",11)
        val page=NexusLiteraryRepresentation.from(book)
        assertEquals(2,page.size)
        assertTrue(page.any{it.space.endsWith("chapter-recurrence")})
        assertFalse(page.any{it.space.endsWith("speaker-recurrence")})
        val plain=NexusLiteraryRepresentation.from(receipt(chaptered=false)
            .put("relationshipSummary",relations()).put("relationshipWindowCoverage",11))
        assertTrue(plain.any{it.space.endsWith("section-recurrence")})
        assertFalse(plain.any{it.space.endsWith("chapter-recurrence")})
        assertEquals(1,NexusLiteraryRepresentation.from(book.put("relationshipWindowCoverage",10)).size)
    }
}
