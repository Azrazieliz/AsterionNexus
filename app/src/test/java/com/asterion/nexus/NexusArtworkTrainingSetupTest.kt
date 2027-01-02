package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Host projection checks only: real E09 signature/optimizer/readback remain native. */
class NexusArtworkTrainingSetupTest {
    private val creator="11111111-2222-3333-4444-555555555555"
    private val target="22222222-3333-4444-5555-666666666666"
    private val digest="a".repeat(64)
    private val op="construct/architecture/E01/main/artwork-corpus"
    private val construct="construct/file/E01/main"
    private val prep="acquire/prepare/observe/image/main/artwork-corpus-512x512/artwork-texture"
    private val meta="acquire/prepare/native-record"
    private val limits=JSONObject().put("maximum_nodes",15000).put("maximum_parameters",12000)
        .put("maximum_tensor_elements",64L shl 20).put("maximum_total_elements",512L shl 20)
    private val policy=JSONObject().put("example",true)
    private val optimizer=JSONObject().put("kind","adamw").put("learningRate",0.0001).put("weightDecay",0.0).put("gradientClip",1.0)
    private fun metadata()=JSONObject().put("artworkCorpusTrainingProfiles",JSONObject().put(op,JSONObject()
        .put("sourceExtent",JSONArray(listOf(4,512,512))).put("preparations",JSONObject().put("artwork-texture",prep))
        .put("metadataPreparation",meta).put("imageProfile",JSONObject().put("architectureLimits",limits))))
        .put("architectureProviderOperations",JSONObject().put("E01",JSONArray().put(op)))
        .put("portableProviderOperations",JSONObject().put("E01",JSONArray().put(construct)))
        .put("nativeAcquisitionOperations",JSONObject().put("asterion.acquire.architecture",JSONObject().put("program",JSONObject()
            .put("source","owned-architecture-corpus").put("canonicalWrite",false).put("architectureProviders",JSONObject().put("E01",JSONArray().put(op)))
            .put("architectureLimits",limits).put("policy",JSONObject().put("optimizer",optimizer)))))
    private fun exports()=JSONObject().also{j->listOf(op,construct,prep,meta,"asterion.acquire.architecture").forEach{j.put(it,JSONObject())};j.put("asterion.profile",JSONObject().put("policy",policy))}
    private fun binding(role:String,count:Long)=JSONObject().put("jobId","job-$role").put("inventoryId","same-inventory").put("snapshotId",role)
        .put("selectionDigest",digest).put("selectionCount",count).put("snapshotRevision","rev-$role")
    @Test fun soundSelectionUsesNativeAudioNotAnimationOrImageCorpus(){
        val sound=NexusArtworkTrainingSetup.soundSelection()
        assertEquals("sound-curriculum",sound.getString("kind"))
        assertEquals("actual-original-audio-packet-clock",sound.getString("eligibilityPolicy"))
        val mimes=sound.getJSONArray("originalMimes")
        assertTrue((0 until mimes.length()).map(mimes::getString).contains("audio/*"))
        assertFalse((0 until mimes.length()).map(mimes::getString).any{it.startsWith("video/")||it.startsWith("image/")})
    }
    @Test fun selectsOnlyActuallyEnrolledAndExportedTopology(){
        val d=metadata();val e=exports();val source=NexusArtworkTrainingSetup.source(d,e)
        assertEquals(op,source.architecture);assertEquals(construct,source.construction);assertEquals(prep,source.preparation)
        assertEquals("asterion.e01.profile/1",source.profileContract.getString("id"))
        e.remove(prep);assertTrue(runCatching{NexusArtworkTrainingSetup.source(d,e)}.isFailure)
        val changed=metadata();changed.getJSONObject("nativeAcquisitionOperations").getJSONObject("asterion.acquire.architecture")
            .getJSONObject("program").getJSONObject("architectureProviders").put("E01",JSONArray())
        assertTrue(runCatching{NexusArtworkTrainingSetup.source(changed,exports())}.isFailure)
    }
    @Test fun realisticTrainUsesIndependentProfileAndActualFourRoleImageCurriculum(){
        val d=JSONObject(metadata().toString().replace("E01","E02"))
        val e=JSONObject(exports().toString().replace("E01","E02"))
        val source=NexusArtworkTrainingSetup.source(d,e,"E02")
        assertEquals("E02",source.profile)
        assertEquals("asterion.e02.profile/1",source.profileContract.getString("id"))
        assertTrue(runCatching{NexusArtworkTrainingSetup.source(d,e,"E01")}.isFailure)
        val trust=JSONObject().put("trustedKeys",JSONObject().put(creator,JSONArray().put(digest)))
            .put("resources",NexusNativeTaskOptions.defaultResources()).put("maximumStoreBytes",16L*1024*1024*1024)
        val bound=mapOf("construction" to binding("construction",1200),"development" to binding("development",100),"sealed" to binding("sealed",100))
        val raw=NexusArtworkTrainingSetup.plan(source,trust,creator,digest,target,"realistic-test","owner",1000L,bound,123L)
        val grant=NexusNativeAcquisition.parse(raw.toString())
        assertEquals("E02",grant.request.getString("derivative"))
        val goals=grant.request.getJSONObject("architectureObjective").getJSONObject("goals")
        assertEquals("asterion.e02-native-corpus-objective/1",goals.getString("schema"))
        assertEquals(1200L*6,goals.getLong("steps"))
        assertEquals(setOf("codec","realistic-image-flow","native-conditioning","edit-localization"),goals.getJSONObject("corpora").keys().asSequence().toSet())
        assertFalse(goals.getJSONObject("selfSupervision").getBoolean("contours"))
        assertEquals("observed-texture-residual-priority/1",goals.getJSONObject("selfSupervision").getString("localDetail"))
        assertEquals(1200L,goals.getJSONObject("stageWeights").getLong("realistic-image-flow"))
        val selected=grant.configuration.getJSONObject("corpora").getJSONObject("artwork").getJSONArray("preparations").getJSONObject(0).getJSONObject("selection")
        assertEquals("overview",selected.getJSONObject("artworkRoleScales").getString("realistic-image-flow"))
        assertEquals("mixed",selected.getJSONObject("artworkRoleScales").getString("codec"))
    }
    @Test fun independentImageGrantUsesItsOwnSignedSourceProfile(){
        val trust=JSONObject().put("trustedKeys",JSONObject().put(creator,JSONArray().put(digest)))
            .put("resources",NexusNativeTaskOptions.defaultResources()).put("maximumStoreBytes",16L*1024*1024*1024)
        val bound=mapOf("construction" to binding("construction",1200),"development" to binding("development",100),"sealed" to binding("sealed",100))
        for(profile in listOf("E01","E02")){
            val source=NexusArtworkTrainingSetup.source(JSONObject(metadata().toString().replace("E01",profile)),
                JSONObject(exports().toString().replace("E01",profile)),profile)
            val raw=NexusArtworkTrainingSetup.plan(source,trust,creator,digest,target,"standalone-image-test","owner",1000L,bound,123L,standalone=true)
            val actual=NexusNativeAcquisition.parse(raw.toString())
            assertEquals(profile,actual.sourceProfile)
            assertEquals(profile,actual.request.getString("derivative"))
            val altered=JSONObject(raw.toString()).put("sourceProfile",if(profile=="E01")"E02" else "E01")
            assertTrue(runCatching{NexusNativeAcquisition.parse(altered.toString())}.isFailure)
            val legacy=JSONObject(raw.toString()).also{it.remove("sourceProfile")}
            assertNotEquals(NexusNativeAcquisitionJobs.grantPin(actual),NexusNativeAcquisitionJobs.grantPin(NexusNativeAcquisition.parse(legacy.toString())))
        }
    }
    @Test fun ordinaryTrainConstructsNativeGrantFromExactObservedPopulations(){
        val trust=JSONObject().put("trustedKeys",JSONObject().put(creator,JSONArray().put(digest)))
            .put("resources",NexusNativeTaskOptions.defaultResources()).put("maximumStoreBytes",16L*1024*1024*1024)
        val s=NexusArtworkTrainingSetup.source(metadata(),exports())
        val bound=mapOf("construction" to binding("construction",1234),"development" to binding("development",100),"sealed" to binding("sealed",100))
        val raw=NexusArtworkTrainingSetup.plan(s,trust,creator,digest,target,"artwork-test","explicit-owner-click",1000L,bound,123L)
        val actual=NexusNativeAcquisition.parse(raw.toString())
        assertEquals(target,actual.request.getString("namespace"))
        assertEquals(1234L,actual.bindings.getJSONObject("artwork").getLong("selectionCount"))
        assertEquals("development",actual.evaluationBindings.getJSONObject("development").getJSONObject("artwork").getString("snapshotId"))
        assertEquals("sealed",actual.evaluationBindings.getJSONObject("sealed").getJSONObject("artwork").getString("snapshotId"))
        val goals=actual.request.getJSONObject("architectureObjective").getJSONObject("goals")
        assertEquals(1234L*7,goals.getLong("steps"));assertEquals(5,goals.getJSONObject("corpora").length())
        assertTrue(goals.getBoolean("allowUnlabeled"))
        val declaration=actual.configuration.getJSONObject("corpora").getJSONObject("artwork")
        assertEquals("explicit-owner-click",declaration.getString("rightsReceipt"))
        assertEquals(prep,declaration.getJSONArray("preparations").getJSONObject(0).getString("operation"))
        assertEquals("/valid",declaration.getJSONArray("preparations").getJSONObject(0).getJSONObject("fields").getString("media_extent_valid"))
        assertFalse(declaration.has("source"));assertFalse(declaration.has("count"))
        assertEquals(1234L*2,goals.getJSONObject("stageWeights").getLong("codec"))
        assertEquals(1234L*2,goals.getJSONObject("stageWeights").getLong("native-conditioning"))
        assertEquals(1234L*7,actual.configuration.getJSONObject("graphAcquisition").getLong("maximumScheduleWeight"))
        val selected=declaration.getJSONArray("preparations").getJSONObject(0).getJSONObject("selection")
        assertEquals("role-scale-rotation/3",selected.getString("artworkVisitSchedule"))
        assertEquals("mixed",selected.getJSONObject("artworkRoleScales").getString("native-conditioning"))
        assertEquals("[\"codec\"]",selected.getJSONArray("artworkTextureRoles").toString())
        assertEquals("overview",selected.getJSONObject("artworkRoleScales").getString("image-flow"))
        assertEquals("mixed",selected.getJSONObject("artworkRoleScales").getString("codec"))
        assertEquals(8,actual.request.getJSONArray("evidence").length())
        assertTrue(runCatching{NexusArtworkTrainingSetup.plan(s,trust,creator,digest,target,"artwork-test","owner",1000L,bound-"sealed",123L)}.isFailure)
    }
    @Test fun successorUsesEveryFreshOriginalThenBoundedReplayAndExactPredecessor(){
        val trust=JSONObject().put("trustedKeys",JSONObject().put(creator,JSONArray().put(digest)))
            .put("resources",NexusNativeTaskOptions.defaultResources()).put("maximumStoreBytes",16L*1024*1024*1024)
        val source=NexusArtworkTrainingSetup.source(metadata(),exports())
        val prior=NexusArtworkTrainingSetup.Prior(JSONObject().put("job","artwork-old").put("requestDigest",digest)
            .put("creatorSha",digest).put("sourceNamespace",creator).put("sourceRevision",digest).put("targetNamespace",target)
            .put("construction",binding("previous",1200)))
        val bound=mapOf("construction" to binding("construction",1300),"development" to binding("development",100),"sealed" to binding("sealed",100))
        val raw=NexusArtworkTrainingSetup.plan(source,trust,creator,digest,target,"artwork-next","owner",1000L,bound,321L,prior,100L)
        val g=NexusNativeAcquisition.parse(raw.toString())
        assertEquals("artwork-old",g.request.getJSONObject("incrementalParent").getString("job"))
        assertEquals(digest,g.request.getJSONObject("incrementalParent").getString("requestDigest"))
        assertEquals(125L*5,g.request.getJSONObject("architectureObjective").getJSONObject("goals").getLong("steps"))
        val initial=g.request.getJSONArray("evidence");for(i in 0 until initial.length())assertTrue(initial.getJSONObject(i).getLong("ordinal")<100)
        assertTrue(runCatching{NexusArtworkTrainingSetup.plan(source,trust,creator,digest,target,"artwork-next","owner",1000L,bound,321L,prior,0L)}.isFailure)
        val targeted=NexusNativeAcquisition.parse(NexusArtworkTrainingSetup.plan(source,trust,creator,digest,target,"artwork-refine","owner",1000L,bound,321L,prior,0L,targetedReplay=37L).toString())
        assertEquals(37L*5,targeted.request.getJSONObject("architectureObjective").getJSONObject("goals").getLong("steps"))
        val references=targeted.request.getJSONArray("evidence")
        assertTrue(references.length()>0)
        for(i in 0 until references.length())assertTrue(references.getJSONObject(i).getLong("ordinal")<37)

    }
    @Test fun metadataDirectionOnlyChangesForActualLearnedTerms(){
        val a=JSONObject().put("canonicalAssociations",JSONArray()).put("observations",JSONArray())
        val empty=NexusArtworkTrainingSetup.learnedDirection(a)
        assertEquals(empty,NexusArtworkTrainingSetup.learnedDirection(a.put("ratings",JSONArray().put(80)).put("metadataRevision","another")))
        val observation=JSONObject().put("scope","image").put("sourceTable","fusion_image_canonical_tags").put("record",JSONObject().put("tag_name","natural light"))
        a.getJSONArray("observations").put(observation);val learned=NexusArtworkTrainingSetup.learnedDirection(a)
        assertNotEquals(empty,learned)
        a.getJSONArray("observations").put(observation);assertEquals(learned,NexusArtworkTrainingSetup.learnedDirection(a))
    }
    @Test fun typedSceneScopeCorrectionReplaysOnlyActualNewDirection(){
        val record=JSONObject().put("tag_name","snow").put("tag_scope","character_observed")
        val item=JSONObject().put("scope","image").put("sourceTable","fusion_image_canonical_tags").put("record",record)
        val a=JSONObject().put("metadata",JSONObject().put("knowledgeStatus","exact-source-and-digest-bound"))
            .put("observations",JSONArray().put(item))
        val prior=NexusArtworkTrainingSetup.learnedDirection(a)
        record.put("tag_scope","illustration")
        val typed=NexusArtworkTrainingSetup.learnedDirection(a)
        assertNotEquals(prior,typed)
        assertEquals(typed,NexusArtworkTrainingSetup.learnedDirection(a.put("ratings",JSONArray().put(99)).put("metadataRevision","refresh")))
        a.getJSONObject("metadata").put("knowledgeStatus","unverified")
        assertEquals(prior,NexusArtworkTrainingSetup.learnedDirection(a))
    }
    @Test fun actualExportMasterKeepsFormatVariantsInOneWork(){
        assertEquals(digest,NexusArtworkObservedEvidence.master("artwork/1/locator/$digest"))
        assertEquals(digest,NexusArtworkObservedEvidence.master("artwork/1/locator/$digest/webp"))
        assertEquals(digest,NexusArtworkObservedEvidence.master("artwork/1/locator/$digest/jpeg"))
        assertNull(NexusArtworkObservedEvidence.master("different/1/locator/$digest"))
    }
}
