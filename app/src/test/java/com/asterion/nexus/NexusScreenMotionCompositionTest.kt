package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusScreenMotionCompositionTest {
    @Test fun exactIllustrationAnchorsRetainBetweenKeyAndFollowingIndependentMovement(){
        val field=NexusResponsiveMotion.Field(listOf(0.1,0.25,0.2,0.3).map{x->
            arrayOfNulls<DoubleArray>(16).also{it[0]=doubleArrayOf(x,0.0)}
        },mapOf("actor" to 0))
        val cursor=NexusScreenMotionComposition.Cursor(listOf(field),listOf(0,2))
        assertTrue(cursor.displacements(0).isNull(0))
        assertEquals(0.1,cursor.displacements(1).getJSONArray(0).getDouble(0),1e-12)
        assertTrue(cursor.displacements(2).isNull(0))
        val tail=cursor.displacements(3)
        assertEquals(0.1,tail.getJSONArray(0).getDouble(0),1e-12)
        assertTrue(tail.isNull(1))
        assertEquals(0.25,NexusScreenMotionComposition.Cursor(listOf(field),emptyList()).displacements(1).getJSONArray(0).getDouble(0),1e-12)
    }
}
