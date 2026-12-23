package com.ailm.android.runtime

import org.json.JSONObject
import kotlin.math.roundToInt

/** Independent 0..100 quality scale; -1 clears user rating, 0 is valid. */
internal object ArtworkPrecisionRatingPolicy {
    val dimensions = linkedMapOf(
        "artstyle" to "Art style",
        "composition" to "Composition",
        "anatomy" to "Anatomical correctness",
        "detail" to "Detail & technique",
        "impact" to "Visual impact",
    )
    fun automaticScore(source: Double): Int? {
        if (!source.isFinite() || source < 0.0 || source > 100.0) return null
        return (if (source <= 10.0) source * 10.0 else source)
            .roundToInt().coerceIn(0, 100)
    }
    private const val ORIGINAL_TECHNICAL="asterion_art_technical_v1"
    private const val CACHED_PREVIEW="verified_cached_technical_preview"

    data class RetainedBasis(val base:Int,val origin:String,val learnedInput:Boolean){
        fun fallbackLabel():String=if(origin==CACHED_PREVIEW)
            "Preview estimate: $base/100 · not a learned rating"
        else "Automatic base: $base/100 · current original analysis not verified"
    }

    /** Existing preview/legacy observations can be displayed honestly
     * without implicitly authorizing them as input to either learner. */
    fun retainedBasis(metadata:JSONObject,currentReviewedOriginal:Boolean):RetainedBasis?{
        val origin=(metadata.opt("aesthetic_model_source") as? String)?.takeIf{it.isNotBlank()}?:return null
        val value=(metadata.opt("aesthetic_score") as? Number)?.toDouble()?:return null
        if(origin in setOf(ORIGINAL_TECHNICAL,CACHED_PREVIEW)&&value !in 0.0..10.0)return null
        val base=automaticScore(value)?:return null
        return RetainedBasis(base,origin,currentReviewedOriginal&&origin==ORIGINAL_TECHNICAL)
    }

    /** Both channels estimate the same owner-minus-baseline residual. */
    fun personalizedScore(
        base: Int,
        tags: ArtworkPreferenceLearning.Evidence,
        pixels: ArtworkPreferenceLearning.VisualEvidence,
    ): Int {
        val votes = tags.maximumTagVotes.coerceAtLeast(0)
        val tagWeight = if (tags.matchingTags > 0) votes / (votes + 4.0) else 0.0
        val visualWeight = pixels.confidence.coerceIn(0.0, 1.0)
        val total = tagWeight + visualWeight
        val offset = if (total > 0) (tags.points * tagWeight +
            pixels.points * visualWeight) / total else 0.0
        return (base + offset).roundToInt().coerceIn(0, 100)
    }

    /** Display only the independent automatic prediction, never manual/effective.
     * A learned residual can legitimately round to zero: evidence, not the
     * difference from the baseline, determines which caption is truthful. */
    fun suggestionLabel(scores: Map<String, Any>): String {
        if (scores["read_state"] == "unavailable") return "Suggested rating unavailable. Retry the lookup."
        if (scores["read_state"] == "checking") return "Checking the suggested rating…"
        if(scores["owner_analysis_status"]=="SCORED"&&
            ((scores["preference_matching_tags"] as? Number)?.toInt()?:0)>0){
            val predicted=(scores["automatic_score"] as? Number)?.toInt()
            if(predicted!=null&&predicted in 0..100)return "Learned suggestion: $predicted/100 · confirmed tag preferences"
        }
        CoreOwnerArtworkRating.retainedCaption(scores["owner_analysis_status"],scores["automatic_score"])?.let{return it}
        fun number(key: String) = (scores[key] as? Number)?.toInt() ?: -1
        val prediction = number("automatic_score")
        val base = number("automatic_base_score")
        val origin = scores["automatic_model"] as? String
        if (prediction !in 0..100 || base !in 0..100 || origin.isNullOrBlank()) {
            return "Suggested rating unavailable · awaiting automatic analysis."
        }
        if(origin!=ORIGINAL_TECHNICAL||scores["automatic_reviewed_original"]!=true)
            return RetainedBasis(base,origin,false).fallbackLabel()
        val tags = number("preference_matching_tags") > 0
        val pixels = ((scores["visual_model_confidence"] as? Number)?.toDouble() ?: 0.0) > 0.0
        val evidence = when {
            pixels && tags -> "visual + tag preferences"
            pixels -> "visual preferences"
            tags -> "tag preferences"
            else -> null
        }
        if (evidence != null) return "Learned suggestion: $prediction/100 · $evidence"
        val examples = number("visual_training_examples").coerceAtLeast(0)
        val need = ArtworkVisualPreferenceModel.MIN_EXAMPLES
        val reason = when {
            scores["visual_evidence_available"] != true -> "no matching personal evidence"
            examples < need -> "$examples/$need visual examples · no matching tags"
            else -> "no matching personal evidence"
        }
        return "Automatic base: $base/100 · $reason"
    }

    fun displayedScore(manual: Int?, automatic: Int?): Int? =
        manual?.takeIf { it in 0..100 } ?: automatic?.takeIf { it in 0..100 }
    fun validManual(score: Int): Boolean = score in -1..100
    fun validDimension(code: String): Boolean = code in dimensions.keys
}
