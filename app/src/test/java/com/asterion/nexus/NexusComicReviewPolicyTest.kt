package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusComicReviewPolicyTest{
    @Test fun noDescriptorReuseForCoarseRecentOrMultiplyLinkedFiles(){
        val stamp=NexusComicReviewFiles.Stamp(1,2,100,33152,1,7,82,8,212)
        assertTrue(stamp.reusable(12))
        assertFalse(stamp.reusable(9))
        assertFalse(stamp.copy(links=2).reusable(12))
        assertFalse(stamp.copy(modifiedNs=0).reusable(12))
        assertFalse(stamp.copy(changedNs=0).reusable(12))
        val local=NexusComicReviewFiles.Key(3,"a".repeat(64),100,"local","device","application/x-cbz")
        assertNotEquals(local,local.copy(id=4))
        assertNotEquals(local,local.copy(kind="cloud-verified"))
        assertNotEquals(local,local.copy(account="other"))
    }
    @Test fun navigationFollowsUndecidedRegionsInReviewedOrderWithoutApprovingFlags(){
        val rows=listOf("a","b","c","d").map{NexusComicReviewPolicy.Entry(it,"","","",null,false,false)}
        val decisions=mutableMapOf("a" to "needs_revision","c" to "abstain")
        fun next(after:Int)=NexusComicReviewPolicy.undecided(rows,after){decisions[it]}
        assertEquals(1,next(-1))
        assertEquals(3,next(1))
        assertEquals(1,next(3))
        decisions["b"]="reviewed"
        assertNull(next(3))
        assertEquals(3,next(-1))
        decisions["d"]="reviewed"
        assertNull(next(-1))
        assertEquals("needs_revision",decisions["a"])
        assertEquals("abstain",decisions["c"])
        assertNull(NexusComicReviewPolicy.undecided(emptyList(),-1){null})
    }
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
