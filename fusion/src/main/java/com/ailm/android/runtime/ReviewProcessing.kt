package com.ailm.android.runtime

/** A processing notice describes unfinished work. It is not a recognition
 * proposal, a filing permission or an instruction to learn owner preferences. */
internal object ReviewProcessing {
    val analysis = setOf("source_unavailable", "unreadable_image", "runtime_failure")
    private val technical = analysis + setOf("organization_failure", "organization_unresolved",
        "relocation_interrupted", "source_cleanup_pending")
    private val technicalSql = technical.joinToString(",") { "'$it'" }
    fun processing(type:String) = type in technical
    fun bulkAllowed(type:String) = type == "generic"
    // This expression is built exclusively from the closed list above,
    // before page ordering and LIMIT. Never filter a truncated UI page.
    fun where(filter:String):String = when(filter){
        "all" -> "1"
        "decisions" -> "r.review_type NOT IN ($technicalSql)"
        "processing" -> "r.review_type IN ($technicalSql)"
        else -> throw IllegalArgumentException("Invalid Review filter")
    }

    fun guidance(type:String) = when(type){
        "source_unavailable" -> "Restore access to the original, then retry analysis. No recognition decision is needed."
        "unreadable_image" -> "The decoder could not read this image. Check the original and format before trying again."
        "runtime_failure" -> "Analysis stopped before all required stages finished. Existing observations are not a complete result."
        "organization_unresolved" -> "Check the destination and routing evidence. No completed move is recorded."
        "organization_failure" -> "Check folder access and the filing receipt before resuming organization."
        "relocation_interrupted", "source_cleanup_pending" ->
            "Check both locations before acting. A verified copy may already exist. Dismissal never removes files."
        else -> ""
    }
}
