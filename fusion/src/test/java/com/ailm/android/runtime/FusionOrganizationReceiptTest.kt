package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class FusionOrganizationReceiptTest {
    @Test fun exactVerifiedNoopNeverAcceptsUnrelatedOrUnverifiedSource(){
        val source="content://exact";val sha="a".repeat(64)
        val valid=mapOf("ok" to true,"status" to "already_organized","verified_noop" to true,"uri" to source)
        assertTrue(FusionOrganizationReceipt.verifiedNoop(valid,source,sha,"account"))
        assertFalse(FusionOrganizationReceipt.verifiedNoop(valid,source+"changed",sha,"account"))
        assertFalse(FusionOrganizationReceipt.verifiedNoop(valid,source,null,"account"))
        assertFalse(FusionOrganizationReceipt.verifiedNoop(valid+("verified_noop" to false),source,sha,"account"))
        assertFalse(FusionOrganizationReceipt.verifiedNoop(valid+("status" to "unchanged"),source,sha,"account"))
        assertFalse(FusionOrganizationReceipt.verifiedNoop(valid+("source_cleanup_pending" to true),source,sha,"account"))
    }
    @Test fun acceptOnlyReconciledEffects() {
        for(status in listOf("organized","already_organized","routed_content","already_routed")){
            val verified=mapOf("ok" to true,"status" to status)
            assertTrue(FusionOrganizationReceipt.committed(verified))
            assertFalse(FusionOrganizationReceipt.committed(verified+("ok" to false)))
            assertFalse(FusionOrganizationReceipt.committed(verified+("source_cleanup_pending" to true)))
        }
        for(status in listOf("destination_missing","unchanged","cloud_review_required","deferred_review_required"))
            assertFalse(FusionOrganizationReceipt.committed(mapOf("ok" to true,"status" to status)))
    }
}
