package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class NexusAmbitionInterestsTest {
    private val a=NexusAmbitionInterests
    private val p=NexusPreferencePeerContract
    private val spec=NexusAmbitionInterests.Spec("E07","Explore original philosophical fantasy",null)
    private val authority="123e4567-e89b-12d3-a456-426614174000"
    private fun occasion(i:Int,stamp:Long=i.toLong(),affirmed:Boolean=true,typed:Boolean=true)=NexusAmbitionInterests.Confirmation(
        "control:"+UUID.nameUUIDFromBytes("event-$i".toByteArray()),UUID.nameUUIDFromBytes("occasion-$i".toByteArray()).toString(),stamp,affirmed,typed)
    private fun proof(vararg c:NexusAmbitionInterests.Confirmation,revision:Long=1)=a.support(spec,c.toList())!!
        .put("knowledgeAuthority",authority).put("revision",revision)
    @Test fun onlyIndependentOngoingOwnerOccasionsQualify(){
        val first=occasion(1);val second=occasion(2)
        assertNull(a.support(spec,listOf(first)))
        assertNull(a.support(spec,listOf(first,first.copy(event="control:replay"))))
        assertNull(a.support(spec,listOf(first,second.copy(stamp=first.stamp))))
        assertNull(a.support(spec,listOf(first,second.copy(typed=false))))
        assertNull(a.support(spec,listOf(first,second,occasion(3,affirmed=false,typed=false))))
        val actual=proof(first,second)
        assertEquals(2,actual.getJSONArray("occasions").length())
        assertFalse(actual.getJSONObject("conclusion").getBoolean("numericPreference"))
        assertEquals("nexus",actual.getJSONObject("conclusion").getJSONObject("context").getString("recipient"))
        assertFalse(actual.has("intervalMs"));assertFalse(actual.has("score"))
    }
    @Test fun verifiedInterestAwaitsNewEvidenceAndNeverOverridesPauseOrCancellation(){
        val first=occasion(1,10);val second=occasion(2,20);val old=proof(first,second)
        val row=JSONObject().put("kind","creative").put("origin","inferred").put("mode",a.MODE).put("desired","waiting-evidence")
            .put("phase","verified").put("waitingSince",100L).put("evidence",old)
        assertFalse(a.mayContinue(row,proof(first,second,revision=2)))
        assertFalse(a.mayContinue(row,proof(first,second,occasion(3,90),revision=3)))
        val fresh=proof(first,second,occasion(4,110),revision=4)
        assertTrue(a.mayContinue(row,fresh))
        assertFalse(a.mayContinue(JSONObject(row.toString()).put("desired","paused"),fresh))
        assertFalse(a.mayContinue(JSONObject(row.toString()).put("desired","cancelled"),fresh))
        assertFalse(a.mayContinue(JSONObject(row.toString()).put("origin","explicit"),fresh))
        assertFalse(a.mayContinue(row,JSONObject(fresh.toString()).put("knowledgeAuthority","different")))
    }
    @Test fun explicitOwnerScopePreventsDuplicateInferredWork(){
        val definition=JSONObject().put("scope",JSONObject().put("profile","E07").put("brief",spec.direction))
        val explicit=JSONObject().put("kind","creative").put("origin","explicit").put("desired","complete").put("definition",definition)
        assertTrue(a.blocks(spec,explicit))
        assertTrue(a.blocks(spec,JSONObject(explicit.toString()).put("desired","cancelled")))
        val active=JSONObject(explicit.toString()).put("desired","active")
        active.getJSONObject("definition").getJSONObject("scope").put("brief","a different current writing task")
        assertFalse(a.blocks(spec,active)) // independent unassigned projects
        assertFalse(a.blocks(NexusAmbitionInterests.Spec("E06",spec.direction,null),active))
        active.getJSONObject("definition").getJSONObject("scope").put("project",authority)
        assertTrue(a.blocks(NexusAmbitionInterests.Spec("E07",spec.direction,authority),active))
        assertFalse(a.blocks(spec,active))
    }
    @Test fun signedAmbitionContractRejectsTemporaryOrUnconfirmedIntent(){
        val request=JSONObject().put("schema",p.SCHEMA).put("eventId","123e4567-e89b-12d3-a456-426614174001")
            .put("occasionId","123e4567-e89b-12d3-a456-426614174002").put("ownerConfirmed",true).put("profile","E07")
            .put("direction",spec.direction).put("affirmed",true).put("context",JSONObject().put("recipient","nexus").put("purpose","creation").put("horizon","ongoing"))
            .put("observedAt",200L).put("expectedAuthority",authority).put("expectedRevision",4L)
        assertEquals(spec,p.creativeAmbition(request,300L).spec)
        for(bad in listOf(JSONObject(request.toString()).put("ownerConfirmed",false),JSONObject(request.toString()).put("intervalMs",1000),
            JSONObject(request.toString()).put("score",80),JSONObject(request.toString()).put("occasionId",request.getString("eventId")),
            JSONObject(request.toString()).apply{getJSONObject("context").put("recipient","interim assistant")},
            JSONObject(request.toString()).apply{getJSONObject("context").put("horizon","one-off")},
            JSONObject(request.toString()).put("requiredOriginal",JSONObject())))assertTrue(runCatching{p.creativeAmbition(bad,300L)}.isFailure)
    }
}
