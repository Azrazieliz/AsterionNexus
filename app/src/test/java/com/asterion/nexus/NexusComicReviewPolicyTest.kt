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
    @Test fun uncertainRegionsStayInTheirSpatialReviewBand(){
        fun row(name:String,x:Int,y:Int,changed:Boolean)=NexusComicReviewPolicy.Entry(
            name,"","","",NexusComicReviewPolicy.Bounds(x,y,x+22,y+22),false,changed)
        val a=row("west",0,10,true)
        val b=row("east",30,14,false)
        val c=row("bottom",30,80,true)
        val entries=listOf(a,c,b)
        assertEquals(listOf(b,a,c),NexusComicReviewPolicy.ordered(entries,"ja"))
        assertEquals(listOf(a,b,c),NexusComicReviewPolicy.ordered(entries,"ko"))
        assertEquals(entries,NexusComicReviewPolicy.ordered(entries,""))
        assertFalse(NexusComicReviewPolicy.validWording("word\u202ehidden"))
        assertFalse(NexusComicReviewPolicy.validWording("a\u0000b"))
    }
}
