package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusBackgroundLearningPolicyTest{
    @Test fun ordinarySixMinuteSlicesDoNotConsumeLimitedDataSyncForegroundTime(){
        val p=NexusBackgroundLearningPolicy
        assertEquals(0L,p.promotionDelayMillis(34))
        assertTrue(p.promotionDelayMillis(35)>6*60_000L)
        assertTrue(p.promotionDelayMillis(36)<10*60_000L)
    }
    @Test fun activePhoneUseAndCreationYieldOnlyBackgroundWork(){
        val p=NexusBackgroundLearningPolicy
        assertNull(p.reason(false,false,1_000_000,0))
        assertNull(p.reason(true,true,1_000_000,0))
        assertNull(p.reason(true,false,1_999,0))
        assertEquals(NexusBackgroundLearningPolicy.Yield.INTERACTIVE,p.reason(true,false,2_000,0))
        assertEquals(NexusBackgroundLearningPolicy.Yield.PRODUCTION,p.reason(false,true,0,1))
        assertEquals(NexusBackgroundLearningPolicy.Yield.PRODUCTION,p.reason(true,false,5000,2))
        assertNull(p.reason(false,false,5000,0))
    }
}
