package com.asterion.nexus

import org.json.JSONObject

/** Presentation counters, not a capability. Construct only after reopening the
 * device-signed envelope and rehashing its private case and response. No raw
 * inputs, examples, result, appeal to quality or owner grants survive here. */
internal class NexusBenchmarkReadback private constructor(
    val profile: String, val namespace: String, val revision: String, val fileSha: String,
    val operation: String, val mechanism: String, val caseHash: String,
    val seed: String, val inputsHash: String, val limitsHash: String, val policyHash: String?,
    val nanos: Long, val requestWork: Long, val workLimit: Long,
    val fuel: Long, val hostWork: Long, val invocationReads: Long, val requestReads: Long,
    val responseBytes: Long
) {
    val invocationWork get() = fuel + hostWork

    /** Same edition + altered seed is a different trial, not an improvement.
     * Even a match compares request costs only, not model quality or ancestry. */
    fun mismatch(other: NexusBenchmarkReadback): String? = when {
        namespace != other.namespace || profile != other.profile -> "Different owner or role"
        operation != other.operation || mechanism != other.mechanism -> "Different operation or mechanism"
        seed != other.seed -> "Different seeds"
        inputsHash != other.inputsHash -> "Different frozen inputs"
        limitsHash != other.limitsHash -> "Different request limits"
        policyHash == null || other.policyHash == null -> "Opening policy wasn’t recorded"
        policyHash != other.policyHash -> "Different resource or acceleration grants"
        revision == other.revision || fileSha == other.fileSha -> "Choose a different revision of this same role"
        else -> null
    }

    companion object {
        const val CLOCK = "elapsedRealtimeNanos: one nativeInvoke request"
        private val p = NexusCorpusProtocol
        private val dimensions = setOf("work", "read_bytes", "output_bytes", "memory_bytes", "depth", "branches")

        private fun JSONObject.count(key: String): Long {
            val value = get(key)
            require(value is Int || value is Long)
            return (value as Number).toLong().also { require(it >= 0L) }
        }

        /** The native opening may bound scratch below the selected ceiling.
         * Capture the actual grant after configuration, never the path, trust
         * roots, qualifications or grant documents in the saved metrics. */
        fun openingPolicy(options: JSONObject, owner: NexusNativeTaskOptions.Admission): String {
            val scratch = if (options.has("inferenceScratch")) {
                val grant = options.getJSONObject("inferenceScratch")
                JSONObject().put("maximumStorageBytes", grant.count("maximumStorageBytes"))
                    .put("maximumWriteBytes", grant.count("maximumWriteBytes"))
            } else JSONObject.NULL
            val acceleration = if (options.has("accelerationQualifications"))
                p.digest(options.getJSONObject("accelerationQualifications")) else JSONObject.NULL
            return p.digest(JSONObject().put("schema","nexus.first-benchmark-opening/1")
                .put("budget", options.getJSONObject("budget")).put("resources", owner.resources)
                .put("scratch", scratch).put("acceleratorGrant", acceleration))
        }

        /** In native_wire the outer budget is the observed whole-request
         * receipt; native_invocation's fuel + hostWork is the invocation only.
         * The ceilings are in limits and are neither of these counters. */
        fun checkCounters(budget: JSONObject, receipt: JSONObject, limits: JSONObject) {
            require(limits.keys().asSequence().toSet() == dimensions && dimensions.all { limits.count(it) > 0L })
            val work = budget.count("work")
            val reads = budget.count("readBytes")
            require(work in 1L..limits.count("work") && reads <= limits.count("read_bytes") &&
                budget.count("outputBytes") in 1L..limits.count("output_bytes") &&
                budget.count("branches") <= limits.count("branches") &&
                receipt.count("fuel") <= work - receipt.count("hostWork") &&
                receipt.count("readBytes") <= reads) { "Inconsistent measured invocation counters." }
        }

        fun from(trial: NexusBaselineBenchmark.Trial, body: JSONObject): NexusBenchmarkReadback {
            val pin = trial.original.pin
            require(body.get("clock") == CLOCK && body.get("authority") == "local host integrity only" &&
                body.get("manifestSha256") == trial.manifest && body.get("caseSha256") == trial.caseHash &&
                body.get("operation") == trial.operation && body.get("mechanism") == trial.mechanism &&
                body.get("seed") == trial.seed && p.same(body.getJSONObject("source"), pin) &&
                body.get("qualityAccepted") == false && body.get("trainingAuthorized") == false &&
                body.get("promoted") == false && p.sha.matches(body.getString("requestSha256")) &&
                p.sha.matches(body.getString("responseSha256")))
            val budget = body.getJSONObject("budget")
            val receipt = body.getJSONObject("receipt")
            val limits = body.getJSONObject("limits")
            checkCounters(budget, receipt, limits)
            val bytes = body.count("responseBytes")
            require(bytes in 1L..limits.count("output_bytes"))
            val policy = if (body.has("openingPolicySha256"))
                (body.get("openingPolicySha256") as String).also { require(p.sha.matches(it)) } else null
            return NexusBenchmarkReadback(trial.original.profile, pin.getString("namespace"),
                pin.getString("revision"), trial.original.sha, trial.operation, trial.mechanism,
                trial.caseHash, trial.seed, trial.inputsHash, p.digest(limits), policy,
                body.count("elapsedNanos"), budget.count("work"), limits.count("work"),
                receipt.count("fuel"), receipt.count("hostWork"), receipt.count("readBytes"),
                budget.count("readBytes"), bytes)
        }
    }
}
