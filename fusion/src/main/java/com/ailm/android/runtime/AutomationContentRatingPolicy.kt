package com.ailm.android.runtime

/** The content-rating obligation is independent of general visual tags.
 * It can be evaluated by the existing isolated WD rating head or by the
 * installed five-class specialist; this does not invent an NSFW stage receipt
 * for a model that was never run. */
internal object AutomationContentRatingPolicy {
    fun missingModel(availableStages: List<String>, artworkHeadAvailable: Boolean): Boolean =
        "nsfw_classification" !in availableStages && !artworkHeadAvailable

    fun stages(availableEnrichment: List<String>, nativeResult: Map<String, Any>): List<String> {
        val required = if (FusionNsfwRatingPolicy.hasEvaluatedArtworkHead(nativeResult)) {
            availableEnrichment
        } else {
            // An absent/failed native head must not silently erase the safety
            // obligation. The normal specialist dispatcher reports its exact
            // missing-model/runtime failure and blocks unattended organization.
            availableEnrichment + "nsfw_classification"
        }
        return AutomationInferenceBudget.order(required.distinct())
    }
}
