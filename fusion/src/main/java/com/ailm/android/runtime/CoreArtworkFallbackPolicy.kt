package com.ailm.android.runtime

/** The exact release-bundled Core WD ViT engine. This historical engine is
 * distinct from owner Analysis and cannot replace a selected edition. */
internal object CoreArtworkFallbackPolicy {
    const val MODEL_ID = "asterion-wd-vit-tagger-v3"
    const val VERSION = "3.0.1"
    const val SOURCE = "apk-assets://bundled_wd_vit_v3.zip"
    // A pin alone is not consent. The compound ticket is persisted with the
    // exact journal attempt; no pending request can inherit later approval.
    const val TASK_AUTHORITY = "_core_approved_wd_pin"
    const val AUTHORITY_CHANGED = "Core’s WD ViT fallback choice changed. No new analysis was saved."
    const val HOLD = "core_analysis_model_hold"
    private val digest = Regex("[0-9a-f]{64}")

    data class Pin(val packageHash: String, val artifactHash: String) {
        fun encode(): String = "$packageHash:$artifactHash"
    }

    fun decode(raw: Any?): Pin? {
        val fields = (raw as? String)?.split(':') ?: return null
        if (fields.size != 2 || fields.any { !digest.matches(it) }) return null
        return Pin(fields[0], fields[1])
    }

    data class Ticket(val pin: Pin, val revision: Long, val generation: Long?) {
        fun encode(): String = "${pin.encode()}:$revision:${generation ?: "selected"}"
    }

    fun ticket(raw: Any?): Ticket? {
        val fields = (raw as? String)?.split(':') ?: return null
        if (fields.size != 4) return null
        val pin = decode("${fields[0]}:${fields[1]}") ?: return null
        val revision = fields[2].toLongOrNull()?.takeIf { it > 0L } ?: return null
        val generation = if (fields[3] == "selected") null
            else fields[3].toLongOrNull()?.takeIf { it >= 0L } ?: return null
        return Ticket(pin, revision, generation).takeIf { it.encode() == raw }
    }

    fun permits(ticket: Ticket, revision: Any?, approved: Any?, held: Any?): Boolean =
        revision == ticket.revision && decode(approved) == ticket.pin &&
            (ticket.generation == null || decode(held) == ticket.pin)

    fun installed(model: Map<String, Any>?): Pin? {
        if (model == null || model["installed"] != true || model["model_id"] != MODEL_ID ||
            model["version"] != VERSION || model["source_uri"] != SOURCE ||
            model["required_runtime"] != "onnx" ||
            (model["supported_tasks"] as? List<*>)?.contains("tag_prediction") != true) return null
        val metadata = model["metadata"] as? Map<*, *> ?: return null
        val archive = metadata["package_hash_sha256"] as? String ?: return null
        val artifact = metadata["artifact_hash_sha256"] as? String ?: return null
        if (!digest.matches(archive) || !digest.matches(artifact) || model["hash_sha256"] != artifact ||
            metadata["packaged_model_sha256"]?.let { it != artifact } == true) return null
        return Pin(archive, artifact)
    }

    /** Withdrawal is explicit. A resumed pass cannot inherit a different
     * package even if the owner elects to use it for a new pass. */
    fun resolve(approved: Any?, held: Any?, installed: Pin?): Pin? =
        decode(approved)?.takeIf { it == installed && (held == null || decode(held) == it) }

    /** The restored donor engine is the initial choice for an authorized
     * Core run. An explicit withdrawal, a previously selected package, or
     * a pass pinned to any other edition must never inherit that default. */
    fun canRestoreDonorChoice(revision:Any?, approved:Any?, held:Any?,
                              ownerAnalysisUnselected:Boolean):Boolean =
        ownerAnalysisUnselected&&revision==null&&approved==null&&held==null

    fun approvalChange(observed: Any?, live: Any?, selected: Pin?): Boolean =
        observed == live && if (selected == null) live != null else live == null
}
