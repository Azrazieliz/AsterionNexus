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

    @Test fun aHighDensityPhoneCanKeepNativeDetailWithoutLiftingThePerDecodeLimit(){
        val budget=NexusDecodeBudget.regionFor(512L shl 20,128L shl 20)
        val view=checkNotNull(NexusPageWindow.visible(0f,-3120f,1440f,12480f,1440,3120,180,1560))
        val region=checkNotNull(view.region(1440,12480,budget.residentPixels))
        assertEquals(1,region.sample)
        assertEquals(1,NexusComicPageDetail.sample(1440,3120,false,1440,180,budget.residentPixels))
        val pieces=NexusComicPageDetail.parts(1440,3120,region.sample,budget)
        assertTrue(pieces.size>1)
        assertTrue(pieces.all{it.valid&&it.pixels<=budget.perDecodePixels})
        assertEquals(1440L*3120,pieces.sumOf{it.pixels})
        assertTrue(pieces.sumOf{it.pixels}<=budget.residentPixels)
        assertTrue(runCatching{
            NexusComicPageDetail.parts(1440,3120,1,budget.copy(residentPixels=1440L*3120-1))
        }.isFailure)
    }

    @Test fun sampledInteriorSeamsCoverTheLastOddOriginalPixelExactlyOnce(){
        val budget=NexusDecodeBudget.regionFor(512L shl 20,128L shl 20)
        val parts=NexusComicPageDetail.parts(2775,6123,2,budget)
        assertTrue(parts.size>1)
        assertEquals(2775L*6123,parts.sumOf{it.pixels})
        assertTrue(parts.any{it.right==2775&&it.bottom==6123})
        parts.forEachIndexed{i,p->
            assertTrue(p.valid&&p.left%2==0&&p.top%2==0)
            val cost=((p.right-p.left+1L)/2)*((p.bottom-p.top+1L)/2)
            assertTrue(cost<=budget.perDecodePixels)
            for(earlier in parts.take(i))assertTrue(earlier.right<=p.left||p.right<=earlier.left||
                earlier.bottom<=p.top||p.bottom<=earlier.top)
        }
        assertTrue(runCatching{NexusComicPageDetail.parts(2775,6123,3,budget)}.isFailure)
        assertTrue(runCatching{NexusComicPageDetail.parts(2775,6123,1,budget)}.isFailure)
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
