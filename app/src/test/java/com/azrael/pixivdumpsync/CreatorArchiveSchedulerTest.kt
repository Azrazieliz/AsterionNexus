package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class CreatorArchiveSchedulerTest {
    @Test fun incompleteHistoryRequestsCatchup(){
        assertTrue(CreatorArchiveScheduler.shouldCatchup(false,0,""))
    }
    @Test fun completedHistoryWithDeferredNewAttachmentsRequestsCatchup(){
        assertTrue(CreatorArchiveScheduler.shouldCatchup(true,25,""))
    }
    @Test fun completedHistoryWithoutDeferredFilesDoesNotLoop(){
        assertFalse(CreatorArchiveScheduler.shouldCatchup(true,0,""))
    }
    @Test fun persistentSourceErrorsWaitForNormalRetryWindow(){
        assertFalse(CreatorArchiveScheduler.shouldCatchup(false,5,"Provider HTTP 403"))
    }
    @org.junit.Test fun selectedRefreshDoesNotScanOtherCreatorsOrOtherProviderAccounts(){
        val selected=ArchiveCreator(CreatorArchiveHost.KEMONO,"patreon","same-id","Creator")
        val another=selected.copy(id="other-id")
        val otherService=selected.copy(service="fanbox")
        val otherHost=selected.copy(host=CreatorArchiveHost.PAWCHIVE)
        val all=listOf(selected,another,otherService,otherHost)
        org.junit.Assert.assertEquals(listOf(selected),CreatorArchiveScheduler.selectedCreators(all,selected.url))
        org.junit.Assert.assertEquals(all,CreatorArchiveScheduler.selectedCreators(all,null))
        org.junit.Assert.assertTrue(CreatorArchiveScheduler.selectedCreators(all,"https://kemono.cr/patreon/user/missing").isEmpty())
    }
}
