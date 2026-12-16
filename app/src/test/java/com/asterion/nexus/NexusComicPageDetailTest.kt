package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusComicPageDetailTest{
    @Test fun longStripCanUpgradeItsVisibleRowsWithoutDecodingTheWholeStrip(){
        val width=1440
        val overview=width/NexusReaderPagePolicy.sample(width,23_000,1080,false)
        assertEquals(180,overview)
        val sample=checkNotNull(NexusComicPageDetail.sample(width,2800,false,1080,overview,3_500_000))
        assertEquals(2,sample)
        assertTrue(width/sample>overview)
        assertTrue((width.toLong()/sample)*(2800/sample)<=3_500_000)
    }

    @Test fun landscapeCanKeepOriginalCrossAxisWhenVisibleCropFits(){
        assertEquals(1,NexusComicPageDetail.sample(1800,1080,true,1080,270,3_500_000))
    }

    @Test fun memoryOrSourcePixelsCanMakeAnUpgradeImpossible(){
        assertNull(NexusComicPageDetail.sample(320,2400,false,1080,320,3_500_000))
        assertNull(NexusComicPageDetail.sample(1440,2800,false,1080,180,1024))
        assertNull(NexusComicPageDetail.sample(1440,2800,false,180,180,3_500_000))
    }
}
