package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNeutralVisualAdmissionTest {
    private val sha="a".repeat(64);private val revision="b".repeat(64);private val corpus="c".repeat(64)
    private fun candidate()=JSONObject().put("protocol","nexus-private-acquired-candidate/1").put("profile","E01")
        .put("signedCandidateReopened",true).put("published",false).put("accepted",false).put("sha256",sha).put("revision",revision)
    private fun identity()=JSONObject().put("neutralVisualCorpus",corpus).put("trainingSource","local-self-laboratory")
        .put("development",JSONObject().put("selectionDigest","d".repeat(64)).put("selectionCount",1))
        .put("sealed",JSONObject().put("selectionDigest","e".repeat(64)).put("selectionCount",1))
    private fun proof():JSONObject{
        val rows=JSONArray()
        for((i,role) in listOf("development","sealed").withIndex()){
            val original=if(i==0)"d".repeat(64) else "f".repeat(64)
            val source=JSONObject().put("partition",role).put("originalSha256",original)
                .put("selectionDigest",identity().getJSONObject(role).getString("selectionDigest"))
                .put("referenceFinePixelsSupplied",false).put("observedScales",JSONArray(listOf("detail","overview")))
                .put("key","1".repeat(64)).put("conditionSha256","2".repeat(64)).put("referenceSha256","3".repeat(64))
            // Actual independent numerical operation over RGBA samples. A
            // reconstructed fixture is not evidence of artistic competence.
            val reference=ByteArray(4*4*4){j->if(j%4==3)255.toByte()else ((j*31+i*7)%256).toByte()}
            val condition=NexusArtworkPackedHeldoutMetrics.condition(reference,4,4,2)
            val baseline=NexusArtworkPackedHeldoutMetrics.measure(reference,condition,4,4,4,4)
            val improved=NexusArtworkPackedHeldoutMetrics.measure(reference,reference,4,4,4,4)
            val scope=JSONObject().put("producer",sha).put("revision",revision).put("source",source.getString("key"))
                .put("condition",source.getString("conditionSha256")).put("reference",source.getString("referenceSha256"))
            rows.put(JSONObject().put("source",source).put("before",baseline)
                .put("after",JSONObject().put("scope",scope).put("metrics",improved).put("rasterSha256","4".repeat(64)))
                .put("change",NexusArtworkPackedHeldoutMetrics.compare(baseline,improved)))
        }
        return JSONObject().put("schema","nexus.initial-public-visual-observation/1").put("candidate",sha).put("revision",revision)
            .put("corpusSha256",corpus).put("localReconstructionNonRegression",true).put("wholeCompositionAndNativeDetail",true)
            .put("generalArtisticQualityEstablished",false).put("semanticIdentityEstablished",false).put("activationAuthorized",false)
            .put("distinctHeldOriginals",2).put("observations",rows)
    }
    @Test fun independentlyRetainedResultCanReopenWithoutTrainingScreen(){
        val row=JSONObject().put("targetDerivative","E01").put("localLab","00000000-0000-0000-0000-000000000001").put("state","boundary")
            .put("receipt",JSONObject().put("phase","complete").put("privateCandidate",candidate()))
        assertNotNull(NexusNeutralVisualAdmission.candidate(row,"E01"))
        assertTrue(NexusNeutralVisualAdmission.qualifies(candidate(),proof(),identity(),corpus))
        assertNull(NexusNeutralVisualAdmission.candidate(row,"E02"))
        row.getJSONObject("receipt").getJSONObject("privateCandidate").put("accepted",true)
        assertNull(NexusNeutralVisualAdmission.candidate(row,"E01"))
    }
    @Test fun scopeAndIndependentCoverageAreRequired(){
        val p=proof()
        p.getJSONArray("observations").getJSONObject(1).getJSONObject("source").put("observedScales",JSONArray(listOf("detail")))
        assertFalse(NexusNeutralVisualAdmission.qualifies(candidate(),p,identity(),corpus))
        val wrong=proof()
        wrong.getJSONArray("observations").getJSONObject(0).getJSONObject("after").getJSONObject("scope").put("producer","f".repeat(64))
        assertFalse(NexusNeutralVisualAdmission.qualifies(candidate(),wrong,identity(),corpus))
        val missing=identity();missing.getJSONObject("sealed").put("selectionCount",2)
        assertFalse(NexusNeutralVisualAdmission.qualifies(candidate(),proof(),missing,corpus))
    }
    @Test fun admissionRecalculatesRealMeasurementInsteadOfTrustingFlag(){
        val p=proof();val row=p.getJSONArray("observations").getJSONObject(0)
        row.getJSONObject("after").put("metrics",row.getJSONObject("before"))
        assertFalse(NexusNeutralVisualAdmission.qualifies(candidate(),p,identity(),corpus))
        val crossed=proof()
        crossed.getJSONArray("observations").getJSONObject(1).getJSONObject("source").put("originalSha256","d".repeat(64))
        assertFalse(NexusNeutralVisualAdmission.qualifies(candidate(),crossed,identity(),corpus))
        assertFalse(NexusNeutralVisualAdmission.qualifies(candidate(),proof().put("activationAuthorized",true),identity(),corpus))
    }
}
