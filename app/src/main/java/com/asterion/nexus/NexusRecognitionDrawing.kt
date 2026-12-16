package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

/** Owner annotations for the existing two-query E08 acquisition. Neither
 * detector results nor filenames can populate this form. Unmarked cells,
 * the second landmark and all unmeasured depths have zero validity. */
internal object NexusRecognitionDrawing {
    enum class Tool(val title: String) {
        REGION("Inside"), OUTSIDE("Outside"), POINT("Visible point"), CLEAR("Unmarked")
    }
    data class Region(
        val cells: List<Int> = List(64) { -1 },
        val point: Int? = null,
        val category: Int? = null,
        val known: Boolean? = null,
        val variance: String = "",
        val depth: String = "",
        val depthVariance: String = ""
    ) {
        fun mark(index: Int, tool: Tool): Region {
            require(index in 0..63 && cells.size == 64)
            val value = when (tool) {
                Tool.REGION, Tool.POINT -> 1
                Tool.OUTSIDE -> 0
                Tool.CLEAR -> -1
            }
            val next = when {
                tool == Tool.POINT -> index
                point == index && value != 1 -> null
                else -> point
            }
            val values = cells.toMutableList().apply { set(index, value) }
            // An observation about one landmark must never silently move
            // to another location. A changed extent also needs new variance.
            return copy(cells = values, point = next,
                variance = if (bounds(values) == bounds(cells)) variance else "",
                depth = if (next == point) depth else "",
                depthVariance = if (next == point) depthVariance else "")
        }
        fun box() = bounds(cells)
    }

    private fun bounds(values: List<Int>): List<Double> {
        val selected = values.indices.filter { values[it] == 1 }
        if (selected.isEmpty()) return emptyList()
        return listOf(selected.minOf { it % 8 } / 8.0, selected.minOf { it / 8 } / 8.0,
            (selected.maxOf { it % 8 } + 1) / 8.0, (selected.maxOf { it / 8 } + 1) / 8.0)
    }

    val questions = listOf(
        "Region search brief" to 32,
        "Observation question" to 32, "Observed answer" to 31,
        "Conditional question" to 16, "Condition" to 16, "Answer under this condition" to 31,
        "Correction question" to 16, "Prior answer" to 16, "Corrected answer" to 31
    )
    data class Draft(val regions: List<Region> = listOf(Region(), Region()),
                     val text: List<String> = List(questions.size) { "" })

    private fun measured(raw: String, title: String): Double {
        val value = raw.trim().replace(',', '.').toBigDecimalOrNull()
        require(value != null && value.signum() >= 0 && value.toFloat().isFinite() &&
            (value.signum() == 0 || value.toFloat() > 0f)) { "Enter a measured, nonnegative " + title + "." }
        return value.toDouble()
    }

    private fun checkRegion(region: Region, index: Int) {
        val name = "Region " + (index + 1)
        require(region.cells.size == 64 && region.cells.all { it in -1..1 } && 1 in region.cells && 0 in region.cells) {
            name + ": mark inside and outside observations."
        }
        require(region.point != null && region.point in 0..63 && region.cells[region.point] == 1) {
            name + ": mark one visible point inside the region."
        }
        require(region.known != null && region.category != null && region.category in 0..3) {
            name + ": specify knownness and the class number."
        }
    }

    /** The construction readout matches bootstrap_recognition.json: local
     * query addresses (not names), identity adjacency, 4 box edges, 4 edge
     * variances, knownness, and seven reserved positions per query. */
    fun encode(source: String, draft: Draft): String = encode(source, draft, scoped2d = false)

    /** A 2D lesson has no measured depth or uncertainty. Those fields are
     * explicitly unobserved, never defaulted to apparently valid labels. */
    fun encode2d(source: String, draft: Draft): String = encode(source, draft, scoped2d = true)

    private fun encode(source: String, draft: Draft, scoped2d: Boolean): String {
        require(NexusCorpusProtocol.sha.matches(source))
        val r = draft.regions
        require(r.size == 2 && draft.text.size == questions.size)
        r.forEachIndexed { index, region -> checkRegion(region, index) }
        val points = r.map { checkNotNull(it.point) }
        require(points.distinct().size == 2) { "Mark a different visible point in each region." }
        val known = r.map { if (it.known == true) 1 else 0 }
        val variances = r.mapIndexed { i, region ->
            List(4) { if (scoped2d) 0.0 else measured(region.variance, "box variance for region " + (i + 1)) }
        }
        val depths = r.mapIndexed { i, region -> if (scoped2d) 0.0 else measured(region.depth, "inverse depth for point " + (i + 1)) }
        val spread = r.mapIndexed { i, region -> if (scoped2d) 0.0 else measured(region.depthVariance, "depth variance for point " + (i + 1)) }
        val t = draft.text
        for ((i, field) in t.withIndex()) {
            val (label, bytes) = questions[i]
            val raw = NexusCorpusProtocol.utf8(field)
            require(field.isNotBlank() && raw.size <= bytes && String(raw, Charsets.UTF_8) == field &&
                field.none { it.isISOControl() }) { "Check " + label.lowercase() + " (up to " + bytes + " UTF-8 bytes)." }
        }
        require(t[1] != t[2] && t[5] !in listOf(t[3], t[4]) && t[8] !in listOf(t[6], t[7])) {
            "Answers must differ from the question, condition and corresponding prior."
        }
        val cells = r.flatMap { it.cells }
        val valid = JSONArray(listOf(1, 1))
        val perception = JSONObject().put("brief", t[0])
            .put("masks", JSONArray(cells.map { if (it == 1) 1 else 0 }))
            .put("mask_valid", JSONArray(cells.map { if (it == -1) 0 else 1 }))
            .put("classes", JSONArray(r.map { checkNotNull(it.category) }))
            .put("knownness", JSONArray(known)).put("knownness_valid", valid)
            .put("boxes", JSONArray(r.flatMap { it.box() })).put("boxes_valid", JSONArray(List(8) { 1 }))
            .put("box_variance", JSONArray(variances.flatten()))
            .put("positions", JSONArray(points.flatMap { listOf((it % 8 + .5) / 8, (it / 8 + .5) / 8, 0.0, 0.0) }))
            .put("positions_valid", JSONArray(listOf(1, 1, 0, 0, 1, 1, 0, 0)))
            .put("visibility", JSONArray(listOf(1, 0, 1, 0)))
            .put("visibility_valid", JSONArray(listOf(1, 0, 1, 0)))
            .put("depth_valid", JSONArray(List(64) { if (!scoped2d && it in points) 1 else 0 }))
            .put("inverse_depth", JSONArray(List(64) { depths.getOrNull(points.indexOf(it)) ?: 0.0 }))
            .put("depth_variance", JSONArray(List(64) { spread.getOrNull(points.indexOf(it)) ?: 0.0 }))
        val construction = JSONObject().put("labels", JSONArray(listOf("0", "1")))
            .put("valid", valid).put("adjacency", JSONArray(listOf(1, 0, 0, 1)))
            .put("fields", JSONArray(r.indices.flatMap { i ->
                r[i].box() + variances[i] + known[i].toDouble() + List(7) { 0.0 }
            }))
        fun answer(question: Int, response: Int) = JSONObject().put("brief", t[question]).put("response", t[response])
        val document = JSONObject().put("schema", if (scoped2d) "nexus.initial-recognition-observations/2" else "nexus.initial-recognition-observations/1")
            .put("source", source).put("perception", perception).put("construction", construction)
            .put("native-observation", answer(1, 2))
            .put("native-conditioning", answer(3, 5).put("condition", t[4]))
            .put("observation-correction", answer(6, 8).put("prior", t[7]))
        if (scoped2d) document.put("supervision", "observed-2d-regions/1")
        // Android org.json may escape a slash. Emit precisely the wire
        // representation the strict observation reader will reopen.
        val encoded = Json.parseToJsonElement(document.toString()).toString()
        NexusRecognitionIntake.observations(source, NexusCorpusProtocol.utf8(encoded))
        return encoded
    }
}
