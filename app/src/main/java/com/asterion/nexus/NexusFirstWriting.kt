package com.asterion.nexus

import org.json.JSONObject
import java.util.UUID

/** E07's full, ordered writing curriculum. These UI checks are in addition
 * to the signed journal and native rechecks, never a new evidence path. */
internal object NexusFirstWriting {
    const val STEPS = NexusGenesisWriting.STEPS
    const val SLICE = NexusGenesisWriting.SLICE
    const val BOUNDARY_BYTES = 2048
    enum class Role(val title: String, val lines: String) {
        LANGUAGE("Language", "Brief • finished text"),
        NARRATIVE("Narrative", "Brief • draft plan • revised plan"),
        CONTINUITY("Continuity", "Premise • statement • one label: entailed, contradicted or unknown"),
        REVISION("Revision", "Draft text • edited text • repair addressing the premise")
    }

    private val p = NexusCorpusProtocol
    private fun sha(value: String) = p.sha.matches(value) && value.any { it != '0' }
    fun validLimits(text: String) = try {
        NexusWritingIntake.boundary(text.trim())
        true
    } catch (_: NexusCreatorWriting.Invalid) { false }

    data class Source(val job: String, val hashes: List<String>, val records: Int, val binding: String) {
        init {
            require(p.uuid.matches(job) && UUID.fromString(job).run { version() == 4 && variant() == 2 })
            require(hashes.size == Role.entries.size && hashes.distinct() == hashes && hashes.all(::sha) &&
                records>0 && sha(binding))
        }
    }

    data class Progress(val job: String, val request: String, val checkpoint: String,
                        val step: Int, val complete: Boolean, val productionSourceBound: Boolean) {
        fun candidate() = if (complete && productionSourceBound)
            NexusGenesisJobs.Candidate(job, "E07", request, checkpoint, step) else null
    }

    /** No training or extra checkpoint is authorized by a status object.
     * A returned slice and a second independent status read must agree. */
    fun read(source: Source, row: JSONObject, previous: Progress? = null): Progress {
        require(row.get("job") == source.job && row.get("profile") == "E07" &&
            row.get("approvalBinding") == source.binding && row.get("packageCreated") == false &&
            row.get("accepted") == false)
        val steps = NexusNativeTaskOptions.positiveInteger(row,"steps")
        val step = NexusNativeTaskOptions.positiveInteger(row,"step")
        require(steps == NexusWritingIntake.courseSteps(source.records).toLong() && step <= steps && step % SLICE == 0L)
        val complete = row.get("complete") as Boolean
        val bound = row.get("productionSourceBound") as Boolean
        val request = row.get("requestSha256") as String
        val checkpoint = row.get("checkpointSha256") as String
        require(complete == (step == steps) && (!bound || complete) && sha(request) && sha(checkpoint))
        if (previous != null) {
            require(previous.job == source.job && previous.request == request && !previous.complete &&
                step > previous.step && previous.checkpoint != checkpoint)
        }
        return Progress(source.job, request, checkpoint, step.toInt(), complete, bound)
    }
}
