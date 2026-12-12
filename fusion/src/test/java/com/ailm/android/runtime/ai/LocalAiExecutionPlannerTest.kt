package com.ailm.android.runtime.ai

import java.io.File
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class LocalAiExecutionPlannerTest {
    // Match native providers' model-level "any declared task" check. Planning
    // must narrow this to the requested stage, without invoking inference.
    private fun route(id: String, modelId: String, task: String): AiRuntimeProvider {
        val caps = AiRuntimeProviderCapabilities(id, id, AiRuntimeType.ONNX, setOf("onnx"), setOf(task),
            emptySet(), setOf("cpu"), emptySet(), emptySet(), emptySet(), emptySet(), emptySet(),
            0, 0, "test", true, true)
        val type = AiRuntimeProvider::class.java
        return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            when (method.name) {
                "getProviderState" -> AiRuntimeProviderState.AVAILABLE
                "getRuntimeId" -> id
                "queryCapabilities" -> caps
                "supportsModel" -> (args!![0] as AiModelDescriptor).let { model ->
                    model.modelId == modelId && model.supportedTasks.any { it == AiTaskTypes.normalize(task) }
                }
                else -> error("Planning should not call ${method.name}")
            }
        } as AiRuntimeProvider
    }

    private fun withModels(check: (AiModelDescriptor, AiModelDescriptor) -> Unit) {
        val file = File.createTempFile("neutral-planner", ".onnx")
        try {
            file.writeBytes(byteArrayOf(1))
            val valid = AiModelDescriptor("valid", "1", "Valid", 1, "a".repeat(64), listOf("ocr"),
                "onnx", listOf("onnx"), emptyList(), emptyMap(), emptyMap(), emptyMap(),
                "local", "", true, "installed", file.absolutePath, 1, 1)
            val higher = valid.copy(modelId = "multi", supportedTasks = listOf("ocr", "captioning"),
                metadata = mapOf("benchmark_results" to mapOf("score" to 20)), updatedAtMs = 2)
            check(valid, higher)
        } finally { file.delete() }
    }

    private fun planner(models: List<AiModelDescriptor>, vararg routes: AiRuntimeProvider) =
        LocalAiExecutionPlanner(
            modelsForTask = { task, id, version -> models.filter {
                (id.isBlank() || it.modelId == id) && (version.isBlank() || it.version == version) &&
                    AiModelTaskSupport.supports(it, task)
            } },
            packageBlocker = { LocalModelEligibility.packageProblem(it, models) },
            hardwareProvider = { AiHardwareProfile(4, false, false, 1L shl 30, 1L shl 29, 0, 0,
                1, emptyList(), emptyList(), false, true, 0, "neutral", "test", 0) },
            memoryStateProvider = { emptyMap() },
            concurrentTaskProvider = { 0 },
            availableBackendsProvider = { routes.toList() },
        )

    @Test fun unsupportedStageCannotMaskCompatibleModelOrRedirectAnExplicitPin() = withModels { valid, higher ->
        val p = planner(listOf(valid, higher), route("caption", "multi", "captioning"), route("scan", "valid", "ocr"))
        val automatic = p.plan("ocr")
        assertEquals(valid, automatic.model)
        assertEquals(listOf("scan"), automatic.runtimeCandidates)
        assertEquals(listOf("valid"), automatic.candidates.map { it["model_id"] })
        assertNull(p.plan("ocr", "multi", "1").model)
        assertEquals(higher, p.plan("captioning", "multi", "1").model)
    }

    @Test fun unreadyPackageCannotOutrankUsableCandidateOrEscapeAnExplicitPin() = withModels { valid, higher ->
        for (blocked in listOf(
            higher.copy(dependencies = listOf("missing@1")),
            higher.copy(sizeBytes = 2),
            higher.copy(metadata = higher.metadata + ("execution_readiness" to mapOf("ready" to false))),
        )) {
            val p = planner(listOf(valid, blocked), route("multi-scan", "multi", "ocr"), route("scan", "valid", "ocr"))
            assertEquals(valid, p.plan("ocr").model)
            assertNull(p.plan("ocr", "multi", "1").model)
        }
    }

    @Test fun healthyHigherScorerWinsButOnlyForCompatibleRoutes() = withModels { valid, higher ->
        val p = planner(listOf(valid, higher), route("caption", "multi", "captioning"),
            route("multi-scan", "multi", "OCR"), route("scan", "valid", "ocr"))
        val selected = p.plan("OCR")
        assertEquals(higher, selected.model)
        assertEquals(listOf("multi-scan"), selected.runtimeCandidates)
        assertEquals(valid, p.plan("ocr", "valid", "1").model)
    }
}
