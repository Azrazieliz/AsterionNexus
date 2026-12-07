package com.azrael.pixivdumpsync

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SearchResultPersistenceTest {
    @Test fun restartRetainsCreatorEvidenceAndSelectedOriginalReferer(){
        val original=AsterionSearchHub.Found("Selected asset","https://example.test/asset.glb",
            "Example publisher","https://example.test/cover.png","selected.glb","GLB","model",
            "https://example.test/author/work",listOf("雪花","Example Author"),
            listOf("Example publisher","Independent index"))
        val restored=AsterionSearchHub.restoreResult(JSONObject(AsterionSearchHub.storeResult(original).toString()))
        assertEquals(original,restored)
    }

    @Test fun oldResultsWithoutProvenanceDoNotInventCreatorIdentity(){
        val restored=AsterionSearchHub.restoreResult(JSONObject()
            .put("title","Old result").put("url","https://example.test/book.epub")
            .put("source","Publisher").put("kind","epub"))
        assertEquals("",restored.referer)
        assertTrue(restored.creators.isEmpty())
        assertEquals("epub",restored.kind)
    }
}
