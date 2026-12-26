package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusTextSpecialistScheduleTest{
    private fun request(profile:String,roles:List<String>,active:Set<String>):JSONObject{
        val key="parameter/evolution.fixture.deep.project.weight"
        val programs=JSONObject()
        for(role in roles)programs.put(role,JSONObject().put("parameters",
            if(role in active)JSONObject().put(key,JSONObject().put("shape",JSONArray(listOf(8,16))))else JSONObject()))
        val growth=JSONObject().put("schema","asterion.native-component-expansion/1").put("behaviorAtInitialization","residual-identity-over-finite-operands")
            .put("newParameters",JSONArray().put(key)).put("plan",JSONObject().put("components",JSONArray().put(JSONObject()
                .put("deepResidual",true).put("optionalSpecialist",true))))
        val arch=JSONObject().put("profile",profile).put("parameters",JSONObject().put(key,JSONObject().put("trainable",true)))
            .put("source",JSONObject().put("nativeEvolution",growth)).put("programs",programs)
        val stages=JSONArray(roles.map{JSONObject().put("entry",it).put("corpus",it).put("weight",1)})
        return JSONObject().put("profile",profile).put("authority",JSONObject().put("adapterFocus","new-components-only/1"))
            .put("proposal",JSONObject().put("architecture",arch).put("acquisition",JSONObject().put("stages",stages)))
    }
    @Test fun largerWorkNeedsActualBaseOrDeepGrowth(){
        val legacy=JSONObject().put("profile","E07").put("authority",JSONObject()).put("proposal",JSONObject()
            .put("architecture",JSONObject().put("source",JSONObject().put("ownedArchitecture",JSONObject()
                .put("width",8).put("context_width",8).put("depth",1)))))
        assertFalse(NexusTextSpecialistSchedule.needsStorageWork(legacy))
        legacy.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getJSONObject("ownedArchitecture").put("width",768)
        assertTrue(NexusTextSpecialistSchedule.needsStorageWork(legacy))
        assertTrue(NexusTextSpecialistSchedule.needsStorageWork(request("E09",NexusTextSpecialistSchedule.creatorRoles,setOf("source-text"))))
    }
    @Test fun writerPrivateGrowthSpends22Of28OnActualTeachPath(){
        val roles=NexusTextSpecialistSchedule.writingRoles
        val r=request("E07",roles,setOf("language-realization"))
        val planned=checkNotNull(NexusTextSpecialistSchedule.derive(r,roles,28))
        assertEquals(listOf(1,1,22,1,1,1,1),planned.weights)
        NexusTextSpecialistSchedule.apply(r,roles,28)
        assertEquals(planned.weights,NexusTextSpecialistSchedule.weights(r))
        val final=NexusTextSpecialistSchedule.cursor(planned.weights,28)
        assertEquals(planned.weights,final.counts)
        for(step in 1..28){
            val pos=NexusTextSpecialistSchedule.cursor(planned.weights,step)
            assertEquals(step,pos.counts.sum())
            assertTrue(pos.counts[pos.index]>0)
        }
    }
    @Test fun writingSharedPlannerUsesAllTeachingMirrorRoles(){
        val roles=NexusTextSpecialistSchedule.writingRoles
        val active=setOf("discourse-plan","discourse-revision","language-realization","semantic-entailment")
        val plan=checkNotNull(NexusTextSpecialistSchedule.derive(request("E07",roles,active),roles,28))
        assertEquals(active,plan.active)
        assertEquals(25,plan.weights.filterIndexed{i,_->roles[i] in active}.sum())
        assertEquals(3,plan.weights.filterIndexed{i,_->roles[i] !in active}.sum())
    }
    @Test fun creatorSharedContextIsNotMistakenForOnlyItsPrimaryRole(){
        val roles=NexusTextSpecialistSchedule.creatorRoles
        val plan=checkNotNull(NexusTextSpecialistSchedule.derive(request("E09",roles,roles.toSet()),roles,16))
        assertEquals(List(8){2},plan.weights)
        val source=checkNotNull(NexusTextSpecialistSchedule.derive(request("E09",roles,setOf("source-image")),roles,16))
        assertEquals(9,source.weights[roles.indexOf("source-image")])
        assertEquals(7,source.weights.filterIndexed{i,_->roles[i]!="source-image"}.sum())
    }
    @Test fun resumesExactHistoricalScheduleAndRejectsDisconnectedFreshWeights(){
        val roles=NexusTextSpecialistSchedule.writingRoles
        val signed=request("E07",roles,setOf("semantic-repair"))
        val fresh=request("E07",roles,setOf("semantic-repair"))
        NexusTextSpecialistSchedule.apply(fresh,roles,28,signed)
        assertEquals(List(7){1},NexusTextSpecialistSchedule.weights(fresh))
        assertTrue(runCatching{NexusTextSpecialistSchedule.derive(request("E07",roles,emptySet()),roles,28)}.isFailure)
    }
    @Test fun checkpointCannotCreditInactiveStageOrMoveRetainedWeight(){
        val roles=NexusTextSpecialistSchedule.writingRoles
        val roster=checkNotNull(NexusTextSpecialistSchedule.derive(request("E07",roles,setOf("language-realization")),roles,28))
        val checkpoint=JSONObject().put("refinementBase",JSONObject().put("capacityMigration",JSONObject().put("newParameters",JSONArray(roster.fresh))))
            .put("last",JSONObject().put("optimizerSkipped",true)).put("refinementMovedParameters",JSONArray(roster.fresh))
        NexusTextSpecialistSchedule.verifyReadback(roster,checkpoint,0,true)
        assertTrue(runCatching{NexusTextSpecialistSchedule.verifyReadback(roster,checkpoint,2,true)}.isFailure)
        checkpoint.put("refinementMovedParameters",JSONArray().put("parameter/retained.weight"))
        assertTrue(runCatching{NexusTextSpecialistSchedule.verifyReadback(roster,checkpoint,0,true)}.isFailure)
    }
}
