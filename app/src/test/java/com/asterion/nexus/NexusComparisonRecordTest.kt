package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusComparisonRecordTest {
    private val p=NexusCorpusProtocol

    @Test fun operatorAndActivationDigestsRemainIdenticalToTheirTwoHistoricalEncodings(){
        val report=JSONObject().put("proof","detached").put("日本","\n\\\"").put("anonymous",JSONObject.NULL)
            .put("x",JSONArray().put(-0.0).put(123.0).put(1.0e-50).put(1.0e23).put(Long.MAX_VALUE))
            .put("nested",JSONObject().put("proof","retained").put("measure",0.25))
        val original=report.toString()
        assertEquals(p.digest(report),NexusComparisonRecord.digest(report))
        val signature=NexusComparisonRecord.digest(report,true)
        assertEquals(p.digest(p.copy(report).apply{remove("proof")}),signature)
        assertEquals(original,report.toString())
        report.put("proof","different")
        assertEquals(signature,NexusComparisonRecord.digest(report,true))
        report.getJSONObject("nested").put("proof","different")
        assertNotEquals(signature,NexusComparisonRecord.digest(report,true))
    }

    @Test fun replayCannotRewriteTheReceiptOrRetainAnEvaluatorProof(){
        val measure=JSONObject().put("before",JSONObject().put("loss",0.125))
        val record=JSONObject().put("qualification",JSONObject().put("certificate","private"))
            .put("proof","signature").put("measurements",JSONArray().put(measure))
            .put("capacityMigration",JSONObject().put("schema","grid")).put("afterRevision","after")
        val copy=NexusComparisonRecord.measurements(record)
        assertFalse(copy.has("proof"))
        assertFalse(copy.has("qualification"))
        copy.getJSONArray("measurements").getJSONObject(0).getJSONObject("before").put("loss",0.5)
        assertEquals(0.125,measure.getJSONObject("before").getDouble("loss"),0.0)
        assertEquals("after",copy.getString("afterRevision"))
    }
}
