package com.ailm.android.runtime.ai

import org.junit.Assert.*
import org.junit.Test

/** Numeric decoder fixtures exercise real output mapping, not native inference. */
class SimilarityOutputContractTest {
    private val contract = ModelInferenceContract(
        "similarity_search",
        TokenizerContract("none", emptyList(), "", "", "", "", 0),
        ImagePreprocessingContract(false, 0, 0, 0, "rgb", "stretch", 1f, emptyList(), emptyList()),
        listOf(TensorInputContract("query", "numeric", "float32", "vector", listOf(-1), "query_embedding", 0f, 0)),
        listOf(TensorOutputContract("scores", 0, "float32", 0f, 0)),
        OutputDecoderContract("similarity", "scores", emptyList(), "", "", "", 500, null),
        ConfidenceContract("identity", 0f),
    )
    private val model = AiModelDescriptor("numeric-fixture", "1", "Numeric fixture", 0L, "",
        listOf("similarity_search"), "onnx", listOf("onnx"), emptyList(), emptyMap(), emptyMap(),
        emptyMap(), "fixture", "", false, "not_installed", "", 0L, 0L)

    private fun decode(values: List<Float>, candidates: List<Map<String, Any>>, selected: ModelInferenceContract = contract): List<Map<*, *>> {
        val result = RuntimeOutputMapper.toResult(
            AiExecutionRequest("fixture", "fixture", "similarity_search", model.modelId, "1", "onnx", 1, 0L,
                mapOf("candidates" to candidates)), model, selected, mapOf("scores" to values), "numeric-fixture",
        )
        return ((result.details["result"] as Map<*, *>)["matches"] as List<*>).map { it as Map<*, *> }
    }

    @Test fun labelFreeSimilarityPreservesAllCandidateIdentitiesAndScores() {
        val ids = (1..64).map { mapOf<String, Any>("image_id" to it) }
        val values = (1..64).map { it / 100f }
        val matches = decode(values, ids)
        assertEquals(64, matches.size)
        assertEquals(64, matches.first()["image_id"])
        assertEquals(0.64, matches.first()["score"] as Double, 0.00001)
        assertEquals((1..64).toSet(), matches.map { it["image_id"] }.toSet())
    }

    @Test fun paddedOutputNeverCreatesAnExtraImageOrChangesItsIdentity() {
        val matches = decode(listOf(0.2f, 0.8f, 0.99f),
            listOf(mapOf("image_id" to 17), mapOf("image_id" to 42)))
        assertEquals(listOf(42, 17), matches.map { it["image_id"] })
    }

    @Test fun invalidScoreCountNonFiniteValueAndMissingIdentityAreRejected() {
        val cases = listOf(
            listOf(0.1f) to listOf(mapOf<String, Any>("image_id" to 1), mapOf("image_id" to 2)),
            listOf(Float.NaN) to listOf(mapOf<String, Any>("image_id" to 1)),
            listOf(0.5f) to listOf(emptyMap<String, Any>()),
        )
        for ((values, candidates) in cases) {
            try { decode(values, candidates); fail("Invalid native result must not become an image match") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun softmaxRemainsBatchDependentAndCannotBeMergedAsGlobalSimilarity() {
        val selected = contract.copy(confidence = ConfidenceContract("softmax", 0f))
        val first = decode(listOf(1f, 0f), listOf(mapOf("image_id" to 1), mapOf("image_id" to 2)), selected)
        val second = decode(listOf(1f, 5f), listOf(mapOf("image_id" to 1), mapOf("image_id" to 3)), selected)
        val a = first.single { it["image_id"] == 1 }["score"] as Double
        val b = second.single { it["image_id"] == 1 }["score"] as Double
        assertTrue(a > b)
    }
}
