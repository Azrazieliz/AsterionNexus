package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class PixivFollowImportTest {
    @Test fun shiftedPagesAdvanceRawOffsetButNeverCertifyMissingIdentities(){
        val overlap=PixivFollowImport.step(24,72,72,24,23,47)
        assertEquals(48,overlap.next)
        assertFalse(overlap.terminal)
        assertTrue(PixivFollowImport.step(overlap.next,72,72,24,24,71).changed)
        assertTrue(PixivFollowImport.step(24,72,72,24,0,24).changed)
        assertTrue(PixivFollowImport.step(24,72,73,24,24,48).changed)
        assertTrue(PixivFollowImport.step(24,72,72,0,0,24).changed)
        assertEquals(PixivFollowImport.PageStep(72,72,true,false),
            PixivFollowImport.step(48,72,72,24,24,72))
        assertEquals(PixivFollowImport.PageStep(0,-1,true,false),
            PixivFollowImport.step(0,-1,-1,0,0,0))
    }
    @Test fun exactBoundaryIncludesOrderAndIdentity(){
        fun page(vararg ids:String)=PixivApi.FollowPage(ids.map{
            PixivApi.UserProfile(it,"Artist "+it,null,emptyList())
        },ids.size)
        assertEquals(PixivFollowImport.digest(page("1","2")),PixivFollowImport.digest(page("1","2")))
        assertNotEquals(PixivFollowImport.digest(page("1","2")),PixivFollowImport.digest(page("2","1")))
        assertNotEquals(PixivFollowImport.digest(page("1","2")),PixivFollowImport.digest(page("1","3")))
    }
}
