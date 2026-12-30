package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorObservationTest {
    private val p = NexusCorpusProtocol
    private fun study() = JSONObject().put("schema", NexusCreatorSpans.SCHEMA).put("profile","E09")
        .put("proposal", JSONObject().put("acquisition", JSONObject().put("steps",16)
            .put("stages", JSONArray().put(JSONObject().put("weight",1)))))
        .put("samples", JSONArray((0..15).map { n ->
            JSONObject().put("stage","stage-0").put("sampleSha256",p.digest("sample-" + n))
                .put("evidence",JSONArray().put(p.digest("source-" + n)))
        }))
    private fun progress() = JSONObject().put("last",JSONObject().put("step", 8).put("sample", 26)
        .put("stage","stage-0").put("evidence",JSONArray().put(p.digest("source-7"))))
        .put("checkpoint", JSONObject().put("step",8).put("cursors", JSONObject().put("stage-0",8)))

    @Test fun stageCursorAndSourceSelectTheObservationWithoutChangingSignedProgress() {
        val request = study()
        val actual = progress()
        val before = p.canonical(actual)
        val observed = NexusCreatorTraining.observation(request, actual, 8)
        assertEquals(7, observed.getInt("ordinal"))
        assertEquals(p.digest("sample-7"), observed.getString("sampleSha256"))
        assertFalse(observed.getBoolean("reportedOrdinalMatches"))
        assertEquals(before, p.canonical(actual))
        actual.getJSONObject("last").put("sample", 7)
        assertTrue(NexusCreatorTraining.observation(request, actual, 8).getBoolean("reportedOrdinalMatches"))
        actual.getJSONObject("last").remove("sample")
        assertFalse(NexusCreatorTraining.observation(request, actual, 8).getBoolean("reportedOrdinalMatches"))
    }

    @Test fun actualE08ShortWindowUsesBoundCursorAndEvidenceWithoutExpandingEnrollment() {
        val request = study().put("profile","E08")
        val samples = request.getJSONArray("samples")
        while(samples.length() > 3) samples.remove(samples.length()-1)
        val actual = progress()
        actual.getJSONObject("last").put("evidence",JSONArray().put(p.digest("source-1")))
        val before = p.canonical(actual)
        val observed = NexusCreatorTraining.observation(request,actual,8)
        assertEquals(1,observed.getInt("ordinal"))
        assertEquals(p.digest("sample-1"),observed.getString("sampleSha256"))
        assertEquals(before,p.canonical(actual))
        request.put("profile","E09")
        assertTrue(runCatching { NexusCreatorTraining.observation(request,actual,8) }.isFailure)
    }

    @Test fun changedCursorStageEvidenceOrEnrollmentIsNeverMatchedByAReportedIndex() {
        fun denied(change: (JSONObject,JSONObject) -> Unit) {
            val request = study()
            val actual = progress()
            actual.getJSONObject("last").put("sample",7)
            change(request,actual)
            assertTrue(runCatching { NexusCreatorTraining.observation(request,actual,8) }.isFailure)
        }
        denied { _,r -> r.getJSONObject("checkpoint").getJSONObject("cursors").put("stage-0",7) }
        denied { _,r -> r.getJSONObject("checkpoint").getJSONObject("cursors").put("stage-1",8) }
        denied { _,r -> r.getJSONObject("last").put("evidence",JSONArray().put(p.digest("source-3"))) }
        denied { _,r -> r.getJSONObject("last").put("stage","stage-1") }
        denied { _,r -> r.getJSONObject("last").put("step",8.5) }
        denied { _,r -> r.getJSONObject("checkpoint").put("step","8") }
        denied { q,_ -> q.getJSONArray("samples").getJSONObject(2).put("stage","other") }
        denied { q,_ -> q.getJSONArray("samples").getJSONObject(7).put("sampleSha256","") }
        denied { q,_ -> q.getJSONArray("samples").remove(15) }
        denied { q,_ -> q.getJSONObject("proposal").getJSONObject("acquisition").getJSONArray("stages").put(JSONObject()) }
    }
}
