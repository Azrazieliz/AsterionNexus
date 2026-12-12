package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/**
 * One explicitly selected construction pair per original. Image scope
 * supplies every model input. Subject scope supplies ONLY a mask target.
 * Never open a review plan, assign a name, create K07 terms, infer consent
 * from a nearby file, or interpret a missing label as a negative.
 */
internal class NexusCreatorSubject {
    private val windows = JSONArray()
    private val used = mutableSetOf<String>()
    private val p = NexusCorpusProtocol
    private fun sha(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun pair(data: ByteArray, check: () -> Unit): Map<String, ByteArray> {
        val parts = mutableMapOf<String, ByteArray>()
        var remaining = 4 * 1024 * 1024
        require(data.size in 1..remaining)
        ZipInputStream(data.inputStream()).use { zip ->
            val block = ByteArray(8192)
            while (true) {
                check()
                val name = zip.nextEntry?.name ?: break
                require(name in setOf("image.png", "subject-mask.png", "construction.txt") && name !in parts)
                val limit = if (name == "construction.txt") 512 else remaining
                val out = ByteArrayOutputStream()
                while (true) {
                    check()
                    val n = zip.read(block)
                    if (n == -1) break
                    require(n in 1..minOf(limit - out.size(), remaining))
                    remaining -= n
                    out.write(block, 0, n)
                }
                zip.closeEntry()
                parts[name] = out.toByteArray()
            }
        }
        require(parts.size == 3)
        return parts
    }

    /** Same exact static raster and coordinate frame on both sides. Check
     * dimensions and framing before any native bitmap allocation. */
    private fun extent(bytes: ByteArray, check: () -> Unit): Pair<Int, Int> {
        val input = ByteBuffer.wrap(bytes)
        require(input.long == 0x89504e470d0a1a0auL.toLong())
        var size: Pair<Int,Int>? = null
        var rows = false
        var chunks = 0
        while (input.hasRemaining()) {
            require(++chunks <= 2048)
            check()
            val n = input.int
            require(n in 0..input.remaining()-8)
            val at = input.position()
            val type = input.int
            if (size == null) require(type == 0x49484452)
            input.position(at + 4 + n)
            require(CRC32().apply { update(bytes, at, n + 4) }.value.toInt() == input.int)
            when (type) {
                0x49484452 -> { // IHDR
                    require(n == 13 && size == null)
                    val w = input.getInt(at+4)
                    val h = input.getInt(at+8)
                    require(w in 16..1024 && h in 16..1024 && input.get(at+12).toInt() == 8 &&
                        input.get(at+13).toInt() in setOf(0, 2, 6))
                    size = w to h
                }
                0x6163544c, 0x6663544c, 0x66644154, 0x65584966 -> error("Use a single registered PNG frame")
                0x49444154 -> rows = true
                0x49454e44 -> {
                    require(n == 0 && rows && !input.hasRemaining())
                    return checkNotNull(size)
                }
            }
        }
        error("Truncated PNG")
    }

    fun add(data: ByteArray, pin: String, count: Int, before: Int,
            decode: (ByteArray,Int,Int) -> IntArray, check: () -> Unit,
            emit: (List<Number>,List<Number>) -> Unit) {
        check()
        require(windows.length() == before && count in 1..16 && sha(data) == pin)
        val parts = pair(data,check)
        val image = parts.getValue("image.png")
        val mask = parts.getValue("subject-mask.png")
        val imageSha = sha(image)
        val maskSha = sha(mask)
        val binding = "nexus.subject-mask/1\nconstruction;learningAllowed=true;sealedTruth=false\n" +
            "$imageSha  image.png\n$maskSha  subject-mask.png"
        val manifest = parts.getValue("construction.txt").toString(Charsets.UTF_8).replace("\r\n","\n").removeSuffix("\n")
        require(manifest == binding && imageSha != maskSha && used.add(imageSha))
        val (w,h) = extent(image, check)
        require(extent(mask, check) == (w to h))
        check()
        val rgba = decode(image,w,h)
        check()
        val silhouette = decode(mask,w,h)
        require(rgba.size == w*h && silhouette.size == w*h &&
            rgba.all { it ushr 24 == 255 } && !rgba.contentEquals(silhouette) &&
            silhouette.all { it == -1 || it == 0xff000000.toInt() })
        // A fixed phase schedule, independent of subject labels. Each
        // sampled target is nearest-neighbour at exactly the source point
        // sampled for the corresponding stride-two image location.
        repeat(count) { i ->
            check()
            val phaseX = 1 + 2 * ((i + 2) % 4)
            val phaseY = 1 + 2 * ((i / 4 + 2) % 4)
            fun index(x: Int, y: Int) = ((8*y+phaseY)*h/128)*w + (8*x+phaseX)*w/128
            val pixels = List(256) { j -> rgba[index(j%16,j/16)] }
            val channels = (0..2).map { c -> pixels.map { ((it ushr (16-8*c)) and 255) / 127.5 - 1.0 } }
            val context = (0..3).flatMap { q ->
                val bins = channels.map { channel -> List(64) { k ->
                    channel[(q/2*8 + k/8)*16 + q%2*8 + k%8]
                } }
                val means = bins.map { it.average() }
                val deviations = bins.mapIndexed { c, values ->
                    sqrt(values.sumOf { (it-means[c])*(it-means[c]) } / 64)
                }
                means + deviations + listOf(q%2 - .5, q/2 - .5)
            }
            val labels = List(64) { j -> if (silhouette[index(2*(j%8),2*(j/8))] == -1) 1 else 0 }
            require(0 in labels && 1 in labels) { "A subject must be observable at the perception grid scale" }
            windows.put(JSONObject().put("sourceSha256",pin).put("imageSha256",imageSha)
                .put("subjectMaskSha256",maskSha).put("width",w).put("height",h)
                .put("phaseX",phaseX).put("phaseY",phaseY))
            emit(channels.flatten() + List(256) { 1.0 } + context, labels)
        }
    }

    fun describe(source: JSONObject, samples: JSONArray) {
        require(windows.length() == samples.length() && (0 until samples.length()).all { i ->
            windows.getJSONObject(i).getString("sourceSha256") ==
                samples.getJSONObject(i).getJSONArray("evidence").getString(0)
        })
        source.put("subjectWindows", windows).put("partition", "construction")
            .put("imageScope", "image").put("maskScope", "subject")
            .put("sampling", "srgb-nchw-phase-eighths-nearest-stride2/1")
            .put("contextEncoding", "quadrant-rgb-mean-std-xy/1")
            .put("ownedArchitecture", NexusCreatorPerception.spec())
    }
}
