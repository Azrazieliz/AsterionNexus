package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOnlineOverviewPolicyTest {
    @Test fun onlySuccessfulCompletedEmptyCategoriesAreCompact() {
        fun shown(matches:Int=0,busy:Boolean=false,more:Boolean=false,stopped:Boolean=false,
                  problem:Boolean=false,ready:Boolean=true)=
            NexusOnlineFederationPolicy.showInOverview(matches,busy,more,stopped,problem,ready)
        assertFalse(shown())
        assertTrue(shown(matches=1))
        assertTrue(shown(busy=true))
        assertTrue(shown(more=true))
        assertTrue(shown(stopped=true))
        assertTrue(shown(problem=true))
        assertTrue(shown(ready=false))
    }
}
