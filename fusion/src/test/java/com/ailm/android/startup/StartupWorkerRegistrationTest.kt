package com.ailm.android.startup

import java.util.ArrayDeque
import java.util.concurrent.TimeoutException
import org.junit.Assert.*
import org.junit.Test

class StartupWorkerRegistrationTest {
    @Test fun lostAndroidAcknowledgmentsRetryWithinTheSameProcessWithoutParallelRegistration() {
        val jobs = ArrayDeque<Runnable>()
        val delays = mutableListOf<Long>()
        val failures = mutableListOf<Exception>()
        val registration = StartupWorkerRegistration({ jobs.add(it) }, { failures.add(it) }, { delays.add(it) })
        var attempts = 0
        registration.request {
            attempts++
            // Reopening the foreground while a retry is active must not enqueue a second registration.
            registration.request { fail("Unexpected parallel registration"); false }
            if (attempts <= 2) throw TimeoutException("WorkManager response unavailable")
            true
        }
        registration.request { fail("Unexpected parallel registration before the runnable starts"); false }
        assertEquals(1, jobs.size)
        jobs.removeFirst().run()
        registration.request { fail("A confirmed registration must not start again"); false }
        assertTrue(jobs.isEmpty())
        assertEquals(3, attempts)
        assertEquals(2, failures.size)
        assertEquals(listOf(1_000L, 2_000L), delays)
    }

    @Test fun pausedOrSupersededDailyRegistrationDoesNotLatchAsComplete() {
        val jobs = ArrayDeque<Runnable>()
        val registration = StartupWorkerRegistration({ jobs.add(it) }, { throw it }, { fail("Owner deferred; do not retry") })
        var attempts = 0
        registration.request { attempts++; false }
        jobs.removeFirst().run()
        assertTrue(jobs.isEmpty())
        assertEquals(1, attempts)
        // The authorized later foreground entry can register both Android jobs.
        registration.request { attempts++; true }
        jobs.removeFirst().run()
        registration.request { fail("Only confirmed registration latches complete"); false }
        assertTrue(jobs.isEmpty())
        assertEquals(2, attempts)
    }

    @Test fun exhaustionLeavesARealLaterForegroundEntryAbleToRearm() {
        val jobs = ArrayDeque<Runnable>()
        val delays = mutableListOf<Long>()
        val failures = mutableListOf<Exception>()
        val registration = StartupWorkerRegistration({ jobs.add(it) }, { failures.add(it) }, { delays.add(it) })
        registration.request { throw IllegalStateException("Android queue unavailable") }
        jobs.removeFirst().run()
        assertTrue(jobs.isEmpty())
        assertEquals(3, failures.size)
        assertEquals(listOf(1_000L, 2_000L), delays)
        var accepted = false
        registration.request { accepted = true; true }
        jobs.removeFirst().run()
        assertTrue(accepted)
    }
}
