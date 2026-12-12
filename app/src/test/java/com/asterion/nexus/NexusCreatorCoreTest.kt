package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.math.*

class NexusCreatorCoreTest {
    private val hash = "b".repeat(64)

    @Test fun noSilentRetargetOfRetainedAuthority() {
        val fields = listOf("generation", "grantPin", "creatorGrantPin", "workingSourcePin", "dependencies", "keyUri",
            "reviewerUri", "creatorKeyUri", "targetNamespace", "targetDerivative", "revision")
        val initial = JSONObject().put("id", hash).put("workingName", "original").put("state", "blocked")
        val before = NexusCreatorCore.selectionId(initial)
        for (field in fields) {
            assertNotEquals(before, NexusCreatorCore.selectionId(JSONObject(initial.toString()).put(field, "different")))
        }
        assertEquals(before, NexusCreatorCore.selectionId(initial.put("lastProgress", 1)))
    }

    private fun reviewed() = JSONObject().put("protocol", "asterion.native-creator/1").put("nativeAuthority", true)
        .put("protectedTruthExposed", false).put("namespace", "target").put("derivative", "K03")
        .put("revision", hash).put("phase", "publication").put("published", false)
        .put("verification", JSONObject().put("candidateRevision", hash).put("candidateSha256", hash)
            .put("actualExecution", true).put("independent", true))

    @Test fun completedOnlyAfterReopeningExactReviewedBytes() {
        val live = reviewed()
        fun result() = NexusCreatorCore.conclusion(live, "target", "K03").getString("state")
        assertEquals("review", result())
        live.put("published", true).put("phase", "complete")
        assertTrue(runCatching { result() }.isFailure)
        live.put("publishedSha256", hash).put("publishedBytes", 123L).put("publicationReadbackVerified", true)
        assertEquals("completed", result())
        for ((key, replacement) in mapOf("namespace" to "other", "derivative" to "E09", "protectedTruthExposed" to true,
                "publishedSha256" to "a".repeat(64), "publishedBytes" to 0, "nativeAuthority" to false)) {
            val changed = JSONObject(live.toString()).put(key, replacement)
            assertTrue(runCatching { NexusCreatorCore.conclusion(changed, "target", "K03") }.isFailure)
        }
        live.getJSONObject("verification").put("actualExecution", false)
        assertTrue(runCatching { result() }.isFailure)
    }

    private fun sha(bytes: ByteArray) = NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun archive(fault: String = ""): ByteArray {
        val files = linkedMapOf<String, ByteArray>()
        val rig = JSONObject().put("units", "m").put("duration_s", 1).put("frame_count", 8).put("fps", 8)
            .put("link_lengths_m", JSONArray("[0.04,0.03]"))
            .put("landmark_materials_srgb", JSONObject().put("root", "#FF0000").put("elbow", "#00FF00").put("tip", "#0000FF"))
        val joints = JSONArray()
        val names = listOf("Root", "Shoulder", "Elbow", "Tip")
        for (i in names.indices) {
            val joint = JSONObject().put("name", names[i]).put("parent", names.getOrNull(i - 1) ?: JSONObject.NULL)
                .put("rest_rotation_xyzw", JSONArray("[0,0,0,1]"))
                .put("rest_translation_m", JSONArray(listOf(listOf(0.0,0.0,.04,.03)[i],0,0)))
            if (i == 0) joint.put("fixed", true)
            if (i in 1..2) joint.put("axis_local", JSONArray("[0,0,1]")).put("type", "revolute")
            joints.put(joint)
        }
        files["rig_rest.json"] = rig.put("joints", joints).toString().toByteArray()
        files["camera.json"] = JSONObject().put("width_px", 192).put("height_px", 192)
            .put("model", "orthographic").put("lens_distortion", "none").put("rolling_shutter", false)
            .put("projection_world_to_image", JSONArray("[[1000,0,0,96.5],[0,-1000,0,96.5]]")).toString().toByteArray()
        val clock = StringBuilder("frame_index,file,time_numerator,time_denominator,time_s,png_sha256\n")
        for (i in 0 until 8) {
            val path = "frames/frame_" + i.toString().padStart(4, '0') + ".png"
            val image = BufferedImage(192, 192, BufferedImage.TYPE_INT_RGB)
            fun disk(x: Int, y: Int, rgb: Int) {
                for (u in -4..4) for (v in -4..4) if (u*u + v*v <= 16) image.setRGB(x+u, y+v, rgb)
            }
            disk(96, 96, 0xff0000)
            disk(136, 96, 0x00ff00)
            if (fault != "missing" || i != 3) {
                val angle = PI / 4 * sin(i * PI / 4)
                disk(136 + (30 * cos(angle)).roundToInt(), 96 - (30 * sin(angle)).roundToInt(), 0x0000ff)
            }
            val raw = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
            files[path] = raw
            val time = if (fault == "clock" && i == 2) 1 else i
            clock.append(listOf(i, path, time, 8, i / 8.0, sha(raw)).joinToString(",")).append('\n')
        }
        files["frame_times.csv"] = clock.toString().toByteArray()
        if (fault == "traversal") files["../bad"] = byteArrayOf(1)
        files["MANIFEST.sha256"] = files.map { (key, raw) -> sha(raw) + "  " + key }.joinToString("\n").toByteArray()
        if (fault == "tampered") files["rig_rest.json"] = byteArrayOf(123, 125)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((path, bytes) in files) {
                zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun solve(input: ByteArray) = NexusCreatorMotion.author(input, { bytes, w, h ->
        ImageIO.read(bytes.inputStream()).getRGB(0, 0, w, h, null, 0, w)
    }, {}, {})

    @Test fun digitalRigProducesNewContinuousControlsWithoutAStoredTrack() {
        val source = archive()
        val motion = JSONObject(solve(source).toString())
        assertEquals(sha(source), motion.getString("sourceSha256"))
        assertEquals(8, motion.getJSONArray("controlsRadians").length())
        val at = NexusCreatorMotion.evaluate(motion, .25)
        assertEquals(.0, at[0], .01)
        assertEquals(PI / 4, at[1], .03)
        val mid = NexusCreatorMotion.evaluate(motion, .0625)
        assertTrue(mid[1] in .2.. .4)
        assertArrayEquals(mid, NexusCreatorMotion.evaluate(motion, -.9375), 1e-10)
    }

    @Test fun missingMarkersAndUnboundArchivesCannotCreateControls() {
        for (bad in listOf("missing", "clock", "tampered", "traversal")) {
            assertTrue(bad, runCatching { solve(archive(bad)) }.isFailure)
        }
    }

    @Test fun cancellationInterruptsBeforeDecodingAnyMorePixels() {
        val source = archive()
        val stopped = IllegalStateException("stop")
        val problem = runCatching {
            NexusCreatorMotion.author(source, { _, _, _ -> error("unexpected decode") }, { throw stopped }, {})
        }.exceptionOrNull()
        assertSame(stopped, problem)
    }
}
