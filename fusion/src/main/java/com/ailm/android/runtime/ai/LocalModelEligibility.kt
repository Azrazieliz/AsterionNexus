package com.ailm.android.runtime.ai

import java.io.File

/** Storage and provider eligibility are not a completed inference or a Files
 * grant. Metadata may veto a package; it cannot authorize a single task. */
internal object LocalModelEligibility {
    fun artifactProblem(model: AiModelDescriptor): String? {
        if (!model.installed) return "Package is not installed."
        fun inspect(path: String, role: String, size: Long = 0): String? {
            val file = File(path)
            return try {
                when {
                    path.isBlank() || !file.isFile -> "Missing $role file. Re-import this package."
                    !file.canRead() -> "Read permission denied for $role. Select a readable package."
                    file.length() == 0L || (size > 0 && file.length() != size) ->
                        "The $role file is incomplete. Re-import this package."
                    else -> null
                }
            } catch (_: SecurityException) {
                "Read permission denied for $role. Select a readable package."
            }
        }
        inspect(model.installPath.trim(), "model", model.sizeBytes)?.let { return it }
        val roles = model.metadata["artifact_paths_by_role"] as? Map<*, *> ?: return null
        for ((role, path) in roles) {
            inspect(path?.toString()?.trim().orEmpty(), "dependency $role")?.let { return it }
        }
        return null
    }

    fun missingDependency(dependency: String, installed: List<AiModelDescriptor>): Boolean {
        val id = dependency.substringBefore('@').trim()
        val version = dependency.substringAfter('@', "").trim()
        if (id.isBlank() || ('@' in dependency && version.isBlank())) return true
        return installed.none {
            it.modelId == id && (version.isBlank() || it.version == version) && artifactProblem(it) == null
        }
    }

    fun packageProblem(model: AiModelDescriptor, installed: List<AiModelDescriptor>): String? {
        artifactProblem(model)?.let { return it }
        val veto = model.metadata["execution_readiness"] as? Map<*, *>
        if (veto?.get("ready") == false) {
            val reasons = (veto["blockers"] as? List<*>)?.joinToString { it.toString().replace('_', ' ') }.orEmpty()
            return reasons.ifBlank { "This package needs a complete inference contract." }
        }
        val missing = model.dependencies.filter { missingDependency(it, installed) }
        return if (missing.isEmpty()) null else "Missing or unreadable dependencies: ${missing.joinToString()}."
    }

    fun runtimeTasks(model: AiModelDescriptor, providers: Map<String, Collection<String>>): Map<String, List<String>> {
        val advertised = providers.mapValues { (_, tasks) -> tasks.map(AiTaskTypes::normalize).toSet() }
        return AiTaskTypes.EXECUTION_TASKS.asSequence()
            .filter { AiModelTaskSupport.supports(model, it) }
            .associateWith { task -> advertised.filterValues { task in it }.keys.toList() }
            .filterValues { it.isNotEmpty() }
    }

    const val REGISTERED_DOWNLOAD_ID = "registered_download_install_id"

    /** Only the exact owner-selected package can restore a missing worker. */
    fun currentDownloadRequest(model: AiModelDescriptor?, run: AiInstallRunRecord): Boolean =
        model != null && !model.installed && model.installState == "queued" && model.installPath.isEmpty() &&
            run.action == "download" && model.modelId == run.modelId && model.version == run.version &&
            model.metadata[REGISTERED_DOWNLOAD_ID] == run.installId && run.details[REGISTERED_DOWNLOAD_ID] == run.installId &&
            model.sourceUri == run.sourceUri && model.hashSha256 == run.expectedHash &&
            run.expectedHash.matches(Regex("[0-9a-f]{64}"))

    /** Re-delivery of a completed download is not a new package selection.
     * The archive hash can differ from its verified runtime artifact hash. */
    fun currentDownloadReceipt(model: AiModelDescriptor, run: AiInstallRunRecord): Boolean {
        val sha = Regex("[0-9a-f]{64}")
        return run.action == "download" && run.status == "succeeded" && model.installed &&
            run.modelId == model.modelId && run.version == model.version && run.sourceUri == model.sourceUri &&
            run.startedAtMs > 0L && model.updatedAtMs in run.startedAtMs..run.finishedAtMs &&
            model.installPath.isNotBlank() && run.details["artifact_path"] == model.installPath &&
            sha.matches(run.expectedHash) && sha.matches(run.actualHash) &&
            model.metadata["package_hash_sha256"] == run.expectedHash &&
            model.metadata["artifact_hash_sha256"] == run.actualHash &&
            model.hashSha256 == run.actualHash
    }

    fun currentVerification(model: AiModelDescriptor, run: AiInstallRunRecord?): Boolean {
        if (run == null || run.action != "verify" || run.status != "succeeded" ||
            run.modelId != model.modelId || run.version != model.version ||
            run.createdAtMs < model.updatedAtMs || run.details["valid"] != true) return false
        val receipt = (run.details["metadata"] as? Map<*, *>)?.get("model") as? Map<*, *> ?: return false
        val metadata = receipt["metadata"] as? Map<*, *> ?: return false
        return receipt["install_path"] == model.installPath &&
            metadata["artifact_hash_sha256"] == model.metadata["artifact_hash_sha256"] &&
            metadata["package_hash_sha256"] == model.metadata["package_hash_sha256"] &&
            (receipt["updated_at_ms"] as? Number)?.toLong() == model.updatedAtMs &&
            receipt["hash_sha256"] == model.hashSha256 && receipt["model_id"] == model.modelId &&
            receipt["version"] == model.version && expectedInstalledArtifactHash(model).isNotBlank()
    }

    fun sessionKey(key: String) = key == "active_model_id" || key == "active_model_version" ||
        key.startsWith("active_model_id.") || key.startsWith("active_model_version.")

    fun retainSelections(settings: Map<String, Any>, models: List<Map<String, Any>>): Map<String, Any> =
        settings.filterKeys { key ->
            if (!sessionKey(key)) return@filterKeys true
            val task = key.substringAfter('.', "")
            val suffix = if (task.isEmpty()) "" else ".$task"
            models.any { model ->
                val ready = (model["ready_tasks"] as? List<*>).orEmpty()
                model["model_id"] == settings["active_model_id$suffix"] &&
                    model["version"] == settings["active_model_version$suffix"] &&
                    ready.isNotEmpty() && (task.isEmpty() || task in ready)
            }
        }

    fun selection(settings: Map<String, Any>, models: List<Map<String, Any>>, task: String): Pair<String, String>? {
        val normalized = AiTaskTypes.normalize(task)
        for (suffix in if (normalized.isBlank()) listOf("") else listOf(".$normalized", "")) {
            val id = settings["active_model_id$suffix"]?.toString().orEmpty()
            val version = settings["active_model_version$suffix"]?.toString().orEmpty()
            if (id.isBlank() || version.isBlank()) continue
            if (models.any { it["model_id"] == id && it["version"] == version &&
                    normalized in (it["ready_tasks"] as? List<*>).orEmpty() }) return id to version
        }
        return null
    }
}
