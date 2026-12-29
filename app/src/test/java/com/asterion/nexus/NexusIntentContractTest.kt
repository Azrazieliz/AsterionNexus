package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusIntentContractTest {
    private val id="123e4567-e89b-12d3-a456-426614174000"
    private val event="123e4567-e89b-12d3-a456-426614174001"
    private fun creative(mode:String="once")=JSONObject().put("kind","creative").put("mode",mode)
        .put("scope",JSONObject().put("profile","E07").put("brief","An original novel about a coastal town."))
    private fun mutation(action:String,revision:Long=0)=JSONObject().put("schema",NexusPreferencePeerContract.SCHEMA)
        .put("objectiveId",id).put("eventId",event).put("expectedRevision",revision).put("action",action).put("ownerConfirmed",true)
    @Test fun oneOffAndRecurringCannotBeConfused(){
        val once=NexusIntentContract.mutation(mutation("create").put("definition",creative()))
        assertEquals("once",once.definition!!.mode);assertNull(once.definition.intervalMs)
        assertTrue(runCatching{NexusIntentContract.definition(creative("recurring"))}.isFailure)
        val recurring=NexusIntentContract.definition(creative("recurring").put("intervalMs",3600000L))
        assertEquals("recurring",recurring.mode);assertEquals(3600000L,recurring.intervalMs)
        assertTrue(runCatching{NexusIntentContract.definition(creative().put("intervalMs",100L))}.isFailure)
    }
    @Test fun ownerControlsHaveStableReceiptAndNoHiddenAction(){
        for(action in listOf("pause","resume","cancel")){
            val m=NexusIntentContract.mutation(mutation(action,7));assertEquals(id,m.id);assertEquals(event,m.event);assertEquals(7L,m.expectedRevision);assertNull(m.definition)
            assertTrue(runCatching{NexusIntentContract.mutation(mutation(action,7).put("definition",creative()))}.isFailure)
        }
        assertTrue(runCatching{NexusIntentContract.mutation(mutation("cancel",7).put("ownerConfirmed",false))}.isFailure)
        assertTrue(runCatching{NexusIntentContract.mutation(mutation("execute",7))}.isFailure)
    }
    @Test fun maintenanceBindsConcreteKnowledgeIdentityAndEvidence(){
        val scope=JSONObject().put("series","SE19").put("character","CH7").put("imageIds",JSONArray(listOf(4,2)))
        val definition=JSONObject().put("kind","character").put("mode","maintenance").put("scope",scope)
        val d=NexusIntentContract.definition(definition)
        assertEquals("maintenance",d.mode);assertEquals(2,d.scope.getJSONArray("imageIds").getInt(0))
        assertTrue(runCatching{NexusIntentContract.definition(definition.put("mode","recurring"))}.isFailure)
        definition.put("mode","once");scope.put("imageIds",JSONArray(listOf(2,2)))
        assertTrue(runCatching{NexusIntentContract.definition(definition)}.isFailure)
        scope.remove("imageIds");assertEquals(0,NexusIntentContract.definition(definition).scope.getJSONArray("imageIds").length())
        scope.put("imageIds",JSONArray(listOf(2)));scope.put("sourceUrl","https://example.com/")
        assertTrue(runCatching{NexusIntentContract.definition(definition)}.isFailure)
    }
    @Test fun queryRequiresScopedProducerKind(){
        val q=JSONObject().put("schema",NexusPreferencePeerContract.SCHEMA).put("kind","creative").put("objectiveId",id)
        assertEquals(id,NexusIntentContract.query(q).id)
        assertTrue(runCatching{NexusIntentContract.query(q.put("kind","all"))}.isFailure)
    }
}
