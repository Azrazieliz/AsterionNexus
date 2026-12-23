package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test

/** Pure parsing checks; actual public exit IP requires a connected phone. */
class NetworkRouteTest {
    @Test fun canonicalPerSiteRouteKeys() {
        assertEquals("eporner.com",NetworkRoute.siteKey("https://www.eporner.com/video-example/"))
        assertEquals("archivebate.com",NetworkRoute.siteKey("archivebate.com"))
        assertEquals("pornhub.com",NetworkRoute.siteKey("https://fr.pornhub.com"))
        assertEquals("pornhub.com",NetworkRoute.siteKey("https://www.pornhub.com"))
        assertEquals("pornhub.com",NetworkRoute.siteKey("https://m.fr.pornhub.com"))
        assertEquals("eporner.com",NetworkRoute.siteKey("https://en.eporner.com/"))
        assertEquals("",NetworkRoute.siteKey("not a domain / invalid url"))
    }
    @Test fun routeSettingsKeyDoesNotIncludeTheSelectedPathOrSignedQuery(){
        assertEquals("example.org",NetworkRoute.siteKey(
            "https://www.example.org/path/private-name?token=redacted#fragment"))
    }
    @Test fun normalConnectionAndExplicitVpnRemainDifferentSelections(){
        val ordinary=NetworkRoute.validatedRoute("direct","ignored",12)
        val vpn=NetworkRoute.validatedRoute("vpn","ignored",12)
        assertEquals(NetworkRoute.Route("direct"),ordinary)
        assertEquals(NetworkRoute.Route("vpn"),vpn)
        assertNotEquals(ordinary,vpn)
        val publisher="https://publisher.example.org/article"
        val cdn="https://cdn.example.net/image"
        assertEquals(publisher,NetworkRoute.selectedRouteSite(publisher,cdn,"direct"))
        assertEquals(cdn,NetworkRoute.selectedRouteSite(publisher,cdn,"vpn"))
        assertEquals(cdn,NetworkRoute.selectedRouteSite(publisher,cdn,"socks5"))
    }
    @Test fun androidNetworkTransportsNeverSilentlyReplaceSavedProxy(){
        for(mode in listOf("direct","vpn"))
            NetworkRoute.requireSystemTransport(NetworkRoute.Route(mode))
        for(mode in listOf("http","socks5")){
            val proxy=NetworkRoute.validatedRoute(mode,"proxy.example",8080)
            val blocked=assertThrows(com.asterion.nexus.NexusDownloadBlocked::class.java){
                NetworkRoute.requireSystemTransport(proxy)
            }
            assertEquals(com.asterion.nexus.NexusDownloadRequirement.VPN_ONLY_TRANSPORT,blocked.requirement)
        }
    }
    @Test fun diagnosticNeverTestsAnotherProxyModeHostOrPort(){
        val saved=NetworkRoute.Route("http","proxy.example",8080)
        assertEquals(saved,NetworkRoute.diagnosticRoute(saved,saved))
        assertEquals(saved,NetworkRoute.diagnosticRoute(saved,null))
        assertEquals(NetworkRoute.Route("direct"),NetworkRoute.diagnosticRoute(NetworkRoute.Route("direct"),null))
        for(draft in listOf(saved.copy(mode="socks5"),saved.copy(host="other.example"),
            saved.copy(port=8081),NetworkRoute.Route("direct"),NetworkRoute.Route("vpn"))){
            assertThrows(IllegalStateException::class.java){NetworkRoute.diagnosticRoute(saved,draft)}
        }
        assertThrows(IllegalStateException::class.java){
            NetworkRoute.diagnosticRoute(NetworkRoute.Route("vpn"),NetworkRoute.Route("direct"))
        }
    }
    @Test fun invalidConfiguredProxyDoesNotBecomeDirect(){
        assertThrows(IllegalArgumentException::class.java){
            NetworkRoute.validatedRoute("http","",8080)
        }
        assertThrows(IllegalArgumentException::class.java){
            NetworkRoute.validatedRoute("socks5","proxy.example",0)
        }
        assertThrows(IllegalArgumentException::class.java){
            NetworkRoute.validatedRoute("unknown","",0)
        }
        assertEquals(NetworkRoute.Route("vpn"),NetworkRoute.validatedRoute("vpn","ignored",12))
        assertEquals(NetworkRoute.Route("http","proxy.example",8080),
            NetworkRoute.validatedRoute("http","proxy.example",8080))
    }
}
