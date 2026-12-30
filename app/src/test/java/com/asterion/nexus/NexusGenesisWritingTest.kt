package com.asterion.nexus

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Neutral schema and page-integrity checks only. These records are not
 * signed, submitted to any trainer or issued as a first edition. */
class NexusGenesisWritingTest {
    @get:Rule val folder=TemporaryFolder()
    private val p=NexusCorpusProtocol
    private val policy=NexusGenesisWriting
    private val roles=listOf("discourse-plan","discourse-revision","language-realization","document-revision",
        "semantic-repair","duplex-semantic-parser","semantic-entailment")
    private val job="12345678-9abc-4def-a012-3456789abcde"
    private val binding=job.replace("-","")+"f".repeat(32)

    private fun selection():JSONObject {
        val content=JSONObject()
        val roots=listOf("language","narrative","continuity","revision").map {
            val text="neutral $it"
            content.put(it,text)
            p.digest(text)
        }
        val assets=JSONObject().put("studies",content).put("declaredBoundaries",JSONArray().put("Test only"))
        val source=JSONObject().put("author","asterion-developed").put("purpose","initial-owned-acquisition")
            .put("approvalBinding",binding).put("ownedArchitecture",JSONObject()).put("parameterNames",JSONObject())
            .put("ownedAssets",JSONObject().put("initialWriting",assets))
            .put("acquisitionComponents",JSONArray(roles.map{JSONObject().put("component",it)}))
        val architecture=JSONObject().put("profile","E07").put("source",source)
            .put("parameters",JSONObject().put("x",JSONObject()))
        val stages=JSONArray(roles.map{JSONObject().put("entry",it).put("corpus",it).put("weight",1)})
        val recipe=JSONObject().put("stages",stages).put("steps",28).put("checkpoint_every",4)
        val admitted=JSONObject().put("partition","construction").put("learningAllowed",true)
            .put("sealedTruth",false).put("originals",JSONArray(roots))
        val samples=JSONArray()
        val evidence=listOf(listOf(1),listOf(1),listOf(0,1),listOf(1,3),listOf(1,2,3),listOf(0,1),listOf(1,2))
        for((i,indices)in evidence.withIndex()) for(k in 0..1) {
            samples.put(JSONObject().put("stage","stage-$i").put("fields",JSONObject().put("ordinal",k))
                .put("evidence",JSONArray(indices.map{roots[it]}.sorted())))
        }
        return JSONObject().put("schema","asterion.initial-native-acquisition/1").put("profile","E07")
            .put("job",job).put("authority",admitted).put("samples",samples)
            .put("proposal",JSONObject().put("architecture",architecture).put("acquisition",recipe))
    }

    @Test fun stageAndReopenPinsEveryOriginalAndSamplePage() {
        val source=selection()
        val pages=NexusCreatorSpans(folder.newFolder("spans").canonicalFile)
        val stored=pages.stage(source){}
        policy.same(stored,source)
        pages.recheck(stored)
        val changed=p.copy(source)
        changed.getJSONArray("samples").getJSONObject(1).getJSONObject("fields").put("ordinal",7)
        assertTrue(runCatching{policy.same(stored,changed)}.isFailure)
        val first=stored.getJSONArray("samples").getJSONObject(0)
        val file=File(folder.root,"spans/sample-"+first.getString("sampleSha256")+".json")
        val bytes=file.readBytes()
        bytes[0]=(bytes[0].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertTrue(runCatching{pages.recheck(stored)}.isFailure)
    }

    @Test fun changedScopeRoleEvidenceOrCadenceIsNotAResume() {
        fun recipe(q:JSONObject)=q.getJSONObject("proposal").getJSONObject("acquisition")
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("job",job.replaceFirst('1','2'))},
            {it.getJSONObject("authority").put("sealedTruth",true)},
            {it.getJSONObject("authority").put("learningAllowed",false)},
            {it.getJSONObject("authority").put("partition","holdout")},
            {recipe(it).put("steps",16)}, {recipe(it).put("checkpoint_every",8)},
            {recipe(it).getJSONArray("stages").getJSONObject(0).put("weight",2)},
            {recipe(it).getJSONArray("stages").getJSONObject(0).put("corpus",roles[1])},
            {it.getJSONArray("samples").getJSONObject(0).put("stage","stage-5")},
            {it.getJSONArray("samples").getJSONObject(0).put("evidence",JSONArray().put(p.digest("neutral revision")))}
        )) assertTrue(runCatching{policy.admit(selection().apply(change),false)}.isFailure)
    }

    @Test fun exactClockDistributesFourCheckpointsIndependentlyOfSevenPrograms() {
        assertEquals(listOf(1,1,1,1,0,0,0),policy.cursors(4))
        assertEquals(listOf(2,1,1,1,1,1,1),policy.cursors(8))
        assertEquals(listOf(3,3,2,2,2,2,2),policy.cursors(16))
        assertEquals(List(7){4},policy.cursors(28))
        for(step in listOf(0,3,7,30,32))assertTrue(runCatching{policy.cursors(step)}.isFailure)
    }

    @Test fun partialReceiptMustBindActualPredecessorAndStageLocalSample() {
        // Native progress now binds the actual staged V2 request and its
        // immutable explicit storage grant, not the pre-stage V1 input.
        val q=NexusCreatorSpans(folder.newFolder("checkpoint-spans").canonicalFile).stage(selection()){}
        val first=q.getJSONArray("samples").getJSONObject(1)
        val request=p.digest(q)
        val signer=p.digest("host")
        val previous=p.digest("previous")
        val params=JSONObject().put("x",JSONObject())
        val cursors=JSONObject().apply { policy.cursors(8).forEachIndexed{i,n->put("stage-$i",n)} }
        val checkpoint=JSONObject().put("step",8).put("sourceRevision",request).put("parameters",params).put("cursors",cursors)
        val last=JSONObject().put("stage","stage-0").put("step",8).put("sample",1)
            .put("loss",1).put("gradientNorm",1).put("evidence",first.getJSONArray("evidence"))
        val row=JSONObject().put("schema","asterion.initial-native-progress/2").put("storage","native-spans")
            .put("phase","private-component-acquisition").put("profile","E07").put("job",job)
            .put("maximumStorageBytes",NexusCreatorSpans.maximum(q)).put("acquisitionPerformed",true)
            .put("complete",false).put("signerSha256",signer).put("requestSha256",request)
            .put("sourceRevision",request).put("previousSha256",previous).put("last",last).put("checkpoint",checkpoint)
            .put("qualityVerified",false).put("packageCreated",false).put("accepted",false)
            .put("canonicalWrite",false).put("sealedTruthConsumed",false).put("gradientMovement",true)
            .put("changedParameters",JSONArray().put("x")).put("movedParameters",JSONArray().put("x"))
            .put("tensorSha256",JSONObject().put("x",p.digest("sample")))
        fun check(receipt:JSONObject)=policy.checkpoint(q,receipt,8,request,signer,previous)
        check(row)
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("maximumStorageBytes",NexusCreatorSpans.maximum(q)+1L)},{it.put("previousSha256",JSONObject.NULL)},{it.put("requestSha256",p.digest("foreign"))},
            {it.put("signerSha256",p.digest("foreign"))},{it.put("complete",true)},{it.put("accepted",true)},
            {it.getJSONObject("last").put("sample",0)}, {it.getJSONObject("last").put("stage","stage-1")},
            {it.getJSONObject("checkpoint").getJSONObject("cursors").put("stage-3",2)}
        )) assertTrue(runCatching{check(p.copy(row).apply(change))}.isFailure)
    }
}
