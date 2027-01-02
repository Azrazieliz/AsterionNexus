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
    @Test fun onlyAttestedTorMapDnsCanUseOpaqueMappedAddresses(){
        assertTrue(p.validDnsMode("tor","tcp_only","tor_mapdns_v1"))
        assertFalse(p.validDnsMode("wireguard","ip","tor_mapdns_v1"))
        assertFalse(p.validDnsMode("tor","ip","tor_mapdns_v1"))
        val mapped=byteArrayOf(240.toByte(),1,2,3)
        assertTrue(p.mappedDnsAddress(mapped,true));assertFalse(p.mappedDnsAddress(mapped,false))
        assertFalse(p.mappedDnsAddress(byteArrayOf(127,0,0,1),true))
        assertFalse(p.mappedDnsAddress(byteArrayOf(10,1,1,1),true))
        assertFalse(p.mappedDnsAddress(byteArrayOf(-1,-1,-1,-1),true))
        assertFalse(p.mappedDnsAddress(ByteArray(16),true))
    }
    @Test fun liveMapDnsLossInvalidatesTheSameReceiptWithoutNeedingANewHandle(){
        var observed=true
        assertTrue(p.dnsWitnessCurrent("tor","tcp_only","tor_mapdns_v1"){observed})
        observed=false
        assertFalse(p.dnsWitnessCurrent("tor","tcp_only","tor_mapdns_v1"){observed})
        assertFalse(p.dnsWitnessCurrent("wireguard","ip","tor_mapdns_v1"){true})
        // Ordinary IP mode does not require the special Tor token endpoint.
        assertTrue(p.dnsWitnessCurrent("wireguard","ip","ordinary_ip"){error("not applicable")})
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
