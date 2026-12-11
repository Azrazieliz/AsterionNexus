package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSearchSelectionTest {
    private val seconds=1_800_000_000L
    private fun current()=JSONObject().put("path","/a").put("size",12L).put("fs_id",73L)
        .put("server_mtime",seconds).put("isdir",0)

    @Test fun completeSelectionDoesNotProbe(){
        val pin=NexusSearchSelection.pin("/a",12L,"73",seconds*1000L){error("unexpected lookup")}
        assertEquals(73L,pin.objectId)
        assertEquals(seconds*1000L,pin.modified)
    }
    @Test fun partialObservationCanOnlyGainMatchingEvidence(){
        val byId=NexusSearchSelection.pin("/a",12L,"73",0L){current()}
        val byTime=NexusSearchSelection.pin("/a",12L,"0",seconds){current()}
        assertEquals(byId.suffix(),byTime.suffix())
        for(row in listOf(current().put("fs_id",74),current().put("size",14),current().put("path","/b"),
            current().put("isdir",1),current().put("server_mtime",0))){
            assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,"73",0L){row}}.isFailure)
        }
        assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,"",seconds+1L){current()}}.isFailure)
        assertTrue(runCatching{NexusSearchSelection.pin("/a",12L,"",0L){current()}}.isFailure)
    }
}
