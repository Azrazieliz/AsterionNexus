package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Work
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadPreferenceIdentityTest {
    private val declared="a".repeat(64)
    private val verified="b".repeat(64)
    @Test fun publisherChecksumsNeverImpersonateAnExactLibraryRating(){
        val member=Member("original","https://example.test/media","original.dat",sha256=declared)
        val work=Work("work","source","Books","Original","publication","edition",listOf(member),true)
        val expected=NexusDownloadV11Preference.descriptor(work.copy(members=listOf(member.copy(sha256=null))))
        val asserted=NexusDownloadV11Preference.descriptor(work)
        assertEquals(expected,asserted)
        assertTrue(asserted.identity.startsWith("download:"))
        assertEquals(asserted,NexusDownloadV11Preference.descriptor(work,verifiedSha="not-a-digest"))
        assertEquals("sha:$verified",NexusDownloadV11Preference.descriptor(work,verifiedSha=verified).identity)
        assertNotEquals(asserted.identity,NexusDownloadV11Preference.descriptor(work.copy(sourceId="alternative")).identity)
        assertNotEquals(asserted.identity,NexusDownloadV11Preference.descriptor(work.copy(edition="corrected")).identity)
    }
    @Test fun torrentReceiversRemainIndependentUntilVerifiedBinding(){
        val one=Member("first","https://example.test/1","one",sha256=declared,destinationModule="Books")
        val two=Member("second","https://example.test/2","two",sha256=declared,destinationModule="Audio")
        val torrent=Work("torrent","source","Torrents","Mixed","release","edition",listOf(one,two),true,kind="torrent")
        val book=NexusDownloadV11Preference.descriptor(torrent,one)
        val music=NexusDownloadV11Preference.descriptor(torrent,two)
        assertNotEquals(book.identity,music.identity)
        assertEquals("Books",book.domain)
        assertEquals("Audio",music.domain)
        assertEquals("sha:$verified",NexusDownloadV11Preference.descriptor(torrent,one,verified).identity)
        assertTrue(music.identity.startsWith("download:"))
    }
}
