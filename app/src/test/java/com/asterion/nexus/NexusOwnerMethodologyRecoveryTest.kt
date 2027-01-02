package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOwnerMethodologyRecoveryTest {
    @Test fun backupOnlyReceiptsRecoverWithoutAdmittingUncommittedStagesOrHeadLocators(){
        val a="a".repeat(64)+".json";val b="b".repeat(64)+".json";val c="c".repeat(64)+".json"
        val names=listOf(b+".bak",a,a+".bak",c+".new","head.json","head.json.bak","write.lock","unpublished.asterion",a+".bak.bak")
        assertEquals(listOf(a,b),NexusOwnerMethodologyRecovery.committedReceiptNames(names))
        assertEquals(listOf(a,b),NexusOwnerMethodologyRecovery.committedReceiptNames(names.reversed()))
        assertTrue(NexusOwnerMethodologyRecovery.committedReceiptNames(listOf(c+".new")).isEmpty())
    }
}
