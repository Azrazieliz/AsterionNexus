package com.asterion.nexus

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import org.junit.Assert.*
import org.junit.Test

class NexusLibraryLearningDraftTest {
    private fun owner(store:ViewModelStore)=object:ViewModelStoreOwner {
        override val viewModelStore=store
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
