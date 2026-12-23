package com.ailm.android.runtime

/** Content classification is optional enrichment, never admission authority.
 * Run only stages that are actually available; an absent rating remains
 * unknown metadata and does not prevent organization. */
internal object AutomationContentRatingPolicy {
    fun stages(availableEnrichment: List<String>): List<String> =
        AutomationInferenceBudget.order(availableEnrichment.distinct())
}
