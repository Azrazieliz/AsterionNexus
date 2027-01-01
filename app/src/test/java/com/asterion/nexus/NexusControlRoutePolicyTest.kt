package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusControlRoutePolicyTest {
    private val a="00000000-0000-0000-0000-000000000001"
    private val b="00000000-0000-0000-0000-000000000002"
    private val p=NexusControlRoutePolicy
    @Test fun bootAndFreshnessAreExact(){
        assertTrue(p.proofFresh(2,2,1000,31000))
        assertFalse(p.proofFresh(2,2,1000,31001))
        assertFalse(p.proofFresh(2,3,1000,1001))
        assertFalse(p.proofFresh(2,2,Long.MIN_VALUE,1000))
        assertFalse(p.proofFresh(2,2,1001,1000))
    }
    @Test fun oldLossDoesNotKillNewActivationAndLostCannotReplay(){
        val prior=NexusControlRoutePolicy.Previous("active",4,b,200)
        assertEquals(NexusControlRoutePolicy.Replacement.IGNORE_STALE_LOSS,p.replacement(prior,"lost",4,a,201))
        assertEquals(NexusControlRoutePolicy.Replacement.IGNORE_STALE_LOSS,p.replacement(prior,"lost",4,b,199))
        assertEquals(NexusControlRoutePolicy.Replacement.REJECT,p.replacement(prior,"active",4,a,200))
        assertEquals(NexusControlRoutePolicy.Replacement.ACCEPT,p.replacement(prior,"lost",4,b,201))
        val lost=NexusControlRoutePolicy.Previous("lost",4,b,201)
        assertEquals(NexusControlRoutePolicy.Replacement.REJECT,p.replacement(lost,"active",4,b,202))
        assertEquals(NexusControlRoutePolicy.Replacement.ACCEPT,p.replacement(lost,"active",4,a,203))
    }
    @Test fun torCannotClaimUdpAndUnlockedChromiumCannotOpen(){
        assertTrue(p.validActivation(a))
        assertFalse(p.validActivation("old-network"))
        assertTrue(p.validTransport("tor","tcp_only"))
        assertFalse(p.validTransport("tor","ip"))
        assertFalse(p.validTransport("wireguard","tcp_only"))
        assertFalse(p.torrentSupported("tor","tcp_only"))
        assertTrue(p.torrentSupported("wireguard","ip"))
        assertFalse(p.webViewSupported(false))
        assertTrue(p.webViewSupported(true))
    }
}
