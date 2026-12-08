package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class PixivFollowImportTest {
    @Test fun exactBoundaryIncludesOrderAndIdentity(){
        fun page(vararg ids:String)=PixivApi.FollowPage(ids.map{
            PixivApi.UserProfile(it,"Artist "+it,null,emptyList())
        },ids.size)
        assertEquals(PixivFollowImport.digest(page("1","2")),PixivFollowImport.digest(page("1","2")))
        assertNotEquals(PixivFollowImport.digest(page("1","2")),PixivFollowImport.digest(page("2","1")))
        assertNotEquals(PixivFollowImport.digest(page("1","2")),PixivFollowImport.digest(page("1","3")))
    }
}
