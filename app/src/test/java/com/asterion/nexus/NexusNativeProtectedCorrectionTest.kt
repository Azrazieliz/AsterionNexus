package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeProtectedCorrectionTest{
    private val scope=NexusNativeRecognitionReview.Scope("attribute","eyes")
    private fun proof()=JSONObject().put("schema","asterion.retained-recognition-correction/1")
        .put("namespace","ns").put("revision","rev").put("object","old").put("reading",0)
        .put("alternativeObject","new").put("alternativeReading",1).put("subject","region")
        .put("kind","attribute").put("family","eyes").put("before",JSONObject().put("value","a")).put("after",JSONObject().put("value","b"))
        .put("selection",JSONObject().put("namespace","ns").put("revision","rev").put("object","new").put("nativePath","/actual"))
        .put("verification",JSONObject().put("sourceEvidence","exact").put("unselectedSemanticFields","exact")
            .put("rawProposals","separately-retained").put("canonicalPublication",false).put("newInference",false)
            .put("independentAcceptance","pending").put("actualSemanticChanges",1).put("protectedFieldsCompared",12)
            .put("selectedProjectionsCompared",2).put("verifiedActualEvidencePages",0).put("pageTransportIdentityIsNotSemanticEquality",true))
    private fun verify(p:JSONObject)=NexusNativeRecognitionReview.validateComparison(p,"ns","rev","old",0,"region",scope,"new",1,false)
    @Test fun exactScopeAndActualProtectedCertificateRequired(){
        verify(proof())
        for(field in listOf("namespace","revision","object","alternativeObject","subject","family")){
            assertTrue(runCatching{verify(proof().put(field,"foreign"))}.isFailure)
        }
        assertTrue(runCatching{verify(proof().put("alternativeReading",2))}.isFailure)
        for(field in listOf("sourceEvidence","unselectedSemanticFields","rawProposals","independentAcceptance")){
            val p=proof();p.getJSONObject("verification").put(field,"changed")
            assertTrue(runCatching{verify(p)}.isFailure)
        }
        for(field in listOf("canonicalPublication","newInference")){
            val p=proof();p.getJSONObject("verification").put(field,true)
            assertTrue(runCatching{verify(p)}.isFailure)
        }
        val p=proof();p.getJSONObject("verification").put("actualSemanticChanges",0)
        assertTrue(runCatching{verify(p)}.isFailure)
    }
    @Test fun scopeCannotAuthorizeAnotherFamilyOrMissingDecision(){
        val offer=JSONObject().put("subject","r").put("hasDecision",false)
            .put("families",org.json.JSONArray().put("eyes"))
        val subject=NexusNativeRecognitionReview.Subject(0,offer)
        scope.requireSubject(subject)
        assertTrue(runCatching{NexusNativeRecognitionReview.Scope("attribute","hair").requireSubject(subject)}.isFailure)
        assertTrue(runCatching{NexusNativeRecognitionReview.Scope("hypothesis").requireSubject(subject)}.isFailure)
        assertTrue(runCatching{NexusNativeRecognitionReview.Scope("region","eyes")}.isFailure)
    }
}
