package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPagedAnchorPolicyTest {
    @Test fun missingVersionWaitsForLaterPages(){
        assertEquals(NexusPagedAnchorPolicy.WAIT,NexusPagedAnchorPolicy.resolve("42:old",listOf("10:a","42:new"),false))
        assertEquals(2,NexusPagedAnchorPolicy.resolve("42:old",listOf("10:a","42:new","42:old"),false))
        assertEquals(NexusPagedAnchorPolicy.MISSING,NexusPagedAnchorPolicy.resolve("42:old",listOf("10:a","42:new"),true))
    }
    @Test fun reorderedWindowRestoresExactVersionRatherThanOrdinal(){
        assertEquals(1,NexusPagedAnchorPolicy.resolve("a:v1",listOf("b:v1","a:v1"),true))
        assertEquals(NexusPagedAnchorPolicy.WAIT,NexusPagedAnchorPolicy.resolve("a:v1",emptyList(),false))
        assertEquals(NexusPagedAnchorPolicy.MISSING,NexusPagedAnchorPolicy.resolve(null,emptyList(),false))
    }
}
