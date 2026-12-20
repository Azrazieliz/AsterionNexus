package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCanvasRefinementTest {
    @Test fun previousWindowsNeverJoinTheNewNativeRefinementJournal(){
        val old=JSONObject().put("schema","nexus.progressive-canvas/6").put("revision","same-producer")
        val fresh=JSONObject(old.toString())
        NexusCanvasRefinement.bind(fresh)
        assertFalse(old.has("nativeRefinement"))
        assertNotEquals(NexusCorpusProtocol.digest(old.toString()),NexusCorpusProtocol.digest(fresh.toString()))
        assertThrows(IllegalArgumentException::class.java){NexusCanvasRefinement.requireNative(old)}
        assertThrows(IllegalArgumentException::class.java){
            NexusCanvasRefinement.requireNative(JSONObject().put("nativeRefinement","asterion.canvas-refinement/1"))
        }
        assertThrows(IllegalArgumentException::class.java){NexusCanvasRefinement.bind(fresh)}
        NexusCanvasRefinement.requireNative(fresh)
    }
}
