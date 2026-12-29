package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusKnowledgeAutonomySchedulingTest {
    @Test fun anIdleDomainDoesNotRemoveLaterDomainsFromTheSlice(){
        assertEquals(listOf(4,5,0,1,2,3),NexusKnowledgeAutonomy.domainOrder(4))
        assertEquals(listOf(0,1,2,3,4,5),NexusKnowledgeAutonomy.domainOrder(6))
    }
}
