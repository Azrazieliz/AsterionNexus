package com.asterion.nexus

import com.azrael.pixivdumpsync.SourceIndex.NexusCatalogueCursor
import org.junit.Assert.*
import org.junit.Test

class NexusRetainedRefreshFrontierTest {
    @Test fun replacementMustReachThePublishedEdgeOrActuallyFinish() {
        val last=NexusCatalogueCursor(120,"https://catalogue.example/part/40")
        fun covered(time:Long,url:String)=NexusOnlineFederationPolicy.refreshCovered(last,NexusCatalogueCursor(time,url))
        assertFalse(covered(121,"https://catalogue.example/part/120"))
        assertFalse(covered(120,"https://catalogue.example/part/39"))
        assertTrue(covered(120,last.url))
        assertTrue(covered(120,"https://catalogue.example/part/40/"))
        assertTrue(covered(119,"https://catalogue.example/part/1"))
        assertTrue(NexusOnlineFederationPolicy.refreshCovered(last,null))
        assertFalse(NexusOnlineFederationPolicy.refreshCovered(null,last))
        assertTrue(NexusOnlineFederationPolicy.refreshCovered(null,null))
    }

    @Test fun equalTimeKeysetsUseSqliteBinaryNotUtf16Ordering() {
        val bmp=NexusCatalogueCursor(120,"https://catalogue.example/\uE000")
        val supplementary=NexusCatalogueCursor(120,"https://catalogue.example/𠮷")
        assertTrue(supplementary.url<bmp.url)
        assertTrue(NexusOnlineFederationPolicy.refreshCovered(bmp,supplementary))
        assertFalse(NexusOnlineFederationPolicy.refreshCovered(supplementary,bmp))
    }
}
