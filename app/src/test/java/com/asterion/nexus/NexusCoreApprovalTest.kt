package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCoreApprovalTest {
    private val host = NexusCoreApproval.Receiver("com.example.nexus", "a".repeat(64))
    private val request = NexusCoreApproval.Request("ab".repeat(32), host, 4L, 3L, 7L, 99L)
    private val receipt = NexusCoreApproval.Receipt(request, "b".repeat(64), "c".repeat(64))

    @Test fun exactReceiptRoundTripsAndKeepsIndependentPins() {
        val echoed = NexusCoreApproval.Receipt.parse(JSONObject(receipt.encode().toString()))
        assertEquals(receipt, echoed)
        assertEquals(host.pkg, echoed.approval().receiver)
        assertEquals(receipt.grantSha, echoed.approval().grantSha)
        assertEquals(receipt.reviewerSha, echoed.approval().reviewerSpkiSha)
    }

    @Test fun windowRejectsDifferentSignerInstallBootRunOrChoice() {
        val now = 110L
        fun valid(r: NexusCoreApproval.Receiver = host, a: Long = 3, g: Long = 4,
                  boot: Long = 7, time: Long = now) = request.current(r,a,g,boot,time)
        assertTrue(valid())
        assertFalse(valid(r=host.copy(pkg="com.example.clone")))
        assertFalse(valid(r=host.copy(signer="d".repeat(64))))
        assertFalse(valid(a=4))
        assertFalse(valid(g=5))
        assertFalse(valid(boot=8))
        assertFalse(valid(time=98L))
        assertTrue(valid(time=99L + NexusCoreApproval.WINDOW_MS - 1L))
        assertFalse(valid(time=99L + NexusCoreApproval.WINDOW_MS))
    }

    @Test fun rejectsAlternateRoleMalformedSignerAndAmbiguousReceiptFields() {
        fun denied(block: () -> Unit) { try { block(); fail("unexpectedly accepted") } catch (_: IllegalArgumentException) {} }
        denied { NexusCoreApproval.Request.parse(request.encode().put("role", "executable-identification")) }
        denied { NexusCoreApproval.Request.parse(request.encode().put("signerSha256", "not-a-fingerprint")) }
        denied { NexusCoreApproval.Request.parse(request.encode().put("authority", -1L)) }
        denied { NexusCoreApproval.Receipt.parse(receipt.encode().put("nativeFileUri", "content://other")) }
        denied { NexusCoreApproval.Receipt.parse(receipt.encode().put("reviewerSpkiSha256", "unsigned")) }
    }
}
