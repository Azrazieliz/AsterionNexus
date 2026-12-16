package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.security.Signature

/** A foreground, same-installation consent to exact selected spatial
 * originals and explicit owner-authored annotations. This is not a trusted
 * third-party rights statement and never asserts independent acceptance. */
internal class NexusGuidedSpatialForeground private constructor(private val body: JSONObject) : NexusForegroundIntake {
    override val profile: String = body.getString("profile")
    override val binding: String = p.digest(body)
    override val job: String = NexusGuidedSpatialTeaching.job(binding)
    override val maximumStorageBytes: Long = body.getLong("maximum")
    val title: String get() = body.getJSONObject("annotations").getString("instruction")
    val limitations: String get() = body.getString("limitations")
    val documents: List<Uri> = body.getJSONArray("sources").let { rows ->
        List(rows.length()) { Uri.parse(rows.getJSONObject(it).getString("uri")) }
    }

    override fun continuation(): JSONObject = JSONObject().put("schema", NexusRetainedTrainingIntake.SCHEMA)
        .put("profile", profile).put("job", job).put("binding", binding).put("maximum", maximumStorageBytes)
        .put("references", JSONArray(documents.map(Uri::toString))).put("context", CONTEXT)

    override fun recheck(c: Context, signal: CancellationSignal) {
        val approved = readApproval(c, binding, signal)
        require(p.same(approved, body)) { "The saved lesson approval changed. Review this exact lesson again." }
        val raw = readSources(c, profile, documents, signal, retain = false)
        val sources = body.getJSONArray("sources")
        raw.forEachIndexed { index, (_, bytes) ->
            require(sources.getJSONObject(index).getString("sha256") == s.hash(bytes)) {
                "A selected original changed. This lesson cannot resume with replacement bytes."
            }
        }
    }

    override fun prepare(c: Context, signal: CancellationSignal): JSONObject {
        recheck(c, signal)
        val raw = readSources(c, profile, documents, signal, retain = false).toMap().toMutableMap()
        val hashes = mutableListOf<String>()
        if (profile == "E04") {
            hashes.add(s.hash(raw.getValue("clip")))
            val notes = NexusGuidedSpatialTeaching.bytes(body.getJSONObject("annotations"))
            raw["annotations"] = notes
            hashes.add(s.hash(notes))
        } else {
            val window = NexusGuidedGeometryOriginal.read(raw.getValue("model"), signal::throwIfCanceled)
            require(p.same(window.provenance, body.getJSONObject("derivation"))) {
                "The model projection no longer matches this exact approved lesson. Its prior state was preserved."
            }
            raw.clear(); raw.putAll(window.inputs)
            hashes.addAll(window.inputs.values.map(s::hash))
            raw["approval"] = NexusGuidedSpatialTeaching.bytes(JSONObject().put("teaching", body.getJSONObject("annotations")))
        }
        val asset = ByteArray(if (profile == "E03") 305834 else 260553)
        DataInputStream(c.assets.open(s.asset(profile))).use { it.readFully(asset); require(it.read() == -1) }
        return s.guidedRequest(asset, profile, raw, job, binding, body.getString("limitations"),
            maximumStorageBytes, hashes, signal::throwIfCanceled)
    }

    companion object {
        const val CONTEXT = "nexus.guided-spatial-consent/1"
        private const val DOMAIN = "nexus.guided-spatial-consent/1\n"
        private val p = NexusCorpusProtocol
        private val s = NexusSpatialIntake
        private val teaching = NexusGuidedSpatialTeaching
        private const val MAX_APPROVAL = 65536L
        data class Review internal constructor(val profile: String, val body: JSONObject,
                                               val firstFrame: IntArray?, val lastFrame: IntArray?) {
            val binding: String get() = p.digest(body)
            val job: String get() = teaching.job(binding)
        }
        data class Media(val sha: String, val clock: NexusGuidedSpatialTeaching.Clock,
                         val firstFrame: IntArray, val lastFrame: IntArray)
        data class Saved(val lessons: List<NexusGuidedSpatialForeground>, val unreadable: Int)

        fun roles(profile: String): List<NexusSpatialIntake.Source> = when (profile) {
            "E03" -> listOf(NexusSpatialIntake.Source("model", "Rigged GLB original", NexusGuidedGeometryOriginal.MAX_BYTES))
            "E04" -> s.sources(profile).drop(3).take(1)
            else -> error("Unsupported spatial lesson")
        }

        private fun readSources(c: Context, profile: String, documents: List<Uri>, signal: CancellationSignal,
                                retain: Boolean): List<Pair<String, ByteArray>> {
            val roles = roles(profile)
            require(documents.size == roles.size && documents.distinct().size == documents.size)
            return roles.mapIndexed { index, role ->
                val uri = documents[index]
                signal.throwIfCanceled()
                require(NexusCreatorWriting.local(c, uri)) { "Choose this original from authorized local storage." }
                if (retain) NexusRetainedRead.retain(c, uri)
                require(NexusRetainedRead.has(c, uri)) { "Restore access to the exact selected original before resuming." }
                role.role to checkNotNull(NexusCreatorEvidence.read(c, uri, signal, motion = false,
                    remaining = role.limit.toLong(), acquire = true).sample)
            }
        }

        /** Read local originals for an explicit review. No key, native
         * computation, learning approval or journal is created here. */
        fun inspect(c: Context, profile: String, documents: List<Uri>, annotations: JSONObject, observedSource: String,
                    signal: CancellationSignal): Review {
            val raw = readSources(c, profile, documents.toList(), signal, retain = true)
            require(raw.size == 1 && s.hash(raw.single().second) == observedSource) {
                "The original changed after you viewed it. Reopen its current frames or model before annotating this lesson."
            }
            val roles = roles(profile)
            val body = JSONObject().put("schema", CONTEXT).put("profile", profile)
                .put("maximum", NexusCreatorSpans.LEGACY_BYTES)
                .put("learningOnly", true).put("independentEvidence", false)
                .put("sources", JSONArray(raw.mapIndexed { i, (role, bytes) ->
                    JSONObject().put("role", role).put("uri", documents[i].toString()).put("sha256", s.hash(bytes))
                }))
                .put("limitations", if (profile == "E04")
                    "Digital eight-frame 16 by 16 study. Owner-authored 2D first/last-frame keypoints and edit marks; no measured 3D, contact, camera, physical K06 or independent quality evidence."
                else "Exact digital GLB rest-pose window with eight source vertices and the original four-joint skin. Declared model-space camera, derived fitting depth and 16 by 16 texture/reference projections; not physical measurements, a complete-model study or independent quality evidence.")
            var first: IntArray? = null
            var last: IntArray? = null
            if (profile == "E04") {
                val clip = raw.single().second
                val clock = teaching.clock(clip, signal::throwIfCanceled)
                val annotation = p.copy(annotations)
                require(annotation.getString("clipSha256") == observedSource) { "These marks belong to another animation original." }
                // Timing and source identity always come from the selected
                // original, never from an editor or a restored text field.
                annotation.put("clipSha256", s.hash(clip)).put("durations", clock.document().getJSONArray("durations"))
                    .put("plays", clock.plays)
                val values = NexusSpatialCodec.read(clip, clock.document(), signal::throwIfCanceled)
                fun frame(index: Int) = IntArray(s.SIZE * s.SIZE) { pixel ->
                    fun channel(n: Int) = ((values[(n * s.FRAMES + index) * s.SIZE * s.SIZE + pixel].toDouble() + 1.0) * 127.5)
                        .let { kotlin.math.round(it).toInt().coerceIn(0, 255) }
                    channel(3) shl 24 or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
                }
                first = frame(0); last = frame(s.FRAMES - 1)
                body.put("annotations", annotation)
                // The existing compiler validates all authored tensors and
                // plans now; a malformed lesson cannot become an approval.
                val assets = JSONObject()
                val stages = JSONObject(c.assets.open(NexusAnimationIntake.ASSET).bufferedReader().use { it.readText() })
                    .getJSONArray("stages")
                NexusAnimationIntake.project(mapOf("clip" to clip, "annotations" to teaching.bytes(annotation)),
                    assets, body.getString("limitations"), stages, signal::throwIfCanceled)
            } else {
                require(raw.map { it.first } == roles.map { it.role })
                val window = NexusGuidedGeometryOriginal.read(raw.single().second, signal::throwIfCanceled)
                body.put("annotations", p.copy(annotations))
                    .put("derivation", window.provenance)
                first = window.preview
                val inputs = window.inputs + ("approval" to teaching.bytes(JSONObject().put("teaching", annotations)))
                val stages = JSONObject(c.assets.open(NexusGeometryIntake.ASSET).bufferedReader().use { it.readText() })
                    .getJSONArray("stages")
                NexusGeometryIntake.project(inputs, JSONObject(), body.getString("limitations"), stages, signal::throwIfCanceled)
            }
            signal.throwIfCanceled()
            return Review(profile, body, first, last)
        }

        /** Separate media inspection for in-app marking. It retains only
         * read access and returns observed pixels; it does not approve work. */
        fun frames(c: Context, uri: Uri, signal: CancellationSignal): Media {
            val raw = readSources(c, "E04", listOf(uri), signal, retain = true).single().second
            val clock = teaching.clock(raw, signal::throwIfCanceled)
            val media = NexusSpatialCodec.read(raw, clock.document(), signal::throwIfCanceled)
            fun frame(index: Int) = IntArray(s.SIZE * s.SIZE) { pixel ->
                fun channel(n: Int) = kotlin.math.round((media[(n * s.FRAMES + index) * s.SIZE * s.SIZE + pixel].toDouble() + 1) * 127.5)
                    .toInt().coerceIn(0, 255)
                channel(3) shl 24 or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
            }
            signal.throwIfCanceled()
            return Media(s.hash(raw), clock, frame(0), frame(s.FRAMES - 1))
        }

        fun model(c: Context, uri: Uri, signal: CancellationSignal): NexusGuidedGeometryOriginal.Window {
            val raw = readSources(c, "E03", listOf(uri), signal, retain = true).single().second
            return NexusGuidedGeometryOriginal.read(raw, signal::throwIfCanceled)
        }

        private fun directory(c: Context, create: Boolean): File = File(c.noBackupFilesDir.canonicalFile,
            "nexus-guided-spatial-lessons").also {
            require(it.canonicalFile == it)
            if (create) require(it.isDirectory || it.mkdirs() || it.isDirectory)
        }

        private fun approval(c: Context, binding: String, create: Boolean = false): AtomicFile {
            require(p.sha.matches(binding))
            return AtomicFile(File(directory(c, create), "$binding.json"))
        }

        private fun signable(body: JSONObject, approved: Long): ByteArray = p.utf8(DOMAIN +
            p.canonical(JSONObject().put("body", body).put("approvedAt", approved)))

        private fun unhex(text: String): ByteArray {
            require(text.length in 2..2048 && text.length % 2 == 0 && text.all { it in "0123456789abcdef" })
            return ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }

        private fun readApproval(c: Context, binding: String, signal: CancellationSignal): JSONObject {
            signal.throwIfCanceled()
            val row = approval(c, binding).openRead().use {
                require(it.channel.size() in 1..MAX_APPROVAL)
                JSONObject(it.readBytes().toString(Charsets.UTF_8))
            }
            val body = row.getJSONObject("body")
            val public = NexusExecutableKeys.operator()
            require(row.getString("publicKey") == p.hex(public.encoded) && p.digest(body) == binding &&
                body.getString("schema") == CONTEXT && body.getString("profile") in setOf("E03", "E04") &&
                body.get("learningOnly") == true && body.get("independentEvidence") == false)
            require(Signature.getInstance("SHA256withECDSA").run {
                initVerify(public); update(signable(body, row.getLong("approvedAt"))); verify(unhex(row.getString("signature")))
            }) { "This lesson's original local approval is unavailable. Existing learned state was preserved." }
            return body
        }

        /** Only the explicit foreground approval calls this method. The app
         * records the user's assertion; it does not certify training rights. */
        @Synchronized fun approve(c: Context, reviewed: Review, signal: CancellationSignal): NexusGuidedSpatialForeground {
            val source = NexusGuidedSpatialForeground(p.copy(reviewed.body))
            val raw = readSources(c, source.profile, source.documents, signal, retain = false)
            val rows = reviewed.body.getJSONArray("sources")
            raw.forEachIndexed { i, (_, bytes) -> require(s.hash(bytes) == rows.getJSONObject(i).getString("sha256")) }
            val existing = approval(c, source.binding)
            if (existing.baseFile.exists() || File(existing.baseFile.path + ".bak").exists()) {
                require(p.same(readApproval(c, source.binding, signal), reviewed.body))
            } else {
                val at = System.currentTimeMillis()
                val record = JSONObject().put("body", p.copy(reviewed.body)).put("approvedAt", at)
                    .put("publicKey", p.hex(NexusExecutableKeys.operator().encoded))
                    .put("signature", p.hex(NexusExecutableKeys.sign(signable(reviewed.body, at))))
                val bytes = p.utf8(record.toString())
                require(bytes.size.toLong() in 1..MAX_APPROVAL)
                signal.throwIfCanceled()
                val store = approval(c, source.binding, create = true)
                val out = store.startWrite()
                try { out.write(bytes); store.finishWrite(out) }
                catch (failure: Throwable) { store.failWrite(out); throw failure }
            }
            source.recheck(c, signal)
            return source
        }

        fun saved(c: Context, profile: String, signal: CancellationSignal): Saved {
            require(profile in setOf("E03", "E04"))
            val root = directory(c, create = false)
            if (!root.exists()) return Saved(emptyList(), 0)
            require(root.isDirectory) { "The saved spatial-lesson directory is unavailable. Existing learned state was preserved." }
            var unreadable = 0
            val lessons = checkNotNull(root.listFiles()) { "Couldn’t list saved spatial lessons. Existing learned state was preserved." }
                .filter { it.isFile && p.sha.matches(it.name.removeSuffix(".json")) && it.extension == "json" }
                .sortedByDescending(File::lastModified).take(24).mapNotNull { file ->
                    signal.throwIfCanceled()
                    try {
                        NexusGuidedSpatialForeground(readApproval(c, file.nameWithoutExtension, signal)).takeIf { it.profile == profile }
                    } catch (failure: android.os.OperationCanceledException) { throw failure }
                    catch (_: Exception) { unreadable++; null }
                }
            return Saved(lessons, unreadable)
        }

        fun restore(c: Context, row: JSONObject, signal: CancellationSignal): NexusGuidedSpatialForeground {
            require(row.getString("context") == CONTEXT && row.getString("schema") == NexusRetainedTrainingIntake.SCHEMA)
            val source = NexusGuidedSpatialForeground(readApproval(c, row.getString("binding"), signal))
            require(p.same(source.continuation(), row)) { "The saved lesson's exact scope changed." }
            source.recheck(c, signal)
            return source
        }
    }
}
