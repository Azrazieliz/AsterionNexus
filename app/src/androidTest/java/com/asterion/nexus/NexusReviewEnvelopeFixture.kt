package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Device-side source fixture. No native call, evaluator enrollment, signing
 * key, training original or access to the real review ledger is involved. */
internal object NexusReviewEnvelopeFixture{
    fun verify(c:Context){
        val parent=File(c.noBackupFilesDir,"test-envelope-"+UUID.randomUUID()).canonicalFile
        val root=File(parent,"independent-review")
        check(parent.mkdir()&&root.mkdir())
        val p=NexusCorpusProtocol
        val sha="a".repeat(64)
        val generation="b".repeat(64)
        val page=File(root,"$sha-$generation.evidence")
        val file=AtomicFile(File(root,"$sha.grant"))
        val stage=File(file.baseFile.path+".staging")
        val signal=CancellationSignal()
        try{
            val cases=JSONArray().put(JSONObject().put("label","Independent 非").put("frame",1000.0))
            val q=JSONObject().put("ledger",File(root,"ledger").path).put("profile","E04").put("generation",generation)
                .put("budget",JSONObject().put("memory_bytes",512L shl 20)).put("operation","phoneReview")
                .put("target",JSONObject().put("candidateSha256",sha)).put("cases",cases)
                .put("executionAuthorized",true).put("independentCustody",true).put("evaluationGrant",true)
            val state=JSONObject().put("schema","nexus.phone-qualification/1").put("request",q)
                .put("remaining",9).put("phase","approved")
            check(NexusReviewEnvelope.step(state)===q)
            val invalid=p.copy(state)
            invalid.getJSONObject("request").put("reviewControl","reserve")
            check(runCatching{NexusReviewEnvelope.freeze(file,invalid,signal)}.isFailure)
            check(runCatching{NexusReviewEnvelope.freeze(file,state,CancellationSignal().apply{cancel()})}.isFailure)
            check(!page.exists())
            NexusReviewEnvelope.freeze(file,state,signal)
            val first=NexusReviewEnvelope.checkpoint(file,state)
            val expected=NexusSymbolicRequest.signed(q)
            check(!first.has("request")&&!page.exists()&&stage.readBytes().contentEquals(expected))
            // Simulate death after pointer publication but before rename.
            stage.writeBytes(expected.clone().apply{set(1,0)})
            check(runCatching{NexusReviewEnvelope.reopen(file,p.copy(first),signal)}.isFailure)
            check(stage.exists()&&!page.exists())
            stage.writeBytes(expected)
            val restored=NexusReviewEnvelope.reopen(file,p.copy(first),signal)
            check(!stage.exists()&&page.readBytes().contentEquals(expected))
            check(NexusSymbolicRequest.signed(restored.getJSONObject("request")).contentEquals(expected))
            check(!NexusReviewEnvelope.step(restored).has("cases"))
            val next=NexusReviewEnvelope.checkpoint(file,restored.put("remaining",8))
            check(next.getInt("remaining")==8&&p.same(first.getJSONObject("sealedRequest"),next.getJSONObject("sealedRequest")))
            check(page.readBytes().contentEquals(expected))
            check(runCatching{NexusReviewEnvelope.release(file,next)}.isFailure)
            val moved=AtomicFile(File(root,"dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd.grant"))
            check(runCatching{NexusReviewEnvelope.reopen(moved,p.copy(first),signal)}.isFailure)
            page.writeBytes(expected.clone().apply{set(1,0)})
            check(runCatching{NexusReviewEnvelope.reopen(file,p.copy(first),signal)}.isFailure)
            check(!File(root,"ledger").exists())
            val unused=p.copy(next).put("phase","withdrawn").put("withdrawal","d".repeat(64))
            NexusReviewEnvelope.release(file,unused)
            NexusReviewEnvelope.release(file,unused)
            check(!page.exists()&&!stage.exists())
        }finally{
            stage.delete()
            page.delete()
            root.delete()
            parent.delete()
        }
    }
}
