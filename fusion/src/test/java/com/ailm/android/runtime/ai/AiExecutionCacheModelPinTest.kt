package com.ailm.android.runtime.ai

import org.junit.Assert.*
import org.junit.Test

class AiExecutionCacheModelPinTest {
    private val model = AiModelDescriptor(
        modelId = "native-model", version = "1.0", displayName = "Native model", sizeBytes = 880,
        hashSha256 = "ab".repeat(32), supportedTasks = listOf("ocr"), requiredRuntime = "onnx",
        supportedRuntimes = listOf("onnx"), dependencies = emptyList(), requiredHardware = emptyMap(),
        compatibility = emptyMap(), metadata = mapOf("package_hash_sha256" to "cd".repeat(32)),
        source = "model_package", sourceUri = "", installed = true, installState = "installed",
        installPath = "/private/models/exact.onnx", createdAtMs = 5L, updatedAtMs = 7L,
    )

    @Test fun samePublicVersionCannotBorrowAnotherArtifactOrRegistration() {
        val pin = requireNotNull(AiExecutionCacheModelPin.from(model))
        for (replacement in listOf(
            model.copy(hashSha256 = "ef".repeat(32)),
            model.copy(metadata = mapOf("package_hash_sha256" to "ef".repeat(32))),
            model.copy(installPath = "/private/models/replacement.onnx"),
            model.copy(updatedAtMs = 8L),
        )) {
            assertEquals(model.version, replacement.version)
            assertNotEquals(pin, AiExecutionCacheModelPin.from(replacement))
        }
        assertEquals(pin, AiExecutionCacheModelPin.from(model.copy(hashSha256 = model.hashSha256.uppercase())))
    }

    @Test fun noCacheIdentityWithoutAnInstalledExactArtifact() {
        assertNull(AiExecutionCacheModelPin.from(null))
        assertNull(AiExecutionCacheModelPin.from(model.copy(installed = false, installState = "queued")))
        assertNull(AiExecutionCacheModelPin.from(model.copy(hashSha256 = "")))
        assertNull(AiExecutionCacheModelPin.from(model.copy(installPath = "")))
        assertNull(AiExecutionCacheModelPin.from(model.copy(updatedAtMs = 0L)))
        assertNull(AiExecutionCacheModelPin.from(model.copy(metadata = mapOf("package_hash_sha256" to "bad"))))
        assertNotNull(AiExecutionCacheModelPin.from(model.copy(metadata = emptyMap())))
    }
}
