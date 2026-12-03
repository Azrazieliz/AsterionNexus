package com.ailm.android.runtime.ai

import org.junit.Assert.*
import org.junit.Test

/** Exercises the actual numeric output decoder; no native inference is claimed. */
class ArtworkRatingOutputContractTest {
    @Test fun everyDedicatedHeadProbabilitySurvivesTagThresholdAndDisplayLimit() {
        val labels = listOf("__wd_rating_general", "__wd_rating_sensitive",
            "__wd_rating_questionable", "__wd_rating_explicit", "1girl")
        val contract = ModelInferenceContract(
            "tag_prediction", TokenizerContract("none", emptyList(), "", "", "", "", 0),
            ImagePreprocessingContract(false, 0, 0, 0, "rgb", "stretch", 1f, emptyList(), emptyList()),
            listOf(TensorInputContract("image", "numeric", "float32", "vector", listOf(-1), "pixels", 0f, 0)),
            listOf(TensorOutputContract("scores", 0, "float32", 0f, 0)),
            OutputDecoderContract("classification", "scores", labels, "", "", "", 1, null),
            ConfidenceContract("identity", .99f),
        )
        val model = AiModelDescriptor("asterion-wd-vit-tagger-v3", "3.0.1", "Numeric fixture", 0L, "",
            listOf("tag_prediction"), "onnx", listOf("onnx"), emptyList(), emptyMap(), emptyMap(),
            emptyMap(), "fixture", "", false, "not_installed", "", 0L, 0L)
        val decoded = RuntimeOutputMapper.toResult(
            AiExecutionRequest("fixture", "fixture", "tag_prediction", model.modelId, model.version,
                "onnx", 1, 0L, emptyMap()), model, contract,
            mapOf("scores" to listOf(.96f, .02f, .01f, .01f, .99f)), "numeric-fixture",
        )
        val result = decoded.details["result"] as Map<*, *>
        val rows = (result["scored_tags"] as List<*>).map { it as Map<*, *> }
        val ratingRows = rows.filter { it["tag"].toString().startsWith("__wd_rating_") }
        assertEquals(labels.take(4).toSet(), ratingRows.map { it["tag"] }.toSet())
        assertEquals(.01, ratingRows.single { it["tag"] == "__wd_rating_explicit" }["score"] as Double, .00001)
        assertTrue(decoded.ok)
    }
}
