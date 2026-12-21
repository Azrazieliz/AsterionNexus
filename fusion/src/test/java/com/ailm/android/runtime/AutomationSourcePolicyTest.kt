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

    @Test fun lostAndroidChildRetainsExactDueTimeAndNextSourceBackoff() {
        val policy = AutomationSourcePolicy
        val held = mapOf("automation_status" to "queued", "automation_source_wait" to policy.DNS,
            "automation_updated_at_ms" to 10_000L, "automation_source_wake_at_ms" to 40_000L,
            "automation_source_wake_streak" to 1)
        assertEquals(AutomationSourcePolicy.SourceWorkRecovery(20_000L, 1), policy.recoverSourceWork(held, 20_000L))
        assertEquals(AutomationSourcePolicy.SourceWorkRecovery(0L, 1), policy.recoverSourceWork(held, 80_000L))
        assertEquals(AutomationSourcePolicy.SourceWorkRecovery(50_000L, 1),
            policy.recoverSourceWork(held + ("automation_source_retry_at_ms" to 70_000L), 20_000L))
        assertEquals(AutomationSourcePolicy.SourceWorkRecovery(),
            policy.recoverSourceWork(held + ("automation_status" to "stopped"), 20_000L))
    }

    @Test fun oldOrIncoherentWakeUsesTheExistingConservativeFallback() {
        val policy = AutomationSourcePolicy
        val held = mapOf("automation_status" to "queued", "automation_source_wait" to policy.CONNECTION,
            "automation_updated_at_ms" to 10_000L, "automation_source_wake_at_ms" to 40_000L,
            "automation_source_wake_streak" to 4)
        assertEquals(AutomationSourcePolicy.SourceWorkRecovery(230_000L), policy.recoverSourceWork(held, 20_000L))
        assertEquals(AutomationSourcePolicy.SourceWorkRecovery(230_000L),
            policy.recoverSourceWork(held - "automation_source_wake_at_ms", 20_000L))
        assertEquals(AutomationSourcePolicy.SourceWorkRecovery(20_000L, 0), policy.recoverSourceWork(
            held + mapOf("automation_source_wait" to policy.READS, "automation_source_wake_streak" to 0),
            20_000L))
    }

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

    @Test fun donorSafOriginalStaysInTheCloudCursorUntilTheExactSourceRecovers() {
        val donor = "content://com.openlocal.office.terabox.documents/document/retained"
        val impostors = listOf(
            donor.replace("documents/", "documents.other/"),
            donor.replace("office.", "offıce."),
            donor.replace("documents/", "documents@other/"),
        )
        for (exact in listOf(donor, donor.uppercase(java.util.Locale.ROOT), source, "TERABOX:/retained")) {
            assertTrue(policy.isCloud(exact))
            assertEquals(policy.DNS, policy.transportFailure(exact, UnknownHostException()))
            assertEquals(null, policy.transportFailure(exact, SecurityException("revoked", UnknownHostException())))
        }
        for (impostor in impostors) {
            assertEquals(false, policy.isCloud(impostor))
            assertEquals(null, policy.transportFailure(impostor, UnknownHostException()))
        }
        val starting = Cursor(Key(15, 4))
        val holding = starting.advance(Key(15, 7), independentOnly = true, cloud = false)
        val cloud = Key(15, 5)
        assertTrue(runCatching { starting.advance(cloud, independentOnly = true, cloud = policy.isCloud(donor)) }.isFailure)
        assertEquals(Key(15, 4), holding.main)
        assertEquals(Cursor(cloud, Key(15, 7)), holding.advance(cloud, independentOnly = false, cloud = policy.isCloud(donor)))
    }

    @Test fun timedOutCloudMetadataKeepsTheExactRetryableCheckpoint() {
        val timeout = java.net.SocketTimeoutException("neutral metadata deadline")
        val problem = requireNotNull(policy.transportFailure(source, IOException(timeout)))
        assertEquals(policy.CONNECTION, problem)
        assertTrue(policy.unavailable(problem))
        assertEquals(policy.CONNECTION, policy.waitingReason(mapOf(
            "automation_status" to "queued", "automation_source_wait" to problem)))
        assertEquals(null, policy.transportFailure("content://other/doc", timeout))
    }

    @Test fun unreadableAccountDirectoryHoldsCloudWithoutConsumingTheCloudCursor() {
        val failed = mapOf<String, Any>("ok" to false, "status" to "catalogue_accounts_unavailable")
        val hold = policy.catalogueHold(failed)
        assertEquals(policy.ACCOUNT_DIRECTORY, hold)
        assertTrue(policy.holdCloud(hold))
        assertEquals(false, policy.unavailable(hold))
        assertEquals("", policy.catalogueHold(failed + ("ok" to true)))
        assertEquals("", policy.catalogueHold(failed + ("status" to "catalogue_partial")))
        assertEquals(hold, policy.waitingReason(mapOf(
            "automation_status" to "queued", "automation_source_wait" to hold)))
        val old = Cursor(Key(15, 4))
        val next = old.advance(Key(15, 7), independentOnly = policy.holdCloud(hold), cloud = false)
        assertEquals(old.main, next.main)
        assertEquals(Key(15, 7), next.independent)
        assertEquals(Key(15, 5), next.advance(Key(15, 5), independentOnly = false, cloud = true).main)
    }

    @Test fun explicitSessionRefusalRetainsASeparateScopedRecoveryReason() {
        val evidence = mapOf<String, Any>("ok" to false, "status" to "catalogue_session_required")
        val hold=policy.catalogueHold(evidence)
        assertEquals(policy.ACCOUNT_SESSION, hold)
        assertTrue(policy.holdCloud(hold))
        assertEquals(false, policy.unavailable(hold))
        assertEquals("", policy.catalogueHold(evidence + ("ok" to true)))
        val queued=mapOf("automation_status" to "queued", "automation_source_wait" to hold,
            "automation_updated_at_ms" to 10_000L, "automation_source_wake_at_ms" to 40_000L,
            "automation_source_wake_streak" to 1)
        assertEquals(hold, policy.waitingReason(queued))
        assertEquals(AutomationSourcePolicy.SourceWorkRecovery(20_000L,1),policy.recoverSourceWork(queued,20_000L))
        assertEquals(null,policy.waitingReason(queued + ("automation_status" to "stopped")))
    }

    @Test fun timeoutDoesNotOverrideNestedIntegrityAccessOrStop() {
        val timeout = java.net.SocketTimeoutException("neutral metadata deadline")
        val refused = listOf(
            ArtworkOriginalIntegrityException(timeout),
            SecurityException("revoked", timeout),
            java.io.FileNotFoundException("selected original unavailable").apply { initCause(timeout) },
            java.nio.file.AccessDeniedException("neutral-original").apply { initCause(timeout) },
            java.io.InterruptedIOException("stopped").apply { initCause(timeout) },
            java.util.concurrent.CancellationException("cancelled").apply { initCause(timeout) }
        )
        for (error in refused)
            assertEquals(null, policy.transportFailure(source, IOException(error)))
        for (error in listOf(ArtworkOriginalIntegrityException(), SecurityException("revoked"),
                java.io.InterruptedIOException("stopped"))) {
            val wrapper = java.net.SocketTimeoutException("misleading deadline wrapper")
            wrapper.initCause(IOException(error))
            assertEquals(null, policy.transportFailure(source, wrapper))
        }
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
