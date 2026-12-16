package com.ailm.android.runtime.ai

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One scalar per independently encoded (query, candidate) pair. Never merge
 * batch softmax, positional class scores, or an unsupported metadata map.
 * An artist's tag/description rank is distinct from by-image visual similarity.
 */
internal object ArtworkPairRanking {
    const val SCHEMA = "artwork-text-pairs/1"
    const val WINDOW = 24
    data class Document(val id: Int,val text: String)

    fun documents(payload: Map<String,Any>): List<Document> {
        val candidates = requireNotNull(payload["candidates"] as? List<*>)
        require(candidates.size in 1..WINDOW)
        val items = candidates.map {
            val row = requireNotNull(it as? Map<*,*>)
            val id = requireNotNull(row["image_id"]?.toString()?.toIntOrNull())
            val text = requireNotNull(row["text"] as? String).trim()
            require(id>0 && text.isNotEmpty())
            Document(id,text)
        }
        require(items.distinctBy { it.id }.size==items.size)
        return items
    }

    fun ranked(scores: List<Pair<Int,Float>>): List<Map<String,Any>> {
        require(scores.all { it.second.isFinite() } && scores.distinctBy { it.first }.size==scores.size)
        return scores.sortedWith(compareByDescending<Pair<Int,Float>>{ it.second }.thenBy{ it.first })
            .mapIndexed { i,(id,score) -> mapOf("image_id" to id,"score" to score.toDouble(),"rank" to i+1) }
    }

    suspend fun execute(
        request: AiExecutionRequest, model: AiModelDescriptor, contract: ModelInferenceContract,
        runtimeId: String, reporter: AiProgressReporter, preprocessor: ModelInputPreprocessor,
        run: (List<PreparedInferenceTensor>) -> Map<String,List<Float>>,
    ): AiExecutionResult {
        require(contract.taskType=="text_reranking" && contract.outputDecoder.type=="reranking" &&
            contract.inputs.any { it.source=="text_ids" } && contract.confidence.type=="identity") {
            "Artwork search requires an independently scored text-pair reranker."
        }
        require(request.payload["model_sha256"]==model.hashSha256 && model.hashSha256.isNotBlank()) {
            "The selected ranking model changed. Refresh and retry."
        }
        val candidates=documents(request.payload)
        val query=requireNotNull(request.payload["query"] as? String)
        require(query.isNotBlank())
        val scores=candidates.mapIndexed { index,candidate ->
            currentCoroutineContext().ensureActive()
            check(request.deadlineAtMs<=0L || System.currentTimeMillis()<request.deadlineAtMs) {
                "Description ranking timed out before all candidates were compared."
            }
            // Only the two texts enter the model. Identity is joined to this
            // invocation's single scalar, never guessed from output position.
            val pair=mapOf("query" to query,"document" to candidate.text,"ranking_contract" to SCHEMA)
            val tensors=preprocessor.prepare(contract,pair)
            val result=RuntimeOutputMapper.toResult(request.copy(payload=pair),model,contract,run(tensors),runtimeId)
            val scalar=(result.details.getValue("score") as Number).toFloat()
            reporter.report(0.15+0.85*(index+1)/candidates.size,"Comparing artwork descriptions")
            candidate.id to scalar
        }
        val matches=ranked(scores)
        return AiExecutionResult(true,"succeeded","Artwork descriptions compared",mapOf(
            "task_type" to contract.taskType,"model_id" to model.modelId,"model_version" to model.version,
            "result" to mapOf("matches" to matches,"ranking_contract" to SCHEMA),
            "matches" to matches,"ranking_contract" to SCHEMA))
    }

    /** Flat numeric search is admitted only if its tensor is derived from these
     * exact, ordered candidate vectors. Query-only graphs cannot score artwork. */
    fun checkNumeric(contract:ModelInferenceContract,payload:Map<String,Any>) {
        val inputs=contract.inputs.filter { it.source=="numeric" && it.dataType=="float32" }
        val candidateInput=inputs.singleOrNull{it.payloadKey.ifBlank{it.name}=="candidate_embeddings"}
        val queryInput=inputs.singleOrNull{it.payloadKey.ifBlank{it.name}=="query_embedding"}
        require(candidateInput!=null && queryInput!=null && candidateInput.name!=queryInput.name) {
            "The selected model does not read separate query and candidate vectors."
        }
        checkVectors(payload)
    }

    /** Validate before staging an image and again at tensor preparation and
     * score decoding. Never fill an absent candidate list from row order. */
    fun checkVectors(payload:Map<String,Any>) {
        val query=requireNotNull(payload["query_embedding"] as? List<*>)
        val values=requireNotNull(payload["candidate_embeddings"] as? List<*>)
        val candidates=requireNotNull(payload["candidates"] as? List<*>)
        require(candidates.isNotEmpty() && query.isNotEmpty() &&
            query.all { (it as? Number)?.toFloat()?.isFinite()==true } &&
            values.size.toLong()==candidates.size.toLong()*query.size)
        fun identity(raw:Any?):String{
            val text=requireNotNull(raw).toString()
            require(raw is String||raw is Int||raw is Long)
            require(text.isNotBlank()&&text==text.trim())
            return text.toLongOrNull()?.toString()?:text
        }
        fun imageKey(raw:Any?):String=identity(raw).also{require((it.toIntOrNull()?:0)>0)}
        val reference=payload["image_id"]?.let{imageKey(it)}
        val ids=hashSetOf<String>()
        candidates.forEachIndexed { index,raw ->
            val row=requireNotNull(raw as? Map<*,*>)
            val id=row["image_id"]?.let{imageKey(it)}?:identity(row["id"])
            if(row["id"]!=null)require(identity(row["id"])==id)
            require(id!=reference && ids.add(id))
            val vector=requireNotNull(row["embedding"] as? List<*>)
            require(vector.size==query.size)
            vector.forEachIndexed { column,value ->
                val expected=requireNotNull(value as? Number).toFloat()
                require(expected.isFinite() && expected==(values[index*query.size+column] as? Number)?.toFloat())
            }
        }
    }
}
