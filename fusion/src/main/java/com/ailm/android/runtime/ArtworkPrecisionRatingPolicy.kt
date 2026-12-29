package com.ailm.android.runtime

import org.json.JSONObject
import kotlin.math.roundToInt

/** Independent technical 0..100 quality scale; signed owner appreciation at separate boundary. */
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
        (scores["suggestion_label"] as? String)?.let{return it}
        val prediction=(scores["automatic_score"] as? Number)?.toInt()?.takeIf(PersonalRating::isScore)
        return if(prediction!=null&&scores["rating_scale"]==PersonalRating.SCHEMA)
            "Suggested personal rating: $prediction/100"
        else "Suggested personal rating unavailable · awaiting owner evidence."
    }

    fun displayedScore(manual: Int?, automatic: Int?): Int? =
        manual?.takeIf(PersonalRating::isScore) ?: automatic?.takeIf(PersonalRating::isScore)
    fun validManual(score: Int): Boolean = PersonalRating.isInput(score)
    fun validQualityDimension(score:Int):Boolean=score in -1..100
    fun validDimension(code: String): Boolean = code in dimensions.keys
}
