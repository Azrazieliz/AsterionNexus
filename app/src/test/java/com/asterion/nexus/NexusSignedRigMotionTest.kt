package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSignedRigMotionTest{
    @Test fun matchingNamedParentMayTransportDifferentActualRestAxes(){
        val domain=JSONObject().put("joint","wrist").put("parent","forearm")
            .put("restQuaternion",JSONArray(listOf(0.0,0.0,0.0,1.0)))
        val context=JSONObject().put("node",4).put("joint",JSONObject().put("joint","wrist").put("parent","forearm")
            .put("restRotation",JSONArray(listOf(0.0,0.0,Math.sqrt(0.5),Math.sqrt(0.5)))))
        assertEquals(4,NexusSignedRigMotion.bind(domain,JSONArray().put(context)).getInt("node"))
        assertTrue(runCatching{NexusSignedRigMotion.bind(JSONObject(domain.toString()).put("parent","different"),JSONArray().put(context))}.isFailure)
        assertTrue(runCatching{NexusSignedRigMotion.bind(domain,JSONArray().put(context).put(context))}.isFailure)
    }
    @Test fun actualAuthoredTranslationRequiresExplicitReceiverDescription(){
        val binding=JSONObject().put("joint","wrist").put("parent","forearm").put("restTranslation",JSONArray(listOf(0,0,1)))
            .put("restRotation",JSONArray(listOf(0,0,0,1)))
        val driver=JSONObject().put("target","joint/wrist").put("frame","parent-local-xyz").put("units","m").put("effect","translation-displacement")
            .put("basis","finite-linear").put("receiverBindingRequired",true).put("receiverBindingState","exact-authored-bind-description")
            .put("receiverBinding",binding)
        assertTrue(NexusSignedRigMotion.authored(driver))
        assertFalse(NexusSignedRigMotion.authored(JSONObject(driver.toString()).apply{remove("receiverBinding")}))
        assertFalse(NexusSignedRigMotion.authored(JSONObject(driver.toString()).put("target","joint/another")))
    }
}
