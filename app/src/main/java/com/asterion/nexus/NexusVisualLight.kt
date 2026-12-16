package com.asterion.nexus

import com.asterion.nexus.NexusVisualLesson.Crop
import com.asterion.nexus.NexusVisualLesson.Pairing
import com.asterion.nexus.NexusVisualLesson.Problem
import com.asterion.nexus.NexusVisualLesson.Teaching
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * A narrow digital E02 construction lesson, not a claim about a camera,
 * light field or material in the selected photograph. Two owner-selected
 * palette codes control a newly authored virtual scene. Its zero-aperture
 * camera, zero-reflectance emitter and constant environment admit an exact
 * image-plane solution; no hidden physical measurement or guessed EXIF.
 */
internal data class NexusVisualLight(
    val ambient: Int, val lamp: Int, val first: Int, val last: Int, val brighten: Boolean
) {
    companion object {
        const val SCHEMA = "nexus.digital-emitter-study/1"
        const val PURPOSE = "Synthetic virtual-light practice only. The picture supplies palette colors, not real-world camera measurements."
        fun read(row: JSONObject): NexusVisualLight {
            require(row.getString("schema") == SCHEMA)
            return NexusVisualLight(row.getInt("ambient"), row.getInt("lamp"), row.getInt("first"),
                row.getInt("last"), row.getBoolean("brighten"))
        }
    }

    fun wire(): JSONObject = JSONObject().put("schema", SCHEMA)
        .put("ambient", ambient).put("lamp", lamp).put("first", first).put("last", last).put("brighten", brighten)

    private fun vector(vararg values: Number) = JSONArray(values.toList())

    /** With the focal length 1/64 m and a 1/1024 m sensor pitch at 1 m
     * focus, each projected pixel spans exactly 1/16 m at z=0. Align the
     * physical edges to pixel boundaries, including non-square grids. */
    private fun camera(crop: Crop) = JSONObject()
        .put("lengthUnit", "m").put("projection", "thin-lens")
        .put("position", vector(0, 0, 1)).put("target", vector(0, 0, 0)).put("up", vector(0, 1, 0))
        .put("focalLength", 1.0 / 64).put("sensorWidth", crop.width / 1024.0)
        .put("sensorHeight", crop.height / 1024.0).put("focusDistance", 1).put("apertureRadius", 0)
        .put("principalPoint", vector(0.5, 0.5)).put("radialDistortion", vector(0, 0, 0))
        .put("tangentialDistortion", vector(0, 0)).put("inverseDistortionTolerance", 0.00001)
        .put("inverseDistortionIterations", 4).put("containingMedia", JSONArray())

    private fun palette(argb: Int, bias: Int, divisor: Int): List<Double> {
        if (argb ushr 24 != 255) throw Problem("Use an opaque color from the picture for each swatch.")
        // This is an explicit mapping to three digital per-nm light bands,
        // not an assertion that RGB codes measure scene radiance.
        return listOf(16, 8, 0).map { shift -> (bias + (argb ushr shift and 255)) / divisor.toDouble() }
    }

    private fun pixel(bands: List<Double>, exposure: Double): Int {
        var value = 255
        for (band in bands) {
            val code = (band * exposure * 255).roundToInt()
            require(code in 1..254)
            value = (value shl 8) or code
        }
        return value
    }

    fun study(crop: Crop, colors: IntArray): Teaching {
        val w = crop.width
        val h = crop.height
        require(colors.size == w * h && listOf(ambient, lamp, first, last).all { it in colors.indices })
        if (colors[ambient] == colors[lamp]) throw Problem("Choose two different colors for the background and light.")
        val left = minOf(first % w, last % w)
        val right = maxOf(first % w, last % w) + 1
        val top = minOf(first / w, last / w)
        val bottom = maxOf(first / w, last / w) + 1
        if (right - left < 2 || bottom - top < 2 || (right - left) * (bottom - top) == w * h)
            throw Problem("Mark opposite corners of a panel and leave some background around it.")

        val sky = palette(colors[ambient], 16, 2048)
        val original = palette(colors[lamp], 64, 1024)
        val gain = if (brighten) 2.0 else 0.5
        val emitted = original.map { it * gain }
        fun panel(i: Int) = i % w in left until right && i / w in top until bottom
        fun render(level: List<Double>, exposure: Double): IntArray {
            val on = pixel(level, exposure)
            val off = pixel(sky, exposure)
            if (on == off) throw Problem("The panel disappears at this exposure. Choose a more distinct lamp color.")
            return IntArray(w * h) { i -> if (panel(i)) on else off }
        }
        val before = render(original, 1.0)
        val after = render(emitted, 1.0)
        val bracket = render(emitted, 0.5)
        val pair = Pairing(before, after, String(CharArray(w * h) { if (panel(it)) 'E' else 'P' }))
        require(!bracket.contentEquals(before) && !bracket.contentEquals(after))

        fun vertex(x: Int, y: Int) = vector((x - w / 2) / 16.0, (h / 2 - y) / 16.0, 0)
        fun face(a: JSONArray, b: JSONArray, c: JSONArray) = JSONObject().put("material", 0).put("object", 0)
            .put("vertices", JSONArray().put(a).put(b).put(c))
        val polygons = JSONArray()
            .put(face(vertex(left, bottom), vertex(right, bottom), vertex(right, top)))
            .put(face(vertex(left, bottom), vertex(right, top), vertex(left, top)))
        val material = JSONObject().put("kind", "diffuse").put("roughness", 1)
            .put("albedo", vector(0, 0, 0)).put("emissionRadiance", JSONArray(emitted))
            .put("extinctionCoefficient", vector(0, 0, 0)).put("refractiveIndex", vector(1, 1, 1))
            .put("interiorMedium", JSONObject.NULL).put("twoSidedEmission", false)
        val scene = JSONObject().put("lengthUnit", "m").put("spectralUnit", "per-nm")
            .put("environmentRadiance", JSONArray(sky)).put("triangles", polygons)
            .put("materials", JSONArray().put(material)).put("media", JSONArray()).put("pointLights", JSONArray())
        val view = camera(crop)
        val direct = JSONObject().put("camera", view).put("scene", scene)
            .put("evidence", JSONArray().put("digital-emitter")).put("unobserved", JSONArray().put("physical scene"))
            .put("uncertainty", 0.5 / 255)
        val native = JSONObject().put("cameras", JSONArray().put(view).put(view)).put("exposures", vector(1, 0.5))
            .put("scene", scene).put("unobserved", JSONArray().put("physical scene"))
        // The fit variable is the actual multiplicative change in emitted
        // radiance. Replaying it reproduces every band exactly (dyadic).
        val targets = JSONArray()
        for (index in original.indices) targets.put(JSONObject()
            .put("path", "/scene/materials/0/emissionRadiance/" + index)
            .put("offset", 0).put("scale", original[index]))
        val power = JSONObject().put("id", "gain").put("lower", 0.25).put("upper", 2.5)
            .put("value", gain).put("targets", targets)
        val inverse = JSONObject().put("native", native).put("parameters", JSONArray().put(power))
            .put("directions", JSONArray().put(vector(1))).put("constraints", JSONArray())

        val fields = JSONObject().put("frame", "grid").put("unit", "px").put("id", "panel")
            .put("box", vector(left, top, right, bottom)).put("gain", gain)
            .put("exposure", vector(1, 0.5)).put("virtual", true)
        val brief = if (brighten) "Brighten the virtual light panel." else "Dim the virtual light panel."
        return Teaching(pair, brief, fields, direct, inverse, bracket)
    }
}
