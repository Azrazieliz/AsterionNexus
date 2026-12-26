package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorAcquisitionTest {
    private val job = "bbd37822-120f-4690-8d15-c4f71fc25fce"
    private val source = "2".repeat(64)
    private val binding = "b".repeat(64)
    private val p = NexusCorpusProtocol
    private fun sampleWave(): ByteArray {
        val n = 2048
        val b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(b.capacity() - 8).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(n * 2)
        repeat(n) { b.putShort((16000 * sin(it * .25)).toInt().toShort()) }
        return b.array()
    }

    private val animation by lazy { NexusCreatorCoreTest().archive(frames = 32, fps = 24) }
    private fun digest(raw: ByteArray) = p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
    private fun image(bytes: ByteArray, w: Int, h: Int) =
        NexusCreatorCoreTest().decodeFixturePng(bytes, w, h)
    private val mesh = ("v 0 0 0\nv 1 0 0\nv 0 1 0\nv 0 1 1\n" + "f 1 2 3\nf 1 3 4\n".repeat(8)).toByteArray()
    private fun original(profile: String) = when (profile) {
        "E03" -> digest(mesh)
        "E04" -> digest(animation)
        "E05", "E06" -> digest(sampleWave())
        else -> source
    }
    private fun request(profile: String): JSONObject {
        val study = NexusCreatorCurriculum(job, profile, binding, 1)
        study.add(original(profile)) { count, emit ->
            when (profile) {
                "E01", "E02", "E08" -> {
                    val pixels = IntArray(64) { (0xff000000L + it * 0x020304).toInt() }
                    NexusCreatorExamples.image(NexusCreatorExamples.Pixels(8, 8, pixels), profile, source, count, emit)
                }
                "E03" -> study.geometry(digest(mesh), mesh, count, {}, emit)
                "E04" -> study.motion(digest(animation), animation, count, ::image, {}, {}, emit)
                "E05" -> study.sound(digest(sampleWave()), sampleWave(), count, {}, emit)
                "E06" -> study.voice(digest(sampleWave()), sampleWave(), count, {}, emit)
                "E07", "E09" -> NexusCreatorExamples.text(
                    "{ \"note\": \"Étude éditable pour vérifier les classes UTF-8.\" }".toByteArray(),
                    profile == "E09", count, emit)
            }
        }
        return study.request()
    }

    @Test fun allNineHaveObservedExamplesAndReachableTensorEntries() {
        val entries = mutableSetOf<String>()
        for (profile in (1..9).map { "E0" + it }) {
            val request = request(profile)
            assertEquals(profile, request.getString("profile"))
            val plan = request.getJSONObject("proposal")
            val arch = plan.getJSONObject("architecture")
            assertEquals(binding, arch.getJSONObject("source").getString("approvalBinding"))
            val entry = arch.getJSONObject("programs").keys().asSequence().single()
            assertTrue(entries.add(entry))
            val graph = arch.getJSONObject("programs").getJSONObject(entry)
            val parameters = arch.getJSONObject("parameters")
            assertEquals(parameters.keys().asSequence().toSet(), graph.getJSONObject("parameters").keys().asSequence().toSet())
            val edges = parameters.keys().asSequence().toMutableSet().also { it.addAll(graph.getJSONObject("inputs").keys().asSequence().toList()) }
            val nodes = graph.getJSONArray("nodes")
            for (i in 0 until nodes.length()) {
                val n = nodes.getJSONObject(i)
                val args = n.getJSONArray("inputs")
                assertTrue((0 until args.length()).all { args.getString(it) in edges })
                assertTrue(edges.add(n.getString("id")))
            }
            val ports = graph.getJSONObject("outputs")
            assertTrue(ports.keys().asSequence().all { ports.getString(it) in edges })
            val samples = request.getJSONArray("samples")
            assertEquals(NexusCreatorCurriculum.STEPS, samples.length())
            for (i in 0 until samples.length()) {
                val sample = samples.getJSONObject(i)
                assertEquals(original(profile), sample.getJSONArray("evidence").getString(0))
                assertEquals("stage-0", sample.getString("stage"))
                val parts = sample.getJSONObject("fields")
                assertEquals(p.canonical(graph.getJSONObject("inputs").getJSONObject(if (parts.has("native")) "tokens" else "x").getJSONArray("shape")),
                    p.canonical(parts.getJSONObject("input").getJSONArray("shape")))
                assertTrue(parts.getJSONObject("target").getJSONArray("values").length() > 0)
            }
            assertTrue(p.utf8(p.canonical(request)).size < 1024 * 1024)
        }
    }

    @Test fun byteClassificationUsesFilesLiteralOffsetAndCausalLabels() {
        val x = request("E07").getJSONArray("samples").getJSONObject(0).getJSONObject("fields")
        val input = x.getJSONObject("input").getJSONArray("values")
        val labels = x.getJSONObject("target").getJSONArray("values")
        assertEquals('o'.code + 8, input.getInt(0))
        val bits = x.getJSONObject("native").getJSONArray("values")
        assertEquals(32, bits.length())
        for (i in 0 until 8) assertEquals(if (('{'.code shr (7-i)) and 1 == 1) 1 else -1, bits.getInt(i))
        for (i in 1 until input.length()) assertEquals(input.getInt(i), labels.getInt(i - 1))
    }

    @Test fun structureExamplesSpanLargeDocumentsRatherThanRejectingFourMiB() {
        val raw = ByteArray(5 * 1024 * 1024) { 'a'.code.toByte() }
        raw[0] = '{'.code.toByte()
        raw[raw.lastIndex] = '}'.code.toByte()
        var samples = 0
        var first = -1
        var last = -1
        NexusCreatorExamples.text(raw, true, 3) { input, labels ->
            if (samples == 0) first = input.first().toInt()
            last = labels.last().toInt()
            samples++
        }
        assertEquals(3, samples)
        assertEquals('{'.code + 8, first)
        assertEquals('}'.code + 8, last)
    }

    @Test fun rejectUnboundEvidenceAndSyntheticFallbacks() {
        val study = NexusCreatorCurriculum(job, "E07", binding, 1)
        assertTrue(runCatching { study.request() }.isFailure)
        assertTrue(runCatching { study.add(source) { _,_ -> } }.isFailure)
        assertTrue(runCatching { NexusCreatorExamples.audio(ByteArray(128), 1, {}, emit = { _,_ -> }) }.isFailure)
        assertTrue(runCatching {
            NexusCreatorExamples.text("not structured, nothing to learn here".toByteArray(), true, 1) { _,_ -> }
        }.isFailure)
        assertTrue(runCatching {
            NexusCreatorExamples.geometry("v 1 2 3\nf 1 2 3".toByteArray(), 1, {}) { _,_,_ -> }
        }.isFailure)
    }

    @Test fun literalEntriesMatchReferenceNativeSequenceTopology() {
        // Compared with portable.lower("sequence", root="" / "program") at
        // Files 1b1bc80. The owned_name of each parameter is the exact suffix
        // of its parameter/ edge; no learned values enter this topology test.
        val expected = mapOf(
            "E07" to "0a7512e9ae93a830f529f9ad23be5ecbb4ae16596d5cce36d25354a1a87704aa",
            "E09" to "ea8014050cbcf557c68b9c4c93dfcd4792004d9ee2811bc0effd66b0fa44c280")
        for ((profile, pin) in expected) {
            val enrolled = request(profile)
            val arch = enrolled.getJSONObject("proposal").getJSONObject("architecture")
            val programs = arch.getJSONObject("programs")
            val graph = programs.getJSONObject(programs.keys().asSequence().single())
            assertEquals(pin, p.digest(graph))
            assertEquals(p.digest(arch.getJSONObject("source").getJSONObject("ownedArchitecture")),
                graph.getString("owned_architecture"))
            val fields = enrolled.getJSONArray("samples").getJSONObject(0).getJSONObject("fields")
            assertEquals("int32", fields.getJSONObject("input").getString("dtype"))
            assertEquals("f32le", fields.getJSONObject("native").getString("dtype"))
        }
    }

    @Test fun encodeDecodeEdgesMatchTheIndependentPortableReferenceAndTheActualTargets() {
        // Compared against the paired lower() entries. Files 5d55f9d E05
        // also includes the structure sequence and sound.context projection;
        // E06 includes voice.transcription.context. The image heads measure
        // differences of the original pixels.
        val expected = mapOf(
            "E01" to "2e16732c0cf488801c61bf1f66a56a9cc2bdca4a1264728934099ac0881f53eb",
            "E02" to "5319d2650c744bd610a0a7e32af8f6bc6878c4b8e8fe9c322743f5ec3029555b",
            "E05" to "7131cc19bb14a3916d99372e55dfb0c06a82ec32a1070da9c878807596f041b1",
            "E06" to "4f644a6f04f31c9019223af8b0ad3b8e31310a593085639302696326b58a8b38")
        for ((profile, pin) in expected) {
            val enrolled = request(profile)
            val plan = enrolled.getJSONObject("proposal")
            val arch = plan.getJSONObject("architecture")
            val programs = arch.getJSONObject("programs")
            val graph = programs.getJSONObject(programs.keys().asSequence().single())
            assertEquals(pin, p.digest(graph))
            val parameters = arch.getJSONObject("parameters").keys().asSequence().filter { it.startsWith("parameter/") }
            assertEquals(when (profile) { "E05" -> 43; "E06" -> 28; else -> 24 }, parameters.count())
            val stage = plan.getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0)
            val mediaLoss = stage.getJSONArray("objectives").getJSONObject(1)
            assertEquals("l1", mediaLoss.getString("kind"))
            assertEquals("media", mediaLoss.getString("target"))
            assertEquals("reconstruction", mediaLoss.getString("output"))
            val observed = enrolled.getJSONArray("samples").getJSONObject(0).getJSONObject("fields")
            val values = observed.getJSONObject("media").getJSONArray("values")
            if (profile in setOf("E01", "E02")) {
                assertEquals(256, values.length())
                val first = values.getDouble(0)
                assertEquals(values.getDouble(1) - first, observed.getJSONObject("dx").getJSONArray("values").getDouble(0), 1e-6)
                assertEquals(values.getDouble(8) - first, observed.getJSONObject("dy").getJSONArray("values").getDouble(0), 1e-6)
            } else {
                assertEquals(if (profile == "E06") 16 else 32, values.length())
                assertEquals(16000, arch.getJSONObject("source").getJSONObject("ownedArchitecture").getInt("sample_rate"))
            }
        }
    }

    @Test fun temporalStudyReadsConsecutivePublicPixelsAndExactSourceClock() {
        val request = request("E04")
        val plan = request.getJSONObject("proposal")
        val arch = plan.getJSONObject("architecture")
        val windows = arch.getJSONObject("source").getJSONArray("temporalWindows")
        val samples = request.getJSONArray("samples")
        assertEquals(16, windows.length())
        val graph = arch.getJSONObject("programs").getJSONObject("motion.continuation")
        // Independent paired portable.lower("codec.encode"/"codec.decode")
        // comparison against Files 731d823: 18 nodes and 24 acquired slots.
        assertEquals("f7afdba36e42cd2ae934204fde8adf74fb5c181bb49b3ffcc017ea06b98b7db1", p.digest(graph))
        assertTrue(graph.getJSONObject("outputs").has("dt"))
        val objectives = plan.getJSONObject("acquisition").getJSONArray("stages")
            .getJSONObject(0).getJSONArray("objectives")
        assertEquals("media", objectives.getJSONObject(1).getString("target"))
        assertEquals("dt", objectives.getJSONObject(2).getString("target"))
        for (i in 0 until windows.length()) {
            val window = windows.getJSONObject(i)
            val fields = samples.getJSONObject(i).getJSONObject("fields")
            assertEquals(12+i, window.getInt("firstFrame"))
            assertEquals(4, window.getInt("frames"))
            assertEquals(24, window.getInt("fps"))
            assertEquals(32, window.getInt("sourceFrames"))
            assertEquals(digest(animation), window.getString("sourceSha256"))
            assertTrue(p.sha.matches(window.getString("cameraSha256")))
            assertTrue(p.sha.matches(window.getString("clockSha256")))
            val media = fields.getJSONObject("media")
            val delta = fields.getJSONObject("dt")
            assertEquals("[1,4,4,8,8]", p.canonical(media.getJSONArray("shape")))
            assertEquals("[1,4,3,8,8]", p.canonical(delta.getJSONArray("shape")))
            val data = media.getJSONArray("values")
            val dt = delta.getJSONArray("values")
            for (t in 0 until 4) {
                val index = t * 64
                assertEquals(2.0 * (12+i+t) / 255 - 1, data.getDouble(index), 1e-6)
                assertEquals(4.0 * (12+i+t) / 255 - 1, data.getDouble(256 + index), 1e-6)
                assertEquals(64.0 / 255 - 1, data.getDouble(512 + index), 1e-6)
                assertEquals(1.0, data.getDouble(768 + index), 0.0)
                if (t < 3) {
                    assertEquals(2.0 / 255, dt.getDouble(index), 1e-6)
                    assertEquals(4.0 / 255, dt.getDouble(192 + index), 1e-6)
                    assertEquals(0.0, dt.getDouble(384 + index), 0.0)
                    assertEquals(0.0, dt.getDouble(576 + index), 0.0)
                }
            }
        }
    }

    @Test fun minimumWindowCannotWrapTheNextPoseIntoItsFirstVelocity() {
        fun sample(fault: String): Pair<List<Number>, List<Number>> {
            val archive = NexusCreatorCoreTest().archive(fault, 17)
            var result: Pair<List<Number>, List<Number>>? = null
            NexusCreatorExamples.motion(archive, 1, ::image, {}, {}) { input, target, _ -> result = input to target }
            return checkNotNull(result)
        }
        val clean = sample("")
        val changed = sample("different-end")
        assertEquals(clean.first, changed.first)
        assertEquals(clean.second.dropLast(4), changed.second.dropLast(4))
        assertNotEquals(clean.second.takeLast(4), changed.second.takeLast(4))
    }

    @Test fun temporalSamplingRejectsClockMixingAndMissingOrRetargetedOriginals() {
        fun add(study: NexusCreatorCurriculum, data: ByteArray, id: String = digest(data)) =
            study.add(id) { count, emit -> study.motion(id, data, count, ::image, {}, {}, emit) }
        val study = NexusCreatorCurriculum(job, "E04", binding, 2)
        add(study, animation)
        assertTrue(runCatching { add(study, NexusCreatorCoreTest().archive(frames = 32, fps = 30)) }.isFailure)
        assertTrue(runCatching { study.request() }.isFailure)
        val substituted = NexusCreatorCurriculum(job, "E04", binding, 1)
        substituted.add(source) { count, emit ->
            substituted.motion(digest(animation), animation, count, ::image, {}, {}, emit)
        }
        assertTrue(runCatching { substituted.request() }.isFailure)
        val single = NexusCreatorCurriculum(job, "E04", binding, 1)
        assertTrue(runCatching { add(single, animation, source) }.isFailure)
        assertTrue(runCatching { add(single, NexusCreatorCoreTest().archive("tampered", 32)) }.isFailure)
        assertTrue(runCatching { add(single, NexusCreatorCoreTest().archive()) }.isFailure)
        assertTrue(runCatching { single.request() }.isFailure)
    }

    @Test fun acousticClockCannotChangeMidStudy() {
        val codec = NexusCreatorCodec("E06")
        val media = List(16) { .5 }
        codec.bind(JSONObject(), media, listOf(16000f / 192000f))
        assertTrue(runCatching { codec.bind(JSONObject(), media, listOf(44100f / 192000f)) }.isFailure)
    }

    @Test fun boundedPageStorageRequiresExactObservedBytesAndImmutableEnrollment() {
        val dir = java.nio.file.Files.createTempDirectory("creator-pages").toFile()
        try {
            val input = request("E07")
            val pages = NexusCreatorSpans(dir)
            val signed = pages.stage(input) {}
            assertTrue(NexusCreatorTraining.sameSelection(signed, input))
            assertTrue(p.same(signed, pages.stage(input) {}))
            pages.recheck(signed)
            val changed = p.copy(input)
            changed.getJSONObject("authority").put("originals", JSONArray().put(binding))
            assertFalse(NexusCreatorTraining.sameSelection(signed, changed))
            val page = signed.getJSONArray("samples").getJSONObject(0)
            assertFalse(page.has("fields"))
            val target = java.io.File(dir, "sample-" + page.getString("sampleSha256") + ".json")
            val bytes = target.readBytes()
            bytes[0] = 0
            target.writeBytes(bytes)
            assertTrue(runCatching { pages.recheck(signed) }.isFailure)
            assertTrue(runCatching { pages.stage(input) {} }.isFailure)
            assertArrayEquals(bytes, target.readBytes())
        } finally { dir.deleteRecursively() }
    }

    @Test fun signatureBindingMovementAndChronologyCannotBeInferredFromProgress() {
        val request = request("E07")
        val parameters = request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("parameters")
        val names = parameters.keys().asSequence().toList()
        val tensor = JSONObject().apply { names.forEach { put(it, binding) } }
        val record = JSONObject().put("schema","asterion.initial-native-progress/1")
            .put("phase","private-component-acquisition").put("job",job).put("profile","E07")
            .put("requestSha256", source).put("sourceRevision", source).put("signerSha256", binding)
            .put("previousSha256", JSONObject.NULL).put("accepted", false).put("canonicalWrite", false)
            .put("qualityVerified",false).put("sealedTruthConsumed",false).put("packageCreated",false)
            .put("complete",false).put("acquisitionPerformed",true)
            .put("checkpoint",JSONObject().put("step", 4).put("sourceRevision",source).put("parameters",parameters))
            .put("last",JSONObject().put("step",4).put("gradientNorm",.12).put("loss",.8)
                .put("evidence",JSONArray().put(source)))
            .put("changedParameters",JSONArray(names)).put("movedParameters",JSONArray(names))
            .put("gradientMovement",true).put("parameterElements", 11000).put("tensorSha256",tensor)
        fun check(row: JSONObject) = NexusCreatorTraining.checkProgress(request,row,source,binding,null,4)
        assertEquals(4, check(record).getInt("step"))
        for ((key, replacement) in mapOf("job" to "other", "previousSha256" to binding, "signerSha256" to source,
                "gradientMovement" to false, "profile" to "E09", "movedParameters" to JSONArray(),
                "qualityVerified" to true, "accepted" to true, "packageCreated" to true, "complete" to true,
                "sealedTruthConsumed" to true, "canonicalWrite" to true)) {
            assertTrue(key, runCatching { check(JSONObject(record.toString()).put(key, replacement)) }.isFailure)
        }
    }
}
