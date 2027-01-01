package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMethodologyCharacterReplayTest{
    @Test fun exactTaskReplayRetainsPartialPopulationAcrossReopenWithoutAcceptingReplacement(){
        val task="task-one";val spec="a".repeat(64);val checkpoint="b".repeat(64)
        val project="12345678-1234-4234-8234-123456789abc"
        val source="c".repeat(64)
        val id=NexusMethodologyCharacterReplay.key(source,project,task)
        assertEquals(id,NexusMethodologyCharacterReplay.key(source,project,task))
        assertNotEquals(id,NexusMethodologyCharacterReplay.key(source,null,task))
        val row=JSONObject().put("task",task).put("spec",spec).put("status","pending").put("outputs",JSONObject())
        NexusMethodologyCharacterReplay.observe(row,NexusNativeProductionContinuation.State(task,spec,"queued",1,checkpoint))
        val saved=JSONObject(row.toString())
        val terminal="d".repeat(64)
        NexusMethodologyCharacterReplay.observe(saved,NexusNativeProductionContinuation.State(task,spec,"completed",2,terminal))
        fun artifact(work:String,sha:String)=JSONObject().put("work",work).put("intent","e".repeat(64))
            .put("sha256",sha).put("bytes",1800).put("project",project)
        val first=artifact("12345678-1234-4234-8234-123456789abd","f".repeat(64))
        NexusMethodologyCharacterReplay.bindOutput(saved.getJSONObject("outputs"),0,first)
        val interrupted=JSONObject(saved.toString())
        val outputs=interrupted.getJSONObject("outputs")
        NexusMethodologyCharacterReplay.bindOutput(outputs,0,first)
        NexusMethodologyCharacterReplay.bindOutput(outputs,1,artifact("12345678-1234-4234-8234-123456789abe","1".repeat(64)))
        assertEquals(2,outputs.length())
        assertEquals(first.toString(),outputs.getJSONObject("0").toString())
        assertTrue(runCatching{NexusMethodologyCharacterReplay.bindOutput(outputs,0,JSONObject(first.toString()).put("sha256","2".repeat(64)))}.isFailure)
        assertTrue(runCatching{NexusMethodologyCharacterReplay.observe(interrupted,NexusNativeProductionContinuation.State(task,spec,"completed",2,"3".repeat(64)))}.isFailure)
        assertTrue(runCatching{NexusMethodologyCharacterReplay.observe(interrupted,NexusNativeProductionContinuation.State(task,"4".repeat(64),"completed",2,terminal))}.isFailure)
    }
}
