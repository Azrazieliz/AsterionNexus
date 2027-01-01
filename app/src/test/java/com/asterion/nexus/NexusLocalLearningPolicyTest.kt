package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusLocalLearningPolicyTest {
    @Test fun neutralFirstUseCanContinueButNeverOverwritesExistingAuthority(){
        assertTrue(NexusLocalLearningPolicy.initialEligible(false,false))
        assertTrue(NexusLocalLearningPolicy.initialContinuation)
        assertFalse(NexusLocalLearningPolicy.initialEligible(false,true))
        assertFalse(NexusLocalLearningPolicy.initialEligible(true,false))
        assertFalse(NexusLocalLearningPolicy.initialEligible(true,true))
    }
}
