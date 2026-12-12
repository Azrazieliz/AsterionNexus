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
    @Test fun acquisitionNeverSelectsOrdinaryDirectMode(){
        assertEquals("vpn",NetworkRoute.acquisitionMode("direct"))
        assertEquals("vpn",NetworkRoute.acquisitionMode("vpn"))
        assertEquals("http",NetworkRoute.acquisitionMode("http"))
        assertEquals("socks5",NetworkRoute.acquisitionMode("socks5"))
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
