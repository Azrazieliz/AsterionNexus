package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusComicReviewPolicyTest{
    @Test fun correctionsBindExactPageGeometryAndSource(){
        val key=NexusComicReviewPolicy.regionKey("こんにちは","[[10,20,30,40]]")
        val other=NexusComicReviewPolicy.regionKey("こんにちは","[[11,20,30,40]]")
        val rows=listOf(NexusComicReviewPolicy.Correction(3,key,"こんにちは","Hello"))
        val snapshot=NexusComicReviewPolicy.Corrections(rows)
        assertEquals("Hello",snapshot.wording(3,key,"こんにちは"))
        assertNull(snapshot.wording(2,key,"こんにちは"))
        assertNull(snapshot.wording(3,other,"こんにちは"))
        assertNull(snapshot.wording(3,key,"こんばんは"))
        assertNotEquals(snapshot.fingerprint,NexusComicReviewPolicy.Corrections(listOf(rows[0].copy(english="Good morning"))).fingerprint)
        assertFalse(NexusComicReviewPolicy.validWording("未翻訳"))
    }
}
