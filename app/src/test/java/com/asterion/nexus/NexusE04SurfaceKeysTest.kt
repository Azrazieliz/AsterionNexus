package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusE04SurfaceKeysTest {
    private fun pose(x:Double)=E04Surface.neutral.toMutableList().apply{this[0]=x}
    private fun surface()=E04Surface(
        "00000000-0000-4000-8000-000000000001","output-0.glb",256,"a".repeat(64),
        "00000000-0000-4000-8000-000000000002","b".repeat(64),"c".repeat(64),
        "00000000-0000-4000-8000-000000000003",pose(0.0),pose(1.0),false)
    @Test fun anInteriorKeyIsActualAndKeepsTheSameSourceAcrossCuts(){
        val original=surface()
        val edited=original.copy(keys=listOf(E04SurfaceKey(2,pose(4.0))))
        edited.check(5,1.0)
        assertEquals(2.0,edited.poseAt(1,5)[0],0.0)
        assertEquals(4.0,edited.poseAt(2,5)[0],0.0)
        assertEquals(2.5,edited.poseAt(3,5)[0],0.0)
        assertEquals(edited,E04Surface.read(edited.json()))
        assertTrue(edited.sameSource(original))
        assertFalse(surface().json().has("keys"))
    }
    @Test fun aShortenedShotCannotSilentlyDropAPriorKey(){
        val edited=surface().copy(keys=listOf(E04SurfaceKey(2,pose(4.0))))
        assertTrue(runCatching{edited.check(3,1.0)}.isFailure)
        assertTrue(runCatching{surface().copy(keys=listOf(E04SurfaceKey(3,pose(4.0)),E04SurfaceKey(2,pose(3.0))))}.isFailure)
    }
}
