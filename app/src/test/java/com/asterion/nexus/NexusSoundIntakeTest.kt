package com.asterion.nexus

import com.asterion.nexus.NexusSoundIntake.Event
import com.asterion.nexus.NexusSoundIntake.Guide
import com.asterion.nexus.NexusSoundIntake.Role
import com.asterion.nexus.NexusSoundIntake.Study
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest

/** Generated host fixtures only. No person, private music, real grant or signer. */
class NexusSoundIntakeTest {
    private val intake = NexusSoundIntake
    private val p = NexusCorpusProtocol
    private val graph = listOf(File("src/main/assets"), File("app/src/main/assets"))
        .map { File(it, intake.ASSET) }.first(File::isFile).readBytes()
    private val bounds = "Engineering only. No assessed competence."
    private val held = setOf(p.digest("different held-out original"))
    private fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun wave(i: Int): ByteArray {
        val b = ByteBuffer.allocate(intake.WAVE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        b.put(p.utf8("RIFF")).putInt(b.capacity() - 8).put(p.utf8("WAVEfmt ")).putInt(16)
            .putShort(1).putShort(2).putInt(intake.RATE).putInt(intake.RATE * 4).putShort(4).putShort(16)
            .put(p.utf8("data")).putInt(b.capacity() - 44)
        repeat(intake.FRAMES) { j ->
            b.putShort((j * (i + 1) * 29 - 32768).toShort())
            b.putShort((32767 - j * (i + 1) * 17).toShort())
        }
        return b.array()
    }
    internal val inputs = Role.entries.map { role ->
        val raw = wave(role.ordinal)
        val sha = hash(raw)
        Study(role, "private-ref:${role.ordinal}", raw, sha, p.digest("test receipt ${role.ordinal}"),
            if (role == Role.TIMBRE) null else Guide(sha, "Study ${role.title}", "É${role.ordinal}"),
            if (role == Role.NON_MUSICAL) Event("Chime / \"C♯\"", 26, 1500) else null)
    }
    private val approved by lazy { intake.inspect(inputs, bounds, held) }

    internal fun request() = intake.request(graph, inputs, bounds, held, approved) { it == approved }
    private fun JSONObject.fields(i: Int) = getJSONArray("samples").getJSONObject(i).getJSONObject("fields")
    private fun JSONObject.values(key: String) = getJSONObject(key).getJSONArray("values")
    private fun refuses(block: () -> Unit) {
        try {
            block()
            fail("Unexpected admission")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun stageAndReopenAllSixSourceBoundPagesWithNoRawUriLeak() {
        val request = request()
        val source = request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val assets = source.getJSONObject("ownedAssets")
        val provenance = assets.getJSONObject("soundSupervision")
        assertEquals(approved.binding, p.digest(provenance))
        assertEquals(approved.binding, source.getString("approvalBinding"))
        assertFalse(p.canonical(request).contains("private-ref:"))
        assertEquals(6, approved.hashes.distinct().size)
        val root = Files.createTempDirectory("nexus-e05-").toFile().canonicalFile
        try {
            val store = NexusCreatorSpans(File(root, "spans"))
            val persisted = store.stage(request) {}
            val encoded = NexusSymbolicRequest.encode(persisted)
            val text = encoded.toString(Charsets.UTF_8)
            assertTrue(encoded.size < (1 shl 20))
            assertTrue(text.contains("\"scale\":1000.0,"))
            assertTrue(p.same(persisted, JSONObject(text)))
            val reopened = JSONObject(text)
            store.recheck(reopened)
            assertArrayEquals(encoded, NexusSymbolicRequest.encode(reopened))
            assertArrayEquals(encoded, NexusSymbolicRequest.encode(store.stage(request()) {}))
            assertFalse(text == p.canonical(persisted))
            refuses { NexusSymbolicRequest.encode(request) }
            store.recheck(persisted)
            val pages = persisted.getJSONArray("samples")
            for ((i, study) in inputs.withIndex()) {
                val row = pages.getJSONObject(i)
                assertFalse(row.has("fields"))
                assertEquals("stage-$i", row.getString("stage"))
                assertEquals(study.waveSha256, row.getJSONArray("evidence").getString(0))
                assertEquals(provenance.getJSONArray("selections").getJSONObject(i).getString("sampleSha256"),
                    row.getString("sampleSha256"))
                val hex = assets.getJSONObject("initialSound").getJSONObject("studies").getString(study.role.title)
                assertEquals(study.wave.size * 2, hex.length)
                assertArrayEquals(study.wave, ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
            }
            File(root, "spans").listFiles()!!.first().appendText(" ")
            refuses { store.recheck(persisted) }
        } finally { root.deleteRecursively() }
    }

    @Test fun everyOriginalSampleAndBothSeamDerivativesUseTheRealClock() {
        val req = request()
        for (i in listOf(2, 4)) {
            val fields = req.fields(i)
            val media = fields.values("media")
            val b = ByteBuffer.wrap(inputs[i].wave).order(ByteOrder.LITTLE_ENDIAN)
            for (c in 0..1) {
                fun sample(t: Int) = b.getShort(44 + 4 * t + 2 * c) / 32768.0
                repeat(intake.FRAMES) { j -> assertEquals(sample(j), media.getDouble(c * intake.FRAMES + j), 0.0) }
                if (i == 4) {
                    repeat(512) { j -> assertEquals(sample(j), fields.values("prefix").getDouble(c * 512 + j), 0.0) }
                    repeat(3) { j -> assertEquals(sample(511 + j) - sample(510 + j),
                        fields.values("boundary_delta").getDouble(c * 3 + j), 0.0) }
                }
            }
        }
    }

    @Test fun lexicalSupervisionTypedEventAndDetachedFlowAreMeasuredAndReplayable() {
        val req = request()
        for (i in listOf(0, 1)) {
            val fields = req.fields(i)
            val tokens = fields.values(if (i == 0) "tokens" else "form")
            val targets = fields.values("targets")
            assertEquals(1, tokens.getInt(0))
            assertEquals(0xc3 + 8, targets.getInt(0))
            assertEquals(0x89 + 8, targets.getInt(1))
            assertEquals('0'.code + i + 8, tokens.getInt(3))
            assertEquals(2, targets.getInt(3))
            assertEquals(-100, targets.getInt(4))
            assertEquals(0, tokens.getInt(4))
        }
        val typed = req.fields(5)
        assertEquals(0.25, typed.values("adjacency").getDouble(0), 0.0)
        assertEquals(0.5, typed.values("adjacency").getDouble(4), 0.0)
        assertEquals(1, typed.values("fields").getInt(2 * 16 + 6))
        assertEquals((26 / 65535.0).toFloat().toDouble(), typed.values("fields").getDouble(3 * 16 + 10), 0.0)
        val proof = ByteBuffer.allocate(3 * (512 * 2 + 1) * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 3..5) {
            val fields = req.fields(i)
            val time = fields.values("time").getDouble(0)
            assertTrue(time > 0.0 && time < 1.0)
            proof.putFloat(time.toFloat())
            for (key in listOf("state", "target_velocity")) {
                val row = fields.values(key)
                assertEquals(512, row.length())
                repeat(row.length()) { proof.putFloat(row.getDouble(it).toFloat()) }
            }
        }
        // Independent source-initializer, codec and flow replay, not an
        // assertion based only on values produced by the intake itself.
        assertEquals("a96442ca240bf6c7f20ea46d5c480b3308035fc697d376f35186073d417a4253", hash(proof.array()))
    }

    @Test fun exactClockExtentAndChannelContractFailClosedEvenWithNewHashes() {
        for (at in listOf(0, 4, 8, 12, 16, 20, 22, 24, 28, 32, 34, 36, 40, -1, -2)) {
            val study = inputs[2]
            val raw = if (at < 0) study.wave.copyOf(study.wave.size + if (at == -1) 1 else -1)
                else study.wave.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            val changed = inputs.toMutableList()
            changed[2] = study.copy(wave = raw, waveSha256 = hash(raw))
            refuses { intake.inspect(changed, bounds, held) }
        }
    }

    @Test fun missingOrChangedRightsSourceRolesGraphAndAnnotationAreRefused() {
        fun study(i: Int, change: (Study) -> Study) = inputs.toMutableList().apply { set(i, change(get(i))) }
        fun invalid(rows: List<Study>) = refuses { intake.inspect(rows, bounds, held) }
        invalid(inputs.drop(1))
        invalid(inputs.reversed())
        invalid(study(0) { it.copy(rightsReceiptSha256 = "0".repeat(64)) })
        invalid(study(0) { it.copy(wave = it.wave.copyOf().apply { this[100] = 0 }) })
        invalid(study(1) { it.copy(reference = inputs[0].reference) })
        invalid(study(0) { it.copy(guide = inputs[1].guide) })
        invalid(study(0) { it.copy(guide = it.guide!!.copy(brief = "É0")) })
        invalid(study(1) { it.copy(guide = it.guide!!.copy(scoreOrForm = "É".repeat(48))) })
        invalid(study(3) { it.copy(guide = it.guide!!.copy(brief = "\uD800")) })
        invalid(study(5) { it.copy(event = null) })
        invalid(study(5) { it.copy(event = Event("noise", 73, 73)) })
        invalid(study(5) { it.copy(event = Event("noise", 1, intake.FRAMES + 1)) })
        invalid(study(5) { it.copy(event = Event("chime\n", 1, 50)) })
        invalid(study(2) { it.copy(wave = inputs[3].wave, waveSha256 = inputs[3].waveSha256) })
        refuses { intake.inspect(inputs, bounds, held + inputs[4].waveSha256) }
        refuses { intake.request(graph, inputs, bounds, held, approved) { false } }
        var count = 0
        refuses { intake.request(graph, inputs, bounds, held, approved) { ++count == 1 } }
        refuses { intake.request(graph.copyOf().apply { this[8] = 0 }, inputs, bounds, held, approved) { true } }
        val changedLiteral = graph.toString(Charsets.UTF_8).replaceFirst("1000.0", "1000.1")
        assertNotEquals(graph.toString(Charsets.UTF_8), changedLiteral)
        refuses { intake.request(p.utf8(changedLiteral), inputs, bounds, held, approved) { true } }
        refuses { intake.request(graph, inputs, "Changed", held, approved) { true } }
        for (rows in listOf(study(5) { it.copy(event = it.event!!.copy(onsetFrame = 11)) },
            study(1) { it.copy(guide = it.guide!!.copy(scoreOrForm = "new")) },
            study(2) { it.copy(rightsReceiptSha256 = p.digest("replacement")) },
            study(3) { it.copy(reference = "replacement") })) {
            refuses { intake.request(graph, rows, bounds, held, approved) { true } }
        }
    }
}
