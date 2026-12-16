package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.CRC32

/** Ordinary, authored teaching notes. Unknown geometry or physical motion is
 * never filled in from a picture. The marked points below are explicitly 2D
 * first/last-frame observations, with unused nodes masked out. */
internal object NexusGuidedSpatialTeaching {
    private val p = NexusCorpusProtocol
    private val s = NexusSpatialIntake
    data class Part(val label: String, val firstX: Float, val firstY: Float,
                    val lastX: Float, val lastY: Float)
    data class Clock(val durations: List<Pair<Int, Int>>, val plays: Long) {
        fun document() = JSONObject().put("durations", JSONArray(durations.map {
            JSONObject().put("numerator", it.first).put("denominator", it.second)
        })).put("plays", plays)
    }

    fun note(text: String, bytes: Int): String = text.trim().also {
        require(it.isNotBlank() && p.utf8(it).size <= bytes) { "Shorten the teaching note before review." }
        require(it.none { c -> c.isISOControl() && c !in "\n\t" })
    }

    fun job(binding: String): String {
        require(p.sha.matches(binding))
        val raw = ByteArray(16) { binding.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        raw[6] = ((raw[6].toInt() and 15) or 64).toByte()
        raw[8] = ((raw[8].toInt() and 63) or 128).toByte()
        return ByteBuffer.wrap(raw).run { UUID(long, long) }.toString()
    }

    /** Read actual APNG clocks. Pixel, CRC, frame layout and changing-frame
     * admission still run through the existing exact spatial decoder. */
    fun clock(raw: ByteArray, check: () -> Unit): Clock {
        val b = ByteBuffer.wrap(raw)
        require(b.remaining() >= 8 && b.long == 0x89504e470d0a1a0aUL.toLong()) { "Choose a complete PNG animation." }
        var plays: Long? = null
        val times = mutableListOf<Pair<Int, Int>>()
        while (b.remaining() >= 12) {
            check()
            val n = b.int
            require(n >= 0 && n <= b.remaining() - 8)
            val start = b.position()
            val end = start + 4 + n
            val tag = b.int
            require(CRC32().also { it.update(raw, start, n + 4) }.value.toInt() == b.getInt(end))
            when (tag) {
                0x6163544c -> {
                    require(plays == null && n == 8 && b.int == s.FRAMES) { "Choose an animation with exactly eight complete frames." }
                    plays = b.int.toLong() and 0xffffffffL
                }
                0x6663544c -> {
                    require(n == 26 && plays != null && times.size < s.FRAMES)
                    b.position(b.position() + 20)
                    val numerator = b.short.toInt() and 65535
                    val denominator = (b.short.toInt() and 65535).let { if (it == 0) 100 else it }
                    require(numerator > 0) { "Every animation frame needs its original nonzero duration." }
                    times.add(numerator to denominator)
                }
            }
            b.position(end + 4)
            if (tag == 0x49454e44) break
        }
        val result = Clock(times.toList(), checkNotNull(plays) { "This is a still image, not a supported animation." })
        require(times.size == s.FRAMES)
        NexusSpatialCodec.read(raw, result.document(), check)
        return result
    }

    fun animation(clip: String, clock: Clock, brief: String, movement: String, scene: String,
                  appearance: String, parts: List<Part>, editable: Set<Int>, protectAll: Boolean): JSONObject {
        require(p.sha.matches(clip) && parts.size in 1..s.NODES && parts.map { it.label }.distinct().size == parts.size)
        val instruction = note(brief, s.CONTEXT - 2)
        val labels = mutableListOf<Int>()
        val fields = mutableListOf<Float>()
        for (i in 0 until s.NODES) {
            val part = parts.getOrNull(i)
            if (part == null) {
                labels.addAll(List(s.LABEL) { 0 })
                fields.addAll(List(16) { 0f })
            } else {
                val ids = s.codes(note(part.label, s.LABEL), s.LABEL)
                labels.addAll(ids + List(s.LABEL - ids.size) { 0 })
                val positions = listOf(part.firstX, part.firstY, part.lastX, part.lastY)
                require(positions.all { it.isFinite() && it in 0f..1f }) { "Mark each named part in the first and last frame." }
                // Authored 2D keypoint feature contract: x/y in the first and
                // last frame, their four presence flags, then eight reserved
                // zero channels. No z, rotation, contact or camera is inferred.
                fields.addAll(positions + List(4) { 1f } + List(8) { 0f })
            }
        }
        val area = s.SIZE * s.SIZE
        require(editable.all { it in 0 until area } && (protectAll && editable.isEmpty() || !protectAll && editable.isNotEmpty())) {
            "Mark an editable area, or explicitly protect the complete first frame."
        }
        val mask = List(area) { if (it in editable) 1 else 0 }
        val known = List(area) { if (protectAll || it in editable) 1 else 0 }
        val typed = JSONObject().put("labels", s.tensor(listOf(1, s.NODES, s.LABEL), labels, true))
            .put("fields", s.tensor(listOf(1, s.NODES, 16), fields))
            .put("valid", s.tensor(listOf(1, s.NODES), List(s.NODES) { if (it < parts.size) 1 else 0 }))
            .put("adjacency", s.tensor(listOf(1, s.NODES, s.NODES), List(s.NODES * s.NODES) {
                if (it / s.NODES == it % s.NODES && it / s.NODES < parts.size) 1 else 0
            }))
        return JSONObject().put("schema", "asterion.digital-animation-study/1").put("clipSha256", clip)
            .put("durations", clock.document().getJSONArray("durations")).put("plays", clock.plays)
            .put("instruction", instruction).put("plans", JSONObject()
                .put("spatial-motion", note(movement, s.TOKENS - 1))
                .put("spatial-construction", note(scene, s.TOKENS - 1))
                .put("artwork-correspondence", note(appearance, s.TOKENS - 1)))
            .put("construction", typed).put("correction", JSONObject()
                .put("editable", s.tensor(listOf(1, 1, s.SIZE, s.SIZE), mask))
                .put("editable_valid", s.tensor(listOf(1, 1, s.SIZE, s.SIZE), known)))
    }

    fun geometry(brief: String, construction: String, appearance: String, depth: String,
                 rig: String, jointNames: List<String>): JSONObject {
        require(jointNames.size == s.NODES && jointNames.distinct().size == s.NODES)
        val structure = note(construction, s.TOKENS - 1)
        val view = note(appearance, s.TOKENS - 1)
        return JSONObject().put("instruction", note(brief, s.CONTEXT - 2))
            .put("plans", JSONObject().put("geometry", structure).put("native-surface", structure)
                .put("reference-reconstruction", view).put("reference-correspondence", view)
                .put("solid-depth-construction", note(depth, s.TOKENS - 1))
                .put("native-conditioning", note(rig, s.TOKENS - 1)))
            .put("jointNames", JSONArray(jointNames.map { note(it, s.LABEL) }))
    }

    /** Strict original-note form expected by Files, including unescaped
     * solidus and compact UTF-8. These are authored notes, never an optimizer
     * request supplied by a document. */
    fun bytes(value: JSONObject): ByteArray = p.utf8(kotlinx.serialization.json.Json
        .parseToJsonElement(p.canonical(value)).toString())
}
