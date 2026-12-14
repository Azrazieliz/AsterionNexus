package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class FusionOrganizationReceiptTest {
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
