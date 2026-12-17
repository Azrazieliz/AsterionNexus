package com.ailm.android.runtime

import com.ailm.android.runtime.AutomationSourcePolicy.Cursor
import com.ailm.android.runtime.AutomationSourcePolicy.Key
import java.io.IOException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationSourcePolicyTest {
    private val source = "content://com.asterion.nexus.terabox.documents/document/fixture"
    private val policy = AutomationSourcePolicy

    @Test fun integrityPermissionAndOtherProvidersAreNotCloudOutages() {
        assertEquals(policy.DNS, policy.transportFailure(source, IOException(UnknownHostException())))
        assertEquals(policy.CONNECTION, policy.transportFailure(source, java.net.ConnectException()))
        assertEquals(null, policy.transportFailure(source, IOException("Original integrity mismatch")))
        assertEquals(null, policy.transportFailure(source, ArtworkOriginalIntegrityException(UnknownHostException())))
        assertEquals(null, policy.transportFailure(source, SecurityException(UnknownHostException())))
        assertEquals(null, policy.transportFailure(source, java.io.InterruptedIOException()))
        assertEquals(null, policy.transportFailure("content://other/doc", UnknownHostException()))
        assertEquals(null, policy.transportFailure(source.replace("documents/", "documents.other/"), UnknownHostException()))
    }

    @Test fun interruptedPassKeepsBothPositionsEvenWithEqualImportClocks() {
        val old = mapOf<String, Any>("cursor_order" to 15L, "cursor_id" to 4)
        val current = policy.cursor(old)
        val ahead = current.advance(Key(15, 6), independentOnly = true, cloud = false)
        val reopened = policy.cursor(old + mapOf("independent_order" to 15L, "independent_id" to 6))
        assertEquals(ahead, reopened)
        assertEquals(Key(15, 4), reopened.main)
        assertEquals(listOf("15", "15", "15", "6"), reopened.selection(true).args.toList())
        val recovered = reopened.advance(Key(15, 5), independentOnly = false, cloud = true)
        assertEquals(Key(15, 6), recovered.independent)
        assertTrue(runCatching { recovered.advance(Key(15, 6), false, false) }.isFailure)
        assertTrue(runCatching { recovered.advance(Key(15, 7), true, true) }.isFailure)
        assertEquals(Cursor(Key(15, 7)), recovered.advance(Key(15, 7), false, false))
    }

    @Test fun sourceWakeIsBoundToTheDisplayedQueuedCheckpoint() {
        val snapshot = mapOf<String, Any>(
            "automation_generation" to 3L, "automation_status" to "queued",
            "automation_updated_at_ms" to 9L, "automation_source_wait" to policy.DNS)
        val saved = mapOf<String, Any>("checkpoint_present" to true, "cursor_id" to 0,
            "force_all" to false, "failed_only" to true)
        assertTrue(policy.mayRetry(snapshot, saved, 3L, 9L, false))
        assertEquals(false, policy.mayRetry(snapshot, saved, 3L, 8L, false))
        assertEquals(false, policy.mayRetry(snapshot, saved, 2L, 9L, false))
        assertEquals(false, policy.mayRetry(snapshot, saved, 3L, 9L, true))
        for (status in listOf("stopped", "paused", "running", "completed"))
            assertEquals(false, policy.mayRetry(snapshot + ("automation_status" to status), saved, 3L, 9L, false))
        val otherWait = snapshot - "automation_source_wait"
        assertEquals(false, policy.mayRetry(otherWait, saved, 3L, 9L, false))
        val legacy = otherWait + ("automation_message" to
            "Five source reads were deferred. Continuing from the saved checkpoint after backoff. Catalogue incomplete.")
        assertTrue(policy.mayRetry(legacy, saved, 3L, 9L, false))
        assertEquals(240L, policy.retryDelaySeconds(Int.MAX_VALUE))
        assertEquals(30L, policy.retryDelaySeconds(0))
    }
}
