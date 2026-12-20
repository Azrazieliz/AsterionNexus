package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSignedGeometryTest {
    private val digest="d".repeat(64)
    private val pin=NexusPrivateReviewSource.Binding("knowledge",digest,"owner:style","K04",digest,digest,100)
    private fun input()=JSONObject().put("schema","asterion.knowledge-run/1").put("tool","E03")
        .put("title","Floor lamp").put("instruction","A tall floor lamp.").put("construction","An arched stem above a round base.")

    @Test fun casePreservesExactSignedDirectionsAndBinding(){
        val row=input().put("text","A tall floor lamp.")
        val task=checkNotNull(NexusSignedGeometry.task(row,"E03",pin))
        assertEquals(pin,task.pin)
        assertEquals(row.getString("instruction"),task.input().getString("brief"))
        assertEquals(row.getString("construction"),task.input().getString("argument"))
        assertEquals(digest,task.witness().getString("sha256"))
    }

    @Test fun appearanceOnlyAndOtherTasksAreNotGeometryInstructions(){
        assertNull(NexusSignedGeometry.task(input().put("tool","E01"),"E03",pin))
        assertNull(NexusSignedGeometry.task(JSONObject().put("visual",true),"E03",pin))
        assertThrows(IllegalArgumentException::class.java){
            NexusSignedGeometry.task(input(),"E03",pin.copy(profile="K01"))
        }
    }

    @Test fun neverDropsAdditionalSignedInstructionsOrExternalOriginals(){
        for(invalid in listOf(
            input().put("argument","A different structure."),
            input().put("text","A different task."),
            input().put("seed","12"),
            input().put("construction",JSONObject().put("triangles",3)),
            input().put("originals",JSONArray().put("foreign original")),
            input().put("instruction","contains\u0000nul")
        ))assertThrows(IllegalArgumentException::class.java){
            NexusSignedGeometry.task(invalid,"E03",pin)
        }
    }

    @Test fun additionalVisualKnowledgeCannotReplaceAnApprovedRevision(){
        fun operator(sha:String)=JSONObject().put("profile","K04").put("namespace",pin.namespace)
            .put("sha256",sha).put("revision",pin.revision).put("manifestChunk","chunk").put("strength",1)
        val current=JSONArray().put(operator(digest))
        assertEquals(1,NexusSignedGeometry.merge(current,JSONArray().put(operator(digest))).length())
        assertEquals(1,NexusSignedGeometry.merge(JSONArray(),current).length())
        assertThrows(IllegalArgumentException::class.java){
            NexusSignedGeometry.merge(current,JSONArray().put(operator("c".repeat(64))))
        }
    }
}
