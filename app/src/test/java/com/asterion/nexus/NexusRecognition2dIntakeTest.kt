package com.asterion.nexus

import java.io.File
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Neutral labelled blocks exercise limited teaching and exact retained
 * topology. These authored fixtures are not a learned or accepted edition. */
class NexusRecognition2dIntakeTest {
    private val image = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAgAAAAGCAIAAABxZ0isAAAAHklEQVR4nGO4ZCQHR3VIgIEoCS6j63CEWwJZO1ESAGFlOvFB7sNUAAAAAElFTkSuQmCC")
    private val sha = "7bef03987fb23bf4cd84d99288271181f44d41e38bc1091925b28089bcba6952"
    private val refs = listOf("local:neutral-original", "local:observed-2d-labels")
    private val limits = "Only these explicitly marked neutral 2D observations; no measured depth."

    private fun sheet(): JSONObject {
        val points = listOf(9, 54)
        val boxes = listOf(.125, .125, .25, .25, .75, .75, .875, .875)
        val known = listOf(1, 0)
        val perception = JSONObject().put("brief", "Find regions")
            .put("masks", JSONArray((0..1).flatMap { row -> List(64) { if (it == points[row]) 1 else 0 } }))
            .put("mask_valid", JSONArray((0..1).flatMap { row -> List(64) { if (it in listOf(points[row], 0)) 1 else 0 } }))
            .put("classes", JSONArray(listOf(0, 1)))
            .put("knownness", JSONArray(known)).put("knownness_valid", JSONArray(listOf(1, 1)))
            .put("boxes", JSONArray(boxes)).put("boxes_valid", JSONArray(List(8) { 1 }))
            .put("box_variance", JSONArray(List(8) { 0 }))
            .put("positions", JSONArray(points.flatMap { listOf((it % 8 + .5) / 8, (it / 8 + .5) / 8, 0.0, 0.0) }))
            .put("positions_valid", JSONArray(listOf(1, 1, 0, 0, 1, 1, 0, 0)))
            .put("visibility", JSONArray(listOf(1, 0, 1, 0))).put("visibility_valid", JSONArray(listOf(1, 0, 1, 0)))
        for (name in listOf("inverse_depth", "depth_valid", "depth_variance"))
            perception.put(name, JSONArray(List(64) { 0 }))
        val construction = JSONObject().put("labels", JSONArray(listOf("0", "1")))
            .put("valid", JSONArray(listOf(1, 1))).put("adjacency", JSONArray(listOf(1, 0, 0, 1)))
            .put("fields", JSONArray((0..1).flatMap { boxes.subList(it * 4, it * 4 + 4) + List(4) { 0 } + known[it] + List(7) { 0 } }))
        fun answer(question: String, reply: String) = JSONObject().put("brief", question).put("response", reply)
        return JSONObject().put("schema", "nexus.initial-recognition-observations/2")
            .put("supervision", NexusRecognitionIntake.OBSERVED_2D).put("source", sha)
            .put("perception", perception).put("construction", construction)
            .put("native-observation", answer("Which?", "Two blocks"))
            .put("native-conditioning", answer("Left?", "Red").put("condition", "Hue"))
            .put("observation-correction", answer("Right?", "Blue").put("prior", "Red"))
    }

    private fun raw(sheet: JSONObject) = listOf(image, NexusCorpusProtocol.utf8(sheet.toString()))

    @Test fun ordinary2dTeachingHasNoUnmeasuredTargetsOrInitializedHeadsInItsExecutable() {
        val selected = raw(sheet())
        val pin = NexusRecognitionIntake.inspect(refs, selected, limits)
        val asset = File("src/main/assets/" + NexusRecognitionIntake.ASSET).readBytes()
        val request = NexusRecognitionIntake.request(asset, refs, selected, limits, pin)
        val proposal = request.getJSONObject("proposal")
        val architecture = proposal.getJSONObject("architecture")
        assertEquals(NexusRecognitionIntake.OBSERVED_2D, architecture.getJSONObject("source").getString("recognitionSupervision"))
        val absent = setOf("variance", "relative_inverse_depth", "depth_variance")
        val graph = architecture.getJSONObject("programs").getJSONObject("perception")
        for (name in absent) assertFalse(graph.getJSONObject("outputs").has(name))
        for (name in listOf("depth.weight", "depth.bias", "variance.weight", "variance.bias")) {
            assertFalse(architecture.getJSONObject("parameters").has("parameter/$name"))
            assertFalse(architecture.getJSONObject("source").getJSONObject("parameterNames").has("parameter/$name"))
            assertFalse(graph.getJSONObject("parameters").has("parameter/$name"))
        }
        val available = graph.getJSONObject("parameters").keys().asSequence().toMutableSet()
        available.addAll(graph.getJSONObject("inputs").keys().asSequence().toList())
        val nodes = graph.getJSONArray("nodes")
        for (i in 0 until nodes.length()) {
            val row = nodes.getJSONObject(i)
            assertEquals("value/" + i.toString().padStart(8, '0'), row.getString("id"))
            val inputs = row.getJSONArray("inputs")
            for (j in 0 until inputs.length()) assertTrue(inputs.getString(j) in available)
            assertTrue(available.add(row.getString("id")))
        }
        val outputs = graph.getJSONObject("outputs")
        outputs.keys().asSequence().forEach { assertTrue(outputs.getString(it) in available) }
        val losses = proposal.getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0).getJSONArray("objectives")
        assertEquals(6, losses.length())
        for (i in 0 until losses.length()) assertFalse(losses.getJSONObject(i).getString("output") in absent)
        val fields = request.getJSONArray("samples").getJSONObject(0).getJSONObject("fields")
        for (name in listOf("box_variance", "inverse_depth", "depth_variance", "depth_valid")) assertFalse(fields.has(name))
    }

    @Test fun limitedModeRejectsInventedMeasurementsAndStillRequiresActualPositiveSupport() {
        for ((name, index) in listOf("box_variance" to 0, "inverse_depth" to 9, "depth_variance" to 54, "depth_valid" to 9)) {
            val changed = sheet()
            changed.getJSONObject("perception").getJSONArray(name).put(index, 1)
            assertThrows(IllegalArgumentException::class.java) { NexusRecognitionIntake.inspect(refs, raw(changed), limits) }
        }
        val unsupported = sheet().put("supervision", "full-recognition")
        assertThrows(IllegalArgumentException::class.java) { NexusRecognitionIntake.inspect(refs, raw(unsupported), limits) }
        val unsupportedClaim = sheet().put("schema", "nexus.initial-recognition-observations/1")
        assertThrows(IllegalArgumentException::class.java) { NexusRecognitionIntake.inspect(refs, raw(unsupportedClaim), limits) }
        val absent = sheet()
        absent.getJSONObject("perception").put("mask_valid", JSONArray(List(128) { 0 }))
        assertThrows(IllegalArgumentException::class.java) { NexusRecognitionIntake.inspect(refs, raw(absent), limits) }
        val uncertain = sheet()
        uncertain.getJSONObject("construction").getJSONArray("fields").put(4, .1)
        assertThrows(IllegalArgumentException::class.java) { NexusRecognitionIntake.inspect(refs, raw(uncertain), limits) }
    }
}
