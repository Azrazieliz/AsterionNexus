package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class PixivSourcePolicyTest {
    private fun allowed(origin:PixivSourceOrigin,account:Boolean=true,automatic:Boolean=false,
                        auto:Boolean=true,present:Boolean=true,selected:Boolean=true,
                        live:Boolean=true,removed:Boolean=false,feed:Boolean=true)=
        PixivSourcePolicy.allows(origin,account,automatic,auto,present,selected,live,removed,feed)
    @Test fun liveAndBackfillKeepTheirOwnPreferences(){
        assertFalse(allowed(PixivSourceOrigin.LIVE,live=false))
        assertTrue(allowed(PixivSourceOrigin.BACKFILL,live=false))
        assertFalse(allowed(PixivSourceOrigin.SELECTED_BACKFILL,selected=false))
        assertFalse(allowed(PixivSourceOrigin.SELECTED_LIVE,selected=false))
        assertTrue(allowed(PixivSourceOrigin.LIVE,selected=false))
    }
    @Test fun removedAndDisabledSourcesDoNotBecomeFeedImports(){
        assertFalse(allowed(PixivSourceOrigin.FOLLOWING,removed=true,present=false))
        assertFalse(allowed(PixivSourceOrigin.FOLLOWING,live=false))
        assertFalse(allowed(PixivSourceOrigin.FOLLOWING,feed=false))
        assertTrue(allowed(PixivSourceOrigin.FOLLOWING,present=false,live=false))
    }
    @Test fun temporaryRestrictionCanResumeOnlyForItsAuthorizedAccount(){
        for(origin in PixivSourceOrigin.values())assertFalse(allowed(origin,account=false))
        assertFalse(allowed(PixivSourceOrigin.LIVE,automatic=true,auto=false))
        assertTrue(allowed(PixivSourceOrigin.LIVE,automatic=true,auto=true))
        assertTrue(allowed(PixivSourceOrigin.DIRECT,auto=false,present=false,live=false,feed=false))
        assertFalse(allowed(PixivSourceOrigin.DIRECT,automatic=true))
    }
}
