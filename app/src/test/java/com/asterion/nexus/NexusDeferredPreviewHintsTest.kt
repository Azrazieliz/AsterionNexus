package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusDeferredPreviewHintsTest {
    data class Source(val account:String,val path:String,val revision:Long)
    @Test fun missedTilesDoNotRepeatOrLoseTheDrainAndChangedRevisionsRemainIndependent(){
        val q=NexusDeferredPreviewHints<Source>(3,2)
        val a=Source("A","/x",1);val changed=a.copy(revision=2);val separate=a.copy(account="B")
        assertEquals(NexusDeferredPreviewHints.Admission.SCHEDULE,q.offer(a))
        assertEquals(NexusDeferredPreviewHints.Admission.SKIPPED,q.offer(a))
        assertEquals(NexusDeferredPreviewHints.Admission.QUEUED,q.offer(changed))
        assertEquals(NexusDeferredPreviewHints.Admission.QUEUED,q.offer(separate))
        assertEquals(NexusDeferredPreviewHints.Admission.SKIPPED,q.offer(Source("A","/y",3)))
        assertEquals(listOf(a,changed),q.take())
        assertEquals(listOf(separate),q.take());assertTrue(q.take().isEmpty())
        assertEquals(NexusDeferredPreviewHints.Admission.SCHEDULE,q.offer(a))
    }
}
