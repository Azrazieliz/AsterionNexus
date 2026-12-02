package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class AutomationRunControllerTest {
    @Test fun delayedWorkerCannotOverwriteStopOrAdvanceItsCursor() {
        val stored = AtomicReference(AutomationRunController.State(3L, "running", false))
        val controller = AutomationRunController(stored::get, stored::set)
        val checked = CountDownLatch(1)
        val release = CountDownLatch(1)
        var cursor = 17
        val thread = Thread {
            assertTrue(controller.isCurrent(3))
            checked.countDown()
            release.await()
            controller.publish(3, "running") { cursor = 18; stored.set(it) }
        }.apply { start() }
        assertTrue(checked.await(2, TimeUnit.SECONDS))
        controller.interrupt(false)
        release.countDown()
        thread.join(2000)
        assertFalse(thread.isAlive)
        assertEquals(17, cursor)
        assertEquals("stopped", stored.get().status)
        // A new controller reads the persisted epoch after process recreation.
        val recreated = AutomationRunController(stored::get, stored::set)
        assertFalse(recreated.publish(3, "queued") { stored.set(it) })
    }

    @Test fun pausedQueuedRunCanResumeButItsPriorWorkerRemainsInvalid() {
        val stored = AtomicReference(AutomationRunController.State(0L, "queued", false))
        val controller = AutomationRunController(stored::get, stored::set)
        val paused = controller.interrupt(true)
        assertEquals("paused", paused.status)
        assertTrue(paused.paused)
        val resumed = controller.begin(paused.generation)!!
        assertFalse(controller.publish(0, "completed") { stored.set(it) })
        assertTrue(controller.publish(resumed, "running") { stored.set(it) })
        assertEquals("running", stored.get().status)
        assertFalse(stored.get().paused)
    }

    @Test fun stopDuringStartPreparationCancelsThatStartRequest() {
        val stored = AtomicReference(AutomationRunController.State(7L, "paused", true))
        val controller = AutomationRunController(stored::get, stored::set)
        val requestEpoch = controller.snapshot().generation
        controller.interrupt(false)
        assertNull(controller.begin(requestEpoch))
        assertEquals("stopped", stored.get().status)
    }

    @Test fun delayedPauseCancellationCannotRemoveResumedWork() {
        val stored = AtomicReference(AutomationRunController.State(1L, "running", false))
        val controller = AutomationRunController(stored::get, stored::set)
        val paused = controller.interrupt(true)
        val resumed = controller.begin(paused.generation)!!
        var queuedGeneration: Long? = null
        assertTrue(controller.mutate(resumed) { queuedGeneration = resumed })
        assertFalse(controller.forGeneration(paused.generation) { queuedGeneration = null })
        assertEquals(resumed, queuedGeneration)
        // Stop serializes with admission too: nothing from the old run can
        // be registered after the cancellation has removed its requests.
        val stopped = controller.interrupt(false)
        assertTrue(controller.forGeneration(stopped.generation) { queuedGeneration = null })
        assertFalse(controller.mutate(resumed) { queuedGeneration = resumed })
        assertNull(queuedGeneration)
    }
}
