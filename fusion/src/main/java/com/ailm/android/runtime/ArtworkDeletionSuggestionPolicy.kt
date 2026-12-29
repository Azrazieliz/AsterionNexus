package com.ailm.android.runtime

import org.json.JSONObject

/**
 * Conservative eligibility for a deletion *suggestion*, never deletion.
 * Ratings reflect subjective taste, not file corruption or RT classification.
 */
internal object ArtworkDeletionSuggestionPolicy {
    const val DEFAULT_THRESHOLD = PersonalRating.DEFAULT_LOW
    const val MIN_TRAINING_EXAMPLES = 30
    const val MIN_MATCHED_FEATURE_VOTES = 3

    /** A cached preview may be shown as an estimate but must not generate
     * a low-rating recommendation, even with matching preference tags. */
    fun automaticBase(metadata:JSONObject,reviewedOriginal:Boolean):Int? =
        ArtworkPrecisionRatingPolicy.retainedBasis(metadata,reviewedOriginal)
            ?.takeIf { it.learnedInput }?.base

    fun eligible(
        predicted: Int,
        threshold: Int,
        trainingExamples: Int,
        establishedTags: Int,
        maxTagVotes: Int,
        manuallyRated: Boolean,
        personalVisualConfidence: Double = 0.0,
    ): Boolean =
        threshold in PersonalRating.MIN..PersonalRating.MAX &&
            PersonalRating.isScore(predicted) &&
            predicted < threshold &&
            (manuallyRated || trainingExamples >= MIN_TRAINING_EXAMPLES &&
            ((establishedTags > 0 && maxTagVotes >= MIN_MATCHED_FEATURE_VOTES) ||
                (personalVisualConfidence.isFinite() && personalVisualConfidence >= 0.50)))
}
