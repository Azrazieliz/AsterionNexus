package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusKnowledgeIntakeTest {
    private fun problem(type: String, originals: Int, prior: Boolean? = null, documents: Int = 0, shapes: Int = 0) =
        NexusKnowledgeIntake.problem(type, "study", prior?.let { JSONObject().put("profile", type).put("visual", it) },
            originals, documents, shapes, 0, "source artist", 24)

    @Test fun firstStudiesDoNotStartBeforeTheirOwnInputMinimum() {
        for ((type, size) in mapOf("K02" to 6, "K03" to 3, "K04" to 3, "K05" to 6, "K06" to 4)) {
            for (count in 0 until size) assertNotNull(problem(type, count))
            assertNull(problem(type, size))
        }
        assertNotNull(problem("K01", 3))
        assertNotNull(problem("K01", 1, prior = false))
        assertNull(problem("K01", 2, prior = false))
        assertNotNull(problem("K07", 8))
        assertNotNull(problem("K02", 7))
        assertNotNull(problem("K05", 7))
        assertNotNull(problem("K02", 6, shapes = 4))
        assertNull(problem("K02", 6, shapes = 6))
    }

    @Test fun extensionsUseExistingEvidenceAndStillRespectRolesAndPairing() {
        assertNull(problem("K03", 0, true, documents = 1))
        assertNull(problem("K01", 0, true, documents = 1))
        assertNull(problem("K02", 0, true, shapes = 2))
        assertNull(problem("K05", 2, true))
        assertNull(problem("K06", 1, true))
        assertNotNull(problem("K06", 0, true, documents = 1))
        assertNotNull(problem("K05", 1, true))
        assertNotNull(problem("K02", 0, true, shapes = 1))
        assertNotNull(problem("K04", 0, true))
    }
}
