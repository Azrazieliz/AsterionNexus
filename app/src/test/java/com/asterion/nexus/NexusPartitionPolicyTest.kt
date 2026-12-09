package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPartitionPolicyTest{
    @Test fun allActualPartitionsArePairwiseExclusive(){
        val roles=listOf("construction","development","sealed")
        for(a in roles)for(b in roles)assertEquals(a!=b,NexusPartitionPolicy.conflicts(a,b))
    }
    @Test fun ownerExcludedGroupsCannotEnterConstructionButCanBeEvaluationEvidence(){
        val p=NexusPartitionPolicy
        assertTrue(p.conflicts("construction","excluded"))
        assertTrue(p.conflicts("excluded","construction"))
        assertFalse(p.conflicts("development","excluded"))
        assertFalse(p.conflicts("excluded","sealed"))
        assertFalse(p.conflicts("excluded","excluded"))
    }
}
