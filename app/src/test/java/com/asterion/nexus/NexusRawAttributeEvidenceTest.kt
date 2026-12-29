package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*

class NexusRawAttributeEvidenceTest {
    private val sha="a".repeat(64)
    private fun observed(family:String,status:String,visibility:String="visible")=JSONObject()
        .put("scope","subject").put("family",family).put("observation",JSONObject().put("subject","s")
            .put("family",family).put("status",status).put("visibility",visibility).put("applicability","applicable")
            .put("source",sha).put("support",JSONObject()).put("values",if(status=="accepted")JSONArray().put(family+"1")else JSONArray()))
    private fun evidence(vararg rows:JSONObject)=JSONObject().put("interpretation","grounded-interpretation")
        .put("subjects",JSONArray().put(JSONObject().put("members",JSONArray().put(JSONObject().put("characterization",JSONObject()
            .put("subject","s").put("rows",JSONArray(rows.toList())))))))
    private fun held()=JSONArray(listOf(true,false).map{JSONObject().put("positive",it).put("groups",1).put("observedPixels",10)
        .put("localAgreement",.8).put("wholeAgreement",.6)})
    private fun term(id:String)=JSONObject().put("term",id).put("eligibleForTentativeRegions",true)
        .put("calibrated",false).put("canonicalWrite",false).put("heldLabels",held())
        .put("fitOnlyModeComparison",JSONObject().put("heldLabelsUsed",false))
        .put("observedSourceGroups",JSONObject().apply{for(i in 1..4)put(i.toString().repeat(64),i.toString().repeat(64))})
    private fun model(vararg rows:JSONObject)=JSONObject().put("schema","asterion.e08-reviewed-spatial-contrast/1")
        .put("edition",sha).put("heldLabelsConsumedByFit",false).put("segmentationQualified",false)
        .put("calibrated",false).put("canonicalWrite",false).put("terms",JSONArray(rows.toList()))
    private fun reviewed(term:String,positive:Int,group:String)=JSONObject().put("scope","subject").put("term",term)
        .put("positive",positive).put("source_sha",group).put("qualificationGroup",group).put("aperture","reviewed-region").put("taxonomyTermPin",JSONObject()
            .put("namespace","K07-actual").put("term",term).put("family",term.takeWhile(Char::isLetter))
            .put("scope","subject").put("canonicalWrite",false).put("semanticDigest",sha))
    private fun rows()=(1..4).map{i->reviewed("HC1",i%2,i.toString().repeat(64))}
    private fun evaluated()=JSONArray((3..4).map{i->JSONObject().put("source",i.toString().repeat(64)).put("qualificationGroup",i.toString().repeat(64))
        .put("term","HC1").put("positive",i%2==1).put("aperture","reviewed-region")})
    @Test fun onlyActualVisibleUnresolvedFamiliesAndIndependentHeldContrasts(){
        val families=NexusRawAttributeEvidence.unresolved(evidence(observed("HC","deferred-review"),
            observed("EC","accepted"),observed("SP","unsupported","occluded"),observed("SC","missing-evidence")))
        assertEquals(setOf("HC"),families)
        val candidate=term("HC1")
        val invalid=term("HC2").put("heldLabels",JSONArray().put(held().getJSONObject(0)))
        val selected=NexusRawAttributeEvidence.eligible(model(candidate,invalid,term("CH1"),term("EC1")),families)
        assertEquals(setOf("HC1"),selected.keys)
        val rows=rows()
        assertEquals(setOf("HC1"),NexusRawAttributeEvidence.currentTerms(selected,rows,"K07-actual",evaluated()).keys)
        assertTrue(NexusRawAttributeEvidence.currentTerms(selected,rows.take(1),"K07-actual",evaluated()).isEmpty())
    }
    @Test fun unlabeledRecurrenceRequiresActualApertureAndNumericalControls(){
        val actual=evidence(observed("HC","deferred-review"));assertEquals(setOf("HC"),NexusRawAttributeEvidence.unresolved(actual,"s"))
        assertTrue(NexusRawAttributeEvidence.unresolved(actual,"unrelated").isEmpty())
        val study=JSONObject().put("schema","asterion.e08-unlabeled-local-recurrence/1")
        for(flag in listOf("semanticLabelEstablished","semanticNoveltyEstablished","semanticNegativeLabels","canonicalWrite","learned","heldEncoderUnseenEstablished","familyLocalSegmentationEstablished"))study.put(flag,false)
        val h=JSONObject().put("heldParticipatedInSelection",false)
        for(prefix in listOf("discovery","held"))h.put(prefix+"Similarity",.9).put(prefix+"WholeControl",.5).put(prefix+"CompetingLocalControl",.7)
        study.put("hypothesis",h);assertTrue(NexusRawAttributeEvidence.recurrenceControls(study))
        h.put("heldCompetingLocalControl",.91);assertFalse(NexusRawAttributeEvidence.recurrenceControls(study))
        h.put("heldCompetingLocalControl",.7);study.put("semanticNoveltyEstablished",true);assertFalse(NexusRawAttributeEvidence.recurrenceControls(study))
    }
    @Test fun actualNativeLocalObservationRemainsProvisional(){
        val candidate=term("HC1");val selected=mapOf("HC1" to candidate)
        val rows=rows()
        val pins=NexusRawAttributeEvidence.currentTerms(selected,rows,"K07-actual",evaluated())
        val extent=JSONArray(listOf(64,64))
        val region=JSONObject().put("term","HC1").put("sourceBounds",JSONArray(listOf(4,8,16,12)))
            .put("heldLabels",held()).put("kind","tentative-reviewed-local-contrast").put("subjectIdentityEstablished",false)
            .put("calibrated",false).put("positiveContrastCells",3).put("strongestObservedContrast",.2)
        val page=JSONObject().put("basis","asterion.e08-reviewed-spatial-contrast/1").put("source",sha).put("sourceExtent",extent)
            .put("reviewOnly",true).put("segmentationQualified",false).put("calibrated",false).put("canonicalWrite",false)
            .put("regions",JSONArray().put(region))
        val native=JSONObject().put("schema","asterion.e08-raw-aperture-concepts/1").put("localOnly",true).put("reviewOnly",true)
            .put("calibrated",false).put("canonicalWrite",false).put("automaticFilingAuthority",false).put("subjectSegmentationQualified",false)
            .put("heldLabelsConsumedByFit",false).put("tentativeSpatialReview",JSONArray().put(page))
        for(field in listOf("edition","rawCheckpointSha256","rawRequestSha256","sourcePayloadSha256"))native.put(field,sha)
        val proof=NexusRawAttributeEvidence.provisional(native,sha,123,extent,pins,selected,JSONObject(),sha)!!
        assertFalse(proof.getBoolean("learningEvidence"));assertFalse(proof.getBoolean("canonicalWrite"))
        assertFalse(proof.getJSONArray("regions").getJSONObject(0).getBoolean("semanticLabelEstablished"))
        region.put("sourceBounds",JSONArray(listOf(63,8,16,12)))
        assertTrue(runCatching{NexusRawAttributeEvidence.provisional(native,sha,123,extent,pins,selected,JSONObject(),sha)}.isFailure)
    }
}
