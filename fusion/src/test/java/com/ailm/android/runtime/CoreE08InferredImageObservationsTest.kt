package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreE08InferredImageObservationsTest {
    private val source="a".repeat(64)
    private fun model(term:String="BG001",scope:String="image",qualified:Boolean=true)=JSONObject()
        .put("id","b".repeat(64)).put("concept",term).put("name","Environment")
        .put("taxonomyScope",scope).put("scope","local-candidate")
        .put("canonicalWrite",false).put("semanticLabelEstablished",false)
        .put("confidence",0.17).put("margin",0.3)
        .put("confidenceKind","conservative-recorded-positive-vs-unlabeled-local-association")
        .put("sourceBounds",JSONArray(listOf(0,0,20,20)))
        .put("taxonomyPin",JSONObject().put("schema","nexus.signed-k07-image-term/1")
            .put("scope","image").put("term",term).put("family",term.take(2)).put("name","Environment")
            .put("canonicalWrite",false).put("sha256","c".repeat(64)).put("entryDigest","d".repeat(64)))
        .put("qualification",JSONObject().put("admitted",qualified).put("heldUsedByFit",false)
            .put("heldSourceGroupsIndependent",true).put("semanticAccuracyEstablished",false)
            .put("localizedRegionGroundTruth",false).put("absenceIsUnknown",true)
            .put("studyConfounders",JSONArray()).put("heldConfounders",JSONArray())
            .put("heldAdjustedConservativeLift",0.18).put("study",JSONObject().put("conservativeLift90",0.17)))
    private fun body(vararg rows:JSONObject)=JSONObject()
        .put("schema","nexus.e08-ordinary-semantic-candidates/1").put("source",source)
        .put("bankScope","ordinary").put("basis","e".repeat(64)).put("canonicalWrite",false)
        .put("semanticLabelEstablished",false).put("observations",JSONArray(rows.toList()))
    @Test fun onlyWholeImageQualifiedInferenceIsAutomaticallyUsable(){
        val admitted=CoreE08InferredImageObservations.parse(body(model(),model("BG002","subject"),
            model("CH001"),model("RT001"),model("SE123"),model("BG003",qualified=false)),source)
        assertEquals(listOf("BG001"),admitted.map{it.term})
        assertEquals(0.17,admitted.single().confidence,0.00001)
        assertTrue(CoreE08InferredImageObservations.parse(body(model()),"f".repeat(64)).isEmpty())
    }
    @Test fun noConfidenceInflationOrRegionDoubleCounting(){
        val tentative=model().put("confidence",0.9)
        val repeated=model().put("margin",0.1)
        val grouped=CoreE08InferredImageObservations.parse(body(model(),repeated,tentative),source)
        assertEquals(1,grouped.size)
        assertEquals(0.3,grouped.single().margin,0.00001)
        assertTrue(CoreE08InferredImageObservations.parse(body(model().put("taxonomyPin",JSONObject())),source).isEmpty())
    }

    @Test fun subjectRequiresExactSignedReceiptAndUnambiguousApertureWithoutCanonicalTruth(){
        val term=model("BG001","subject")
        term.getJSONObject("taxonomyPin").put("schema","nexus.signed-k07-subject-term/1").put("scope","subject")
        val checkpoint=JSONObject().put("proof","native")
        val digest=java.security.MessageDigest.getInstance("SHA-256")
            .digest(NexusCorpusFusion.canonical(checkpoint).toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt()and 255)}
        val extent=JSONArray(listOf(40,40))
        val association=JSONObject().put("schema","nexus.e08-inferred-subject-aperture/1").put("source",source)
            .put("sourceExtent",extent).put("task","task").put("object","object").put("checkpoint",digest)
            .put("subjectIndex",0).put("group","subject-one").put("supportRegion",1).put("sourceSupportDigest","f".repeat(64))
            .put("sourceSupportDigestKind","sha256-framed-native-source-runs/1").put("aperturePixels",400)
            .put("subjectSupportLowerBound",260).put("otherSubjectSupport",0).put("allGroundedSubjectsChecked",true)
            .put("coordinateFrameVerified",true).put("semanticGroundTruth",false).put("canonicalIdentity",false).put("canonicalWrite",false)
        term.put("subjectAssociation",association)
        val candidate=body(term).put("coordinateFrameVerified",true).put("coordinateFrame","original-top-left-y-down-unrotated").put("sourceExtent",extent)
        val actual=JSONObject().put("subject","subject-one").put("members",JSONArray())
        val receipt=JSONObject().put("interpretation","grounded-interpretation").put("task","task").put("object","object").put("checkpoint",checkpoint)
            .put("original",JSONObject().put("sha256",source)).put("subjects",JSONArray(listOf(actual)))
            .put("nativeSubjectSlots",JSONArray(listOf(JSONObject().put("subjectIndex",0).put("group","subject-one"))))
        assertEquals(0,CoreE08InferredImageObservations.parse(candidate,source,receipt).single().subjectIndex)
        assertTrue(CoreE08InferredImageObservations.parse(candidate,source).isEmpty())
        association.put("otherSubjectSupport",1)
        assertTrue(CoreE08InferredImageObservations.parse(candidate,source,receipt).isEmpty())
        association.put("otherSubjectSupport",0)
        actual.put("members",JSONArray(listOf(JSONObject().put("characterization",JSONObject().put("rows",JSONArray(listOf(
            JSONObject().put("family","BG").put("observation",JSONObject().put("status","inapplicable")))))))))
        assertTrue(CoreE08InferredImageObservations.parse(candidate,source,receipt).isEmpty())
    }
}
