package com.azrael.pixivdumpsync

import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class PixivCookieHandlerTest {
    private val url=URI("https://www.pixiv.net/ajax/settings/self")
    @Test fun simultaneousRequestsRemainBoundAfterAccountSwitch(){
        val cookies=PixivCookieHandler(null)
        cookies.currentCookie={"PHPSESSID=222_fixture"}
        val ready=CountDownLatch(2);val release=CountDownLatch(1)
        val pool=Executors.newFixedThreadPool(2)
        try{
            val jobs=listOf("111_fixture","222_fixture").map{session->pool.submit<String>{
                cookies.withSession("PHPSESSID="+session){
                    ready.countDown();check(release.await(3,TimeUnit.SECONDS))
                    cookies.get(url,linkedMapOf())["Cookie"]!!.single()
                }
            }}
            assertTrue(ready.await(3,TimeUnit.SECONDS))
            cookies.currentCookie={"PHPSESSID=333_fixture"};release.countDown()
            assertEquals("PHPSESSID=111_fixture",jobs[0].get(3,TimeUnit.SECONDS))
            assertEquals("PHPSESSID=222_fixture",jobs[1].get(3,TimeUnit.SECONDS))
            assertEquals("PHPSESSID=333_fixture",cookies.get(url,linkedMapOf())["Cookie"]!!.single())
        }finally{release.countDown();pool.shutdownNow()}
    }
    @Test fun explicitMetadataHeaderDoesNotAlsoReadAmbientOrDuplicateCookies(){
        val cookies=PixivCookieHandler(null)
        cookies.currentCookie={"PHPSESSID=ambient_fixture"}
        cookies.withExplicitSession("PHPSESSID=selected_fixture"){
            assertTrue(cookies.get(url,linkedMapOf()).isEmpty())
            assertTrue(cookies.get(url,linkedMapOf("Cookie" to mutableListOf("PHPSESSID=selected_fixture"))).isEmpty())
        }
        assertEquals("PHPSESSID=ambient_fixture",cookies.get(url,linkedMapOf())["Cookie"]!!.single())
    }
    @Test fun credentialsNeverFollowAnUntrustedOrCleartextRedirect(){
        val cookies=PixivCookieHandler(null)
        cookies.withSession("PHPSESSID=fixture"){
            assertTrue(cookies.get(URI("https://pixiv.net.example.test/"),linkedMapOf()).isEmpty())
            assertTrue(cookies.get(URI("http://www.pixiv.net/"),linkedMapOf()).isEmpty())
        }
        assertTrue(cookies.get(url,linkedMapOf()).isEmpty())
    }
}
