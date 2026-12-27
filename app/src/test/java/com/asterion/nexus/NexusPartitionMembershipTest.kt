package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPartitionMembershipTest {
    @Test fun exactClosureMembersAndRelatedSourceKeysCannotBecomeFalseNegatives(){
        val proof=checkNotNull(NexusPartitionMembership.sized(20_000,256*1024))
        for(i in 0 until 10_000){
            proof.add("sha","original-$i")
            proof.add("key","actual-source-work-$i")
        }
        val reopened=NexusPartitionMembership(proof.bytes.copyOf())
        assertEquals(proof.digest(),reopened.digest())
        for(i in 0 until 10_000){
            assertTrue(reopened.mayContain("sha","original-$i"))
            assertTrue(reopened.mayContain("key","actual-source-work-$i"))
        }
        assertTrue((0 until 1000).any{!reopened.mayContain("key","unrelated-$it")})
    }
    @Test fun tinyDeviceGrantOnlyIncreasesConservativeRechecks(){
        val proof=checkNotNull(NexusPartitionMembership.sized(1000,1))
        for(i in 0 until 1000)proof.add("key","work-$i")
        assertTrue((0 until 1000).all{proof.mayContain("key","work-$it")})
        assertNull(NexusPartitionMembership.sized(1000,0))
    }
}
