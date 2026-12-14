package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class FusionDuplicateConsolidationTest {
    private val abc="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val local=StandaloneRuntime.NexusRatingSource("content://a",3L,4L,abc,null,null,null,null)
    private val cloud=StandaloneRuntime.NexusRatingSource("content://b",3L,5L,abc,"account","/b",9L,"checksum")

    @Test fun revisionIncludesBothLocationsAndProviderIdentity() {
        val expected=FusionDuplicateConsolidation.revision(5,local,6,cloud)
        assertNotEquals(expected,FusionDuplicateConsolidation.revision(5,local.copy(modified=7L),6,cloud))
        assertNotEquals(expected,FusionDuplicateConsolidation.revision(5,local,6,cloud.copy(remoteId=12L)))
        assertNotEquals(expected,FusionDuplicateConsolidation.revision(6,cloud,5,local))
    }

    @Test fun requireFreshExactCompleteBytesAndRespectCancellation() {
        fun read(text:String,active:Boolean=true)=FusionDuplicateConsolidation.verify(text.byteInputStream(),3L,abc){active}
        read("abc")
        for(text in listOf("ab","abcd","abd","abc")) {
            try { read(text,text!="abc");fail("A changed or cancelled source must not consolidate") }
            catch(_:IllegalStateException){}
        }
    }

    @Test fun preservePersonalSpellingAndZeroRating() {
        val a=FusionDuplicateConsolidation.Item(5,"a",local,"Rain|Snow",false,0,emptyList())
        val b=FusionDuplicateConsolidation.Item(6,"b",cloud,"snow|Rain",true,-1,emptyList())
        val plan=FusionDuplicateConsolidation.PairReview(1,10,a,b)
        assertEquals("Rain|Snow|snow",plan.newLabels(5))
        assertEquals(0,plan.selected(5).rating)
        assertEquals(-1,plan.selected(6).rating)
    }
}
