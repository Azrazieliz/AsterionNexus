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
            registration.request { fail("Unexpected parallel registration") }
            if (attempts <= 2) throw TimeoutException("WorkManager response unavailable")
        }
        registration.request { fail("Unexpected parallel registration before the runnable starts") }
        assertEquals(1, jobs.size)
        jobs.removeFirst().run()
        registration.request { fail("A confirmed registration must not start again") }
        assertTrue(jobs.isEmpty())
        assertEquals(3, attempts)
        assertEquals(2, failures.size)
        assertEquals(listOf(1_000L, 2_000L), delays)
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
        registration.request { accepted = true }
        jobs.removeFirst().run()
        assertTrue(accepted)
    }
}
