package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/**
 * Author the native E07 task from the four *selected* plain-text studies.
 * No document may specify a graph, selector, grant, label mapping or path.
 * This intentionally has no signer, checkpoint access or runtime entry.
 */
internal object NexusWritingIntake {
    private val p = NexusCorpusProtocol
    const val ASSET = "asterion/writing-graphs-v1.json"
    private const val TEMPLATE = "120e63bf467416d753f183e6a82e13186396c00f5b4bf358a3bbaa372275cf1d"
    private const val STEPS = 28
    private const val SLICE = 4
    private const val EXTENT = 256
    const val MAX_ORIGINAL = 4 * 3 * EXTENT
    private val studies = listOf("language", "narrative", "continuity", "revision")
    private val labels = listOf("entailed", "contradicted", "unknown")

    data class Pin(val job: String, val hashes: List<String>, val records: Int, val binding: String,
                   val maximumStorageBytes: Long = NexusCreatorSpans.LEGACY_BYTES,
                   val graph:NexusWritingGraphProfiles=NexusWritingGraphProfiles.LEGACY)

    private fun valid(condition: Boolean, reason: String) {
        if (!condition) throw NexusCreatorWriting.Invalid(reason)
    }

    private fun textAllowed(text: String): Boolean = text.isNotBlank() && text.none {
        it.isISOControl() || it == '\uFEFF' || it in '\u202a'..'\u202e' ||
            it in '\u2066'..'\u2069' || it == '\u061c' || it == '\u200e' || it == '\u200f'
    }

    fun boundary(text: String) {
        val raw = p.utf8(text)
        valid(text.length <= 2048 && raw.size <= 2048 && textAllowed(text) &&
            text.trim() == text && raw.toString(Charsets.UTF_8) == text,
            "Enter a limitation in one line, up to 2,048 UTF-8 bytes, without surrounding spaces or controls.")
    }

    private fun decode(role: String, raw: ByteArray): String {
        valid(raw.size in 1..MAX_ORIGINAL, "Check the $role study size and record count.")
        val text = raw.toString(Charsets.UTF_8)
        valid(p.utf8(text).contentEquals(raw), "The $role original must be exact UTF-8.")
        return text
    }

    private fun lines(role: String, text: String, narrative: Boolean = false): List<List<String>> {
        // Split fields for acquisition only. The retained study is always the
        // exact original including CRLF, accents and any final newline.
        val fields = text.replace("\r\n", "\n").removeSuffix("\n").split('\n')
        val width = when { role=="language"->2; narrative&&role=="narrative"->4; else->3 }
        valid(fields.size in width..4 * width && fields.size % width == 0,
            "Use 1 to 4 records in $role, each with $width lines.")
        fields.forEachIndexed { index, value ->
            valid(textAllowed(value) && p.utf8(value).size <= EXTENT - 2,
                "Check $role line ${index + 1}: no blanks, BOM or control characters; 254 UTF-8 bytes maximum.")
        }
        return fields.chunked(width)
    }

    private fun field(values: List<Int>, target: Boolean = false) =
        JSONObject().put("shape", JSONArray(listOf(1, EXTENT)))
            .put("dtype", if (target) "f32le" else "int32")
            .put("values", JSONArray(List(EXTENT) { i -> values.getOrNull(i) ?: if (target) -100 else 0 }))

    private fun bytes(value: String) = p.utf8(value).map { (it.toInt() and 255) + 8 }

    /** Complete teacher forcing, not next-byte component study. Every
     * supervised target is an observed field; truth is never guessed. */
    private fun pages(records: List<List<List<String>>>, hashes: List<String>, validateOnly: Boolean = false,
                      narrative: Boolean = false): JSONArray {
        val samples = JSONArray()
        fun emit(i: Int, role: Int, roots: List<Int>, answer: String, vararg context: Pair<String, String>, partialTarget:Boolean=false) {
            valid(context.none { it.second == answer },
                "Record ${i + 1} repeats the answer in its input. Use a distinct observed answer.")
            if (role == 6) valid(answer in labels,
                "Continuity record ${i + 1} needs exactly entailed, contradicted or unknown.")
            if (validateOnly) return
            val fields = JSONObject()
            for ((name, value) in context) fields.put(name, field(listOf(1) + bytes(value) + 2))
            if (role == 6) {
                val truth = labels.indexOf(answer)
                fields.put("truth", JSONObject().put("shape", JSONArray(listOf(1)))
                    .put("dtype", "f32le").put("values", JSONArray(listOf(truth))))
            } else {
                val output = bytes(answer)
                fields.put("tokens", field(listOf(1) + output))
                    // A source-derived partial parser has no observed
                    // claim roster, modality or speaker. Mask them rather
                    // than training a fake empty list, invented fact or EOS.
                    .put("targets", field(if(partialTarget)output else output + 2, target = true))
            }
            samples.put(JSONObject().put("stage", "stage-$role")
                .put("evidence", JSONArray(roots.map { hashes[it] }.sorted())).put("fields", fields))
        }
        for (role in 0..6) for (i in records.first().indices) {
            val language = records[0][i]
            val plan = records[1][i]
            val witness = records[2][i]
            val edit = records[3][i]
            when (role) {
                0 -> emit(i, role, listOf(1), plan[1], "brief_tokens" to plan[0])
                1 -> emit(i, role, listOf(1), plan[2], "brief_tokens" to plan[0], "prior_plan" to plan[1])
                2 -> emit(i, role, listOf(0, 1), language[1],
                    "brief_tokens" to language[0], "plan_tokens" to plan[2])
                3 -> emit(i, role, listOf(1, 3), edit[1], "brief_tokens" to plan[0], "source_text" to edit[0])
                4 -> emit(i, role, listOf(1, 2, 3), edit[2], "brief_tokens" to plan[0],
                    "source_text" to edit[1], "conflict" to witness[0])
                5 -> emit(i, role, listOf(0, 1), if(narrative)plan[3] else plan[2],
                    "source_text" to language[1], partialTarget=narrative)
                6 -> emit(i, role, listOf(1, 2), witness[2], "brief_tokens" to witness[0],
                    "plan_tokens" to plan[2], "statement_tokens" to witness[1])
            }
        }
        return samples
    }

    /** Transpose owner-entered examples into the existing four document
     * roles. No generated answer, authority, job, sample tensor or grant.
     * The saved bytes still go through inspect() and normal authorization. */
    fun authored(examples: List<List<String>>): List<String> {
        valid(examples.size in 1..4, "Write one to four aligned examples.")
        val widths = studies.map { if (it == "language") 2 else 3 }
        examples.forEachIndexed { index, fields ->
            valid(fields.size == widths.sum(), "Complete every field in example ${index + 1}.")
            fields.forEachIndexed { field, value ->
                valid(value.length <= EXTENT - 2 && textAllowed(value) && p.utf8(value).size <= EXTENT - 2 &&
                    p.utf8(value).toString(Charsets.UTF_8) == value,
                    "Example ${index + 1}, field ${field + 1}: enter one nonblank line of at most 254 UTF-8 bytes.")
            }
        }
        val texts = studies.indices.map { role ->
            val start = widths.take(role).sum()
            examples.flatMap { it.subList(start, start + widths[role]) }.joinToString("\n")
        }
        val hashes = texts.map { p.digest(it) }
        valid(hashes.distinct().size == studies.size, "Each role must be a different original.")
        val records = studies.mapIndexed { i, role -> lines(role, decode(role, p.utf8(texts[i]))) }
        pages(records, hashes, validateOnly = true)
        return texts
    }

    /** No private text or URI goes into the public job identity. A fresh
     * approval of the same role assignment reopens only that journal. */
    private fun pin(refs: List<String>, hashes: List<String>, boundaries: String, count: Int, maximum:Long,graph:NexusWritingGraphProfiles): Pin {
        NexusCreatorSpans.range(maximum)
        val selected = JSONArray()
        for (i in studies.indices) selected.put(JSONObject().put("role", studies[i])
            .put("reference", p.digest(refs[i])).put("sha256", hashes[i]))
        val binding = p.digest(JSONObject().put("protocol", "nexus.writing.local-evidence/1")
            .put("profile", "E07").put("selections", selected).put("template", graph.fullSha)
            .put("boundaries", boundaries).put("records", count)
            .put("steps", STEPS).put("checkpoint", SLICE).put("maximumStorageBytes", maximum)
            .put("scope", "unsealed-private-construction-and-study-retention"))
        val id = ByteArray(16) { i -> binding.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        id[6] = ((id[6].toInt() and 15) or 64).toByte()
        id[8] = ((id[8].toInt() and 63) or 128).toByte()
        val uuid = ByteBuffer.wrap(id).run { UUID(long, long) }
        return Pin(uuid.toString(), hashes, count, binding,maximum,graph)
    }

    private data class Bank(val pin: Pin, val texts: List<String>, val samples: JSONArray)

    private fun open(refs: List<String>, raw: List<ByteArray>, boundaries: String, maximum:Long,graph:NexusWritingGraphProfiles): Bank {
        boundary(boundaries)
        valid(refs.size == 4 && raw.size == 4 && refs.distinct().size == 4, "Choose four different originals.")
        val texts = studies.mapIndexed { i, role -> decode(role, raw[i]) }
        val hashes = texts.map { p.digest(it) }
        valid(hashes.distinct().size == 4, "Two roles have the same original. Choose distinct studies.")
        // The extra exact masked-span field is private to a versioned
        // source-derived lesson. The old manual and V1 course wire is
        // unchanged, including outstanding signed continuations.
        val narrative=boundaries.startsWith(NexusWritingNarrativeLesson.BOUNDARY)
        val records = studies.mapIndexed { i, role -> lines(role, texts[i],narrative) }
        valid(records.map { it.size }.distinct().size == 1, "The four originals need the same number of records.")
        if(narrative)for(i in records[0].indices)require(records[1][i][3]==NexusWritingNarrativeLesson.parserPrefix(records[0][i][1]))
        return Bank(pin(refs, hashes, boundaries, records[0].size,maximum,graph), texts, pages(records, hashes,narrative=narrative))
    }

    fun inspect(refs: List<String>, raw: List<ByteArray>, boundaries: String,
                maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES,graph:NexusWritingGraphProfiles=NexusWritingGraphProfiles.LEGACY): Pin =
        open(refs, raw, boundaries,maximumStorageBytes,graph).pin

    fun requireSame(pin: Pin, raw: List<ByteArray>) {
        valid(raw.size == 4 && raw.mapIndexed { i, bytes -> p.digest(decode(studies[i], bytes)) } == pin.hashes,
            "An original has changed. Inspect the new selection before starting a separate run.")
    }

    fun request(asset: ByteArray, refs: List<String>, raw: List<ByteArray>, boundaries: String, approved: Pin): JSONObject {
        val bank = open(refs, raw, boundaries,approved.maximumStorageBytes,approved.graph)
        valid(bank.pin == approved, "The approved inputs changed. Inspect them again.")
        require(p.hex(MessageDigest.getInstance("SHA-256").digest(asset)) == approved.graph.fullSha&&asset.size==approved.graph.fullBytes)
        val template = JSONObject(asset.toString(Charsets.UTF_8))
        val architecture = template.getJSONObject("architecture")
        val content = JSONObject().apply { studies.forEachIndexed { i, role -> put(role, bank.texts[i]) } }
        val initial = JSONObject().put("studies", content).put("declaredBoundaries", JSONArray(listOf(boundaries)))
        architecture.getJSONObject("source").put("approvalBinding", approved.binding)
            .put("ownedAssets", JSONObject().put("tokenizer", JSONObject().put("merges", JSONArray()))
                .put("initialWriting", initial))
        val plan = JSONObject().put("steps", STEPS).put("checkpoint_every", SLICE)
            .put("seed", approved.binding.take(12).toLong(16)).put("learning_rate", 0.001)
            .put("weight_decay", 0.01).put("gradient_clip", 1).put("maximum_sample_bytes", 1 shl 20)
            .put("device", "cpu").put("stages", template.getJSONArray("stages"))
        val authority = JSONObject().put("partition", "construction").put("learningAllowed", true)
            .put("sealedTruth", false).put("originals", JSONArray(approved.hashes))
            .put("maximumStorageBytes",approved.maximumStorageBytes)
        // V1 is only an in-process container. The signer pages and reopens
        // every observation, then sends the resulting V2 manifest to Files.
        return JSONObject().put("schema", "asterion.initial-native-acquisition/1")
            .put("job", approved.job).put("profile", "E07").put("authority", authority)
            .put("proposal", JSONObject().put("architecture", architecture).put("acquisition", plan))
            .put("samples", bank.samples)
    }
}
