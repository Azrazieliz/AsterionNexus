package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONObject

/** The separately supplied owner fingerprint, not a key in the selected
 * sheet, identifies the approver. No prior-file, observer or issuance grant. */
internal class NexusCreatorApproval private constructor(
    val scopeSha: String, val sheetSha: String, val limits: String, val start: Long, val end: Long,
    val roots: Map<String, String>, val lessons: Map<String, String>, val heldCount: Int,
    val maximumStorageBytes: Long, val graph:NexusCreatorIntake.Graph, val checkpoint:Int,
    // Keep the signed parent, work and identity pins as exclusions. They
    // are not additional training roots or a grant to open held examples.
    val teachingLineage: Set<String>, val heldLineage: Set<String>
) {
    fun current(now: Long) = now >= start && now < end

    companion object {
        const val MAX_BYTES = 256 * 1024
        private val p = NexusCorpusProtocol
        private val metadata = setOf("sha256", "source", "identity", "work", "lineage", "rightsReceipt")
        private fun JSONObject.exact(names: Set<String>) = require(keys().asSequence().toSet() == names)
        private fun pin(s: String) = s.also { require(p.sha.matches(it) && it.any { c -> c != '0' }) }
        private fun JSONObject.digest(name: String) = pin(get(name) as String)

        // Bound nesting before either JSON parser. Compact re-encoding also
        // rejects duplicate fields and nonliteral spelling of signed strings.
        internal fun document(raw: String): JSONObject {
            var depth = 0
            var quoted = false
            var escaped = false
            for (c in raw) when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                c == '"' -> quoted = !quoted
                quoted -> Unit
                c == '[' || c == '{' -> require(++depth <= 16)
                c == ']' || c == '}' -> require(--depth >= 0)
            }
            require(!quoted && depth == 0 && Json.parseToJsonElement(raw).toString() == raw)
            return JSONObject(raw)
        }

        fun read(bytes: ByteArray, independentOwnerPin: String, now: Long, maximumBytes:Int=MAX_BYTES): NexusCreatorApproval {
            require(maximumBytes>0&&bytes.size in 1..maximumBytes)
            val text = bytes.toString(Charsets.UTF_8)
            require(p.utf8(text).contentEquals(bytes))
            val envelope = document(text)
            envelope.exact(setOf("schema", "signed", "ownerSpkiHex", "signatureDerHex"))
            require(envelope.get("schema") == "nexus.initial-creator-approval/1")
            val spki = envelope.get("ownerSpkiHex") as String
            val signed = envelope.get("signed") as String
            val der = envelope.get("signatureDerHex") as String
            require(spki.length == 182 && spki.startsWith("3059301306072a8648ce3d020106082a8648ce3d03010703420004"))
            require(der.length in 16..144 && NexusFirstPlan.verify(spki, der, signed) == pin(independentOwnerPin))
            val q = document(signed)
            q.exact(setOf("schema", "profile", "ownerSpkiPin", "scope", "template", "selection", "lessons",
                "heldOut", "notBeforeUtcMs", "expiresAtUtcMs", "boundaries", "steps", "checkpoint", "maximumStorageBytes"))
            require(q.get("schema") == "nexus.initial-creator-selection/1" && q.get("profile") == "E09" &&
                q.get("scope") == "unsealed-private-creator-construction-and-study-retention" &&
                q.digest("ownerSpkiPin") == independentOwnerPin)
            val graph=NexusCreatorIntake.Graph.entries.singleOrNull{it.sha==q.digest("template")}
                ?:error("Unknown exact signed Creator graph template")
            p.integer(q, "steps", 16, 16)
            val checkpoint=p.integer(q,"checkpoint",1,4).toInt()
            require(checkpoint==4||checkpoint==1&&graph.detailObservation)
            val maximum = NexusCreatorSpans.scopeMaximum(q)
            val start = p.integer(q, "notBeforeUtcMs", 1, 9007199254740991L)
            val end = p.integer(q, "expiresAtUtcMs", 1, 9007199254740991L)
            require(now >= start && now < end)
            val limits = q.get("boundaries") as String
            require(limits.isNotBlank() && p.utf8(limits).size <= 2048 &&
                limits.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() })
            val train = mutableSetOf<String>()
            val excluded = mutableSetOf<String>()
            fun roots(row: JSONObject, into: MutableSet<String>): String {
                val sha = row.digest("sha256")
                val parents = row.getJSONArray("lineage")
                require(parents.length() <= 32)
                val lineage = (0 until parents.length()).map { pin(parents.get(it) as String) }
                require(sha !in lineage && lineage.distinct() == lineage)
                row.digest("rightsReceipt")
                into.addAll(lineage)
                into.addAll(listOf(sha, row.digest("source"), row.digest("identity"), row.digest("work")))
                return sha
            }
            val roles = NexusCreatorIntake.roles
            val expected = roles + listOf("image", "audio", "video", "geometry", "text")
            val selection = q.getJSONArray("selection")
            require(selection.length() == expected.size)
            val hashes = linkedMapOf<String, String>()
            for ((i, role) in expected.withIndex()) {
                val row = selection.getJSONObject(i)
                row.exact(metadata + "role")
                require(row.get("role") == role)
                hashes[role] = roots(row, train)
            }
            require(hashes.values.toSet().size == 13)
            val lessons = q.getJSONObject("lessons")
            lessons.exact(roles.toSet())
            val observations = roles.associateWith { role ->
                val raw = lessons.get(role) as String
                val lesson = document(raw)
                val full=role=="native-construction"&&(lesson.getString("schema") in setOf("asterion.creator-full-construction-lesson/1","asterion.creator-full-construction-lesson/2",NexusCreatorScopedFeedback.LESSON,NexusCreatorFullPair.BUNDLE))
                require(p.utf8(raw).size in 1..(if(full)maximumBytes else 65536) && p.digest(raw) == hashes.getValue(role))
                require((full||lesson.get("schema") == "asterion.creator-lesson/1") && lesson.get("role") == role)
                if (role == "source-text") require(p.digest(lesson.get("brief") as String) == hashes.getValue("text"))
                if (role == "source-geometry") require(p.digest(lesson.get("source") as String) == hashes.getValue("geometry"))
                raw
            }
            val held = q.getJSONArray("heldOut")
            require(held.length() <= 128)
            val protected = (0 until held.length()).map {
                val row = held.getJSONObject(it)
                row.exact(metadata)
                roots(row, excluded)
            }
            require(protected.distinct() == protected && train.none { it in excluded })
            return NexusCreatorApproval(p.digest(signed), p.digest(text), limits, start, end,
                hashes.toMap(), observations, protected.size, maximum, graph, checkpoint, train.toSet(), excluded.toSet())
        }
    }
}
