package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class CoreArtworkFallbackPolicyTest {
    private val policy = CoreArtworkFallbackPolicy
    private val packageHash = "a".repeat(64)
    private val artifactHash = "b".repeat(64)
    private val exact = CoreArtworkFallbackPolicy.Pin(packageHash, artifactHash)
    private val other = CoreArtworkFallbackPolicy.Pin("c".repeat(64), artifactHash)
    private val row = mapOf(
        "installed" to true, "model_id" to policy.MODEL_ID, "version" to policy.VERSION,
        "source_uri" to policy.SOURCE, "hash_sha256" to artifactHash, "required_runtime" to "onnx",
        "supported_tasks" to listOf("tag_prediction"),
        "metadata" to mapOf("package_hash_sha256" to packageHash, "artifact_hash_sha256" to artifactHash),
    )

    @Test fun historicalDefaultNeverOverridesAnOwnerChoiceOrExistingPass(){
        assertTrue(policy.canRestoreDonorChoice(null,null,null,true))
        assertFalse(policy.canRestoreDonorChoice(null,null,null,false)) // Selected/held owner Analysis.
        assertFalse(policy.canRestoreDonorChoice(3L,null,null,true)) // Explicitly turned WD ViT off.
        assertFalse(policy.canRestoreDonorChoice(0L,null,null,true)) // Damaged/unknown preference is not absence.
        assertFalse(policy.canRestoreDonorChoice(null,exact.encode(),null,true))
        assertFalse(policy.canRestoreDonorChoice(null,null,exact.encode(),true))
    }

    @Test fun noApprovalOrOtherClassifierCannotStartCore() {
        assertNull(policy.resolve(null, null, exact))
        assertNull(policy.resolve("true", null, exact))
        assertNull(policy.installed(row + ("model_id" to "other-compatible-tagger")))
        assertNull(policy.installed(row + ("source_uri" to "content://other/bundled_wd_vit_v3.zip")))
        assertNull(policy.installed(row + ("hash_sha256" to "c".repeat(64))))
        assertNull(policy.installed(row + ("version" to "3.0.2")))
        assertEquals(exact, policy.installed(row))
    }

    @Test fun withdrawnOrMissingExactEditionNeverFallsBack() {
        val retained = exact.encode()
        assertNull(policy.resolve(null, retained, exact))
        assertNull(policy.resolve(retained, retained, null))
        assertNull(policy.resolve(retained, retained, other))
        assertNull(policy.resolve(other.encode(), retained, other))
        assertEquals(exact, policy.resolve(retained, retained, exact))
        assertEquals(other, policy.resolve(other.encode(), null, other))
    }

    @Test fun taskTicketBindsExactApprovalAndDurablePass() {
        val batch = CoreArtworkFallbackPolicy.Ticket(exact, 9L, 27L)
        val manual = batch.copy(generation = null)
        assertEquals(batch, policy.ticket(batch.encode()))
        assertEquals(manual, policy.ticket(manual.encode()))
        assertNull(policy.ticket(exact.encode()))
        assertNull(policy.ticket(batch.copy(revision = 0L).encode()))
        assertNull(policy.ticket(batch.copy(generation = -1L).encode()))
        assertFalse(policy.permits(batch, 9L, exact.encode(), null))
        assertFalse(policy.permits(batch, 9L, exact.encode(), other.encode()))
        assertFalse(policy.permits(batch, 9L, null, exact.encode()))
        assertFalse(policy.permits(batch, 11L, exact.encode(), exact.encode()))
        assertTrue(policy.permits(batch, 9L, exact.encode(), exact.encode()))
        assertTrue(policy.permits(manual, 9L, exact.encode(), other.encode()))
    }

    @Test fun onlyExplicitCurrentChoiceChangesApproval() {
        val saved = exact.encode()
        assertTrue(policy.approvalChange(null, null, exact))
        assertFalse(policy.approvalChange(null, null, null))
        assertFalse(policy.approvalChange(null, saved, exact))
        assertFalse(policy.approvalChange(saved, saved, other))
        assertFalse(policy.approvalChange(saved, other.encode(), null))
        assertTrue(policy.approvalChange(saved, saved, null))
    }
}
