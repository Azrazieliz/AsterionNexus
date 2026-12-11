package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject

/** One frozen pure operation on an exact preserved edition. Deliberately no
 * journal, edit key, acquisition, publication, evaluator or learning capability. */
internal object NexusBaselineBenchmark {
    private val P = NexusCorpusProtocol
    private val B = NexusInitialBaselines
    private const val SCHEMA = "nexus.initial-benchmark-case/1"
    private val fields = setOf("schema", "manifestSha256", "source", "operation", "inputs", "seed")
    data class Trial(val manifest: String, val original: NexusInitialBaselines.Original, val operation: String,
                     val mechanism: String, val seed: String, val canonicalCase: String) {
        val caseHash = P.digest(canonicalCase)
    }

    fun template(cohort: NexusInitialBaselines.Collection, original: NexusInitialBaselines.Original, operation: String): String {
        require(original in cohort.files && operation in original.operations)
        return JSONObject().put("schema", SCHEMA).put("manifestSha256", cohort.plan.expected)
            .put("source", original.pin).put("operation", operation).put("inputs", JSONObject())
            .put("seed", P.digest(original.sha + ":" + operation)).toString(2)
    }

    fun select(cohort: NexusInitialBaselines.Collection, document: JSONObject): Trial {
        require(document.keys().asSequence().toSet() == fields && document.get("schema") == SCHEMA &&
            document.get("manifestSha256") == cohort.plan.expected) { "Use a case made for these exact sixteen editions." }
        val source = document.getJSONObject("source")
        val original = requireNotNull(cohort.files.singleOrNull { P.same(it.pin, source) }) { "The case names a different revision." }
        val operation = P.text(document, "operation", 4096)
        val mechanism = requireNotNull(original.operations[operation]) { "Not a verified initial operation." }
        val seed = P.text(document, "seed")
        require(P.sha.matches(seed) && !document.isNull("inputs")) { "Supply frozen inputs and a 32-byte lowercase hex seed." }
        val canonical = P.canonical(document)
        require(P.utf8(canonical).size <= 1024 * 1024) { "The benchmark case exceeds one MiB." }
        return Trial(cohort.plan.expected, original, operation, mechanism, seed, canonical)
    }

    // Inspect only host-owned counters and authority. The potentially large
    // native result is never expanded into a second object tree or exported.
    private fun counters(reader: JsonReader, names: Set<String>): JSONObject {
        reader.beginObject()
        val out = JSONObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            if (field in names) {
                require(!out.has(field) && reader.peek() == JsonToken.NUMBER)
                val n = reader.nextString().toLong()
                require(n >= 0L)
                out.put(field, n)
            } else reader.skipValue()
        }
        reader.endObject()
        require(out.length() == names.size)
        return out
    }

    private fun measured(raw: String, trial: Trial, limits: JSONObject): JSONObject {
        val actual = JSONObject()
        JsonReader(raw.reader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                require(!actual.has(field))
                when (field) {
                    "namespace", "revision", "mechanism" -> actual.put(field, reader.nextString())
                    "validatedPure", "acquisitionGranted" -> actual.put(field, reader.nextBoolean())
                    "result" -> {
                        require(reader.peek() != JsonToken.NULL)
                        reader.skipValue()
                        actual.put("hasResult", true)
                    }
                    "dependencies" -> {
                        reader.beginArray()
                        require(!reader.hasNext()) { "Use a standalone initial case. Foreign retention needs separate authority." }
                        reader.endArray()
                        actual.put(field, 0)
                    }
                    "receipt" -> actual.put(field, counters(reader, setOf("fuel", "hostWork", "readBytes")))
                    "budget" -> actual.put(field, counters(reader, setOf("work", "readBytes", "outputBytes", "branches")))
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
        val source = trial.original.pin
        require(actual.get("hasResult") == true && actual.get("validatedPure") == true &&
            actual.get("acquisitionGranted") == false && actual.getInt("dependencies") == 0 &&
            actual.get("namespace") == source.get("namespace") && actual.get("revision") == source.get("revision") &&
            actual.get("mechanism") == trial.mechanism) { "The result did not come from the frozen pure mechanism." }
        val budget = actual.getJSONObject("budget")
        val receipt = actual.getJSONObject("receipt")
        require(budget.getLong("work") in 1L..limits.getLong("work") &&
            budget.getLong("readBytes") <= limits.getLong("read_bytes") &&
            budget.getLong("outputBytes") in 1L..limits.getLong("output_bytes") &&
            budget.getLong("branches") <= limits.getLong("branches") &&
            receipt.getLong("fuel") <= limits.getLong("work") - receipt.getLong("hostWork"))
        return JSONObject().put("budget", budget).put("receipt", receipt)
    }

    fun measure(c: Context, cohort: NexusInitialBaselines.Collection, trial: Trial,
                signal: CancellationSignal): JSONObject {
        val checked = select(cohort, NexusBaselineDocuments.parse(trial.canonicalCase))
        require(checked == trial && NexusBenchmarkArchive.reopen(c, cohort, trial, signal) == null) {
            "This case is already preserved. Reopen it instead."
        }
        val original = trial.original
        val row = original.pin
        val available = NexusBenchmarkArchive.remaining(c, cohort) - P.utf8(trial.canonicalCase).size - 65556L
        val limits = NexusNativeTaskOptions.sessionBudget(cohort.plan.owner)
        val output = minOf(available, limits.getLong("output_bytes"), Runtime.getRuntime().maxMemory() / 16L)
        require(output >= 4096) { "Not enough private space or output allowance for this case." }
        limits.put("output_bytes", output)
        val evidence = B.opening(c, cohort.plan, original.file, row, true, signal) { runtime ->
            val cap = JSONObject(runtime.request(JSONObject().put("method", "capabilities").toString()))
            require(cap.get("protocol") == "asterion.native/1" && cap.get("authority") == "Authorized" &&
                cap.get("compute") == true && cap.get("edit") == false && cap.get("tasks") == false &&
                cap.get("preservedBaselineSha256") == original.sha &&
                listOf("namespace", "revision", "profile").all { cap.get(it) == row.get(it) })
            val manifest = JSONObject(runtime.request(JSONObject().put("method", "nativeQuery")
                .put("operation", "manifestMetadata").put("namespace", row.get("namespace"))
                .put("revision", row.get("revision")).put("manifestChunk", row.get("manifestChunk")).toString()))
            require(manifest.get("complete") == true &&
                listOf("namespace", "revision", "profile", "manifestChunk").all { manifest.get(it) == row.get(it) })
            val exports = manifest.getJSONObject("exports")
            val selector = if (exports.has(trial.operation)) {
                require(exports.getJSONObject(trial.operation).get("object") == trial.mechanism)
                trial.operation
            } else trial.mechanism
            val request = JSONObject().put("method", "nativeInvoke").put("operation", selector)
                .put("namespace", row.get("namespace")).put("revision", row.get("revision"))
                .put("inputs", NexusBaselineDocuments.parse(trial.canonicalCase).get("inputs"))
                .put("seed", trial.seed).put("budget", limits).toString()
            signal.throwIfCanceled()
            val start = SystemClock.elapsedRealtimeNanos()
            val raw = runtime.request(request)
            val elapsed = SystemClock.elapsedRealtimeNanos() - start
            signal.throwIfCanceled()
            require(elapsed >= 0 && raw.length.toLong() <= output)
            val response = P.utf8(raw)
            require(response.size.toLong() <= output)
            val observed = measured(raw, trial, limits)
                .put("manifestSha256", cohort.plan.expected).put("caseSha256", trial.caseHash)
                .put("source", row).put("operation", trial.operation).put("mechanism", trial.mechanism)
                .put("requestSha256", P.digest(request)).put("seed", trial.seed).put("limits", limits)
                .put("elapsedNanos", elapsed).put("clock", "elapsedRealtimeNanos: one nativeInvoke request")
                .put("authority", "local host integrity only").put("qualityAccepted", false)
                .put("trainingAuthorized", false).put("promoted", false)
            observed to response
        }
        signal.throwIfCanceled()
        return NexusBenchmarkArchive.retain(c, cohort, trial, evidence.first, evidence.second, signal)
    }
}
