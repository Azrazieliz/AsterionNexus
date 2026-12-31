package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusGeometryAuthoredKeysTest {
    @Test fun exactLocalRotationAndOrderedJointClock(){
        val q=NexusGeometryAuthoredKeys.rotation(0.0,0.0,90.0)
        assertEquals(0.0,q[0],1e-8);assertEquals(0.0,q[1],1e-8)
        assertEquals(kotlin.math.sqrt(0.5),q[2],1e-8);assertEquals(kotlin.math.sqrt(0.5),q[3],1e-8)
        val rows=mapOf((5 to 2) to q,(5 to 0) to listOf(0.0,0.0,0.0,1.0),(2 to 1) to q)
        val plan=NexusGeometryAuthoredKeys.plan("a".repeat(64),"b".repeat(64),3,24,rows)
        val channels=plan.getJSONArray("tracks")
        assertEquals(2,channels.getJSONObject(0).getInt("node"))
        assertEquals(5,channels.getJSONObject(1).getInt("node"))
        val keys=channels.getJSONObject(1).getJSONArray("keys")
        assertEquals(0,keys.getJSONObject(0).getInt("frame"))
        assertEquals(2,keys.getJSONObject(1).getInt("frame"))
        assertTrue(runCatching{NexusGeometryAuthoredKeys.plan("a".repeat(64),"b".repeat(64),2,24,rows)}.isFailure)
    }
}
