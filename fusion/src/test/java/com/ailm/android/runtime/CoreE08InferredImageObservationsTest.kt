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
    @Test fun contextualQualificationRequiresTheExactServingRepresentation(){
        val row=model().put("featureFamily","adjacent-two-hop-apertures/1")
        val kind="conservative-recorded-positive-vs-unlabeled-contextual-local-association"
        row.put("confidenceKind",kind).getJSONObject("qualification").put("confidenceKind",kind)
        assertEquals(1,CoreE08InferredImageObservations.parse(body(row),source).size)
        row.getJSONObject("qualification").put("confidenceKind","conservative-recorded-positive-vs-unlabeled-local-association")
        assertTrue(CoreE08InferredImageObservations.parse(body(row),source).isEmpty())
        row.getJSONObject("qualification").put("confidenceKind",kind)
        row.remove("featureFamily")
        assertTrue(CoreE08InferredImageObservations.parse(body(row),source).isEmpty())
        row.put("featureFamily","unverified-family")
        assertTrue(CoreE08InferredImageObservations.parse(body(row),source).isEmpty())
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
    @Test fun partialSubjectBindingIgnoresPageButNotSignedCorrectionOrSource(){
        val actual=JSONObject().put("subject","subject-one").put("members",JSONArray())
        val receipt=JSONObject().put("interpretation","grounded-interpretation").put("task","task").put("object","object")
            .put("checkpoint",JSONObject().put("proof","native")).put("original",JSONObject().put("sha256",source))
            .put("subjects",JSONArray(listOf(actual))).put("nativeSubjectSlots",JSONArray(listOf(JSONObject().put("subjectIndex",0).put("group","subject-one"))))
        val old=CoreE08InferredImageObservations.subjectBinding(receipt,source)
        assertNotNull(old)
        receipt.put("ordinarySemanticCandidates",body(model()))
        assertEquals(old,CoreE08InferredImageObservations.subjectBinding(receipt,source))
        receipt.put("recognitionReviewDigest","new correction")
        assertNotEquals(old,CoreE08InferredImageObservations.subjectBinding(receipt,source))
        receipt.remove("recognitionReviewDigest")
        actual.put("members",JSONArray().put(JSONObject().put("observation","corrected")))
        assertNotEquals(old,CoreE08InferredImageObservations.subjectBinding(receipt,source))
        assertNull(CoreE08InferredImageObservations.subjectBinding(receipt,"f".repeat(64)))
        receipt.put("ordinaryWeakSemanticOnly",true)
        assertNull(CoreE08InferredImageObservations.subjectBinding(receipt,source))
    }
    @Test fun fragmentedSubjectProofRequiresExactRosterAndUnionReceipt(){
        val term=model("BG001","subject")
        term.getJSONObject("taxonomyPin").put("schema","nexus.signed-k07-subject-term/1").put("scope","subject")
        val checkpoint=JSONObject().put("proof","native")
        fun sha(value:JSONObject)=java.security.MessageDigest.getInstance("SHA-256")
            .digest(NexusCorpusFusion.canonical(value).toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt()and 255)}
        val extent=JSONArray(listOf(40,40));val regions=JSONArray(listOf(
            JSONObject().put("region",2).put("sourceSupportDigest","f".repeat(64)),
            JSONObject().put("region",5).put("sourceSupportDigest","a".repeat(64))))
        val proof=JSONObject().put("schema","nexus.e08-signed-region-union/2").put("source",source).put("sourceExtent",extent)
            .put("group","subject-one").put("sourceBounds",term.getJSONArray("sourceBounds")).put("unionPixels",260).put("regions",regions)
        val association=JSONObject().put("schema","nexus.e08-inferred-subject-aperture/2").put("source",source).put("sourceExtent",extent)
            .put("task","task").put("object","object").put("checkpoint",sha(checkpoint)).put("subjectIndex",0).put("group","subject-one")
            .put("sourceSupportDigest",sha(proof)).put("sourceSupportDigestKind","sha256-canonical-signed-region-union/2")
            .put("supportRegionCustody",regions).put("aperturePixels",400).put("subjectSupportLowerBound",260)
            .put("otherSubjectSupport",0).put("allGroundedSubjectsChecked",true).put("coordinateFrameVerified",true)
            .put("semanticGroundTruth",false).put("canonicalIdentity",false).put("canonicalWrite",false)
        term.put("subjectAssociation",association)
        val candidate=body(term).put("coordinateFrameVerified",true).put("coordinateFrame","original-top-left-y-down-unrotated").put("sourceExtent",extent)
        val slot=JSONObject().put("subjectIndex",0).put("group","subject-one").put("supportRegions",JSONArray(listOf(2,5)))
        val receipt=JSONObject().put("interpretation","grounded-interpretation").put("task","task").put("object","object").put("checkpoint",checkpoint)
            .put("original",JSONObject().put("sha256",source)).put("subjects",JSONArray(listOf(JSONObject().put("subject","subject-one").put("members",JSONArray()))))
            .put("nativeSubjectSlots",JSONArray(listOf(slot)))
        assertEquals(0,CoreE08InferredImageObservations.parse(candidate,source,receipt).single().subjectIndex)
        association.put("subjectSupportLowerBound",261)
        assertTrue(CoreE08InferredImageObservations.parse(candidate,source,receipt).isEmpty())
        association.put("subjectSupportLowerBound",260);slot.put("supportRegions",JSONArray(listOf(2,7)))
        assertTrue(CoreE08InferredImageObservations.parse(candidate,source,receipt).isEmpty())
    }
    @Test fun retrievalPageCannotAdvanceAnInvalidOrContradictoryInterval(){
        val payload=body(model()).put("retrievalComplete",false)
        val page=JSONObject().put("schema","nexus.e08-inference-page/1").put("imageId",4)
            .put("generation",17L).put("queryDigest","d".repeat(64)).put("after","").put("through","b".repeat(64)).put("finished",false)
        payload.put("retrievalPage",page)
        val decoded=CoreE08InferredImageObservations.retrievalPage(payload)!!
        assertEquals(17L,decoded.generation);assertFalse(decoded.finished)
        assertTrue(CoreE08InferredImageObservations.hasPendingPage(JSONObject().put("ordinarySemanticCandidates",payload).toString()))
        page.put("after","c".repeat(64))
        assertThrows(IllegalArgumentException::class.java){CoreE08InferredImageObservations.retrievalPage(payload)}
        page.put("after","a".repeat(64)).put("finished",true)
        assertThrows(IllegalArgumentException::class.java){CoreE08InferredImageObservations.retrievalPage(payload)}
        payload.put("retrievalComplete",true)
        assertFalse(CoreE08InferredImageObservations.hasPendingPage(JSONObject().put("ordinarySemanticCandidates",payload).toString()))
        page.put("queryDigest","not-custody")
        assertThrows(IllegalArgumentException::class.java){CoreE08InferredImageObservations.retrievalPage(payload)}
    }
    @Test fun independentlyQualifiedWholeImageObservationNeverBecomesSubjectAttribute(){
        val global=model().put("scope","image-candidate").put("region",-1)
            .put("confidenceKind","conservative-recorded-positive-vs-unlabeled-whole-image-association")
            .put("sourceBounds",JSONArray(listOf(0,0,40,30)))
        val candidate=body(global).put("sourceExtent",JSONArray(listOf(30,40)))
        assertEquals(1,CoreE08InferredImageObservations.parse(candidate,source).size)
        global.put("taxonomyScope","subject")
        assertTrue(CoreE08InferredImageObservations.parse(candidate,source).isEmpty())
        global.put("taxonomyScope","image").put("sourceBounds",JSONArray(listOf(1,0,39,30)))
        assertTrue(CoreE08InferredImageObservations.parse(candidate,source).isEmpty())
        global.put("sourceBounds",JSONArray(listOf(0,0,40,30))).put("region",1)
        assertTrue(CoreE08InferredImageObservations.parse(candidate,source).isEmpty())
    }
    @Test fun independentlyAdmittedInteractionAndRelativeModesReachWeakObservations(){
        val families=mapOf("orthogonal-aperture-interactions/1" to "conservative-recorded-positive-vs-unlabeled-interaction-local-association",
            "leave-one-aperture-out-contrast/1" to "conservative-recorded-positive-vs-unlabeled-relative-local-association")
        for((family,kind) in families){
            val row=model().put("featureFamily",family).put("confidenceKind",kind)
            row.getJSONObject("qualification").put("confidenceKind",kind)
            assertEquals(1,CoreE08InferredImageObservations.parse(body(row),source).size)
            row.getJSONObject("qualification").put("confidenceKind","conservative-recorded-positive-vs-unlabeled-local-association")
            assertTrue(CoreE08InferredImageObservations.parse(body(row),source).isEmpty())
            row.getJSONObject("qualification").put("confidenceKind",kind)
            row.put("scope","image-candidate").put("region",-1)
            assertTrue(CoreE08InferredImageObservations.parse(body(row).put("sourceExtent",JSONArray(listOf(20,20))),source).isEmpty())
        }
    }
    @Test fun jointUnionQualificationCannotInflateIndividualConfidence(){
        val row=model();val q=row.getJSONObject("qualification")
        q.put("jointFixedModeRequalification",true).put("jointUnionAdjustedConservativeLift",0.11)
            .put("jointUnionStudy",JSONObject().put("conservativeLift90",0.12))
        assertTrue(CoreE08InferredImageObservations.parse(body(row),source).isEmpty())
        row.put("confidence",0.1)
        assertEquals(1,CoreE08InferredImageObservations.parse(body(row),source).size)
        q.remove("jointUnionStudy")
        assertTrue(CoreE08InferredImageObservations.parse(body(row),source).isEmpty())
        q.remove("jointFixedModeRequalification")
        q.put("initialJointBankQualified",true).put("initialUnionAdjustedConservativeLift",0.08)
            .put("initialUnionStudy",JSONObject().put("conservativeLift90",0.12))
        assertTrue(CoreE08InferredImageObservations.parse(body(row),source).isEmpty())
        row.put("confidence",0.07)
        assertEquals(1,CoreE08InferredImageObservations.parse(body(row),source).size)
    }
}
