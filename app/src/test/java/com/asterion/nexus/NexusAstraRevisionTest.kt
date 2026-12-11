package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAstraRevisionTest {
    @Test fun exactWorkspaceKeysSeparateSpecialistModeAndProject(){
        assertNotEquals(NexusAstraRecents.workspaceKey("Art","anime",""),NexusAstraRecents.workspaceKey("Art","realistic",""))
        assertNotEquals(NexusAstraRecents.workspaceKey("Art","temporal",""),NexusAstraRecents.workspaceKey("Foundry","animation",""))
        assertNotEquals(NexusAstraRecents.workspaceKey("Writer","writing","a"),NexusAstraRecents.workspaceKey("Writer","writing","b"))
    }
    @Test fun retainedProfilesCannotBeReinterpretedByAnUnrelatedWorkspace(){
        assertTrue(NexusAstraRecents.validProfile("Art","anime","E01"))
        assertTrue(NexusAstraRecents.validProfile("Sound","voice","E06"))
        assertTrue(NexusAstraRecents.validProfile("Foundry","animation","E04"))
        assertFalse(NexusAstraRecents.validProfile("Foundry","animation","E03"))
        assertFalse(NexusAstraRecents.validProfile("Unrecognized","anime","E01"))
        assertFalse(NexusAstraRecents.validProfile("Sound","writing","E07"))
    }
    @Test fun onlyExactNativeRevisionIdentifiersAreRetained(){
        assertTrue(NexusAstraRecents.validRevision("a".repeat(64)))
        assertFalse(NexusAstraRecents.validRevision(null))
        assertFalse(NexusAstraRecents.validRevision(""))
        assertFalse(NexusAstraRecents.validRevision("a".repeat(63)))
        assertFalse(NexusAstraRecents.validRevision("latest"))
    }
}
