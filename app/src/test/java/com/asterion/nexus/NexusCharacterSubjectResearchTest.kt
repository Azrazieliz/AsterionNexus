package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCharacterSubjectResearchTest {
    private val mode=NexusNativeResearchContinuation.CHARACTER_SUBJECT
    private val subject=NexusNativeResearchContinuation.Objective(mode,"Artoria Saber","en")
    private val scope=NexusNativeResearchContinuation.Scope("research-id","owner","a".repeat(64),subject)

    @Test fun characterMustNotBePassedOrResumedAsASeries(){
        val request=scope.request("start")
        assertEquals(mode,request.getString("mode"))
        assertEquals("Artoria Saber",request.getString("reference"))
        assertFalse(request.has("series"))
        val actual=JSONObject().put("protocol","asterion.native-research/1").put("run",scope.run)
            .put("producer",scope.namespace).put("producerRevision",scope.revision).put("sequence",1)
            .put("objective",subject.json()).put("phase","investigating").put("researchComplete",false)
            .put("canonicalWrite",false).put("externalCanonicalWrite",false)
        scope.checkOrigin(actual)
        assertThrows(IllegalArgumentException::class.java){
            scope.checkOrigin(JSONObject(actual.toString()).put("objective",subject.json().put("reference","Another person")))
        }
        assertThrows(IllegalArgumentException::class.java){
            scope.checkOrigin(JSONObject(actual.toString()).put("objective",subject.json().put("mode","add-series")))
        }
        assertFalse(scope.request("inspect").has("reference"))
    }
    @Test fun currentWebApprovalOnlyNeverInheritsPrivateLibrary(){
        val web=JSONObject().put("webOriginalCapture",JSONObject().put("providers",JSONArray().put(JSONObject())))
        assertTrue(NexusNativeResearchContinuation.characterWebOnly(true,web))
        assertFalse(NexusNativeResearchContinuation.characterWebOnly(false,web))
        assertFalse(NexusNativeResearchContinuation.characterWebOnly(true,JSONObject()))
        assertFalse(NexusNativeResearchContinuation.characterWebOnly(true,JSONObject(web.toString()).put("nexusOriginalCapture",JSONObject())))
        assertFalse(NexusNativeResearchContinuation.characterWebOnly(true,JSONObject().put("webOriginalCapture",JSONObject().put("providers",JSONArray()))))
    }
}
