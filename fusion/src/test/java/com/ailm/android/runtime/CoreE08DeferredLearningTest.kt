package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class CoreE08DeferredLearningTest {
    @Test fun retryBackoffHonorsProviderAndExactSourceChange(){
        assertEquals(61_000L,CoreE08DeferredLearning.nextAttempt(1000,1,null,true))
        assertEquals(121_000L,CoreE08DeferredLearning.nextAttempt(1000,1,null,false))
        assertEquals(500_000L,CoreE08DeferredLearning.nextAttempt(1000,1,500_000,false))
        assertEquals(1_801_000L,CoreE08DeferredLearning.nextAttempt(1000,100,null,true))
        val source=StandaloneRuntime.NexusRatingSource("file:///original.png",100,1,"a".repeat(64),null,null,null,null)
        assertNotEquals(CoreE08DeferredLearning.key(1,source),CoreE08DeferredLearning.key(1,source.copy(sha256="b".repeat(64))))
        assertNotEquals(CoreE08DeferredLearning.key(1,source.copy(sha256=null)),
            CoreE08DeferredLearning.key(1,source.copy(sha256=null,modified=2)))
    }
}
