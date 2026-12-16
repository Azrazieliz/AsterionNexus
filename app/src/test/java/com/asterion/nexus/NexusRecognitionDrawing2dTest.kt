package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Neutral annotations only. These fixtures are not a learned edition or
 * independent evidence and never invoke the native learner. */
class NexusRecognitionDrawing2dTest {
    private val source = "a".repeat(64)
    private fun draft(): NexusRecognitionDrawing.Draft {
        fun region(point: Int, outside: Int, group: Int) = NexusRecognitionDrawing.Region()
            .mark(point, NexusRecognitionDrawing.Tool.POINT)
            .mark(outside, NexusRecognitionDrawing.Tool.OUTSIDE)
            .copy(category = group, known = group == 0)
        return NexusRecognitionDrawing.Draft(listOf(region(9, 18, 0), region(54, 45, 1)),
            listOf("Blocks?", "Which?", "Two blocks", "Left?", "Color", "Red", "Right?", "Red", "Blue"))
    }

    @Test fun ordinaryMarksCompileWithoutInventingDepthOrUncertainty() {
        val text = NexusRecognitionDrawing.encode2d(source, draft())
        val document = JSONObject(text)
        assertEquals("nexus.initial-recognition-observations/2", document.getString("schema"))
        assertEquals(NexusRecognitionIntake.OBSERVED_2D, document.getString("supervision"))
        val truth = document.getJSONObject("perception")
        for (field in listOf("box_variance", "inverse_depth", "depth_variance", "depth_valid")) {
            val values = truth.getJSONArray(field)
            for (i in 0 until values.length()) assertEquals(0.0, values.getDouble(i), 0.0)
        }
        val construction = document.getJSONObject("construction").getJSONArray("fields")
        for (region in 0..1) for (field in 4..7) assertEquals(0.0, construction.getDouble(region * 16 + field), 0.0)
        assertEquals(4, NexusRecognitionIntake.observations(source, text.toByteArray()).size)
    }

    @Test fun missingMarksAndAnswersStayMissing() {
        val original = draft()
        val emptyPoint = original.regions[0].copy(point = null)
        val emptyKnownness = original.regions[0].copy(known = null)
        for (bad in listOf(emptyPoint, emptyKnownness)) assertThrows(IllegalArgumentException::class.java) {
            NexusRecognitionDrawing.encode2d(source, original.copy(regions = listOf(bad, original.regions[1])))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NexusRecognitionDrawing.encode2d(source, original.copy(text = List(original.text.size) { "" }))
        }
        // Full measured imports still require actual numeric measurements.
        assertThrows(IllegalArgumentException::class.java) { NexusRecognitionDrawing.encode(source, original) }
    }
}
