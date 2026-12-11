package com.ailm.android.runtime.ai

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LocalModelEligibilityTest {
    private val installed = AiModelDescriptor("local", "1", "Local", 1L, "a".repeat(64),
        listOf("ocr"), "onnx", listOf("onnx"), emptyList(), emptyMap(), emptyMap(),
        emptyMap(), "local", "", true, "installed", "artifact.onnx", 10L, 10L)

    @Test fun providerAndPackageMustBothSupportTheTask() {
        assertTrue(LocalModelEligibility.runtimeTasks(installed, emptyMap()).isEmpty())
        val tasks = LocalModelEligibility.runtimeTasks(installed,
            mapOf("local-runtime" to listOf("ocr", "tag_prediction", "verify_model")))
        assertEquals(setOf("ocr"), tasks.keys)
    }

    @Test fun aReceiptBindsTheSpecificInstallation() {
        val receipt = AiInstallRunRecord("r", "local", "1", "verify", "", "", "", "succeeded",
            AiValidationReport(true, emptyList(), mapOf("model" to installed.toMap())).toMap(),
            0, 11L, 11L, 11L, "")
        assertTrue(LocalModelEligibility.currentVerification(installed, receipt))
        assertFalse(LocalModelEligibility.currentVerification(installed.copy(installPath = "other"), receipt))
        assertFalse(LocalModelEligibility.currentVerification(installed.copy(updatedAtMs = 11L), receipt))
        assertFalse(LocalModelEligibility.currentVerification(installed.copy(hashSha256 = "b".repeat(64)), receipt))
        assertFalse(LocalModelEligibility.currentVerification(installed, receipt.copy(status = "failed")))
    }

    @Test fun oneCandidateIsNotAnAssignmentAndVersionCannotLeakBetweenTasks() {
        val list = listOf(installed.toMap() + ("ready_tasks" to listOf("ocr")))
        val settings = mapOf("active_model_id" to "local", "active_model_version" to "1",
            "active_model_id.ocr" to "other", "active_model_version.ocr" to "2", "threads" to 2)
        assertNull(LocalModelEligibility.selection(emptyMap(), list, "ocr"))
        assertNull(LocalModelEligibility.selection(settings, list, "tag_prediction"))
        assertEquals("local" to "1", LocalModelEligibility.selection(settings, list, "ocr"))
        assertEquals(mapOf("threads" to 2), LocalModelEligibility.retainSelections(settings, emptyList()))
    }

    @Test fun dependenciesMustBeReadableAndVersionMatched() {
        val path = File.createTempFile("test-local-model", ".onnx")
        try {
            path.writeBytes(byteArrayOf(1))
            val model = installed.copy(installPath = path.absolutePath)
            assertFalse(LocalModelEligibility.missingDependency("local@1", listOf(model)))
            assertTrue(LocalModelEligibility.missingDependency("local@2", listOf(model)))
            assertNotNull(LocalModelEligibility.packageProblem(model.copy(metadata =
                mapOf("execution_readiness" to mapOf("ready" to false))), emptyList()))
            path.writeBytes(byteArrayOf())
            assertTrue(LocalModelEligibility.missingDependency("local@1", listOf(model)))
        } finally { path.delete() }
    }
}
