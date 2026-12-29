package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreUnknownReconsiderationTest {
    private val source="a".repeat(64)
    private val full="b".repeat(64)
    private val characters="c".repeat(64)
    private val ref=CoreOwnerArtworkAnalysis.Ref("d".repeat(64),1)
    private val knowledge=CoreOwnerArtworkAnalysis.KnowledgePin("test","r","e".repeat(64))
    private fun winner()=CoreOwnerArtworkAnalysis.RecognizedSubject("CH2","name","SE1","series",0.9,knowledge)
    private fun body():JSONObject{
        val subject=JSONObject().put("status","identified-inferred").put("identity","CH2")
        val kept=JSONObject().put("subjectIndex",0).put("identity","CH2").put("knowledge",JSONObject()
            .put("namespace",knowledge.namespace).put("revision",knowledge.revision).put("sha",knowledge.sha))
        return JSONObject().put("schema","nexus.core-native-recognition/1").put("interpretation","grounded-interpretation")
            .put("recognitionRosterDigest",full).put("recognitionCharacterRosterDigest",characters)
            .put("original",JSONObject().put("sha256",source))
            .put("subjects",JSONArray().put(subject)).put("acceptedSeriesSubjects",JSONArray().put(kept))
    }
    private fun result(body:JSONObject=body(),route:CoreOwnerArtworkAnalysis.NativeRoute?=CoreOwnerArtworkAnalysis.NativeRoute(knowledge,listOf(winner())))=
        CoreOwnerArtworkAnalysis.Result(ref.edition,source,"f".repeat(64),emptyList(),null,false,body.toString(),route)
    @Test fun onlyActualCurrentNativeWinnerQualifies(){
        assertEquals(winner(),CoreUnknownReconsideration.winner(result(),ref,source,full,characters))
        assertNull(CoreUnknownReconsideration.winner(result(body().put("recognitionCharacterRosterDigest","old")),ref,source,full,characters))
        assertNull(CoreUnknownReconsideration.winner(result(route=null),ref,source,full,characters))
        assertNull(CoreUnknownReconsideration.winner(result(route=CoreOwnerArtworkAnalysis.NativeRoute(knowledge,emptyList(),true)),ref,source,full,characters))
        val wrong=body().also{it.getJSONArray("acceptedSeriesSubjects").getJSONObject(0).getJSONObject("knowledge").put("sha","0".repeat(64))}
        assertNull(CoreUnknownReconsideration.winner(result(wrong),ref,source,full,characters))
        val unresolved=body().also{it.getJSONArray("subjects").getJSONObject(0).put("status","unknown-under-calibrated-scope")}
        assertNull(CoreUnknownReconsideration.winner(result(unresolved),ref,source,full,characters))
    }
    @Test fun oldUnknownIsNotAnOwnerDeclaration(){
        val hypothesis=JSONObject().put("state","supported-no-known-match").put("candidateCoverageComplete",true).put("missingCandidateComparisons",0)
        val member=JSONObject().put("status","unknown-under-calibrated-scope").put("pageScanComplete",true).put("openSetHypothesis",hypothesis)
        val subject=JSONObject().put("identity",JSONObject.NULL).put("status","unknown-under-calibrated-scope").put("members",JSONArray().put(member))
        val old=body().put("subjects",JSONArray().put(subject)).put("originalCharacter",true).put("filingTaxonomy",JSONObject())
        assertTrue(CoreUnknownReconsideration.unresolved(old))
        hypothesis.put("candidateCoverageComplete",false)
        assertFalse(CoreUnknownReconsideration.unresolved(old))
    }
}
