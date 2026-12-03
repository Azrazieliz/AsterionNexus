package com.ailm.android.runtime

/** A missing/invalid model is actionable failure, not a successful empty search. */
internal class SemanticSearchUnavailableException(
    val state: String,
    message: String,
) : IllegalStateException(message)

internal object SemanticSearchResultPolicy {
    fun requireSuccess(response: Map<String, Any>) {
        if (response["ok"] == true) return
        val state = response["status"]?.toString()?.takeIf(String::isNotBlank) ?: "unavailable"
        val message = response["message"]?.toString()?.takeIf(String::isNotBlank)
            ?: "Semantic search could not execute ($state). Check model readiness and retry."
        throw SemanticSearchUnavailableException(state, message)
    }

    fun invalidContract(): Nothing = throw SemanticSearchUnavailableException(
        "invalid_contract", "Semantic model returned an invalid image identity or score. Correct the model contract and retry.",
    )
}
