package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class RegistrationSyncScopeTest {
    @Test fun hostLabelIsNotConsentForAnotherFeedOrProfile(){
        val first="https://catalog.example/Title?feed=Case"
        for(other in listOf("https://catalog.example/title?feed=Case","https://catalog.example/Title?feed=case",
            "https://catalog.example/Title","https://catalog.example/","https://www.catalog.example/Title?feed=Case")){
            assertEquals(SiteControls.key(first),SiteControls.key(other))
            assertFalse(SiteControls.sameRegistration(first,other))
        }
        assertTrue(SiteControls.sameRegistration(first,"https://CATALOG.example:443/Title?feed=Case"))
        assertTrue(SiteControls.registrationKey(first).matches(Regex("[a-f0-9]{64}")))
        assertFalse(SiteControls.sameRegistration("not a URL","not a URL"))
    }
    @Test fun documentedNativeLandingOnlyKeepsItsAlias(){
        assertTrue(SiteControls.sameRegistration("https://buondua.com/","https://buondua.net/albums"))
        assertFalse(SiteControls.sameRegistration("https://buondua.com/","https://buondua.net/albums/35"))
        assertFalse(SiteControls.sameRegistration("https://www.4khd.com/","https://www.4khd.com/pages/cosplay"))
    }
}
