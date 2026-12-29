package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSubordinateStyleLawTest {
    private fun h(n:Int)=n.toString(16).padStart(64,'0')
    private fun ns(n:Int)="00000000-0000-0000-0000-00000000000$n"
    private val authority=JSONObject().put("profile","K04").put("namespace",ns(9)).put("revision",h(9)).put("sha256",h(10)).put("manifestChunk",h(11))
    private fun source(n:Int)=JSONObject().put("originalSha256",h(n)).put("receiptSha256",h(n+20))
        .put("subjectNamespace",ns(n)).put("subjectIdentity","identity-$n")
    @Test fun exactDistinctSubjectsAndHeldLawRequired(){
        val proof=NexusSubordinateStyleLaw.proof(authority,listOf(source(1),source(2)),source(3))
        assertFalse(NexusSubordinateStyleLaw.distinctSubject(proof,ns(1),"different-name"))
        assertTrue(NexusSubordinateStyleLaw.distinctSubject(proof,ns(4),"different-name"))
        assertTrue(runCatching{NexusSubordinateStyleLaw.proof(authority,listOf(source(1),source(2)),source(1))}.isFailure)
        val survey=JSONObject().put("originals",3).put("independentGroups",3).put("selectionIndex",2).put("nearDuplicates",JSONArray())
        assertNull(NexusSubordinateStyleLaw.fit(JSONObject().put("survey",survey),proof))
        val law=JSONObject().put("distinct",3).put("active",1).put("directions",JSONArray().put(JSONObject()
            .put("decision","updated").put("fitWorks",2).put("unmodifiedMse",1.0).put("selectedMse",0.5)))
        survey.put("lift",law)
        assertTrue(checkNotNull(NexusSubordinateStyleLaw.fit(JSONObject().put("survey",survey),proof)).getBoolean("luminanceDetail"))
        survey.put("selectionIndex",1)
        assertNull(NexusSubordinateStyleLaw.fit(JSONObject().put("survey",survey),proof))
    }
    @Test fun frozenDetailAgreementIsNotQualityAcceptance(){
        val kernel=JSONArray(listOf(1.0,0.0,0.0,0.0,0.0,0.0))
        val filters=JSONArray().put(kernel).put(JSONObject.NULL).put(JSONObject.NULL).put(JSONObject.NULL)
        val law=JSONObject().put("structure",JSONObject().put("field",JSONObject().put("lift",JSONObject().put("filters",filters))))
        // x0=1,y=1 -> fixed kernel removes the entire observed residual.
        val upper=JSONArray((0..6).flatMap{i->(i..6).map{j->if(i in setOf(0,6)&&j in setOf(0,6))1.0 else 0.0}})
        val survey=JSONObject().put("lift",JSONArray().put(upper).put(upper).put(upper).put(upper))
        val measured=checkNotNull(NexusSubordinateStyleLaw.residualAgreement(law,survey))
        assertTrue(measured.getBoolean("lawAgreement"))
        assertFalse(measured.getBoolean("independentQualityAccepted"));assertFalse(measured.getBoolean("causalUtilityEstablished"))
    }
}
