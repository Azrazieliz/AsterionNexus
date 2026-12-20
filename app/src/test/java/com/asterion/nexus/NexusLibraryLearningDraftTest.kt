package com.asterion.nexus

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import org.junit.Assert.*
import org.junit.Test

class NexusLibraryLearningDraftTest {
    private fun owner(store:ViewModelStore)=object:ViewModelStoreOwner {
        override val viewModelStore=store
    }

    private fun group(ids:LongRange,revision:String="d".repeat(32)+":8",more:Boolean=false,
                      before:Long?=null,profile:NexusLibraryLearningApproval.Profile=NexusLibraryLearningApproval.Profile.DRAWING)=
        NexusLibraryLearningApproval.Review(profile,"",16,128L shl 20,revision,1761234567890L,
            ids.reversed().map{id->NexusLibraryLearningApproval.Preview(NexusLibraryLearningApproval.Pin(id,
                id.toString(16).padStart(64,'a'),1200,"image/png","registered:2:$id:"+"b".repeat(64)),"Original $id")},
            more,beforeLocationId=before)

    @Test fun aNineteenOriginalLibraryContinuesWithAFreshUnsignedGroupAfterTheFirstApproval(){
        val store=ViewModelStore()
        val newStore=ViewModelStore()
        try{
            val draft=NexusLibraryLearningDraft.forProfile(owner(store),"E01")
            val visible=group(4L..19L,more=true)
            draft.review.value=visible
            draft.excluded.value=setOf(4L,5L)
            val checked=visible.withSelected((6L..19L).toSet())
            assertEquals(14,checked.count)
            assertEquals(4L,checked.nextOlderPage()?.beforeLocationId)
            assertNull(draft.olderPage)
            draft.approvalSaved(visible)
            val cursor=checkNotNull(draft.olderPage)
            assertNull(draft.review.value)
            assertEquals(4L,cursor.beforeLocationId)
            assertSame(cursor,NexusLibraryLearningDraft.forProfile(owner(store),"E01").olderPage)
            assertNull(NexusLibraryLearningDraft.forProfile(owner(newStore),"E01").olderPage)
            assertNull(NexusLibraryLearningDraft.forProfile(owner(store),"E02").olderPage)

            val older=group(1L..3L,before=cursor.beforeLocationId)
            assertTrue(draft.openedOlderPage(cursor,older))
            assertSame(older,draft.review.value)
            assertEquals(listOf(3L,2L,1L),older.entries.map{it.pin.locationId})
            assertTrue(draft.excluded.value.isEmpty())
            assertNull(older.previousApproval)
            assertFalse(draft.openedOlderPage(cursor,older))
            // Canceling the fresh review does not grant anything or lose
            // the older catalogue starting point. A duplicate old approval
            // callback may not publish over an active or canceled page.
            draft.clearReview()
            draft.approvalSaved(visible)
            assertNull(draft.review.value)
            assertSame(cursor,draft.olderPage)
            assertTrue(draft.openedOlderPage(cursor,older))
            draft.approvalSaved(older)
            assertNull(draft.review.value)
            assertNull(draft.olderPage)
            assertFalse(draft.openedOlderPage(cursor,older))
        }finally{store.clear();newStore.clear()}
    }

    @Test fun generationProfileAndCursorChangeCannotPublishOverTheSameAnchor(){
        val store=ViewModelStore()
        try{
            val draft=NexusLibraryLearningDraft.forProfile(owner(store),"E01")
            val visible=group(4L..19L,more=true)
            draft.review.value=visible
            draft.approvalSaved(visible)
            val cursor=checkNotNull(draft.olderPage)
            val changed="d".repeat(32)+":9"
            assertThrows(NexusLibraryLearningApproval.CatalogueChanged::class.java){
                NexusLibraryLearningApproval.requireReviewFrontier(cursor.registryRevision,changed)
            }
            for(wrong in listOf(group(1L..3L,changed,before=4),group(1L..3L,before=5),
                group(1L..3L,before=4,profile=NexusLibraryLearningApproval.Profile.SCENE))){
                assertThrows(IllegalArgumentException::class.java){draft.openedOlderPage(cursor,wrong)}
                assertNull(draft.review.value)
            }
            draft.clearOlderPage(cursor)
            assertNull(draft.olderPage)
            assertFalse(draft.openedOlderPage(cursor,group(1L..3L,before=4)))
            draft.review.value=visible
            draft.approvalSaved(visible)
            val fresh=checkNotNull(draft.olderPage)
            assertNotSame(cursor,fresh)
            draft.clearOlderPage(cursor)
            assertSame(fresh,draft.olderPage)
            draft.clear()
            assertNull(draft.olderPage)
        }finally{store.clear()}
    }

    @Test fun anOlderUnsignedGroupAndItsExactUncheckedRowsSurviveOnlyWithinTheActivityStore(){
        val store=ViewModelStore()
        val secondStore=ViewModelStore()
        try {
            val first=NexusLibraryLearningDraft.forProfile(owner(store),"E01")
            fun picture(id:Long)=NexusLibraryLearningApproval.Preview(NexusLibraryLearningApproval.Pin(
                id,id.toString(16).padStart(64,'a'),1200,"image/png","registered:2:$id:"+"b".repeat(64)),
                "Original $id")
            val reviewed=NexusLibraryLearningApproval.Review(NexusLibraryLearningApproval.Profile.DRAWING,
                "",16,128L shl 20,"d".repeat(32)+":8",1761234567890L,listOf(picture(80),picture(77)),true,
                beforeLocationId=100L)
            first.review.value=reviewed
            first.excluded.value=setOf(77L)
            first.unreadable.value="c".repeat(64) to 77L

            val recreated=NexusLibraryLearningDraft.forProfile(owner(store),"E01")
            assertSame(first,recreated)
            assertSame(reviewed,recreated.review.value)
            assertEquals(100L,checkNotNull(recreated.review.value?.beforeLocationId))
            assertEquals(77L,checkNotNull(recreated.review.value?.nextBeforeLocationId))
            assertEquals(setOf(77L),recreated.excluded.value)
            assertEquals(first.unreadable.value,recreated.unreadable.value)
            assertNull(NexusLibraryLearningDraft.forProfile(owner(store),"E02").review.value)
            assertNull(NexusLibraryLearningDraft.forProfile(owner(secondStore),"E01").review.value)

            recreated.clear()
            assertNull(first.review.value)
            assertTrue(first.excluded.value.isEmpty())
            assertNull(first.unreadable.value)
        }finally{
            store.clear()
            secondStore.clear()
        }
    }
}
