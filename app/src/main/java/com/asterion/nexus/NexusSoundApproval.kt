package com.asterion.nexus

import com.asterion.nexus.NexusSoundIntake.Event
import com.asterion.nexus.NexusSoundIntake.Guide
import com.asterion.nexus.NexusSoundIntake.Role
import com.asterion.nexus.NexusSoundIntake.Study
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.security.MessageDigest

/** The sheet supplies only human-observed labels and a construction grant.
 * Never accept a key as trusted merely because it appears on the sheet.
 * Held-out entries are commitments, never files, annotations or examples. */
internal class NexusSoundApproval private constructor(
    val scopeSha: String, val sheetSha: String, val boundaries: String,
    val start: Long, val end: Long, private val rows: List<Row>, val heldOut: Set<String>,
    val maximumStorageBytes: Long
) {
    private data class Row(val role: Role, val sha: String, val receipt: String, val guide: Guide?, val event: Event?)
    data class Source(val reference: String, val bytes: ByteArray)

    fun current(now: Long) = now >= start && now < end

    fun expectedRecordings() = rows.map { it.role.title to it.sha }

    /** Picker order cannot silently move an observation to another role. */
    fun ordered(inputs: List<Source>): List<Study> {
        require(inputs.size == rows.size && inputs.map { it.reference }.distinct().size == rows.size)
        val bySha = inputs.associateBy { require(it.bytes.size == NexusSoundIntake.WAVE_BYTES); sha(it.bytes) }
        require(bySha.size == rows.size)
        return rows.map { row ->
            val input = requireNotNull(bySha[row.sha]) { "An approved Sound original is missing or changed." }
            Study(row.role, input.reference, input.bytes, row.sha, row.receipt, row.guide, row.event)
        }
    }

    companion object {
        const val MAX_BYTES = 64 * 1024
        private val p = NexusCorpusProtocol
        private val provenance = setOf("sha256", "source", "identity", "work", "lineage", "rightsReceipt")
        private fun sha(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        private fun JSONObject.exact(names: Set<String>) = require(keys().asSequence().toSet() == names)
        private fun digestPin(s: String) = s.also { require(p.sha.matches(it) && it.any { c -> c != '0' }) }
        private fun JSONObject.pin(key: String) = digestPin(get(key) as String)
        private fun JSONObject.integer(key: String): Long {
            val value = get(key)
            require(value is Int || value is Long)
            return (value as Number).toLong().also { require(it in 0..9007199254740991L) }
        }

        // Bound nesting before recursive parsing. A compact, duplicate-free
        // JSON string is required; those exact bytes are signed, not a rewrite.
        private fun document(text: String): JSONObject {
            var depth = 0
            var quoted = false
            var escaped = false
            for (c in text) when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                c == '"' -> quoted = !quoted
                quoted -> Unit
                c == '[' || c == '{' -> require(++depth <= 8)
                c == ']' || c == '}' -> require(--depth >= 0)
            }
            require(!quoted && depth == 0 && Json.parseToJsonElement(text).toString() == text)
            return JSONObject(text)
        }

        fun read(bytes: ByteArray, independentOwnerPin: String, now: Long): NexusSoundApproval {
            require(bytes.size in 1..MAX_BYTES)
            val text = bytes.toString(Charsets.UTF_8)
            require(p.utf8(text).contentEquals(bytes))
            val envelope = document(text)
            envelope.exact(setOf("schema", "signed", "ownerSpkiHex", "signatureDerHex"))
            require(envelope.get("schema") == "nexus.initial-sound-approval/1")
            val key = envelope.get("ownerSpkiHex") as String
            val signed = envelope.get("signed") as String
            val signature = envelope.get("signatureDerHex") as String
            require(key.length == 182 && key.startsWith("3059301306072a8648ce3d020106082a8648ce3d03010703420004"))
            require(signature.length in 16..144 && NexusFirstPlan.verify(key, signature, signed) == digestPin(independentOwnerPin))
            val q = document(signed)
            q.exact(setOf("schema", "profile", "ownerSpkiPin", "scope", "template", "selection", "heldOut",
                "boundaries", "notBeforeUtcMs", "expiresAtUtcMs", "steps", "checkpoint", "maximumStorageBytes"))
            require(q.get("schema") == "nexus.initial-sound-selection/1" && q.get("profile") == "E05" &&
                q.get("scope") == "unsealed-private-construction-and-study-retention" &&
                q.pin("ownerSpkiPin") == independentOwnerPin && q.pin("template") == NexusSoundIntake.TEMPLATE &&
                q.integer("steps") == NexusSoundIntake.STEPS.toLong() &&
                q.integer("checkpoint") == NexusSoundIntake.SLICE.toLong())
            val maximum = NexusCreatorSpans.scopeMaximum(q)
            val start = q.integer("notBeforeUtcMs")
            val end = q.integer("expiresAtUtcMs")
            require(start > 0 && now >= start && now < end)
            val entries = q.getJSONArray("selection")
            val held = q.getJSONArray("heldOut")
            require(entries.length() == 6 && held.length() <= 128)
            val train = mutableSetOf<String>()
            val excluded = mutableSetOf<String>()
            fun roots(row: JSONObject, into: MutableSet<String>): String {
                val sha = row.pin("sha256")
                val parents = row.getJSONArray("lineage")
                require(parents.length() <= 32)
                val lineage = (0 until parents.length()).map { digestPin(parents.get(it) as String) }
                require(sha !in lineage && lineage.distinct().size == lineage.size)
                into.addAll(lineage)
                into.addAll(listOf(sha, row.pin("source"), row.pin("identity"), row.pin("work")))
                row.pin("rightsReceipt")
                return sha
            }
            val rows = Role.entries.map { role ->
                val row = entries.getJSONObject(role.ordinal)
                val keys = provenance + "role" + if (role == Role.TIMBRE) emptySet() else setOf("brief", "scoreOrForm")
                row.exact(if (role == Role.NON_MUSICAL) keys + "nativeConstruction" else keys)
                require(row.get("role") == role.title)
                val sha = roots(row, train)
                val guide = if (role == Role.TIMBRE) null else Guide(sha, row.get("brief") as String,
                    row.get("scoreOrForm") as String)
                val event = if (role == Role.NON_MUSICAL) row.getJSONObject("nativeConstruction").let {
                    it.exact(setOf("name", "onsetFrame", "endFrameExclusive"))
                    fun frame(key: String) = it.integer(key).also { n -> require(n <= NexusSoundIntake.FRAMES) }.toInt()
                    Event(it.get("name") as String, frame("onsetFrame"), frame("endFrameExclusive"))
                } else null
                Row(role, sha, row.pin("rightsReceipt"), guide, event)
            }
            val protected = (0 until held.length()).map {
                val row = held.getJSONObject(it)
                row.exact(provenance)
                roots(row, excluded)
            }
            require(rows.map { it.sha }.distinct().size == rows.size && protected.distinct().size == protected.size &&
                train.none { it in excluded }) { "Study and held-out source, work, identity or lineage overlap." }
            return NexusSoundApproval(p.digest(signed), sha(bytes), q.get("boundaries") as String,
                start, end, rows, protected.toSet(), maximum)
        }
    }
}
