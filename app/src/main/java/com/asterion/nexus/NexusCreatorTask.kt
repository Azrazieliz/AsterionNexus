package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** An activity receipt, not native authority. An attempt can only resume the
 * same inputs. Its private checkpoint is always resolved again by the core. */
internal data class NexusCreatorTask(
    val id: String,
    val profile: String,
    val objective: String,
    val originals: List<Original>,
    val setup: Setup?,
    val updated: Long,
    val attempt: Long = 1,
    val stage: Stage = Stage.QUEUED,
    val message: String = QUEUE_MESSAGE,
    val revision: String? = null,
    val sha256: String? = null,
    val acquire: Boolean = false,
    val inputDigest: String? = null
) {
    enum class Stage(val label: String) {
        QUEUED("Queued"), RUNNING("In progress"), STOPPING("Stopping"),
        CANCELLED("Cancelled"), INTERRUPTED("Interrupted"), FAILED("Failed"),
        BLOCKED("Action needed"), PREPARED("Checkpoint saved"), REVIEW("Review required"),
        COMPLETED("File created")
    }

    data class Original(val uri: String, val label: String) {
        init {
            require(uri.length <= 8192 && uri.startsWith("content://") &&
                uri.substringAfter("content://").substringBefore('/').isNotBlank())
            require(label.isNotBlank() && label.length <= 160)
        }
    }

    /** Unlike a direct authoring job, a retained setup already binds its own
     * objective, exact resources, credentials and evidence. Never mix them. */
    data class Setup(val id: String, val jobId: String, val profile: String, val identity: String, val namespace: String, val revision: String,
                     val targetNamespace: String, val targetJob: String) {
        init {
            require(digest.matches(id) && digest.matches(jobId) && profile in NexusInitialBaselines.profiles)
            require(identity.isNotBlank() && identity.length <= 8192)
            require(namespace.isNotBlank() && namespace.length <= 1024 && digest.matches(revision))
            require(targetNamespace.isNotBlank() && targetNamespace != namespace && targetNamespace.length <= 1024)
            require(targetJob.isNotBlank() && targetJob.length <= 128)
        }

        fun encode(): JSONObject = JSONObject().put("id", id).put("jobId", jobId).put("profile", profile)
            .put("identity", identity).put("namespace", namespace).put("revision", revision)
            .put("targetNamespace", targetNamespace).put("targetJob", targetJob)

        companion object {
            fun read(row: JSONObject) = Setup(row.getString("id"), row.getString("jobId"), row.getString("profile"),
                row.getString("identity"), row.getString("namespace"), row.getString("revision"),
                row.getString("targetNamespace"), row.getString("targetJob"))
        }
    }

    init {
        require(validId(id) && updated >= 0 && attempt in 1 until Long.MAX_VALUE)
        require(profile in NexusInitialBaselines.profiles && message.isNotBlank() && message.length <= 2048)
        require(!acquire || (setup == null && profile.startsWith("E") &&
            stage != Stage.REVIEW && stage != Stage.COMPLETED))
        if (setup == null) {
            require(objective == objective.trim() && objective.length >= 2)
            require(originals.isNotEmpty() && (originals is NexusCreatorInputs.Roster || originals.map { it.uri }.toHashSet().size == originals.size))
            // Fixed independently consented private component experiments
            // keep their 16-step exact study protocol; ordinary evidence
            // intake has no such source-population restriction.
            require(!acquire || originals.size <= NexusCreatorCurriculum.STEPS)
            require(profile != "K06" || originals.size == 1)
        } else {
            require(profile == setup.profile && objective == setup.identity && originals.isEmpty())
        }
        require(inputDigest == null || digest.matches(inputDigest))
        require((sha256 == null) == (revision == null))
        if (revision != null) {
            require(digest.matches(revision) && digest.matches(checkNotNull(sha256)))
            require(stage == Stage.REVIEW || stage == Stage.COMPLETED)
        }
        require(stage != Stage.COMPLETED || revision != null)
    }

    val canCancel get() = stage == Stage.QUEUED || stage == Stage.RUNNING
    val canResume get() = stage in setOf(Stage.FAILED, Stage.BLOCKED, Stage.CANCELLED, Stage.INTERRUPTED, Stage.PREPARED)
    val inFlight get() = canCancel || stage == Stage.STOPPING
    val workName get() = "nexus-creator:$id:$attempt"

    fun start() = when (stage) {
        Stage.QUEUED -> copy(stage = Stage.RUNNING, message = "Checking access and the retained checkpoint…")
        else -> null
    }

    fun progress(text: String) = if (stage == Stage.RUNNING && text.isNotBlank())
        copy(message = text.take(2048)) else this

    fun resume(): NexusCreatorTask {
        require(canResume)
        return copy(stage = Stage.QUEUED, attempt = attempt + 1, message = QUEUE_MESSAGE)
    }

    fun cancel(): NexusCreatorTask = when (stage) {
        Stage.RUNNING -> copy(stage = Stage.STOPPING, message = "Stopping at a safe boundary…")
        Stage.QUEUED -> cancelled()
        else -> this
    }

    private fun cancelled() = copy(stage = Stage.CANCELLED, message = "Cancelled. Any saved work is retained.")

    fun interrupted(): NexusCreatorTask = when (stage) {
        Stage.STOPPING -> cancelled()
        Stage.RUNNING -> copy(stage = Stage.INTERRUPTED, message = "Work stopped before a final receipt. Resume to check the native journal.")
        else -> this
    }

    fun failed(text: String, blocked: Boolean = false): NexusCreatorTask = when {
        stage == Stage.STOPPING -> cancelled()
        canCancel -> copy(stage = if (blocked) Stage.BLOCKED else Stage.FAILED, message = text.take(2048))
        else -> this
    }

    /** Cancellation is cooperative. A native commit that won the race must
     * remain visible; a late progress callback may never supersede its proof. */
    fun resolve(result: JSONObject): NexusCreatorTask {
        require(stage == Stage.RUNNING || stage == Stage.STOPPING)
        val next = when (result.getString("state")) {
            "completed" -> Stage.COMPLETED
            "review" -> Stage.REVIEW
            "blocked" -> Stage.BLOCKED
            "prepared" -> Stage.PREPARED
            "failed" -> Stage.FAILED
            else -> error("Unrecognised native outcome")
        }
        if (stage == Stage.STOPPING && next !in setOf(Stage.REVIEW, Stage.COMPLETED)) return cancelled()
        return copy(stage = next, message = result.getString("message").take(2048),
            revision = result.optionalText("revision"), sha256 = result.optionalText("sha256"))
    }

    /** Reinspection may only confirm a previously reviewed, identical candidate.
     * A stale review isn't authority for a different file at that namespace. */
    fun inspected(receipt: JSONObject): NexusCreatorTask {
        require(stage == Stage.REVIEW && setup != null && revision != null)
        val checked = copy(stage = Stage.RUNNING, revision = null, sha256 = null).resolve(receipt)
        require(checked.stage == Stage.REVIEW || checked.stage == Stage.COMPLETED)
        require(checked.revision == revision && checked.sha256 == sha256)
        return checked
    }

    fun metadata(): JSONObject = JSONObject().put("version", if(inputDigest==null)2 else 3).put("id", id).put("profile", profile)
        .put("acquire", acquire).put("approvalBinding", if (acquire) NexusCreatorFit.binding(this) else null)
        .put("setup", setup?.encode() ?: JSONObject.NULL)
        .put("attempt", attempt).put("stage", stage.name).put("message", message)
        .put("revision", revision).put("sha256", sha256).put("updated", updated)
        .apply { inputDigest?.let{put("inputDigest",it)} }

    fun encode(): JSONObject = metadata().put("objective", objective)
        .put("originals", JSONArray().apply {
            originals.forEach { put(JSONObject().put("uri", it.uri).put("label", it.label)) }
        })

    companion object {
        private const val QUEUE_MESSAGE = "Waiting for Android to start the work and for available storage."
        private val digest = Regex("[a-f0-9]{64}")
        fun validId(id: String) = id.length == 36 && runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
        private fun JSONObject.optionalText(name: String) = if (isNull(name)) null else getString(name)

        fun read(id: String, row: JSONObject, inputs:Pair<String,List<Original>>?=null): NexusCreatorTask {
            require(row.getString("id") == id && row.has("setup"))
            val acquire = when (row.getInt("version")) {
                1 -> { require(!row.has("acquire")); false }
                2,3 -> row.get("acquire") as? Boolean ?: error("Missing explicit learning selection")
                else -> error("Unknown Creator receipt")
            }
            val version=row.getInt("version")
            val inputDigest=if(version==3)row.getString("inputDigest").also{require(digest.matches(it))}else null
            require((version==3)==(inputs!=null))
            val selected=inputs ?: run{
                val items=row.getJSONArray("originals")
                row.getString("objective") to List(items.length()){i->
                    val original=items.getJSONObject(i)
                    Original(original.getString("uri"),original.getString("label"))
                }
            }
            return NexusCreatorTask(id, row.getString("profile"), selected.first, selected.second,
                if (row.isNull("setup")) null else Setup.read(row.getJSONObject("setup")),
                row.getLong("updated"), row.getLong("attempt"), Stage.valueOf(row.getString("stage")),
                row.getString("message"), row.optionalText("revision"), row.optionalText("sha256"), acquire,inputDigest).also {
                if (acquire) require(row.getString("approvalBinding") == NexusCreatorFit.binding(it))
                else require(!row.has("approvalBinding"))
            }
        }
    }
}
