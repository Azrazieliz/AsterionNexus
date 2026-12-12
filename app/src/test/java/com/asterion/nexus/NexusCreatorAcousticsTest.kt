package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Arithmetic PCM vectors. No speech, speaker labels, transcript or private keys. */
class NexusCreatorAcousticsTest {
    private val p = NexusCorpusProtocol
    private fun digest(raw: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    private fun study(n: Int = 1) = NexusCreatorCurriculum("30bc4df4-59f9-4c95-8180-2a771bf9ee75",
        "E06", p.digest("test:acoustic"), n)
    private fun pcm(n: Int, channels: Int = 1, hz: Int = 16000, changeAt: Int = n): ByteArray {
        val stride = channels * 2
        val b = ByteBuffer.allocate(44 + n * stride).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(b.capacity() - 8).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(channels.toShort()).putInt(hz).putInt(hz * stride)
            .putShort(stride.toShort()).putShort(16).put("data".toByteArray()).putInt(n * stride)
        repeat(n) { i ->
            b.putShort((i + if (i >= changeAt) 500 else 0).toShort())
            if (channels == 2) b.putShort((3 * i).toShort())
        }
        return b.array()
    }
    private fun request(vararg data: ByteArray): JSONObject {
        val voice = study(data.size)
        data.forEach { raw ->
            val sha = digest(raw)
            voice.add(sha) { count, emit -> voice.voice(sha, raw, count, {}, emit) }
        }
        return voice.request()
    }
    private fun fields(req: JSONObject, index: Int = 0) = req.getJSONArray("samples")
        .getJSONObject(index).getJSONObject("fields")
    private fun window(req: JSONObject, index: Int = 0) = req.getJSONObject("proposal").getJSONObject("architecture")
        .getJSONObject("source").getJSONArray("acousticWindows").getJSONObject(index)
    private fun rejects(block: () -> Unit) = assertTrue(runCatching(block).isFailure)

    @Test fun changingLaterPcmCannotLeakIntoAnyOfTheThreeInputs() {
        val raw = pcm(640)
        val before = request(raw)
        val cut = window(before).getInt("targetStart")
        assertEquals(258, cut)
        val after = request(pcm(640, changeAt = cut))
        val a = fields(before)
        val b = fields(after)
        for (port in listOf("input", "media", "acousticMedia"))
            assertTrue(p.same(a.getJSONObject(port), b.getJSONObject(port)))
        assertFalse(p.same(a.getJSONObject("laterAcoustics"), b.getJSONObject("laterAcoustics")))
        val target = a.getJSONObject("laterAcoustics")
        assertEquals("[1,64,8]", target.getJSONArray("shape").toString())
        val y = target.getJSONArray("values")
        for (k in 0 until 256) {
            val at = (k / 4) * 8 + k % 4
            assertEquals((cut + k) / 32768.0, y.getDouble(at), 0.0)
            assertEquals(1.0 / 32768.0, y.getDouble(at + 4), 0.0)
        }
        assertEquals(640, window(before, 15).getInt("targetStart") + 256)
    }

    @Test fun mixedLengthsNarrowToTheSmallestRealWindowWithoutPaddingOrInventingChannels() {
        val first = pcm(650)
        val last = pcm(32, 2)
        val req = request(first, last)
        for (i in 0..15) {
            val short = i >= 8
            val window = window(req, i)
            assertEquals(digest(if (short) last else first), window.getString("sourceSha256"))
            assertEquals(if (short) 2 else 1, window.getInt("sourceChannels"))
            assertEquals(16000, window.getInt("sampleRate"))
            assertEquals(12, window.getInt("frames"))
            val at = window.getInt("firstFrame")
            assertEquals(at + 12, window.getInt("targetStart"))
            assertTrue(at + 24 <= window.getInt("sourceFrames"))
            val fields = fields(req, i)
            val x = fields.getJSONObject("acousticMedia").getJSONArray("values")
            val media = fields.getJSONObject("media").getJSONArray("values")
            assertEquals(12, x.length())
            for (j in 0..11) {
                val expected = (if (short) 2 else 1) * (at + j) / 32768.0
                assertEquals(expected, x.getDouble(j), 1e-10)
                assertEquals(expected, media.getDouble(j + 4), 1e-10)
            }
        }
    }

    @Test fun refuseDigestSubstitutionMixedClocksAndInterruptedReads() {
        val a = pcm(256)
        val b = pcm(256, hz = 44100)
        rejects { request(a, b) }
        rejects { request(pcm(31)) }
        val voice = study()
        rejects { voice.add(digest(b)) { n, emit -> voice.voice(digest(b), a, n, {}, emit) } }
        var checks = 0
        rejects { voice.add(digest(a)) { n, emit -> voice.voice(digest(a), a, n, {
            check(++checks < 7)
        }, emit) } }
        assertEquals(7, checks)
        rejects { voice.request() }
    }

    @Test fun measuredAcousticHeadReachesAnExplicitNativeObjectiveAndNeverSubmitsLabels() {
        val plan = request(pcm(4096)).getJSONObject("proposal")
        val arch = plan.getJSONObject("architecture")
        val source = arch.getJSONObject("source")
        assertEquals("voice.transcription.context", source.getString("acousticEntry"))
        val graph = arch.getJSONObject("programs").getJSONObject(source.getString("task"))
        val nodes = graph.getJSONArray("nodes")
        val path = (0 until nodes.length()).map { nodes.getJSONObject(it) }
            .filter { it.getString("id").startsWith("acoustic/") }
        assertEquals(listOf("conv", "silu", "transpose", "linear"), path.map { it.getString("op") })
        assertEquals("acousticMedia", path.first().getJSONArray("inputs").getString(0))
        assertEquals(path.last().getString("id"), graph.getJSONObject("outputs").getString("acousticContext"))
        val stage = plan.getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0)
        assertEquals(setOf("x", "media", "acousticMedia"), stage.getJSONObject("inputs").keys().asSequence().toSet())
        val objective = stage.getJSONArray("objectives").getJSONObject(2)
        assertEquals("acousticContext", objective.getString("output"))
        assertEquals("laterAcoustics", objective.getString("target"))
        assertEquals("mse", objective.getString("kind"))
    }
}
