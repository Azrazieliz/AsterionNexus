package com.asterion.nexus

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkOwnerReferenceMomentsTest {
    @Test fun everyOriginalContributesWithoutRetainingAllImages(){
        val bank=NexusArtworkOwnerReferences.Moments(2)
        for(i in 0 until 4097){
            val a=i.toDouble();val b=-a
            bank.add(JSONArray(listOf(a,b)),JSONArray(listOf(a*a,b*b)))
        }
        assertEquals(4097L,bank.count)
        assertEquals(2048.0,bank.mean().getDouble(0),1e-9)
        assertEquals(-2048.0,bank.mean().getDouble(1),1e-9)
        assertEquals((4096.0*8193.0/6.0),bank.squareMean().getDouble(0),1e-6)
    }
    @Test fun invalidLearnedMomentsDoNotBecomeReferenceEvidence(){
        val bank=NexusArtworkOwnerReferences.Moments(1)
        assertFalse(runCatching{bank.add(JSONArray(listOf(2.0)),JSONArray(listOf(1.0)))}.isSuccess)
        assertEquals(0L,bank.count)
    }
}
