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
    @Test fun collidingLegacyCreatorKeysDoNotShareReceipts(){
        val first=ArchiveCreator(CreatorArchiveHost.KEMONO,"gumroad","Aa","Artist")
        val other=first.copy(id="BB")
        org.junit.Assert.assertEquals(first.url.hashCode(),other.url.hashCode())
        org.junit.Assert.assertNotEquals(CreatorArchiveScheduler.key(first),CreatorArchiveScheduler.key(other))
        org.junit.Assert.assertNotEquals(CreatorArchiveScheduler.key(first),
            CreatorArchiveScheduler.key(first.copy(host=CreatorArchiveHost.PAWCHIVE)))
    }

    @Test fun historyRequiresTheExactPredecessorIncludingAttachments(){
        val creator=ArchiveCreator(CreatorArchiveHost.KEMONO,"gumroad","one","Artist")
        val before=CreatorArchives.parsePage(
            """[{"id":"same","file":{"path":"/aa/first.png"}}]""",creator)
        val revised=CreatorArchives.parsePage(
            """[{"id":"same","file":{"path":"/aa/replacement.png"}}]""",creator)
        val original=CreatorArchiveScheduler.pageIdentity(before)
        val changed=CreatorArchiveScheduler.pageIdentity(revised)
        assertTrue(CreatorArchiveScheduler.resumable(50050L,original,original))
        assertFalse(CreatorArchiveScheduler.resumable(50050L,original,changed))
        assertFalse(CreatorArchiveScheduler.resumable(50L,null,original))
        assertFalse(CreatorArchiveScheduler.resumable(49L,original,original))
    }
}
