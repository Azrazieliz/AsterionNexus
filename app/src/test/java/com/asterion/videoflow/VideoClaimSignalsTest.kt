package com.asterion.videoflow

import java.util.concurrent.FutureTask
import org.junit.Assert.*
import org.junit.Test

class VideoClaimSignalsTest {
    private val url="https://neutral.invalid/asset-a"
    private val original=VideoClaimKey.from(7,1,url)
    private fun task()=FutureTask<Int>{1}

    @Test fun delayedBroadcastCannotStopTheRetriedOriginal(){
        val signals=VideoClaimSignals()
        val before=signals.begin(original)
        val oldTask=task()
        before.attach(oldTask)
        val retry=original.copy(lease=3L)
        val current=signals.begin(retry)
        val freshTask=task()
        current.attach(freshTask)
        signals.cancel(original)
        assertTrue(oldTask.isCancelled)
        assertFalse(current.stopped)
        assertFalse(freshTask.isCancelled)
        signals.release(original,before)
        signals.cancel(original)
        freshTask.run()
        assertEquals(1,freshTask.get().toInt())
    }

    @Test fun recycledIdAndLeaseStillRequireTheSameOriginal(){
        val signals=VideoClaimSignals()
        val changed=VideoClaimKey.from(7,1,"https://neutral.invalid/asset-b")
        val owner=signals.begin(changed)
        assertNotEquals(original,changed)
        assertFalse(changed.toString().contains("neutral.invalid"))
        assertEquals(64,changed.identity.length)
        signals.cancel(original)
        assertFalse(owner.stopped)
        signals.cancel(changed)
        assertTrue(owner.stopped)
    }

    @Test fun stopBetweenStagesCancelsTheLateAttachmentOnlyForThisLease(){
        val signals=VideoClaimSignals()
        val owner=signals.begin(original)
        val previous=task()
        owner.attach(previous)
        owner.detach(previous)
        signals.cancel(original)
        val next=task()
        owner.attach(next)
        assertTrue(next.isCancelled)
        assertFalse(previous.isCancelled)
        signals.release(original,owner)
        val fresh=signals.begin(original.copy(lease=5L))
        assertFalse(fresh.stopped)
    }

    @Test fun obsoleteCompletionCannotUnregisterTheCurrentOwnerOrTask(){
        val signals=VideoClaimSignals()
        val old=signals.begin(original)
        signals.release(original,old)
        val replacement=signals.begin(original)
        val task=task()
        replacement.attach(task)
        signals.release(original,old)
        replacement.detach(FutureTask<Int>{2})
        signals.cancel(original)
        assertTrue(task.isCancelled)
    }
}
