package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Non-musical arithmetic PCM vectors, not a reference recording or a qualified score. */
class NexusCreatorSoundTest {
    private val p = NexusCorpusProtocol
    private fun sha(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun pcm(frames: Int, gain: Int, hz: Int = 16000, cut: Int = 1280): ByteArray {
        val b = ByteBuffer.allocate(44 + frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(b.capacity() - 8).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(2).putInt(hz).putInt(hz * 4).putShort(4).putShort(16)
            .put("data".toByteArray()).putInt(frames * 4)
        repeat(frames) { i ->
            b.putShort((if (i < cut) i else 0).toShort())
            b.putShort((if (i < cut) -2 * i else gain).toShort())
        }
        return b.array()
    }
    private fun request(vararg data: ByteArray, hash: (ByteArray) -> String = ::sha,
                        check: () -> Unit = {}): JSONObject {
        val study = NexusCreatorCurriculum("30bc4df4-59f9-4c95-8180-2a771bf9ee75", "E05", p.digest("test:sound"), data.size)
        data.forEach { raw ->
            val digest = hash(raw)
            study.add(digest) { count, emit -> study.sound(digest, raw, count, check, emit) }
        }
        return study.request()
    }
    private fun fields(req: JSONObject) = req.getJSONArray("samples").getJSONObject(0).getJSONObject("fields")
    private fun source(req: JSONObject) = req.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
    private fun control(sample: JSONObject): String {
        val labels = sample.getJSONObject("scoreLabels").getJSONArray("values")
        val tokens = sample.getJSONObject("scoreTokens").getJSONArray("values")
        val text = StringBuilder()
        for (i in 0 until labels.length()) {
            val label = labels.getInt(i)
            if (label == -100) continue
            if (label != ','.code + 8) assertEquals(label, tokens.getInt(i + 1))
            text.append((label - 8).toChar())
        }
        return text.toString()
    }

    @Test fun futurePeakDoesNotConditionItsOwnFirstDecisionOrWaveformInputs() {
        val a = fields(request(pcm(2000, -24576)))
        val b = fields(request(pcm(2000, 16384)))
        for (name in listOf("scoreMemory", "input", "media", "scoreValid"))
            assertTrue(p.same(a.getJSONObject(name), b.getJSONObject(name)))
        val prefix = "{\"gain\":"
        for (i in prefix.indices) for (sample in listOf(a,b))
            assertEquals(prefix[i].code + 8, sample.getJSONObject("scoreTokens").getJSONArray("values").getInt(i))
        val expected = a.getJSONObject("scoreTarget").getJSONArray("values")
        val valid = a.getJSONObject("scoreValid").getJSONArray("values")
        for (j in 0 until valid.length()) assertEquals(if (j / 8 == prefix.lastIndex) 1 else 0, valid.getInt(j))
        val offset = prefix.lastIndex * 8
        assertEquals(0.0, expected.getDouble(offset + 2), 0.0)
        assertEquals(0.75, expected.getDouble(offset + 6), 0.0)
        assertEquals("0.75,", control(a))
        assertEquals("0.5,", control(b))
        val memory = a.getJSONObject("scoreMemory").getJSONArray("values")
        assertEquals(319.0 / 32768, memory.getDouble(2), 0.0)
        assertEquals(638.0 / 32768, memory.getDouble(6), 0.0)
    }

    @Test fun fullScaleSilenceAndOnePcmCodeUseExactDecimalTargets() {
        for ((code, expected) in listOf(-32768 to "1,", 0 to "0,", 1 to "0.000030517578125,")) {
            val raw = pcm(32, code, cut = 24)
            val req = request(raw)
            val row = source(req).getJSONArray("scoreWindows").getJSONObject(0)
            assertEquals(sha(raw), row.getString("sourceSha256"))
            assertEquals(6, row.getInt("blockFrames"))
            assertEquals(24, row.getInt("targetStart"))
            assertEquals(expected, control(fields(req)))
        }
    }

    @Test fun signedStructureHeadAndScoreProjectionShareTheExactCausalState() {
        val req = request(pcm(2200, -2000))
        val plan = req.getJSONObject("proposal")
        val arch = plan.getJSONObject("architecture")
        assertEquals("structure", source(req).getString("sequenceRoot"))
        val graph = arch.getJSONObject("programs").getJSONObject("audio.stereo-continuation")
        val nodes = graph.getJSONArray("nodes")
        assertTrue(nodes.length() <= arch.getJSONObject("limits").getInt("maximum_nodes"))
        val byId = (0 until nodes.length()).map { nodes.getJSONObject(it) }.associateBy { it.getString("id") }
        val outputs = graph.getJSONObject("outputs")
        val logits = byId.getValue(outputs.getString("scoreLogits")).getJSONArray("inputs")
        val response = byId.getValue(outputs.getString("scoreResponse")).getJSONArray("inputs")
        assertEquals("parameter/structure.logits.weight", logits.getString(1))
        assertEquals("parameter/score_context.weight", response.getString(1))
        assertEquals(logits.getString(0), response.getString(0))
        assertTrue(byId.values.any { it.getString("op") == "attention" &&
            it.getJSONObject("attrs").getBoolean("causal") &&
            byId.getValue(it.getJSONArray("inputs").getString(0)).getJSONArray("inputs")
                .getString(1).startsWith("parameter/structure.") })
        val objectives = plan.getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0).getJSONArray("objectives")
        assertEquals("cross_entropy", objectives.getJSONObject(2).getString("kind"))
        assertEquals("scoreValid", objectives.getJSONObject(3).getString("validity"))
    }

    @Test fun rejectUnverifiedOriginalClockSwitchAndCancellation() {
        val raw = pcm(2200, 10)
        assertTrue(runCatching { request(raw, hash = { p.digest("other") }) }.isFailure)
        assertTrue(runCatching { request(raw, pcm(2200, 10, hz = 44100)) }.isFailure)
        var calls = 0
        assertTrue(runCatching { request(raw, check = { if (++calls == 8) throw InterruptedException() }) }
            .exceptionOrNull() is InterruptedException)
    }
}
