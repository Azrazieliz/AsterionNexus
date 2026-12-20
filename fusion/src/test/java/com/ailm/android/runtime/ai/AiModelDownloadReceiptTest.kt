package com.ailm.android.runtime.ai

import org.junit.Assert.*
import org.junit.Test

class AiModelDownloadReceiptTest {
    private val artifact = "ab".repeat(32)
    private val archive = "df".repeat(32)
    private val path = "/private/model-packages/exact/recognizer.onnx"
    private val model = AiModelDescriptor(
        modelId = "recognizer", version = "1.0", displayName = "Recognizer", sizeBytes = 880,
        hashSha256 = artifact, supportedTasks = listOf("ocr"), requiredRuntime = "onnx",
        supportedRuntimes = listOf("onnx"), dependencies = emptyList(), requiredHardware = emptyMap(),
        compatibility = emptyMap(), metadata = mapOf("package_hash_sha256" to archive, "artifact_hash_sha256" to artifact),
        source = "download", sourceUri = "https://example.invalid/model.zip", installed = true, installState = "installed",
        installPath = path, createdAtMs = 5L, updatedAtMs = 12L,
    )
    private val run = AiInstallRunRecord(
        installId = "exact", modelId = model.modelId, version = model.version, action = "download", sourceUri = model.sourceUri,
        expectedHash = archive, actualHash = artifact, status = "succeeded", details = mapOf("artifact_path" to path),
        retryCount = 0, createdAtMs = 5L, startedAtMs = 8L, finishedAtMs = 15L, errorMessage = "",
    )

    @Test fun exactCompletedArchiveReceiptUsesSeparatePackageAndArtifactDigests() {
        assertTrue(LocalModelEligibility.currentDownloadReceipt(model, run))
        assertFalse(LocalModelEligibility.currentDownloadReceipt(model, run.copy(actualHash = archive)))
        assertFalse(LocalModelEligibility.currentDownloadReceipt(model, run.copy(expectedHash = artifact)))
    }

    @Test fun sameModelIdAndVersionCannotBorrowAnotherInstallReceipt() {
        for (different in listOf(
            model.copy(installPath = "/different/recognizer.onnx"),
            model.copy(hashSha256 = "90".repeat(32)),
            model.copy(sourceUri = "https://example.invalid/replacement.zip"),
            model.copy(updatedAtMs = 16L),
            model.copy(installed = false),
        )) assertFalse(LocalModelEligibility.currentDownloadReceipt(different, run))
        for (different in listOf(
            run.copy(status = "running"), run.copy(finishedAtMs = 0L), run.copy(details = emptyMap()),
        )) assertFalse(LocalModelEligibility.currentDownloadReceipt(model, different))
    }
}
