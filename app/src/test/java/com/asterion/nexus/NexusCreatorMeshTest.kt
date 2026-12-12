package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.math.sqrt

/** Neutral source and summary data. No signer, optimizer or owner input. */
class NexusCreatorMeshTest {
    private val p = NexusCorpusProtocol
    private val task = NexusCreatorTask("efa8497d-215f-4956-b4b2-710817bdec99", "E03", "Neutral mesh",
        listOf(NexusCreatorTask.Original("content://fixture/mesh", "My mesh")), null, 1740000000000L,
        stage = NexusCreatorTask.Stage.PREPARED, acquire = true)
    private val surface = buildString {
        for (y in 0..2) for (x in 0..4) append("v $x $y ${x*y/8.0}\n")
        for (y in 0..1) for (x in 0..3) {
            val a = 5 * y + x + 1
            append("f $a ${a+1} ${a+6}\nf $a ${a+6} ${a+5}\n")
        }
    }.toByteArray()
    private fun sha(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun study(data: ByteArray): JSONObject {
        val author = NexusCreatorCurriculum(task.id, "E03", NexusCreatorFit.binding(task), 1)
        val pin = sha(data)
        author.add(pin) { count, emit -> author.geometry(pin, data, count, {}, emit) }
        return author.request()
    }
    private fun raw(request: JSONObject) = p.utf8(p.canonical(request.getJSONArray("samples").getJSONObject(15)))
    private fun summary(data: ByteArray, sample: ByteArray) = JSONObject()
        .put("profile", "E03").put("approvalBinding", NexusCreatorFit.binding(task))
        .put("originalCount", 1).put("originalDigests", JSONArray(listOf(sha(data))))
        .put("step", 16).put("steps", 16).put("parameterCount", 999L).put("loss", .12)
        .put("complete", true).put("objective", "cross_entropy + mse").put("digest", "c".repeat(64))
        .put("requestSha256", "d".repeat(64)).put("historical", false).put("staged", false)
        .put("lastObservation", JSONObject().put("ordinal", 15).put("sampleSha256", sha(sample))
            .put("reportedOrdinalMatches", true))
    private fun rejects(block: () -> Any?) { assertTrue(runCatching { block() }.isFailure) }

    @Test fun exactLastRetainedPageRecoversIndexedGeometryWithoutOriginal() {
        val parent = Files.createTempDirectory("retained-window").toFile()
        try {
            val request = study(surface)
            val root = File(parent, "nexus-creator-components/" + task.id + "/spans")
            val sample = raw(request)
            rejects { NexusCreatorSpans.observed(parent, task.id, sha(sample)) }
            assertFalse(root.exists())
            assertTrue(root.mkdirs())
            val stored = NexusCreatorSpans(root).stage(request) {}
            val last = stored.getJSONArray("samples").getJSONObject(15)
            assertEquals(sha(sample), last.getString("sampleSha256"))
            val fit = NexusCreatorFit.read(task, summary(surface, sample))
            val observed = checkNotNull(fit.mesh)
            val bytes = NexusCreatorSpans.observed(parent, task.id, observed.sample)
            assertArrayEquals(sample, bytes)
            val mesh = NexusCreatorMesh.read(task, fit, bytes)
            assertEquals(sha(surface), mesh.original)
            assertEquals(10, mesh.points.size)
            assertEquals(8, mesh.triangles.size)
            assertEquals(listOf(0,1,2), mesh.triangles.first())
            assertEquals(listOf(0,2,3), mesh.triangles[1])
            assertEquals(1.0 / sqrt(21.0), mesh.points.first().y, 1e-6)
            val front = mesh.project(0.0, 0.0)
            val side = mesh.project(90.0, 0.0)
            assertNotEquals(front, side)
            for (i in front.indices) {
                assertTrue(front[i].norm <= 1.000001)
                assertEquals(front[i].z, side[i].x, 1e-10)
                assertEquals(-front[i].x, side[i].z, 1e-10)
            }
            rejects { mesh.project(Double.NaN, 0.0) }
            val page = File(root, "sample-" + observed.sample + ".json")
            page.writeBytes(sample.copyOf().apply { this[0] = 0 })
            rejects { NexusCreatorSpans.observed(parent, task.id, observed.sample) }
            page.writeBytes(ByteArray(1_048_577))
            rejects { NexusCreatorSpans.observed(parent, task.id, observed.sample) }
            rejects { NexusCreatorSpans.observed(parent, "../" + task.id, observed.sample) }
            rejects { NexusCreatorSpans.observed(parent, task.id, "../bad") }
        } finally { parent.deleteRecursively() }
    }

    @Test fun onlyCommittedCurrentMeshStudiesHaveAViewAndNoneCanContinueText() {
        val bytes = raw(study(surface))
        val row = summary(surface, bytes)
        fun checkHidden(j: JSONObject) = assertNull(NexusCreatorFit.read(task, j).mesh)
        assertTrue(NexusCreatorJobs.hasReadableStudy(listOf("bad","found"), "E03") { if (it == "bad") error("bad") else task })
        assertFalse(NexusCreatorJobs.study(task, "E07"))
        assertFalse(NexusCreatorJobs.study(task.copy(acquire = false), "E03"))
        assertFalse(NexusCreatorContinuation.study(task, "E03"))
        assertFalse(NexusCreatorContinuation.eligible(task, NexusCreatorFit.read(task, row)))
        checkHidden(p.copy(row).put("staged", true))
        checkHidden(p.copy(row).put("historical", true))
        checkHidden(p.copy(row).put("objective", "mse"))
        checkHidden(p.copy(row).put("step", 8).put("complete", false))
        for (key in listOf("requestSha256", "historical", "staged", "lastObservation"))
            checkHidden(p.copy(row).apply { remove(key) })
        for ((key, value) in listOf("ordinal" to 14, "ordinal" to "15", "reportedOrdinalMatches" to "true",
                "reportedOrdinalMatches" to false, "sampleSha256" to "xyz"))
            checkHidden(p.copy(row).apply { getJSONObject("lastObservation").put(key, value) })
        assertNull(NexusCreatorFit.read(task.copy(stage = NexusCreatorTask.Stage.CANCELLED), row).mesh)
    }

    @Test fun aChangedRootOrEventCannotStandInForTheActualMeasuredPatch() {
        val original = raw(study(surface))
        val fit = NexusCreatorFit.read(task, summary(surface, original))
        rejects { NexusCreatorMesh.read(task, fit, original + byteArrayOf(32)) }
        rejects { NexusCreatorMesh.read(task.copy(objective = "another"), fit, original) }
        rejects { NexusCreatorMesh.read(task, fit.copy(originals = listOf("e".repeat(64))), original) }
        for ((key, index, value) in listOf(Triple("coordinates", 3, 10), Triple("target", 2, 10),
                Triple("vertex_target", 33, 22), Triple("vertex_target", 33, 1), Triple("coordinates_valid", 3, 0))) {
            val bad = JSONObject(String(original, Charsets.UTF_8))
            bad.getJSONObject("fields").getJSONObject(key).getJSONArray("values").put(index, value)
            val changed = p.utf8(p.canonical(bad))
            rejects { NexusCreatorMesh.read(task, NexusCreatorFit.read(task, summary(surface, changed)), changed) }
        }
    }

    @Test fun coincidentVerticesRemainDistinctAndRepeatedFaceEventsStayCollapsed() {
        for (separate in listOf(true, false)) {
            val vertices = "v 0 0 0\nv 1 0 0\nv 0 1 0\n"
            val face = "f -3 -2 -1\n"
            val data = (if (separate) (vertices + face).repeat(16) else vertices + face.repeat(16)).toByteArray()
            val sample = raw(study(data))
            val mesh = NexusCreatorMesh.read(task, NexusCreatorFit.read(task, summary(data, sample)), sample)
            assertEquals(if (separate) 24 else 3, mesh.points.size)
            assertEquals(if (separate) 8 else 1, mesh.triangles.size)
        }
    }
}
