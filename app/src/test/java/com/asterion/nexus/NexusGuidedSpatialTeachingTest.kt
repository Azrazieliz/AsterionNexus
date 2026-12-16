package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/** Neutral authored bytes only. These fixtures are never installed as
 * training lessons, permission records or independent qualification. */
class NexusGuidedSpatialTeachingTest {
    private val t = NexusGuidedSpatialTeaching
    private fun clip(): ByteArray {
        val out = ByteArrayOutputStream()
        val stream = DataOutputStream(out)
        stream.writeLong(0x89504e470d0a1a0aUL.toLong())
        fun chunk(name: String, raw: ByteArray) {
            val tag = name.toByteArray(Charsets.US_ASCII)
            stream.writeInt(raw.size); stream.write(tag); stream.write(raw)
            stream.writeInt(CRC32().also { it.update(tag); it.update(raw) }.value.toInt())
        }
        chunk("IHDR", ByteBuffer.allocate(13).putInt(16).putInt(16).putInt(0x08060000).put(0).array())
        chunk("sRGB", byteArrayOf(0))
        chunk("acTL", ByteBuffer.allocate(8).putInt(8).putInt(2).array())
        var sequence = 0
        for (frame in 0 until 8) {
            chunk("fcTL", ByteBuffer.allocate(26).putInt(sequence++).putInt(16).putInt(16)
                .putInt(0).putInt(0).putShort((frame + 1).toShort()).putShort(100).putShort(0).array())
            val encoded = ByteArrayOutputStream()
            DeflaterOutputStream(encoded).use { compressed ->
                repeat(16) {
                    compressed.write(0)
                    repeat(16) { compressed.write(frame * 24); compressed.write(0); compressed.write(0); compressed.write(255) }
                }
            }
            if (frame == 0) chunk("IDAT", encoded.toByteArray())
            else chunk("fdAT", ByteBuffer.allocate(encoded.size() + 4).putInt(sequence++).put(encoded.toByteArray()).array())
        }
        chunk("IEND", byteArrayOf())
        return out.toByteArray()
    }

    @Test fun timingComesFromTheExactOriginalAndChangedBytesAreRejected() {
        val original = clip()
        val clock = t.clock(original) {}
        assertEquals(2L, clock.plays)
        assertEquals((1..8).map { it to 100 }, clock.durations)
        val changed = original.clone().apply { this[size / 2] = (this[size / 2].toInt() xor 1).toByte() }
        assertTrue(runCatching { t.clock(changed) {} }.isFailure)
    }

    @Test fun onlyMarkedPartsAndEditableCellsBecomeKnownAnnotations() {
        val original = clip()
        val note = t.animation(NexusSpatialIntake.hash(original), t.clock(original) {}, "A sliding marker",
            "Move from left to right", "One visible marker", "Keep its red colour",
            listOf(t.Part("marker", .1f, .5f, .8f, .5f)), setOf(3, 5), false)
        val typed = note.getJSONObject("construction")
        assertEquals("[1,0,0,0]", typed.getJSONObject("valid").getJSONArray("values").toString())
        val fields = typed.getJSONObject("fields").getJSONArray("values")
        assertTrue((16 until fields.length()).all { fields.getDouble(it) == 0.0 })
        val mask = note.getJSONObject("correction").getJSONObject("editable_valid").getJSONArray("values")
        assertEquals(2, (0 until mask.length()).count { mask.getInt(it) == 1 })
        assertEquals(0, mask.getInt(4))
        assertEquals("asterion.digital-animation-study/1", NexusSpatialIntake.document(t.bytes(note)).getString("schema"))
    }

    @Test fun absentMarksAndUnassertedFullFrameProtectionCannotBecomeTrainingLabels() {
        val clock = t.Clock(List(8) { 1 to 10 }, 1)
        val part = listOf(t.Part("marker", .1f, .2f, .3f, .4f))
        assertTrue(runCatching { t.animation("a".repeat(64), clock, "Move", "Move", "Scene", "Colour", part, emptySet(), false) }.isFailure)
        assertTrue(runCatching { t.animation("a".repeat(64), clock, "Move", "Move", "Scene", "Colour", part, setOf(1), true) }.isFailure)
        assertTrue(runCatching { t.animation("a".repeat(64), clock, "Move", "Move", "Scene", "Colour",
            listOf(t.Part("marker", Float.NaN, .2f, .3f, .4f)), setOf(1), false) }.isFailure)
    }

    @Test fun changingAnOriginalOrAnAnnotationSelectsAnotherJob() {
        fun body(uri: String, sha: String, description: String) = JSONObject().put("profile", "E04")
            .put("originals", JSONArray().put(JSONObject().put("uri", uri).put("sha256", sha)))
            .put("description", description)
        val first = body("content://local/one", "a".repeat(64), "move")
        val originalJob = t.job(NexusCorpusProtocol.digest(first))
        assertEquals(originalJob, t.job(NexusCorpusProtocol.digest(JSONObject(first.toString()))))
        assertNotEquals(originalJob, t.job(NexusCorpusProtocol.digest(body("content://local/two", "a".repeat(64), "move"))))
        assertNotEquals(originalJob, t.job(NexusCorpusProtocol.digest(body("content://local/one", "b".repeat(64), "move"))))
        assertNotEquals(originalJob, t.job(NexusCorpusProtocol.digest(body("content://local/one", "a".repeat(64), "stop"))))
    }
}
