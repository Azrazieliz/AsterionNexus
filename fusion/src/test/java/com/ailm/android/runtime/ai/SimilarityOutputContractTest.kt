package com.ailm.android.runtime.ai

import org.junit.Assert.*
import org.junit.Test

/** Numeric decoder fixtures exercise real output mapping, not native inference. */
class SimilarityOutputContractTest {
    private val contract = ModelInferenceContract(
        "similarity_search",
        TokenizerContract("none", emptyList(), "", "", "", "", 0),
        ImagePreprocessingContract(false, 0, 0, 0, "rgb", "stretch", 1f, emptyList(), emptyList()),
        listOf(TensorInputContract("query", "numeric", "float32", "vector", listOf(-1), "query_embedding", 0f, 0),
            TensorInputContract("candidates", "numeric", "float32", "vector", listOf(-1), "candidate_embeddings", 0f, 0)),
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
                mapOf("candidates" to candidates.mapIndexed { i,row -> row+("embedding" to listOf(i+1f)) },
                    "query_embedding" to listOf(1f),"candidate_embeddings" to candidates.indices.map { it+1f })),
            model, selected, mapOf("scores" to values), "numeric-fixture",
        )
        return ((result.details["result"] as Map<*, *>)["matches"] as List<*>).map { it as Map<*, *> }
    }

    @Test(expected=IllegalArgumentException::class)
    fun queryOnlyGraphCannotScoreCandidateMetadata() {
        decode(listOf(0.9f),listOf(mapOf("image_id" to 7,"text" to "mountains")),
            contract.copy(inputs=contract.inputs.take(1)))
    }

    @Test(expected=IllegalArgumentException::class)
    fun mismatchedCandidateTensorOrderFailsClosed() {
        ArtworkPairRanking.checkNumeric(contract,mapOf(
            "query_embedding" to listOf(1f),"candidate_embeddings" to listOf(2f,1f),
            "candidates" to listOf(mapOf("image_id" to 7,"embedding" to listOf(1f)),
                mapOf("image_id" to 8,"embedding" to listOf(2f)))))
    }

    @Test fun duplicateDecoderRequiresRealOrderedVectorsAndExcludesTheQuery(){
        val selected=contract.copy(taskType="duplicate_detection")
        val inputs=mapOf("image_id" to 3,"query_embedding" to listOf(0.5f),
            "candidate_embeddings" to listOf(0.1f,0.7f),
            "candidates" to listOf(mapOf("image_id" to 7,"embedding" to listOf(0.1f)),
                mapOf("image_id" to 9,"embedding" to listOf(0.7f))))
        fun result(input:Map<String,Any>,spec:ModelInferenceContract=selected):Map<*,*> {
            val answer=RuntimeOutputMapper.toResult(
                AiExecutionRequest("fixture","fixture","duplicate_detection",model.modelId,"1","onnx",1,0L,input),
                model,spec,mapOf("scores" to listOf(0.1f,0.9f)),"numeric-fixture")
            return answer.details["result"] as Map<*,*>
        }
        val ranked=result(inputs)
        assertEquals("model_similarity_only",ranked["evidence"])
        assertEquals(9,((ranked["duplicate_pairs"] as List<*>).first() as Map<*,*>)["image_id"])
        assertTrue((ranked["groups"] as List<*>).isEmpty())
        assertTrue(runCatching{result(inputs,selected.copy(inputs=selected.inputs.take(1)))}.isFailure)
        for(bad in listOf(inputs-"candidate_embeddings",inputs-"candidates",inputs+("image_id" to 7),
                inputs+("image_id" to "009"),inputs+("candidate_embeddings" to listOf(0.7f,0.1f)),
                inputs+("candidates" to listOf(mapOf("image_id" to 7),mapOf("image_id" to 9))))){
            assertTrue(runCatching{result(bad)}.isFailure)
        }
    }

    @Test fun reorderKeepsScoresBoundToTheSameDocumentTensors() {
        val pair = contract.copy(taskType="text_reranking",tokenizer=TokenizerContract(
            "unigram",listOf("<s>","<pad>","</s>","<unk>","▁query","▁red","▁blue"),
            "<unk>","<s>","</s>","<pad>",16,
            vocabularyScores=List(7){-1f},pairTemplate="xlm_roberta"),
            inputs=listOf(TensorInputContract("ids","text_ids","int64","sequence",listOf(1,16),"query",0f,0)),
            outputs=listOf(contract.outputs.single().copy(shape=listOf(1,1))),
            outputDecoder=contract.outputDecoder.copy(type="reranking"))
        val docs=listOf(mapOf("image_id" to 7,"text" to "blue"),mapOf("image_id" to 8,"text" to "red"))
        fun rank(rows: List<Map<String,Any>>) = kotlinx.coroutines.runBlocking {
            val request=AiExecutionRequest("fixture","fixture","text_reranking",model.modelId,"1","onnx",1,0L,
                mapOf("query" to "query","model_sha256" to "fixture","candidates" to rows))
            // A deterministic scalar from the real encoded document tensor;
            // different texts must reach the scorer independently of order.
            ArtworkPairRanking.execute(request,model.copy(hashSha256="fixture"),pair,"fixture",
                AiProgressReporter { _,_ -> },ModelInputPreprocessor(null)) { inputs ->
                mapOf("scores" to listOf(inputs.single().longs[4].toFloat()))
            }.details["matches"] as List<*>
        }
        val matches=rank(docs)
        assertEquals(matches,rank(docs.reversed()))
        assertEquals(7,(matches.first() as Map<*,*>)["image_id"])
        assertEquals(6.0,(matches.first() as Map<*,*>)["score"])
        assertEquals(5.0,(matches.last() as Map<*,*>)["score"])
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
