package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

class AutomationRunControllerTest {
    @Test fun displayedControlsCannotInterruptAReplacementRun() {
        val stored = AtomicReference(AutomationRunController.State(10L, "running", false))
        val controller = AutomationRunController(stored::get, stored::set)
        val paused = controller.interruptDisplayed(10L, paused = true)!!
        val resumed = controller.begin(paused.generation)!!
        assertNull(controller.interruptDisplayed(10L, paused = true))
        assertNull(controller.interruptDisplayed(paused.generation, paused = false))
        assertEquals(resumed, controller.snapshot().generation)
        assertTrue(controller.isCurrent(resumed))
        val stopped = controller.interruptDisplayed(resumed, paused = false)!!
        assertEquals("stopped", stopped.status)
        assertNull(controller.interruptDisplayed(stopped.generation, paused = true))
        assertNull(controller.interruptDisplayed(stopped.generation, paused = false))
    }

    @Test fun displayedStopStillStopsDailyDiscoveryAfterItsExactPassSettles() {
        data class Saved(val state: AutomationRunController.State, val main: Int, val independent: Int)
        val checkpoint = mapOf<String, Any>("retained_worker_scope" to true, "checkpoint_present" to true,
            "force_all" to false, "failed_only" to true, "cursor_id" to 19)
        for (status in listOf("no_work", "completed", "completed_with_errors", "more_pending",
            "review_pending", "failed", "blocked", "interrupted")) {
            val saved = AtomicReference(Saved(AutomationRunController.State(18L, "running", false), 19, 37))
            fun controller() = AutomationRunController({ saved.get().state }, { next ->
                saved.updateAndGet { it.copy(state = next) }
            })
            assertTrue(controller().publish(18L, status) { next -> saved.updateAndGet { it.copy(state = next) } })
            assertNotNull(AutomationStartPolicy.backgroundPlan(status, false, checkpoint))
            val stopped = checkNotNull(controller().interruptDisplayed(18L, paused = false))
            assertEquals(AutomationRunController.State(19L, "stopped", false, AutomationStartPolicy.betweenPasses(status)), stopped)
            assertEquals(Saved(stopped, 19, 37), saved.get())
            val recreated = controller()
            assertNull(AutomationStartPolicy.backgroundPlan(recreated.snapshot().status, false, checkpoint))
            assertFalse(recreated.forGeneration(18L) { fail("Delayed recovery must not submit old work") })
            assertNull(recreated.begin(18L))
            assertNull(recreated.interruptDisplayed(stopped.generation, paused = false))
        }
    }

    @Test fun lateStopForAFinishedNotificationCannotStopItsReplacementDailyPass() {
        val stored = AtomicReference(AutomationRunController.State(18L, "completed", false))
        val controller = AutomationRunController(stored::get, stored::set)
        val replacement = checkNotNull(controller.begin(18L))
        assertNull(controller.interruptDisplayed(18L, paused = false))
        assertTrue(controller.isCurrent(replacement))
        assertNull(controller.interruptDisplayed(18L, paused = true))
    }

    @Test fun interpassHoldSurvivesRecreationAndDoesNotReplayThePreviousPass() {
        for (status in listOf("idle", "completed", "no_work", "review_pending", "completed_with_errors", "more_pending")) {
            val state = AtomicReference(AutomationRunController.State(17L, status, false))
            fun controller() = AutomationRunController(state::get, state::set)
            val paused = checkNotNull(controller().interruptDisplayed(17L, true))
            assertTrue(paused.heldBetweenPasses)
            assertNull(AutomationStartPolicy.backgroundPlan(paused.status, paused.paused, emptyMap()))
            val stopped = checkNotNull(controller().interruptDisplayed(paused.generation, false))
            assertTrue(stopped.heldBetweenPasses)
            assertFalse(controller().isCurrent(paused.generation))
            assertNotNull(controller().begin(stopped.generation, "stopped"))
            assertFalse(state.get().heldBetweenPasses)
        }
        val state = AtomicReference(AutomationRunController.State(0L, "running", false))
        assertFalse(checkNotNull(AutomationRunController(state::get, state::set).interruptDisplayed(0L, true)).heldBetweenPasses)
    }

    @Test(timeout = 5_000) fun recoveryWaitsForStartAdmissionAndRechecksRegisteredWork() = runBlocking {
        val stored = AtomicReference(AutomationRunController.State(0L, "idle", false))
        val controller = AutomationRunController(stored::get, stored::set)
        val prepared = CompletableDeferred<Long>()
        val finishPreparation = CompletableDeferred<Unit>()
        val registered = AtomicBoolean(false)
        val registrations = AtomicInteger()
        val start = async(Dispatchers.Default) {
            controller.admit {
                val generation = controller.begin(0L)!!
                prepared.complete(generation)
                // Represents readiness/counting before initial WM registration.
                finishPreparation.await()
                assertTrue(controller.mutate(generation) {
                    registered.set(true)
                    registrations.incrementAndGet()
                })
            }
        }
        val observedGeneration = prepared.await()
        // UNDISPATCHED enters admit immediately and suspends on the actual
        // mutex while Start is paused, making the interleaving deterministic.
        val recovery = async(start = CoroutineStart.UNDISPATCHED) {
            controller.admit {
                if (!controller.isCurrent(observedGeneration) || registered.get()) return@admit
                controller.mutate(observedGeneration) { registrations.incrementAndGet() }
            }
        }
        assertFalse(recovery.isCompleted)
        assertEquals(0, registrations.get())
        finishPreparation.complete(Unit)
        start.await()
        recovery.await()
        assertEquals(1, registrations.get())
    }

    @Test(timeout = 5_000) fun stopDoesNotWaitForAdmissionAndRejectsLatePreparation() = runBlocking {
        val stored = AtomicReference(AutomationRunController.State(0L, "idle", false))
        val controller = AutomationRunController(stored::get, stored::set)
        val prepared = CompletableDeferred<Long>()
        val finishPreparation = CompletableDeferred<Unit>()
        val start = async(Dispatchers.Default) {
            controller.admit {
                val generation = controller.begin(0L)!!
                prepared.complete(generation)
                finishPreparation.await()
                controller.mutate(generation) { fail("Interrupted Start cannot register work") }
            }
        }
        prepared.await()
        // This would deadlock if Stop reused the admission mutex.
        val stopped = controller.interrupt(false)
        assertEquals("stopped", stopped.status)
        finishPreparation.complete(Unit)
        assertFalse(start.await())
    }

    @Test fun queuedIntentRemainsRecoverableAfterProcessDeathBeforeEnqueue() = runBlocking {
        data class Saved(val state: AutomationRunController.State, val cursor: Int,
            val forceAll: Boolean, val failedOnly: Boolean, val total: Int)
        val saved = AtomicReference(Saved(AutomationRunController.State(0L, "idle", false), -1, false, false, 0))
        val watchdogRegistered = AtomicBoolean(false)
        fun controller() = AutomationRunController({ saved.get().state }, { next ->
            saved.updateAndGet { it.copy(state = next) }
        })
        val initial = controller()
        initial.admit {
            watchdogRegistered.set(true)
            initial.begin(0L) { next ->
                saved.set(Saved(next, 0, false, true, 17))
            }
            // Deliberately omit enqueue: the process ends after durable intent.
        }
        val recovered = controller()
        recovered.admit {
            assertTrue(watchdogRegistered.get())
            val intent = saved.get()
            assertEquals("queued", intent.state.status)
            assertEquals(0, intent.cursor)
            assertTrue(intent.failedOnly)
            assertFalse(intent.forceAll)
            assertEquals(17, intent.total)
            val generation = recovered.begin(intent.state.generation)!!
            assertTrue(recovered.mutate(generation) { })
            assertFalse(recovered.mutate(intent.state.generation) { fail("Old worker cannot publish into recovery") })
            assertEquals(intent.copy(state = saved.get().state), saved.get())
        }
    }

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

    @Test(timeout = 5_000) fun interruptedCatalogPreparationKeepsExactIntentAndRejectsLateCompletion() {
        data class Saved(val state: AutomationRunController.State, val cursor: Int,
            val forceAll: Boolean, val failedOnly: Boolean, val catalogPrepared: Boolean, val total: Int)
        for ((forceAll, failedOnly) in listOf(true to false, false to true)) {
            val saved = AtomicReference(Saved(AutomationRunController.State(0L, "idle", false),
                0, forceAll, failedOnly, false, 0))
            fun controller() = AutomationRunController({ saved.get().state }, { next ->
                saved.updateAndGet { it.copy(state = next) }
            })
            val initial = controller()
            val generation = initial.begin(0L)!!
            // Durable queue precedes catalogue I/O. A new process finds the
            // exact failed-only/all-images scope even before the first image.
            val recovered = controller()
            assertEquals("queued", recovered.snapshot().status)
            assertFalse(saved.get().catalogPrepared)
            val preparing = CountDownLatch(1)
            val finish = CountDownLatch(1)
            val lateCommit = AtomicBoolean(true)
            val oldWorker = Thread {
                preparing.countDown()
                finish.await()
                lateCommit.set(recovered.mutate(generation) {
                    saved.updateAndGet { it.copy(catalogPrepared = true, total = 999) }
                })
            }.apply { start() }
            assertTrue(preparing.await(2, TimeUnit.SECONDS))
            val paused = recovered.interrupt(true)
            val resumed = recovered.begin(paused.generation)!!
            finish.countDown()
            oldWorker.join(2000)
            assertFalse(oldWorker.isAlive)
            assertFalse(lateCommit.get())
            assertFalse(saved.get().catalogPrepared)
            assertEquals(forceAll, saved.get().forceAll)
            assertEquals(failedOnly, saved.get().failedOnly)
            assertEquals(0, saved.get().cursor)
            assertTrue(recovered.mutate(resumed) {
                saved.updateAndGet { it.copy(catalogPrepared = true, total = 17) }
            })
            // Continuation/recreation preserves the successful checkpoint;
            // it does not restart metadata I/O or alter the selected scope.
            assertEquals(resumed, controller().snapshot().generation)
            assertTrue(saved.get().catalogPrepared)
            assertEquals(17, saved.get().total)
            assertEquals(forceAll, saved.get().forceAll)
            assertEquals(failedOnly, saved.get().failedOnly)
        }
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
