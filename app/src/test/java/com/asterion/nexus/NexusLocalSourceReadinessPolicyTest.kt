package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusLocalSourceReadinessPolicyTest {
    @Test fun indexedSourceCanOnlyRecoverAnEmptyIdentity(){
        for(mask in 0 until 64){
            fun has(bit:Int)=mask and (1 shl bit)!=0
            assertEquals("identity mask $mask",mask==0,NexusLocalLearningPolicy.retainedSourceRecoveryAllowed(
                has(0),has(1),has(2),has(3),has(4),has(5)))
        }
    }
    @Test fun corpusSpecialistsCanPrepareWithoutHistoricalGenesisLowering(){
        for(profile in listOf("E01","E02","E03","E04","E05"))assertTrue(profile,NexusLocalLearningPolicy.sourcePreparationAvailable(profile,false))
        for(profile in listOf("E06","E07","E08","E09"))assertFalse(profile,NexusLocalLearningPolicy.sourcePreparationAvailable(profile,false))
        for(profile in (1..9).map{"E0$it"})assertTrue(profile,NexusLocalLearningPolicy.sourcePreparationAvailable(profile,true))
        assertFalse(NexusLocalLearningPolicy.initialEligible(false,true))
        assertFalse(NexusLocalLearningPolicy.initialEligible(true,false))
        assertTrue(NexusLocalLearningPolicy.initialEligible(false,false))
    }
}
