package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class AlohaSourcesTest {
    @Test fun userApprovedBookmarksOnly() {
        val sites=AlohaSources.all
        assertEquals(44,sites.size)
        assertEquals(44,sites.map{it.url}.toSet().size)
        assertTrue(sites.all{it.url.startsWith("https://")})
        assertTrue(sites.none{it.url.contains("slot-id=")})
        assertTrue(sites.none{it.area==AlohaArea.REFERENCE ||
            it.area==AlohaArea.STUDY})
        assertEquals(5,AlohaSources.by(AlohaArea.COSPLAY).size)
        assertEquals(20,AlohaSources.by(AlohaArea.ADULT).size)
        assertEquals(setOf("pornpics.com", "en.girlstop.info", "erosberry.com"),
            AlohaSources.by(AlohaArea.ARTWORK).map { it.host }.toSet())
        assertTrue(AlohaSources.by(AlohaArea.ADULT).none {
            it.host in setOf("pornpics.com", "en.girlstop.info", "erosberry.com")
        })
        assertTrue(AlohaSources.by(AlohaArea.VIDEOS).isEmpty())
        assertEquals(3,AlohaSources.by(AlohaArea.TORRENTS).size)
        assertEquals(setOf("onejav.com","sukebei.nyaa.si","xxxclub.to"),
            AlohaSources.by(AlohaArea.TORRENTS).map{it.host}.toSet())
        assertFalse(sites.any{it.host=="cums.net"})
        assertFalse(sites.any{it.host=="camstreams.tv"})
        assertFalse(sites.any{it.host=="avple.tv"})
        assertTrue(sites.any{it.host=="pornpics.com"})
        assertTrue(sites.any{it.host=="en.girlstop.info"})
        assertTrue(sites.any{it.host=="erosberry.com"})
        assertFalse(sites.any{it.host=="celeb.st"})
        assertFalse(AlohaSources.by(AlohaArea.COSPLAY).any{
            it.host=="pimpbunny.com" })
        assertFalse(sites.any{it.host=="4kgirl.com"})
        assertTrue(AlohaSources.by(AlohaArea.COSPLAY).any{it.host=="everia.club"})
        assertTrue(AlohaSources.by(AlohaArea.ADULT).any{
            it.host=="pimpbunny.com" && it.url=="https://pimpbunny.com/" })
        assertEquals("pimpbunny.com",
            SiteControls.controlKey("https://pimpbunny.com/models/"))
        assertEquals("pimpbunny.com",
            SiteControls.controlKey("https://pimpbunny.com/videos/actual-scene/"))
        assertFalse(sites.any{it.host=="onscreens.me"})
        assertTrue(AlohaSources.by(AlohaArea.ADULT).any{
            it.name=="DSYSAV" && it.url=="https://dsysav.com/en" &&
                it.host=="dsysav.com" })
        assertTrue(AlohaSources.by(AlohaArea.ADULT).any{it.host=="archivebate.com"})
        assertTrue(sites.none{it.host in setOf("mp4hentai.com","hentaihaven.xxx","helloporn.com")})
        assertEquals(5,AlohaSources.by(AlohaArea.HENTAI).size)
        assertFalse(sites.any{it.host in setOf("xvideos.com","peekvids.com","tnaflix.com")})
        assertEquals(3,AlohaSources.by(AlohaArea.COMICS).size)
        assertEquals(4,AlohaSources.by(AlohaArea.BOOKS).size)
        assertTrue(AlohaSources.by(AlohaArea.GAMES).isEmpty())
        assertEquals(1,AlohaSources.by(AlohaArea.ASSETS).size)
    }
    @Test fun onlyMissingSourcesAreShownInAlohaAdditions() {
        val newSites=AlohaSources.additions
        assertEquals(34,newSites.size)
        assertEquals(34,newSites.map{it.host}.toSet().size)
        assertTrue(newSites.any{it.host=="fullporner.com"})
        assertTrue(newSites.any{it.host=="porneec.com"})
        assertTrue(newSites.any{it.host=="taiav.com"})
        assertTrue(newSites.any{it.host=="notfans.com"})
        assertTrue(newSites.any{it.host=="archivebate.com"})
        assertTrue(newSites.any{it.host=="mangadex.org"})
        assertFalse(newSites.any{it.host=="sushiscan.net"})
        assertTrue(newSites.any{it.host=="nhentai.xxx"})
        assertTrue(newSites.any{it.host=="nhentai.net"})
        assertTrue(newSites.any{it.host=="freewebnovel.com"})
        assertTrue(newSites.any{it.host=="onejav.com"})
        assertFalse(newSites.any{it.host=="pornhits.com" || it.host=="omg.porn" || it.host=="omg.xxx"})
        assertFalse(newSites.any{it.host=="cosplaytele.com" ||
            it.host=="4kgirl.com" || it.host=="everia.club"})
        assertFalse(newSites.any{it.host=="sukebei.nyaa.si"})
        assertFalse(newSites.any{it.host=="db.bepis.moe"})
    }
}
