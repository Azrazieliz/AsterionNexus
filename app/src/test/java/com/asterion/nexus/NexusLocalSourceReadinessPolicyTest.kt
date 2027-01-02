package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusLocalSourceReadinessPolicyTest {
    @Test fun corpusSpecialistsCanPrepareWithoutHistoricalGenesisLowering(){
        for(profile in listOf("E01","E02","E03","E04","E05"))assertTrue(profile,NexusLocalLearningPolicy.sourcePreparationAvailable(profile,false))
        for(profile in listOf("E06","E07","E08","E09"))assertFalse(profile,NexusLocalLearningPolicy.sourcePreparationAvailable(profile,false))
        for(profile in (1..9).map{"E0$it"})assertTrue(profile,NexusLocalLearningPolicy.sourcePreparationAvailable(profile,true))
        assertFalse(NexusLocalLearningPolicy.initialEligible(false,true))
        assertFalse(NexusLocalLearningPolicy.initialEligible(true,false))
        assertTrue(NexusLocalLearningPolicy.initialEligible(false,false))
    }
}
