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

    private fun marked(): NexusRecognitionDrawing.Draft {
        fun region(p: Int, absent: Int, category: Int) = NexusRecognitionDrawing.Region()
            .mark(p, NexusRecognitionDrawing.Tool.POINT)
            .mark(absent, NexusRecognitionDrawing.Tool.OUTSIDE)
            .copy(category = category, known = category == 0, variance = "0,125",
                depth = "0.5", depthVariance = "0.01")
        return NexusRecognitionDrawing.Draft(listOf(region(9, 18, 0), region(54, 45, 1)),
            listOf("Regions?", "Which?", "Two blocks", "Left?", "Color", "Red", "Right?", "Red", "Blue"))
    }

    @Test fun localDrawingKeepsAbsentSeparateFromUnobservedAndUsesProductionQuerySlots() {
        val text = NexusRecognitionDrawing.encode(source, marked())
        val bytes = text.toByteArray()
        val pair = listOf(image, bytes)
        val pin = NexusRecognitionIntake.inspect(refs, pair, scope)
        assertEquals(source, pin.original)
        assertEquals(NexusCorpusProtocol.digest(text), pin.labels)
        val sheet = JSONObject(text)
        val truth = sheet.getJSONObject("perception")
        fun count(name: String): Int {
            val array = truth.getJSONArray(name)
            return (0 until array.length()).count { array.getInt(it) == 1 }
        }
        assertEquals(2, count("masks"))
        assertEquals(4, count("mask_valid"))
        assertEquals(1, truth.getJSONArray("mask_valid").getInt(18))
        assertEquals(0, truth.getJSONArray("masks").getInt(18))
        assertEquals(0, truth.getJSONArray("mask_valid").getInt(19))
        assertEquals(2, count("depth_valid"))
        assertEquals(2, count("visibility_valid"))
        assertEquals(4, count("positions_valid"))
        val graph = sheet.getJSONObject("construction")
        assertEquals("0", graph.getJSONArray("labels").getString(0))
        assertEquals("1", graph.getJSONArray("labels").getString(1))
        val fields = graph.getJSONArray("fields")
        assertEquals(32, fields.length())
        for (i in 0..1) {
            for (edge in 0..3) {
                assertEquals(truth.getJSONArray("boxes").getDouble(i * 4 + edge), fields.getDouble(16 * i + edge), 0.0)
                assertEquals(0.125, fields.getDouble(16 * i + 4 + edge), 0.0)
            }
            assertEquals(1 - i, fields.getInt(16 * i + 8))
            for (reserved in 9..15) assertEquals(0, fields.getInt(16 * i + reserved))
        }
        val request = NexusRecognitionIntake.request(asset, refs, pair, scope, pin)
        assertEquals(4, request.getJSONArray("samples").length())
        assertThrows(IllegalArgumentException::class.java) {
            NexusRecognitionIntake.observations("0".repeat(64), bytes)
        }
    }

    @Test fun movingLandmarksOrBoundsInvalidatesMeasurementsAndMissingEvidenceIsNotInvented() {
        val example = marked()
        val first = example.regions.first()
        val moved = first.mark(5, NexusRecognitionDrawing.Tool.POINT)
        assertTrue(moved.variance.isEmpty() && moved.depth.isEmpty() && moved.depthVariance.isEmpty())
        for (bad in listOf(moved, first.mark(9, NexusRecognitionDrawing.Tool.CLEAR),
            first.copy(known = null), first.copy(category = null), first.copy(variance = ""),
            first.copy(depth = "-1"), first.copy(depthVariance = "NaN"), first.copy(depth = "1e-500"))) {
            assertThrows(IllegalArgumentException::class.java) {
                NexusRecognitionDrawing.encode(source, example.copy(regions = listOf(bad, example.regions[1])))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            NexusRecognitionDrawing.encode(source, example.copy(regions = listOf(first, first)))
        }
    }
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
    @Test fun widerObservedRegionsLeaveUnmarkedQueriesAndDepthUnsupervised(){
        val observed=NexusRecognitionWideDrawing.Region().mark(34,NexusRecognitionDrawing.Tool.POINT)
            .mark(67,NexusRecognitionDrawing.Tool.REGION).mark(800,NexusRecognitionDrawing.Tool.OUTSIDE).copy(category=1,known=true)
        val text=listOf("Regions","What is visible?","A red block","Where?","left","A block at left","Correct hue?","blue","red")
        val draft=NexusRecognitionWideDrawing.Draft(regions=listOf(observed)+List(7){NexusRecognitionWideDrawing.Region()},text=text)
        val encoded=NexusRecognitionWideDrawing.encode(source,draft).toByteArray()
        val rows=NexusRecognitionIntake.observations(source,encoded)
        val first=rows.first()
        assertEquals(listOf(1,8,32,32),(0 until first.getJSONObject("masks").getJSONArray("shape").length()).map{first.getJSONObject("masks").getJSONArray("shape").getInt(it)})
        assertEquals(-100,first.getJSONObject("classes").getJSONArray("values").getInt(1))
        assertEquals(0,first.getJSONObject("knownness_valid").getJSONArray("values").getInt(1))
        assertFalse(first.has("inverse_depth"));assertFalse(first.has("box_variance"))
        val complete=NexusRecognitionWideDrawing.encode(source,draft.copy(completeCoverage=true)).toByteArray()
        val declared=NexusRecognitionIntake.observations(source,complete).first()
        assertEquals(3,declared.getJSONObject("classes").getJSONArray("values").getInt(1))
        assertEquals(1,declared.getJSONObject("knownness_valid").getJSONArray("values").getInt(1))
        assertEquals(1,declared.getJSONObject("mask_valid").getJSONArray("values").getInt(32*32))
        val pair=listOf(image,encoded)
        val pin=NexusRecognitionIntake.inspect(refs,pair,scope)
        assertTrue(pin.wide)
        val asset=File("src/main/assets/"+NexusRecognitionIntake.WIDE_ASSET).readBytes()
        val request=NexusRecognitionIntake.request(asset,refs,pair,scope,pin)
        assertEquals("observed-2d-regions/1",request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getString("recognitionSupervision"))
        NexusFullAcquisition.admit(request,checkNotNull(NexusFullAcquisition.route("E08")),pin.job,false,pin.binding)
    }

    @Test fun everyWiderBatchRoleHasTheSameExactOrderedSources(){
        val second=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAgAAAAGCAIAAABxZ0isAAAAEUlEQVR4nGMQsdmCFTEMpAQAK6gwwVtuAN8AAAAASUVORK5CYII=")
        val secondSha=NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(second))
        val region=NexusRecognitionWideDrawing.Region().mark(34,NexusRecognitionDrawing.Tool.POINT)
            .mark(67,NexusRecognitionDrawing.Tool.OUTSIDE).copy(category=1,known=true)
        fun labels(sha:String,name:String)=NexusRecognitionWideDrawing.encode(sha,NexusRecognitionWideDrawing.Draft(
            regions=listOf(region)+List(7){NexusRecognitionWideDrawing.Region()},
            text=listOf("Regions","What is visible?",name,"Where?","left","A block at left","Correct hue?","other",name))).toByteArray()
        val inputs=listOf(image,labels(source,"red"),second,labels(secondSha,"blue"))
        val refs=this.refs+listOf("local:original2","local:observations2")
        val pin=NexusRecognitionIntake.inspect(refs,inputs,scope)
        assertEquals(2,pin.sources.size)
        val asset=File("src/main/assets/"+NexusRecognitionIntake.WIDE_ASSET).readBytes()
        val request=NexusRecognitionIntake.request(asset,refs,inputs,scope,pin)
        val route=checkNotNull(NexusFullAcquisition.route("E08"))
        NexusFullAcquisition.admit(request,route,pin.job,false,pin.binding)
        val rows=request.getJSONArray("samples")
        assertEquals(8,rows.length())
        repeat(4){i->
            assertEquals("stage-$i",rows.getJSONObject(i*2).getString("stage"))
            assertEquals(source,rows.getJSONObject(i*2).getJSONArray("evidence").getString(0))
            assertEquals(secondSha,rows.getJSONObject(i*2+1).getJSONArray("evidence").getString(0))
        }
        rows.getJSONObject(3).put("evidence",JSONArray().put(source))
        assertTrue(runCatching{NexusFullAcquisition.admit(request,route,pin.job,false,pin.binding)}.isFailure)
    }

}
