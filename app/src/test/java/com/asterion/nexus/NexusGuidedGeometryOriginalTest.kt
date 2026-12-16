package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NexusGuidedGeometryOriginalTest {
    /** A neutral digital cube and declared four-joint skin, never a hidden
     * qualification original or an automatically supplied teaching lesson. */
    private fun fixture(weightsValid: Boolean = true): ByteArray {
        val binary = ByteArrayOutputStream()
        val views = JSONArray()
        val access = JSONArray()
        fun array(raw: ByteArray, count: Int, type: String, component: Int): Int {
            while (binary.size() % 4 != 0) binary.write(0)
            val index = views.length()
            views.put(JSONObject().put("buffer", 0).put("byteOffset", binary.size()).put("byteLength", raw.size))
            binary.write(raw)
            val id = access.length()
            access.put(JSONObject().put("bufferView", index).put("componentType", component).put("count", count).put("type", type))
            return id
        }
        fun floats(values: List<Float>) = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            values.forEach { putFloat(it) }
        }.array()
        val vertices = (0 until 8).map { i -> listOf(if (i and 1 == 0) -.5f else .5f,
            if (i and 2 == 0) -.5f else .5f, if (i and 4 == 0) -.5f else .5f) }
        val position = array(floats(vertices.flatten()), 8, "VEC3", 5126)
        val normal = array(floats(List(8) { listOf(0f, 0f, 1f) }.flatten()), 8, "VEC3", 5126)
        val uv = array(floats((0 until 8).flatMap { listOf(if (it and 1 == 0) 0f else 1f, if (it and 2 == 0) 0f else 1f) }), 8, "VEC2", 5126)
        val joint = array(ByteArray(32), 8, "VEC4", 5121)
        val weight = array(floats(List(8) { listOf(if (weightsValid) 1f else .5f, 0f, 0f, 0f) }.flatten()), 8, "VEC4", 5126)
        val triangles = listOf(0, 1, 2, 1, 3, 2, 4, 6, 5, 5, 6, 7, 0, 4, 1, 1, 4, 5, 2, 3, 6, 3, 7, 6)
        val indices = array(ByteBuffer.allocate(triangles.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            triangles.forEach { putShort(it.toShort()) }
        }.array(), triangles.size, "SCALAR", 5123)
        val nodes = JSONArray().put(JSONObject().put("mesh", 0).put("skin", 0))
        repeat(4) { i -> nodes.put(JSONObject().put("name", "joint ${i + 1}").apply {
            if (i < 3) put("children", JSONArray().put(i + 2))
        }) }
        val root = JSONObject().put("asset", JSONObject().put("version", "2.0"))
            .put("buffers", JSONArray().put(JSONObject().put("byteLength", binary.size())))
            .put("bufferViews", views).put("accessors", access).put("nodes", nodes)
            .put("scenes", JSONArray().put(JSONObject().put("nodes", JSONArray().put(0).put(1)))).put("scene", 0)
            .put("skins", JSONArray().put(JSONObject().put("joints", JSONArray(listOf(1, 2, 3, 4)))))
            .put("meshes", JSONArray().put(JSONObject().put("primitives", JSONArray().put(JSONObject()
                .put("attributes", JSONObject().put("POSITION", position).put("NORMAL", normal).put("TEXCOORD_0", uv)
                    .put("JOINTS_0", joint).put("WEIGHTS_0", weight)).put("indices", indices)))))
        var text = root.toString()
        while (text.toByteArray(Charsets.UTF_8).size % 4 != 0) text += " "
        while (binary.size() % 4 != 0) binary.write(0)
        val json = text.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(28 + json.size + binary.size()).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x46546c67).putInt(2).putInt(28 + json.size + binary.size())
            .putInt(json.size).putInt(0x4e4f534a).put(json).putInt(binary.size()).putInt(0x004e4942).put(binary.toByteArray()).array()
    }

    @Test fun glbRestWindowKeepsSourceIdentityAndDeclaresDerivedDepth() {
        val original = fixture()
        val window = NexusGuidedGeometryOriginal.read(original) {}
        assertEquals(NexusSpatialIntake.hash(original), window.provenance.getString("sourceSha256"))
        assertEquals(false, window.provenance.getBoolean("independentEvidence"))
        assertEquals(false, window.provenance.getBoolean("physicalDepth"))
        assertEquals(8, window.provenance.getJSONArray("sourceVertices").length())
        val mesh = NexusSpatialIntake.document(window.inputs.getValue("mesh"))
        assertEquals(8, mesh.getJSONObject("surface").getJSONArray("coordinates").length())
        val depth = NexusSpatialIntake.document(window.inputs.getValue("depth"))
        assertEquals("owned-inferred", depth.getString("measurementState"))
        assertEquals("fit", depth.getJSONObject("independentPartition").getString("role"))
        assertEquals(false, depth.getJSONObject("calibration").getBoolean("physicalMeasurement"))
        assertTrue((0 until depth.getJSONArray("valid").length()).count { depth.getJSONArray("valid").getBoolean(it) } >= 3)
        NexusSpatialCodec.read(window.inputs.getValue("reference"), null) {}
        NexusSpatialCodec.read(window.inputs.getValue("texture"), null) {}
    }

    @Test fun importerNeverRepairsSourceSkinWeightsIntoMadeUpSupervision() {
        assertTrue(runCatching { NexusGuidedGeometryOriginal.read(fixture(weightsValid = false)) {} }.isFailure)
    }
}
