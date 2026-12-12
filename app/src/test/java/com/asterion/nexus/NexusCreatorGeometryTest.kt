package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest
import kotlin.math.sqrt

class NexusCreatorGeometryTest {
    private val p = NexusCorpusProtocol
    private val job = "bbd37822-120f-4690-8d15-c4f71fc25fce"
    // A non-planar patch with shared edges, measured coordinates and varying normals.
    private val surface = buildString {
        for (y in 0..2) for (x in 0..4) append("v $x $y ${x * y / 8.0}\n")
        for (y in 0..1) for (x in 0..3) {
            val a = 5 * y + x + 1
            append("f $a ${a+1} ${a+6}\nf $a ${a+6} ${a+5}\n")
        }
    }.toByteArray()
    private fun sha(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun study(data: ByteArray = surface, pin: String = sha(data), check: () -> Unit = {}): JSONObject {
        val author = NexusCreatorCurriculum(job, "E03", p.digest("neutral geometry fixture"), 1)
        author.add(pin) { count, emit -> author.geometry(pin, data, count, check, emit) }
        return author.request()
    }
    private fun JSONObject.fields() = getJSONArray("samples").getJSONObject(0).getJSONObject("fields")
    private fun JSONObject.data(key: String) = getJSONObject(key).getJSONArray("values")
    private fun JSONArray.ints() = List(length()) { getInt(it) }

    @Test fun nonPlanarSurfaceHasCausalEventsMeasuredVerticesAndExactFacePointers() {
        val request = study()
        val source = request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val windows = source.getJSONArray("geometryWindows")
        assertEquals(16, windows.length())
        val first = windows.getJSONObject(0)
        assertEquals(0, first.getInt("firstFace"))
        assertEquals(8, windows.getJSONObject(15).getInt("firstFace"))
        assertEquals(sha(surface), first.getString("sourceSha256"))
        assertEquals(listOf(0,1,6,5,2,7,3,8,4,9), first.getJSONArray("sourceVertices").ints())
        assertEquals((0..7).toList(), first.getJSONArray("faceEvents").ints())
        val scale = first.getDouble("sourceScale")
        assertEquals(sqrt(21.0), scale, 1e-10)
        val fields = request.fields()
        val events = listOf(8) + List(10) { 9 } + List(8) { 10 } + listOf(14,2)
        assertEquals(events + List(14) { -100 }, fields.data("target").ints())
        assertEquals(listOf(1) + events + List(13) { 0 }, fields.data("input").ints())
        val valid = List(105) { if (it in 3..32) 1 else 0 }
        assertEquals(valid, fields.data("coordinates_valid").ints())
        assertEquals(valid, fields.data("normals_valid").ints())
        val xyz = fields.data("coordinates")
        val normals = fields.data("normals")
        for (row in 1..10) {
            for (j in 0..2) assertEquals(fields.data("vertices").getDouble(3*(row-1)+j),
                xyz.getDouble(3*row+j), 1e-6)
            assertEquals(1.0, (0..2).sumOf { j -> normals.getDouble(3*row+j).let { it * it } }, 1e-6)
        }
        assertEquals(0.125, xyz.getDouble(11) * scale, 1e-6)
        // The two incident faces at the origin contribute (-1/8,-1/8,2).
        assertEquals(-1.0 / sqrt(258.0), normals.getDouble(3), 1e-6)
        assertEquals(16.0 / sqrt(258.0), normals.getDouble(5), 1e-6)
        assertEquals(32, fields.data("native").length())
        assertEquals(sqrt(65.0) / 8.0, fields.data("native").getDouble(6) * scale * scale, 1e-6)
        val faces = fields.data("vertex_target").ints()
        assertTrue(faces.take(33).all { it == -100 } && faces.drop(57).all { it == -100 })
        assertEquals(listOf(0,1,2,0,2,3), faces.subList(33,39))
        assertTrue(faces.subList(33,57).all { it in 0..9 })
        assertEquals(List(10) { 0 } + List(14) { -1_000_000_000 }, fields.data("pointerMask").ints())
    }

    @Test fun geometryStudyBindsOnlyTheMeasuredFilesHeads() {
        val proposal = study().getJSONObject("proposal")
        val arch = proposal.getJSONObject("architecture")
        assertEquals("measured-obj-program/1", arch.getJSONObject("source").getString("geometry"))
        val stage = proposal.getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0)
        val graph = arch.getJSONObject("programs").getJSONObject(stage.getString("entry"))
        assertEquals("geometry", graph.getString("entry"))
        // Compared against Files portable.lower(geometry): 38 reachable nodes
        // plus one add for right-hand padding and 26 owned parameter slots.
        assertEquals("6e7514ccb628467219bc0f50162cf60b557a1339df3479d559f591241d34c1a8", p.digest(graph))
        assertEquals(setOf("logits", "coordinates", "normals", "vertex_pointer"),
            graph.getJSONObject("outputs").keys().asSequence().toSet())
        val losses = stage.getJSONArray("objectives")
        assertEquals(4, losses.length())
        for (i in 1..2) {
            val loss = losses.getJSONObject(i)
            assertEquals("mse", loss.getString("kind"))
            assertEquals(loss.getString("target") + "_valid", loss.getString("validity"))
        }
        val pointer = losses.getJSONObject(3)
        assertEquals("cross_entropy", pointer.getString("kind"))
        assertEquals(3, pointer.getInt("class_axis"))
        assertEquals(-100, pointer.getInt("ignore_index"))
    }

    @Test fun disconnectedCoincidentIndicesAreNeverWeldedOrTruncated() {
        val data = "v 0 0 0\nv 1 0 0\nv 0 1 0\nf -3 -2 -1\n".repeat(16).toByteArray()
        val fields = study(data).fields()
        assertEquals(listOf(8) + List(24) { 9 } + List(8) { 10 } + listOf(14,2),
            fields.data("target").ints())
        assertTrue(fields.data("pointerMask").ints().all { it == 0 })
        assertEquals((0..23).toList(), fields.data("vertex_target").ints().subList(75,99))
    }

    @Test fun rejectChangedCancelledDegenerateAndConflictingInputs() {
        assertTrue(runCatching { study(pin = sha(surface + 1.toByte())) }.isFailure)
        assertTrue(runCatching { study(check = { throw InterruptedException() }) }
            .exceptionOrNull() is InterruptedException)
        val base = "v 0 0 0\nv 1 0 0\nv 0 1 0\n"
        for (invalid in listOf("f 1 2 2", "f 1 3 2", "f -4 1 3")) {
            val raw = (base + invalid + "\n" + "f 1 2 3\n".repeat(15)).toByteArray()
            assertTrue(invalid, runCatching { study(raw) }.isFailure)
        }
    }
}
