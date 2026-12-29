package com.asterion.nexus

import com.asterion.nexus.NexusVisualIntake.Profile
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.Adler32
import java.util.zip.CRC32
import kotlin.math.abs

/**
 * A local, owner-authored edit, not a teacher guessed from an image. The
 * displayed result and the exact supervised result use the same rasterizer.
 * No generated pixels, labels or camera data stand in for held-out evidence.
 */
internal object NexusVisualLesson {
    private val p = NexusCorpusProtocol
    const val SCHEMA = "nexus.owned-visual-lesson/1"
    const val PERMIT_MS = 24 * 60 * 60 * 1000L
    const val DECLARATION = "I own these originals and the edit. The study and each reserved original are independent, " +
        "with no shared subject, work, source or ancestry. None of the reserved originals has been used for learning or review."
    const val PURPOSE = "Private learning and retention on this phone only. No sharing, publication or qualification."

    class Problem(message: String,val exactBoundaryConflict:Boolean=false) : IllegalArgumentException(message)

    data class Crop(val x: Int, val y: Int, val width: Int, val height: Int) {
        init { require(x >= 0 && y >= 0 && NexusVisualGrid.accepts(width, height)) }
        fun check(w: Int, h: Int) = require(x <= w - width && y <= h - height)
        /** A directional move stops at the edge; it never wraps a row. */
        fun move(at: Int, dx: Int, dy: Int): Int {
            require(at in 0 until width * height && dx in -width..width && dy in -height..height)
            return (at / width + dy).coerceIn(0, height - 1) * width +
                (at % width + dx).coerceIn(0, width - 1)
        }
        fun wire(): JSONObject = JSONObject().put("x", x).put("y", y).put("width", width).put("height", height)
        companion object {
            fun read(row: JSONObject) = Crop(row.getInt("x"), row.getInt("y"), row.getInt("width"), row.getInt("height"))
        }
    }

    /** Positions are indices in the reviewed grid, whether a detail or a whole-picture study. */
    data class Line(val from: Int, val to: Int, val color: Int, val guide: Int? = null) {
        init { require(color ushr 24 == 255 && from >= 0 && to >= 0 && from != to && (guide == null || guide >= 0)) }
        fun wire(): JSONObject = JSONObject().put("from", from).put("to", to).put("color", color)
            .apply { if (guide != null) put("guide", guide) } // no new field in a signed straight edit
        companion object {
            fun read(row: JSONObject) = Line(row.getInt("from"), row.getInt("to"), row.getInt("color"),
                if (row.has("guide")) row.getInt("guide") else null)
        }
    }

    class Pairing(val before: IntArray, val after: IntArray, val coverage: String) {
        init {
            require(before.size == after.size && coverage.length == before.size)
            require(coverage.indices.all { (coverage[it] == 'P' && before[it] == after[it]) ||
                (coverage[it] == 'E' && before[it] != after[it]) })
            if ('E' !in coverage || 'P' !in coverage)
                throw Problem("Choose a different ink or line. The lesson needs both changed pixels and unchanged pixels.")
        }
    }

    private fun segment(edited: IntArray, w: Int, from: Int, to: Int, color: Int) {
        var x = from % w
        var y = from / w
        val endX = to % w
        val endY = to / w
        val dx = abs(endX - x)
        val dy = -abs(endY - y)
        val sx = if (x < endX) 1 else -1
        val sy = if (y < endY) 1 else -1
        var error = dx + dy
        while (true) {
            edited[y * w + x] = color
            if (x == endX && y == endY) break
            val twice = error * 2
            if (twice >= dy) { error += dy; x += sx }
            if (twice <= dx) { error += dx; y += sy }
        }
    }

    fun draw(crop: Crop, pixels: IntArray, line: Line): Pairing {
        val w = crop.width
        require(pixels.size == w * crop.height && line.from in pixels.indices && line.to in pixels.indices)
        val edited = pixels.copyOf()
        val guide = line.guide
        if (guide == null) segment(edited, w, line.from, line.to, line.color)
        else {
            require(guide in pixels.indices)
            val x = line.from % w
            val y = line.from / w
            val ex = line.to % w
            val ey = line.to / w
            val gx = guide % w
            val gy = guide / w
            if ((ex - x) * (gy - y) == (ey - y) * (gx - x))
                throw Problem("Move the guide away from the straight line.")
            // Owner's one handle is both controls of the existing cubic
            // grammar. Integer Bernstein evaluation keeps resume identical
            // across devices. The maximum per-axis step is under one pixel.
            val n = 4L * maxOf(w, crop.height)
            val denominator = n * n * n
            fun point(a: Int, control: Int, b: Int, i: Long): Int {
                val j = n - i
                val value = a * j * j * j + 3L * control * i * j * n + b * i * i * i
                return ((value + denominator / 2) / denominator).toInt()
            }
            var last = line.from
            for (i in 1L..n) {
                val next = point(y, gy, ey, i) * w + point(x, gx, ex, i)
                if (next != last) segment(edited, w, last, next, line.color)
                last = next
            }
            require(last == line.to)
        }
        val coverage = String(CharArray(pixels.size) { if (edited[it] != pixels[it]) 'E' else 'P' })
        return Pairing(pixels, edited, coverage)
    }

    /** Stable RGBA8 PNG: a single uncompressed DEFLATE block. The lattice
     * admits at most 8,192 pixels. Never delegate signed bytes to a changing
     * platform compressor or include photo metadata in a teaching page. */
    internal fun png(crop: Crop, pixels: IntArray): ByteArray {
        require(pixels.size == crop.width * crop.height)
        val raw = ByteArrayOutputStream().apply {
            for (y in 0 until crop.height) {
                write(0)
                for (x in 0 until crop.width) {
                    val argb = pixels[y * crop.width + x]
                    write(argb ushr 16); write(argb ushr 8); write(argb); write(argb ushr 24)
                }
            }
        }.toByteArray()
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        fun chunk(tag: String, payload: ByteArray) {
            val name = p.utf8(tag)
            data.writeInt(payload.size); data.write(name); data.write(payload)
            data.writeInt(CRC32().apply { update(name); update(payload) }.value.toInt())
        }
        data.writeLong(0x89504e470d0a1a0aUL.toLong())
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply {
            writeInt(crop.width); writeInt(crop.height); write(byteArrayOf(8, 6, 0, 0, 0))
        }
        chunk("IHDR", header.toByteArray())
        val body = ByteArrayOutputStream()
        DataOutputStream(body).apply {
            require(raw.size in 1..65535)
            write(0x78); write(0x01); write(1)
            write(raw.size); write(raw.size ushr 8)
            write(raw.size.inv()); write(raw.size.inv() ushr 8)
            write(raw); writeInt(Adler32().apply { update(raw) }.value.toInt())
        }
        chunk("IDAT", body.toByteArray())
        chunk("IEND", byteArrayOf())
        return out.toByteArray()
    }

    /** The compact input grammar is stricter than Android's JSONObject escaping. */
    internal fun bytes(value: JSONObject) = p.utf8(Json.parseToJsonElement(p.canonical(value)).toString())
    private fun sha(value: ByteArray) = NexusVisualRights.hash(value)
    private fun digest(value: String) = require(p.sha.matches(value) && value.any { it != '0' })

    /** No pixels, labels or measured scores. A comparison already frozen
     * by the owner may contain old regression obligations. Their existing
     * roles must survive; they are never fresh evidence for qualification. */
    data class Frozen(val suite: String, val previous: List<String>) {
        init {
            digest(suite)
            require(previous == previous.distinct().sorted())
            previous.forEach(::digest)
        }

        fun wire(): JSONObject = JSONObject().put("suite", suite).put("previous", JSONArray(previous))

        companion object {
            fun read(row: JSONObject): Frozen {
                val ids = row.getJSONArray("previous")
                return Frozen(row.getString("suite"), List(ids.length()) { ids.getString(it) })
            }

            fun capture(spec: JSONObject?, held: Set<String>): Frozen? {
                if (spec == null || !spec.optBoolean("automatic")) return null
                require(spec.getString("schema") == "nexus.image-comparison/1")
                digest(spec.getString("baseline"))
                val rows = spec.getJSONArray("cases")
                val count = spec.optInt("protectedCases")
                require(count in 0..rows.length())
                val used = spec.optJSONArray("used")
                val history = if (used == null) emptySet() else List(used.length()) { used.getString(it) }.toSet()
                val previous = sortedSetOf<String>()
                val seen = mutableSetOf<String>()
                var preserved = 0
                var novel = 0
                var diagnostics = 0
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    val sha = row.getString("sha256")
                    val purpose = row.getString("purpose")
                    digest(sha)
                    require(seen.add(sha))
                    when (purpose) {
                        "preserve" -> preserved++
                        "novel" -> novel++
                        "diagnostic" -> diagnostics++
                        else -> throw Problem("The frozen comparison has an unknown reference type.")
                    }
                    if (sha !in held)
                        throw Problem("Select all the frozen comparison pictures, including retained references.")
                    if (i < count) {
                        require(sha in history && purpose != "novel")
                        previous.add(sha)
                    } else require(sha !in history)
                }
                require(preserved >= 2 && novel >= 2 && diagnostics != 1)
                return Frozen(p.digest(spec), previous.toList())
            }
        }
    }

    class Teaching(val pair: Pairing, val brief: String, val construction: JSONObject, val direct: JSONObject,
                   val inverse: JSONObject? = null, val bracket: IntArray? = null)

    fun drawing(crop: Crop, pixels: IntArray, line: Line): Teaching {
        val pair = draw(crop, pixels, line)
        val w = crop.width
        val guide = line.guide
        if (guide != null) {
            fun point(at: Int) = JSONArray().put(JSONObject().put("constant", at % w))
                .put(JSONObject().put("constant", at / w))
            val command = JSONObject().put("op", "cubic").put("point", point(line.to))
                .put("control1", point(guide)).put("control2", point(guide))
            // Pack the exact RGB value in one integer; the native 16-node
            // conditioning tree has room for all three points, not a fourth array.
            val fields = JSONObject().put("frame", "grid").put("unit", "px").put("op", "cubic")
                .put("from", JSONArray(listOf(line.from % w, line.from / w)))
                .put("to", JSONArray(listOf(line.to % w, line.to / w)))
                .put("guide", JSONArray(listOf(guide % w, guide / w))).put("rgb24", line.color and 0xffffff)
            val brief = "Bend the line toward (" + guide % w + "," + guide / w + ")."
            return Teaching(pair, brief, fields, command)
        }
        // The acquired E01 template owns the command grammar, not a full
        // anatomical drawing document. Supply the actual endpoint and bind
        // both points and RGB to the 16-node native conditioning tree.
        val command = JSONObject().put("op", "line").put("point", JSONArray()
            .put(JSONObject().put("constant", line.to % w)).put(JSONObject().put("constant", line.to / w)))
        val fields = JSONObject().put("frame", "grid").put("unit", "px").put("op", "line")
            .put("from", JSONArray(listOf(line.from % w, line.from / w)))
            .put("to", JSONArray(listOf(line.to % w, line.to / w)))
            .put("rgb", JSONArray(listOf(line.color ushr 16 and 255, line.color ushr 8 and 255, line.color and 255)))
        val brief = "Draw a line to (" + line.to % w + "," + line.to / w + ")."
        return Teaching(pair, brief, fields, command)
    }

    /** Only the owner may assert that a root is an independent, single-work,
     * single-subject original. Content hashes are not face/identity inference.
     * Every crop, label and target inherits that same original's groups and
     * exact lineage. Multi-work/related material must use the signed import. */
    data class Recipe(
        val reference: String, val original: String, val crop: Crop, val line: Line?,
        val reserved: List<String>, val start: Long, val maximum: Long, val light: NexusVisualLight? = null,
        val frozen: Frozen? = null, val frame: NexusVisualFrame? = null
    ) {
        val profile = if (light != null) Profile.RADIOMETRIC else Profile.IMAGE
        val purpose = when {
            light != null -> NexusVisualLight.PURPOSE + " " + PURPOSE
            frame != null -> frame.summary(crop) + " " + PURPOSE
            else -> PURPOSE
        }
        val declaration = if (frozen == null || frozen.previous.isEmpty()) DECLARATION else
            "I own these originals and the edit. The study and each reserved original are independent, " +
            "with no shared subject, work, source or ancestry. No reserve was used for learning. " +
            "Only the " + frozen.previous.size + " marked references were reviewed before. " +
            "They remain for regression or diagnosis, never as fresh evidence."
        val expires = Math.addExact(start, PERMIT_MS)
        init {
            require((line != null) != (light != null))
            if (frame != null) {
                require(light == null)
                frame.check(crop)
            }
            digest(original)
            require(reference.isNotBlank() && reference.length <= 8192 && start > 0 && expires <= 253402300799999L)
            require(reserved.isNotEmpty() && reserved == reserved.distinct().sorted())
            if (frozen != null) require(reserved.toSet().containsAll(frozen.previous))
            if (original in reserved) throw Problem("The learning image is also reserved. Choose an unrelated original.")
            reserved.forEach(::digest)
            NexusCreatorSpans.range(maximum)
        }

        // A draft survives a rotation and can outlive the displayed consent
        // window. Never renew a timestamp implicitly or sign a stale review.
        fun current(now: Long) = now in start until expires
        fun requireReview(now: Long) {
            if (!current(now)) throw Problem("This review is no longer current. Choose Edit lesson, then review it again.")
        }

        fun wire(): JSONObject = JSONObject().put("schema", SCHEMA).put("profile", profile.code)
            .put("reference", reference).put("original", original).put("crop", crop.wire())
            .apply { if (light != null) put("light", light.wire()) else put("line", checkNotNull(line).wire()) }
            .apply { if (frozen != null) put("frozen", frozen.wire()) }
            .apply { if (frame != null) put("frame", frame.wire()) }
            .put("reserved", JSONArray(reserved)).put("start", start).put("maximum", maximum)

        fun teaching(pixels: IntArray): Teaching = light?.study(crop, pixels) ?: drawing(crop, pixels, checkNotNull(line))

        fun inspect(pixels: IntArray, owner: ByteArray): NexusVisualRights.Open {
            val lesson = teaching(pixels)
            val body = wire().put("reference", p.digest(reference)).put("owner", sha(owner))
                .put("declaration", declaration).put("purpose", purpose).put("expires", expires)
            val receipt = p.digest(body)
            val before = png(crop, lesson.pair.before)
            val after = png(crop, lesson.pair.after)
            val direct = bytes(lesson.direct)
            val inverse = lesson.inverse?.let { bytes(it) }
            val fit = lesson.bracket?.let { png(crop, it) }
            require((inverse != null) == (fit != null) && (fit != null) == (profile == Profile.RADIOMETRIC))
            val teachers = JSONObject().put(profile.direct, sha(direct))
            val views = JSONArray()
            if (inverse != null && fit != null) {
                teachers.put("radiometric-inverse", sha(inverse))
                views.put(sha(after)).put(sha(fit))
            }
            val note = bytes(JSONObject().put("schema", "asterion.initial-visual-supervision/1")
                .put("profile", profile.code).put("source", sha(before)).put("target", sha(after))
                .put("teaching", teachers).put("fit", views)
                .put("brief", lesson.brief).put("construction", lesson.construction).put("coverage", lesson.pair.coverage))
            val selected = linkedMapOf("source" to before, "target" to after, "annotation" to note, profile.direct to direct)
            if (inverse != null && fit != null) {
                selected["radiometric-inverse"] = inverse
                selected["fit-1"] = fit
            }
            val inputs = selected.map { (role, data) -> NexusVisualRights.Source(role, "owned:$receipt:$role", data) }

            fun record(id: String, root: String, parents: List<String>): JSONObject {
                fun group(name: String) = p.digest("nexus.owner-declared-single-original/1:$name:$root")
                return JSONObject().put("sha256", id).put("source", group("source")).put("identity", group("identity"))
                    .put("work", group("work")).put("lineage", JSONArray(parents.distinct().filter { it != id }))
                    .put("rightsReceipt", receipt)
            }
            val selection = JSONArray()
            for ((role, data) in selected) {
                val parents = when (role) {
                    "source" -> listOf(original)
                    "target" -> listOf(original, sha(before))
                    "radiometric-inverse" -> listOf(original, sha(before), sha(after), sha(checkNotNull(fit)))
                    else -> listOf(original, sha(before), sha(after))
                }
                selection.put(record(sha(data), original, parents).put("role", role))
            }
            val held = JSONArray(reserved.map { record(it, it, emptyList()) })
            val roster = bytes(JSONObject().put("schema", "nexus.visual-rights/1").put("profile", profile.code)
                .put("ownerSpkiHex", p.hex(owner)).put("notBeforeUtcMs", start).put("expiresAtUtcMs", expires)
                .put("boundaries", declaration + " " + purpose).put("selection", selection).put("heldOut", held))
            if (roster.size > NexusVisualRights.LIMIT)
                throw Problem("This group of reserved images is too large. Choose a smaller group.")
            return NexusVisualRights.open(profile, inputs, roster, sha(owner), maximum)
        }

        companion object {
            fun read(row: JSONObject): Recipe {
                val reserve = row.getJSONArray("reserved")
                return Recipe(row.getString("reference"), row.getString("original"), Crop.read(row.getJSONObject("crop")),
                    row.optJSONObject("line")?.let { Line.read(it) }, List(reserve.length()) { reserve.getString(it) },
                    row.getLong("start"), row.getLong("maximum"), row.optJSONObject("light")?.let { NexusVisualLight.read(it) },
                    row.optJSONObject("frozen")?.let { Frozen.read(it) },
                    row.optJSONObject("frame")?.let { NexusVisualFrame.read(it) })
                    .also { require(p.same(it.wire(), row)) }
            }
        }
    }
}
