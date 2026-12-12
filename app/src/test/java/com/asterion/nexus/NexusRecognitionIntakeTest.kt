package com.asterion.nexus

import java.io.File
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Two neutral colour blocks. The sheet, not a recognizer, supplies the supervision. */
class NexusRecognitionIntakeTest {
    private val image = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAgAAAAGCAIAAABxZ0isAAAAHklEQVR4nGO4ZCQHR3VIgIEoCS6j63CEWwJZO1ESAGFlOvFB7sNUAAAAAElFTkSuQmCC")
    private val refs = listOf("local:original", "local:observations")
    private val scope = "Neutral fixture, construction only"
    private val source = "7bef03987fb23bf4cd84d99288271181f44d41e38bc1091925b28089bcba6952"
    private fun sheet(): JSONObject {
        val red = List(64) { if (it % 8 < 4 && it / 8 < 5) 1 else 0 }
        val blue = List(64) { if (it % 8 >= 4 && it / 8 >= 3) 1 else 0 }
        val boxes = listOf(0, 0, .5, .67, .5, .33, 1, 1)
        val truth = JSONObject().put("brief", "Regions").put("masks", JSONArray(red + blue))
            .put("knownness", JSONArray(listOf(1, 0))).put("knownness_valid", JSONArray(listOf(1, 0)))
            .put("classes", JSONArray(listOf(0, 1))).put("boxes", JSONArray(boxes))
            .put("positions", JSONArray(boxes)).put("box_variance", JSONArray(List(8) { 0 }))
            .put("depth_variance", JSONArray(List(64) { 0 }))
            .put("depth_valid", JSONArray(List(64) { red[it] + blue[it] }))
            .put("inverse_depth", JSONArray(List(64) { red[it] + blue[it] * .5 }))
        for ((key, size) in mapOf("mask_valid" to 128, "boxes_valid" to 8, "positions_valid" to 8,
            "visibility" to 4, "visibility_valid" to 4)) truth.put(key, JSONArray(List(size) { 1 }))
        val construction = JSONObject().put("labels", JSONArray(listOf("red", "blue")))
            .put("valid", JSONArray(listOf(1, 1))).put("adjacency", JSONArray(listOf(.75, .25, .25, .75)))
            .put("fields", JSONArray(boxes.chunked(4).flatMap { it + List(12) { 0 } }))
        fun answer(question: String, reply: String) = JSONObject().put("brief", question).put("response", reply)
        return JSONObject().put("schema", "nexus.initial-recognition-observations/1").put("source", source)
            .put("perception", truth).put("construction", construction)
            .put("native-observation", answer("What blocks?", "red and blue"))
            .put("native-conditioning", answer("On left?", "red").put("condition", "hue"))
            .put("observation-correction", answer("On right?", "blue").put("prior", "red"))
    }

    private fun raw(labels: JSONObject = sheet()) = listOf(image, labels.toString().toByteArray())
    private val asset get() = File("src/main/assets/" + NexusRecognitionIntake.ASSET).readBytes()
    internal fun request(): JSONObject {
        val labels = raw()
        val pin = NexusRecognitionIntake.inspect(refs, labels, scope)
        return NexusRecognitionIntake.request(asset, refs, labels, scope, pin)
    }

    @Test fun projectedOriginalAndFourExactStages() {
        val request = request()
        val pages = request.getJSONArray("samples")
        assertEquals(4, pages.length())
        for (i in 0..3) {
            val page = pages.getJSONObject(i)
            assertEquals("stage-$i", page.get("stage"))
            assertEquals(source, page.getJSONArray("evidence").get(0))
            assertEquals(NexusCorpusProtocol.hex(image), page.get("recognition"))
            assertFalse(page.getJSONObject("fields").has("image"))
        }
        assertTrue(pages.getJSONObject(2).getJSONObject("fields").has("condition_tokens"))
        assertTrue(pages.getJSONObject(3).getJSONObject("fields").has("prior_tokens"))
    }

    @Test fun rejectUnobservedOrReplacedEvidence() {
        val pin = NexusRecognitionIntake.inspect(refs, raw(), scope)
        val gap = sheet().apply { getJSONObject("perception").remove("knownness_valid") }
        val swapped = sheet().apply { getJSONObject("observation-correction").put("response", "green") }
        assertTrue(runCatching { NexusRecognitionIntake.inspect(refs, raw(gap), scope) }.isFailure)
        assertTrue(runCatching { NexusRecognitionIntake.request(asset, refs, raw(swapped), scope, pin) }.isFailure)
        assertTrue(runCatching { NexusRecognitionIntake.request(asset, refs.reversed(), raw(), scope, pin) }.isFailure)
    }
}
