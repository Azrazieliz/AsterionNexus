package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Source
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11WebsitePolicyTest {
    private val policy=NexusDownloadV11WebsitePolicy
    private val paused=Source("neutral","https://publisher.example.org/","Publisher","Books",enabled=false)
    @Test fun obsoletePauseRestoresOnlyOrdinaryRegistration(){
        assertTrue(policy.continuous(paused).enabled)
        for(metadata in listOf("""{"transient":true}""","""{"gameMaintenanceOnly":true}""","""{"legacyExactObjective":"exact"}""")){
            val source=paused.copy(metadata=metadata)
            assertEquals(source,policy.continuous(source))
        }
    }
    @Test fun deliberateRemovalSurvivesMigrationAndAliasDiscovery(){
        val removed=policy.retire(paused)
        assertFalse(removed.enabled)
        assertEquals(removed,policy.continuous(removed))
        assertFalse(policy.mayRegisterAutomatically("https://www.publisher.example.org/",listOf(removed)))
        assertTrue(policy.mayRegisterAutomatically("https://other.example.org/",listOf(removed)))
        val restored=policy.restore(removed)
        assertTrue(restored.enabled)
        assertFalse(policy.removed(restored))
        assertTrue(NexusDownloadV11SourceFrontier.sameDiscovery(paused,restored))
        assertFalse(NexusDownloadV11SourceFrontier.current(paused.copy(enabled=true),removed))
    }
    @Test fun historicalRemovalsAreNotReenrolledButOwnerRegistrationWins(){
        val retired=paused.copy(url="https://www.4kgirl.com/")
        assertTrue(policy.removed(policy.continuous(retired)))
        assertFalse(policy.mayRegisterAutomatically(retired.url,emptyList()))
        assertTrue(policy.continuous(policy.restore(retired)).enabled)
    }
}
