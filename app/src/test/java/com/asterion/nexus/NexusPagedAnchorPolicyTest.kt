package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPagedAnchorPolicyTest {
    @Test fun missingVersionWaitsForLaterPages(){
        assertEquals(NexusPagedAnchorPolicy.WAIT,NexusPagedAnchorPolicy.resolve("42:old",listOf("10:a","42:new"),false))
        assertEquals(2,NexusPagedAnchorPolicy.resolve("42:old",listOf("10:a","42:new","42:old"),false))
        assertEquals(NexusPagedAnchorPolicy.MISSING,NexusPagedAnchorPolicy.resolve("42:old",listOf("10:a","42:new"),true))
    }
    @Test fun reorderedWindowRestoresExactVersionRatherThanOrdinal(){
        assertEquals(1,NexusPagedAnchorPolicy.resolve("a:v1",listOf("b:v1","a:v1"),true))
        assertEquals(NexusPagedAnchorPolicy.WAIT,NexusPagedAnchorPolicy.resolve("a:v1",emptyList(),false))
        assertEquals(NexusPagedAnchorPolicy.MISSING,NexusPagedAnchorPolicy.resolve(null,emptyList(),false))
    }
    @Test fun linkedLayoutsRoundTripSameOriginalWithoutForeignOffset(){
        val file="scope:object:42"
        val grid=NexusLinkedAnchorPolicy.transfer(null,file,"grid",37)
        assertEquals(0,NexusLinkedAnchorPolicy.offset(grid,file,"covers"))
        val covers=NexusLinkedAnchorPolicy.transfer(grid,file,"covers",0)
        assertEquals(37,NexusLinkedAnchorPolicy.offset(covers,file,"grid"))
        val different=NexusLinkedAnchorPolicy.transfer(covers,"scope:object:99","covers",0)
        assertEquals(0,NexusLinkedAnchorPolicy.offset(different,"scope:object:99","grid"))
        assertEquals(0,NexusLinkedAnchorPolicy.offset(different,file,"grid"))
    }
    @Test fun renamedOriginalResolvesStableIdentityInEitherPresentation(){
        val before=NexusLinkedAnchorPolicy.identity("a","42","a:/One.epub:42:10:1")
        val renamed=NexusLinkedAnchorPolicy.identity("a","42","a:/Changed.epub:42:10:2")
        assertEquals(before,renamed)
        assertEquals(NexusPagedAnchorPolicy.WAIT,NexusPagedAnchorPolicy.resolve(before,listOf("a:object:3"),false))
        assertEquals(1,NexusPagedAnchorPolicy.resolve(before,listOf("a:object:3",renamed),true))
        assertNotEquals(before,NexusLinkedAnchorPolicy.identity("b","42","other-account"))
        assertNotEquals(before,NexusLinkedAnchorPolicy.identity("a","43","replacement-file"))
        assertEquals("unverified-revision",NexusLinkedAnchorPolicy.identity("a","0","unverified-revision"))
    }
    @Test fun exactRevisionWitnessWinsTransientDuplicateProviderIdentity(){
        val point=NexusLinkedAnchorPolicy.transfer(null,"account:object:42","covers",0,"old-path:revision:42")
        val ids=listOf("account:object:42","account:object:42")
        assertEquals(1,NexusLinkedAnchorPolicy.resolve(point,listOf("shadow-path:revision:42","old-path:revision:42"),ids,true))
        val mismatches=listOf("unknown-path:revision:42","new-path:revision:42")
        assertEquals(NexusPagedAnchorPolicy.WAIT,NexusLinkedAnchorPolicy.resolve(point,mismatches,ids,false))
        assertEquals(NexusPagedAnchorPolicy.MISSING,NexusLinkedAnchorPolicy.resolve(point,mismatches,ids,true))
        // Same verified stable identity but only a newer revision: retain the
        // original identity, never transfer an old item's pixel coordinates.
        assertEquals(0,NexusLinkedAnchorPolicy.resolve(point,listOf("new-path:revision:42"),ids.take(1),true))
    }
    @Test fun changedVerifiedRevisionDropsOldLayoutOffsetsOnly(){
        val identity="account:object:42"
        val first=NexusLinkedAnchorPolicy.transfer(null,identity,"posters",78,"revision-v1")
        val feed=NexusLinkedAnchorPolicy.transfer(first,identity,"feed",0,"revision-v1")
        assertEquals(78,NexusLinkedAnchorPolicy.restoredOffset(feed,"revision-v1","posters"))
        assertEquals(0,NexusLinkedAnchorPolicy.restoredOffset(feed,"revision-v2","posters"))
        val changed=NexusLinkedAnchorPolicy.transfer(feed,identity,"feed",0,"revision-v2")
        assertEquals(identity,changed.identity)
        assertEquals("revision-v2",changed.witness)
        assertEquals(0,NexusLinkedAnchorPolicy.offset(changed,identity,"posters"))
    }
}
