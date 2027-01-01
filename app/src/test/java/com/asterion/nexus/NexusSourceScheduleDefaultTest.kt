package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusSourceScheduleDefaultTest {
    @Test fun ordinaryDefaultNeverCreatesConsentOrOverridesExplicitChoices(){
        assertTrue(NexusSourceScheduleDefault.eligible(false){true})
        assertFalse(NexusSourceScheduleDefault.eligible(false){false})
        assertFalse(NexusSourceScheduleDefault.eligible(true){error("Explicit decision must not bind or inspect consent")})
        assertFalse(NexusSourceScheduleDefault.eligible(true){false})
    }
}
