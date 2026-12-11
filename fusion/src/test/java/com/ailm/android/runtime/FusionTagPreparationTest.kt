package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class FusionTagPreparationTest {
    private val owner = setOf("EC001", "OF017-11")

    @Test fun substitutionsCannotHideLostCategoriesAndUserExtensionsRemainValid() {
        assertTrue(runCatching { FusionTagPreparation.verified(owner, listOf("EC001", "ZZ003")) }.isFailure)
        val current = FusionTagPreparation.verified(owner, owner + "ZZ003")
        assertTrue(current.ready)
        current.verify(owner + "ZZ004")
        assertTrue(runCatching { current.verify(setOf("EC001")) }.isFailure)
    }

    @Test fun incompleteOrFailedRegistryCannotAuthorizeEdits() {
        val preparing = FusionTagPreparation.preparing("Checking backup")
        val blocked = FusionTagPreparation.failed(preparing.message, IllegalStateException(" "))
        assertFalse(preparing.ready)
        assertFalse(blocked.ready)
        assertTrue(blocked.blocked)
        assertTrue(blocked.message.contains("Checking backup"))
        assertTrue(blocked.message.contains("IllegalStateException"))
        assertTrue(runCatching { blocked.verify(owner) }.isFailure)
        assertNotSame(FusionTagPreparation.verified(owner, owner), FusionTagPreparation.verified(owner, owner))
    }
}
