package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusInitiativeOpportunityTest {
    private val opportunity=NexusInitiativeOpportunity
    private fun conclusion(kind:String="owner-feature",role:String="novel-native-facet",key:String="interleaved-phrasing",value:String="unusual phrase")=
        JSONObject().put("kind",kind).put("role",role).put("key",key).put("value",value)
            .put("strength",0.17).put("confidence",0.25).put("support",1).put("contradiction",0)
            .put("context",JSONObject().put("purpose","creation")).put("relationships",JSONArray())
            .put("evidenceReferences",JSONArray(listOf("owner-exact")))
    private fun evidence(kind:String="feature",active:Boolean=true)=JSONArray().put(JSONObject()
        .put("id","owner-exact").put("kind",kind).put("active",active))

    @Test fun openVocabularyAndOneActualJudgementCanInformOptionalExploration(){
        assertEquals(NexusIntentContract.creative,opportunity.domains.keys)
        assertTrue(opportunity.evidenceMatches(conclusion(),evidence()))
        assertTrue(opportunity.evidenceMatches(conclusion("owner-statement"),evidence("statement")))
        assertFalse(opportunity.evidenceMatches(conclusion("owner-statement"),evidence("feature")))
        assertFalse(opportunity.evidenceMatches(conclusion(),evidence(active=false)))
        assertNull(opportunity.references(conclusion("owner-quality-dimension")))
        assertNull(opportunity.references(conclusion("subject-depiction-contrast")))
        assertNull(opportunity.references(conclusion().put("strength",-0.8)))
        assertNull(opportunity.references(conclusion().put("contradiction",1)))
        assertNull(opportunity.references(conclusion("previous-prediction")))
        assertFalse(opportunity.evidenceMatches(conclusion(),evidence("automatic-acquisition")))
        assertNull(opportunity.references(conclusion().put("context",JSONObject().put("recipient","temporary-assistant"))))
        assertNull(opportunity.references(conclusion().put("context",JSONObject().put("purpose","inspection"))))
        assertNotNull(opportunity.references(conclusion().put("context",JSONObject().put("purpose","creation").put("circumstance","winter"))))
    }
    @Test fun exactContextAndRelationshipAreDistinctGoalIdentities(){
        val first=conclusion()
        val second=JSONObject(first.toString()).put("relationships",JSONArray().put(JSONObject().put("role","unfamiliar").put("key","tempo").put("value","slower")))
        assertNotEquals(NexusCorpusProtocol.digest(opportunity.scopeIdentity("E06","Audio",first)),
            NexusCorpusProtocol.digest(opportunity.scopeIdentity("E06","Audio",second)))
        assertTrue(opportunity.direction(second).contains("slower"))
        assertTrue(opportunity.direction(second).contains("optional"))
        val third=JSONObject(second.toString()).put("context",JSONObject().put("purpose","creation").put("circumstance","winter"))
        assertNotEquals(NexusCorpusProtocol.digest(opportunity.scopeIdentity("E06","Audio",second)),
            NexusCorpusProtocol.digest(opportunity.scopeIdentity("E06","Audio",third)))
        assertTrue(opportunity.direction(third).contains("winter"))
    }
    @Test fun noProfileSingletonAndIntensiveGateRequiresActualPowerAndIdle(){
        val a=JSONObject().put("profile","E01")
        val b=JSONObject(a.toString()).put("project","project-a")
        assertFalse(opportunity.sameActiveProject(a,a))
        assertFalse(opportunity.sameActiveProject(a,b))
        assertTrue(opportunity.sameActiveProject(b,b))
        assertFalse(opportunity.sameActiveProject(b,JSONObject(b.toString()).put("project","project-b")))
        for(interactive in listOf(null,true,false))for(charging in listOf(null,true,false))
            assertEquals(interactive==false&&charging==true,NexusInitiativePower.permitsIntensive(interactive,charging))
    }
    @Test fun contentLengthIsNotAnObjectiveLimit(){
        val ids=(1..2048).toList()
        val definition=JSONObject().put("kind","character").put("mode","once")
            .put("scope",JSONObject().put("series","SE1").put("character","CH2").put("imageIds",JSONArray(ids)))
        assertEquals(ids.size,NexusIntentContract.definition(definition).scope.getJSONArray("imageIds").length())
        val brief="original creative brief ".repeat(1000)
        val creative=JSONObject().put("kind","creative").put("mode","once")
            .put("scope",JSONObject().put("profile","E07").put("brief",brief))
        assertEquals(brief,NexusIntentContract.definition(creative).scope.getString("brief"))
    }
}
