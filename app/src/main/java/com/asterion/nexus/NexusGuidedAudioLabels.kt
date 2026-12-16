package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Compiles the owner's ordinary observations into the existing, replayed
 * E05/E06 curricula. Nothing here grants rights, signs, reads a URI or trains.
 * Unobserved material and held-out examples are never synthesized. */
internal object NexusGuidedAudioLabels {
    private val p = NexusCorpusProtocol
    const val BOUNDARIES = "Only these owner-selected originals and owner-authored observations for private on-phone learning. No independent review, identity certification, publication or sharing is authorized."
    const val VALIDITY = 7L * 24 * 60 * 60 * 1000
    val voiceSeed = NexusVoiceIntake.TEMPLATE.take(12).toLong(16)
    data class Original(val reference: String, val wave: ByteArray) {
        val sha get() = NexusVoiceIntake.hash(wave)
    }
    data class Sound(val brief: String, val observation: String, val event: String = "",
                     val onsetMs: String = "", val endMs: String = "")
    data class Voice(val language: String, val words: String, val symbol: String, val articulation: String,
                     val character: String, val speechStartMs: String, val speechEndMs: String,
                     val sungStartMs: String, val sungEndMs: String, val note: String,
                     val register: Int, val stress: Double, val effort: Double, val dynamics: Double, val uncertainty: Double)

    fun compact(value: JSONObject): String = Json.parseToJsonElement(value.toString()).toString()
    private fun text(value: String, maximum: Int, label: String): String = value.trim().also {
        require(it.isNotBlank() && p.utf8(it).size <= maximum && p.utf8(it).toString(Charsets.UTF_8) == it && it.none { c ->
            c.isISOControl() || c == '\uFEFF' || Character.getType(c) == Character.FORMAT.toInt() ||
                c == '\u2028' || c == '\u2029'
        }) { "$label: add a short observation without line breaks." }
    }
    fun frame(milliseconds: String, rate: Int, label: String): Int {
        val raw = milliseconds.trim()
        require(raw.matches(Regex("[0-9]+(?:\\.[0-9]{1,3})?")) && raw.length <= 12) {
            "$label: enter a time in milliseconds."
        }
        return try { BigDecimal(raw).multiply(BigDecimal(rate)).divide(BigDecimal(1000)).intValueExact() }
        catch (_: ArithmeticException) { throw IllegalArgumentException("$label: use a position on this recording’s sample clock.") }
    }
    /** A note is an explicit reported observation, never detected or guessed. */
    fun noteHz(note: String): Double {
        val m = Regex("([A-G])(#?)([1-7])").matchEntire(note.trim())
            ?: throw IllegalArgumentException("Choose the note you heard in the sung recording.")
        val semitone = mapOf("C" to 0, "D" to 2, "E" to 4, "F" to 5, "G" to 7, "A" to 9, "B" to 11).getValue(m.groupValues[1])
        val midi = (m.groupValues[3].toInt() + 1) * 12 + semitone + if (m.groupValues[2].isEmpty()) 0 else 1
        return 440.0 * StrictMath.pow(2.0, (midi - 69) / 12.0)
    }
    fun pcm(raw: ByteArray, rate: Int, frames: Int): FloatArray {
        require(raw.size == 44 + frames * 4) { "Choose a complete supported stereo WAV, or explicitly make a study excerpt first." }
        val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(s: String) = s.all { b.get().toInt() == it.code }
        require(tag("RIFF") && b.int == raw.size - 8 && tag("WAVEfmt ") && b.int == 16 &&
            b.short.toInt() == 1 && b.short.toInt() == 2 && b.int == rate && b.int == rate * 4 &&
            b.short.toInt() == 4 && b.short.toInt() == 16 && tag("data") && b.int == raw.size - 44) {
            "Use a stereo PCM16 WAV at $rate Hz with a standard header. Nexus has not converted or replaced the original."
        }
        return FloatArray(frames * 2) { b.getShort(44 + (it % frames) * 4 + (it / frames) * 2) / 32768f }
    }
    private fun originals(rows: List<Original>, count: Int) {
        require(rows.size == count && rows.map { it.reference }.distinct().size == count &&
            rows.map { it.sha }.distinct().size == count) { "Choose different originals for each role; a duplicate is not another example." }
    }
    private fun root(sha: String, origin: String, performer: String, receipt: String): JSONObject {
        require(p.sha.matches(sha) && p.sha.matches(receipt) && receipt.any { it != '0' })
        // These are explicitly owner-stated groups, not inferred source,
        // independent identity or canonical work authority.
        return JSONObject().put("sha256", sha).put("source", p.digest("owner-stated-origin:$origin"))
            .put("identity", p.digest("owner-stated-performer:$performer"))
            .put("work", p.digest("owner-stated-work:$origin")).put("lineage", JSONArray())
            .put("rightsReceipt", receipt)
    }
    private fun base(profile: String, owner: String, rows: JSONArray, origin: String, performer: String,
                     now: Long, maximum: Long): JSONObject {
        text(origin, 160, "Origin or work")
        text(performer, 160, "Performer or creator")
        require(p.sha.matches(owner) && now > 0 && now <= 9007199254740991L - VALIDITY)
        NexusCreatorSpans.range(maximum)
        val sound = profile == "E05"
        return JSONObject().put("schema", if (sound) "nexus.initial-sound-selection/1" else "nexus.initial-voice-selection/2")
            .put("profile", profile).put("ownerSpkiPin", owner)
            .put("scope", if (sound) "unsealed-private-construction-and-study-retention" else "unsealed-private-voice-construction-and-study-retention")
            .put("template", if (sound) NexusSoundIntake.TEMPLATE else NexusVoiceIntake.TEMPLATE)
            .put("selection", rows).put("heldOut", JSONArray()).put("boundaries", BOUNDARIES)
            .put("notBeforeUtcMs", now).put("expiresAtUtcMs", now + VALIDITY)
            .put("steps", 16).put("checkpoint", 4).put("maximumStorageBytes", maximum)
    }
    fun sound(rows: List<Original>, labels: List<Sound>, origin: String, performer: String, receipt: String,
              owner: String, now: Long, maximum: Long): JSONObject {
        originals(rows, 6)
        require(labels.size == 6)
        val selection = JSONArray()
        val studies = NexusSoundIntake.Role.entries.mapIndexed { i, role ->
            val source = rows[i]
            pcm(source.wave, NexusSoundIntake.RATE, NexusSoundIntake.FRAMES)
            val row = root(source.sha, origin, performer, receipt).put("role", role.title)
            val label = labels[i]
            val guide = if (role == NexusSoundIntake.Role.TIMBRE) null else {
                val brief = text(label.brief, 94, "${role.title}: request")
                val observation = text(label.observation, if (role == NexusSoundIntake.Role.FORMATION) 95 else 126,
                    "${role.title}: observed score or form")
                require(brief != observation) { "Describe the request and its observed result separately." }
                row.put("brief", brief).put("scoreOrForm", observation)
                NexusSoundIntake.Guide(source.sha, brief, observation)
            }
            val event = if (role != NexusSoundIntake.Role.NON_MUSICAL) null else {
                val first = frame(label.onsetMs, NexusSoundIntake.RATE, "Sound starts")
                val last = frame(label.endMs, NexusSoundIntake.RATE, "Sound ends")
                require(first in 0 until last && last <= NexusSoundIntake.FRAMES) { "Mark the event within the selected 128 ms recording." }
                NexusSoundIntake.Event(text(label.event, 72, "Observed event"), first, last).also {
                    row.put("nativeConstruction", JSONObject().put("name", it.name).put("onsetFrame", first).put("endFrameExclusive", last))
                }
            }
            selection.put(row)
            NexusSoundIntake.Study(role, source.reference, source.wave, source.sha, receipt, guide, event)
        }
        // Exercise the existing complete scope compiler before presenting
        // approval. A complete but malformed label cannot become a lesson.
        NexusSoundIntake.inspect(studies, BOUNDARIES, emptySet(), maximumStorageBytes = maximum)
        return base("E05", owner, selection, origin, performer, now, maximum)
    }
    private fun pair(role: String, context: JSONObject, value: JSONObject): String =
        "{\"captured_context\":" + compact(context) + ",\"component\":" + JSONObject.quote(role) + ",\"value\":" + compact(value) + "}"
    private fun metrics(pcm: FloatArray, first: Int, last: Int): List<Double> {
        val frames = pcm.size / 2
        require(first in 0 until last && last <= frames)
        var energy = 0.0; var mean = 0.0; var peak = 0.0; var crossings = 0
        for (c in 0..1) for (i in first until last) {
            val v = pcm[c * frames + i].toDouble()
            energy += v * v; mean += v; peak = maxOf(peak, kotlin.math.abs(v))
            if (i > first && (v < 0) != (pcm[c * frames + i - 1] < 0)) crossings++
        }
        val n = 2.0 * (last - first)
        return listOf(StrictMath.sqrt(energy / n), peak, mean / n, crossings / n).map { it.toFloat().toDouble() }
    }
    fun voice(rows: List<Original>, label: Voice, origin: String, performer: String, receipt: String,
              owner: String, now: Long, maximum: Long): JSONObject {
        originals(rows, 2)
        val pcm = rows.map { pcm(it.wave, 8000, NexusVoiceIntake.FRAMES) }
        val words = text(label.words, 20, "Spoken and sung syllable")
        require(words.codePointCount(0, words.length) <= 8 && words.none(Char::isWhitespace)) {
            "This starter lesson covers one sustained syllable, up to eight characters. Use a matching spoken and sung syllable."
        }
        val language = text(label.language, 16, "Language")
        val symbol = text(label.symbol, 12, "Sound symbol")
        val articulation = text(label.articulation, 64, "How the sound is made")
        val character = text(label.character, 96, "Observed vocal character")
        fun span(a: String, z: String, name: String): Pair<Int, Int> {
            val first = frame(a, 8000, "$name starts"); val last = frame(z, 8000, "$name ends")
            require(first in 0 until last && last <= NexusVoiceIntake.FRAMES) { "Mark $name within its 192 ms recording." }
            return first to last
        }
        val spoken = span(label.speechStartMs, label.speechEndMs, "Spoken sound")
        val sung = span(label.sungStartMs, label.sungEndMs, "Sung sound")
        require(label.register in 0..2 && listOf(label.stress, label.effort, label.dynamics, label.uncertainty).all { it.isFinite() && it in 0.0..1.0 }) {
            "Choose the observed stress, effort, dynamics, register and uncertainty."
        }
        val hz = noteHz(label.note)
        require(hz < 4000)
        val pronunciation = JSONObject().put("language", language).put("units", JSONArray().put(JSONObject()
            .put("phone", 1).put("boundary", "syllable").put("stress", label.stress)
            .put("start", 0).put("end", words.codePointCount(0, words.length))))
        fun clock(n: Int) = JSONObject().put("numerator", n).put("denominator", 8000)
        val score = JSONObject().put("kind", "singing").put("notes", JSONArray().put(JSONObject()
            .put("id", "observed-note").put("start", clock(sung.first)).put("duration", clock(sung.second - sung.first))
            .put("frequency_hz", hz).put("text_start", 0).put("text_end", words.codePointCount(0, words.length))
            .put("register", listOf("chest", "mixed", "head")[label.register])
            .put("effort", label.effort).put("dynamics", label.dynamics)))
        val annotations = linkedMapOf<String, String>()
        annotations["phonology"] = pair("phonology", JSONObject().put("transcript", words).put("instruction", "")
            .put("sourceScore", JSONObject.NULL), pronunciation)
        annotations["singing-score"] = pair("singing-score", JSONObject().put("transcript", words).put("instruction", "")
            .put("pronunciation", pronunciation), score)
        annotations["singing-alignment"] = pair("singing-alignment", JSONObject().put("transcript", words)
            .put("pronunciation", pronunciation).put("score", score), JSONObject().put("segments", JSONArray().put(JSONObject()
            .put("phone_index", 0).put("note_id", "observed-note").put("weight", 1))))
        annotations["vocal-identity-construction"] = pair("vocal-identity-construction", JSONObject().put("transcript", words),
            JSONObject().put("observed", JSONObject().put("description", character)))
        annotations["speech-transcription"] = compact(JSONObject().put("schema", "asterion.voice-observation/1")
            .put("waveSha256", rows[0].sha).put("transcription", JSONObject().put("text", words).put("language", language)
            .put("uncertainty", label.uncertainty).put("events", JSONArray().put(JSONObject().put("kind", "speech")
                .put("startSample", spoken.first).put("endSample", spoken.second).put("startCharacter", 0)
                .put("endCharacter", words.codePointCount(0, words.length)).put("uncertainty", label.uncertainty)))))
        annotations["acoustic-alignment"] = compact(JSONObject().put("schema", "asterion.voice-observation/1")
            .put("waveSha256", rows[0].sha).put("phones", JSONArray(listOf(1))))
        val tokens = listOf(1) + p.utf8(words).map { (it.toInt() and 255) + 8 } + 2
        val brief = JSONArray(tokens + List(512 - tokens.size) { 0 })
        fun padded(value: Number, pad: Number = 0) = JSONArray(listOf(value, pad, pad, pad))
        val measured = metrics(pcm[1], sung.first, sung.second)
        val performance = JSONObject().put("phones", padded(1)).put("brief_tokens", brief)
            .put("log_duration", padded(StrictMath.log((sung.second - sung.first) / 8.0)))
            .put("phone_valid", padded(1)).put("log_hz", padded(StrictMath.log(hz))).put("voiced", padded(1))
            .put("effort", padded(label.effort)).put("register", padded(label.register, -100))
            .put("acoustic", JSONArray(measured + List(12) { 0 }))
            .put("acoustic_valid", JSONArray(List(4) { 1 } + List(12) { 0 }))
            // A score note alone does not establish a measured pitch deviation.
            .put("observed_log_note_ratio", padded(0)).put("note_valid", padded(0))
        fun controls(role: String, observation: JSONObject) = compact(JSONObject().put("schema", "asterion.voice-controls/1")
            .put("component", role).put("waveSha256", rows[1].sha).put("observations", observation))
        annotations["performance"] = controls("performance", performance)
        val encoder = NexusSoundEncoder(voiceSeed, "E06")
        val flow = encoder.project(pcm[1], rows[1].sha)
        val source = encoder.encode(pcm[0])
        val identity = metrics(pcm[0], spoken.first, spoken.second)
        annotations["waveform-flow"] = controls("waveform-flow", JSONObject().put("phones", padded(1))
            .put("brief_tokens", brief).put("start", padded(sung.first / 8.0)).put("end", padded(sung.second / 8.0))
            .put("identity", JSONArray(identity + List(12) { 0 })).put("time", JSONArray(listOf(flow.time)))
            .put("source", JSONArray(source.toList())).put("state", JSONArray(flow.state.toList()))
            .put("target_velocity", JSONArray(flow.velocity.toList())))
        val selection = JSONArray(rows.mapIndexed { i, sourceRow -> root(sourceRow.sha, origin, performer, receipt)
            .put("role", if (i == 0) "speech" else "singing").put("performerConsentReceipt", receipt)
            .put("voiceIdentityLearningAllowed", true) })
        val observed = JSONArray(NexusVoiceIntake.roles.filterNot { it == "waveform-codec" }.map { role ->
            val raw = annotations.getValue(role)
            root(p.digest(raw), origin, performer, receipt).put("component", role)
                .put("waveSha256", rows[if (role in setOf("speech-transcription", "acoustic-alignment")) 0 else 1].sha)
                .put("originalUtf8", raw)
        })
        for ((role, raw) in annotations) {
            require(p.utf8(raw).size in 1..65536) { "The complete $role observation exceeds this starter lesson’s capacity." }
            if (role in NexusVoiceIntake.roles.take(4)) {
                val pair = JSONObject(raw)
                require(p.utf8(compact(pair.getJSONObject("captured_context"))).size <= 510 &&
                    p.utf8(compact(pair.getJSONObject("value"))).size <= 383) {
                    "Shorten the words or observations so the complete $role lesson fits."
                }
            }
        }
        return base("E06", owner, selection, origin, performer, now, maximum).put("observations", observed)
            .put("initializationSeed", voiceSeed).put("acoustic_hop_samples", 8)
            .put("phone_inventory", JSONArray().put(JSONObject().put("id", 1).put("language", language).put("symbol", symbol)
                .put("features", JSONObject().put("ownerObservation", articulation))))
    }
}
