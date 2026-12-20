package com.asterion.nexus

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NexusSignedCanvasPlanTest {
    private val digest="d".repeat(64)
    private val pin=NexusPrivateReviewSource.Binding("knowledge",digest,"namespace","K01","revision",digest,100)
    private fun row()=JSONObject().put("schema","asterion.knowledge-run/1").put("tool","E02")
        .put("text","Warm light on the left").put("width",640).put("height",480).put("seed",7)
    @Test fun exactDirectedCanvas(){
        val t=requireNotNull(NexusSignedCanvas.task(row(),"E02",pin))
        assertEquals(pin,t.pin);assertEquals("Warm light on the left",t.direction)
        assertEquals(640,t.width);assertEquals(480,t.height);assertEquals("7",t.seed)
        assertNull(NexusSignedCanvas.task(row(),"E01",pin))
        assertNull(NexusSignedCanvas.task(JSONObject().put("appearance","red"),"E02",pin))
    }
    @Test fun neverSilentlyDropsInputs(){
        for(r in listOf(row().put("originals",JSONArray().put("original")),row().put("path","untrusted"),
            row().put("width","640"),row().put("width",0),row().put("instruction","Different task"),
            row().put("mesh",JSONObject()),row().put("learnedDefaults",JSONObject().put("width",120)))){
            assertTrue(runCatching{NexusSignedCanvas.task(r,"E02",pin)}.isFailure)
        }
    }
}
