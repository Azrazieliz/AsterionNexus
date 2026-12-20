package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAcquisitionReceiptTest {
    private val revision="a".repeat(64)
    private fun summary()=JSONObject().put("protocol","asterion.native-corpus-acquisition/1")
        .put("job","job").put("sourceRevision",revision).put("sourceNamespace","source")
        .put("derivative","E08").put("targetNamespace","target").put("phase","proposal")
        .put("sequence",1).put("candidateReady",false).put("accepted",false)
        .put("canonicalWrite",false).put("qualityVerified",false).put("sealedTruthConsumed",false)
    private val signer="d".repeat(64)
    private val digest="e".repeat(64)
    private val objective=JSONObject().put("namespace","target").put("identity","entity")
    private val request=JSONObject().put("derivative","E08").put("namespace","target").put("constructionObjective",objective)
    private val binding=JSONObject().put("snapshotId","snapshot").put("snapshotRevision","snapshot-revision")
        .put("inventoryId","inventory").put("selectionDigest",digest).put("selectionCount",7L)
    private val bindings=JSONObject().put("corpus",binding)
    private fun source()=JSONObject().put("contract",NexusCorpusProtocol.CONTRACT).put("sourceKind","NEXUS")
        .put("providerPackage","nexus").put("providerSigner",signer).put("snapshotId","snapshot")
        .put("snapshotRevision","snapshot-revision").put("assetCount",7L).put("snapshotAssetCount",10L)
        .put("transportPurpose","library_read").put("claimsCanonicalTruth",false)
        .put("observedSelection",JSONObject().put("inventoryId","inventory").put("count",7L).put("digest",digest))
    private fun index()=JSONObject().put("protocol","asterion.nexus-acquisition-index/1")
        .put("corpus","corpus").put("source",source()).put("count",7L).put("nextOrdinal",4L)
        .put("pageSize",4).put("complete",false).put("indexDigest",JSONObject.NULL)
        .put("canonicalWrite",false).put("originalMediaCopied",false)
    private fun frontier(indexes:JSONArray=JSONArray().put(index()))=
        JSONObject().put("protocol","asterion.nexus-acquisition-index-frontier/1")
            .put("job","job").put("sourceNamespace","source").put("sourceRevision",revision)
            .put("status","source-index-pending").put("nativeAcquisitionAdvanced",false)
            .put("complete",false).put("originalMediaCopied",false).put("pagesAdvanced",1).put("indexes",indexes)
    private fun validate(result:JSONObject,operation:String,admitted:JSONObject=bindings)=
        NexusAcquisitionReceipts.validate(result,operation,"job","source",revision,request,admitted,4,"nexus",signer)
    private fun rejects(block:()->Unit){
        try{block();fail("Expected native receipt rejection")}catch(_:IllegalArgumentException){}
    }
    @Test fun nativeSequenceIsNotAcceptance(){
        assertFalse(validate(summary(),"inspect").getBoolean("accepted"))
        rejects{validate(summary().put("canonicalWrite",true),"advance")}
        rejects{validate(summary().put("sourceNamespace","another"),"inspect")}
        rejects{validate(summary().put("job","another"),"inspect")}
        rejects{validate(summary(),"cancel")}
        assertEquals("cancelled",validate(summary().put("phase","cancelled"),"cancel").getString("phase"))
    }
    @Test fun sourceIndexPendingCannotBecomeAnAcquisitionAdvance(){
        val r=frontier()
        assertFalse(validate(r,"advance").getBoolean("nativeAcquisitionAdvanced"))
        rejects{validate(r,"start")}
        rejects{validate(JSONObject(r.toString()).put("nativeAcquisitionAdvanced",true),"advance")}
        val retargeted=JSONObject(r.toString())
        retargeted.getJSONArray("indexes").getJSONObject(0).getJSONObject("source").put("snapshotId","other")
        rejects{validate(retargeted,"advance")}
        val countChanged=JSONObject(r.toString())
        countChanged.getJSONArray("indexes").getJSONObject(0).put("count",8)
        rejects{validate(countChanged,"advance")}
        val complete=JSONObject(r.toString())
        complete.getJSONArray("indexes").getJSONObject(0).put("complete",true).put("nextOrdinal",7)
            .put("indexDigest",digest)
        rejects{validate(complete,"advance")}
    }
    @Test fun verifiedBanksOutsideTheCurrentNativePhaseAreNotRequiredInAPendingReceipt(){
        val admitted=JSONObject(bindings.toString()).put("later-audio",
            JSONObject(binding.toString()).put("snapshotId","audio-snapshot"))
        // The native proposal phase selected only its bound image-bank subset.
        val returned=validate(frontier(),"advance",admitted)
        assertFalse(returned.getBoolean("nativeAcquisitionAdvanced"))
        assertFalse(returned.getBoolean("complete"))
        assertEquals(1,returned.getJSONArray("indexes").length())
        val later=index().put("corpus","later-audio")
        later.getJSONObject("source").put("snapshotId","audio-snapshot")
        assertFalse(validate(frontier(JSONArray().put(later)),"advance",admitted).getBoolean("complete"))
        rejects{validate(frontier(JSONArray()),"advance",admitted)}
        rejects{validate(frontier(JSONArray().put(index().put("corpus","unbound"))),"advance",admitted)}
        rejects{validate(frontier(JSONArray().put(index()).put(index())),"advance",admitted)}
        rejects{validate(frontier(JSONArray().put(later)).put("sourceRevision","different"),"advance",admitted)}
        rejects{validate(frontier(JSONArray().put(later)).put("sourceNamespace","unrelated"),"advance",admitted)}
        later.getJSONObject("source").put("snapshotId","snapshot")
        rejects{validate(frontier(JSONArray().put(later)),"advance",admitted)}
    }

    @Test fun candidateKeepsActualProjectionReceiptWithoutPrivateSpanPaths(){
        // Candidate is a different actual upstream variant, not a phase summary.
        val r=JSONObject().put("job","job").put("sourceRevision",revision).put("derivative","E08")
            .put("accepted",false).put("canonicalWrite",false).put("qualityVerified",false).put("sealedTruthConsumed",false)
            .put("state","unaccepted-native-closure").put("acquisitionPerformed",true)
            .put("requestDigest","b".repeat(64)).put("constructionObjective",objective)
            .put("nativeCandidate",JSONObject().put("namespace","target").put("derivative","E08")
                .put("portableClosure",true).put("chunks",JSONArray().put(JSONObject().put("path","private-span"))))
        val retargeted=JSONObject(r.toString())
        retargeted.getJSONObject("nativeCandidate").put("namespace","wrong")
        rejects{validate(retargeted,"candidate")}
        val digest=NexusCorpusProtocol.digest(r.getJSONObject("nativeCandidate").toString())
        val result=validate(r,"candidate")
        assertEquals(digest,result.getString("returnedProjectionSha256"))
        assertFalse(result.has("nativeCandidate"))
        assertFalse(result.getBoolean("candidateMaterialized"))
        assertFalse(result.getBoolean("qualityVerified"))
    }
    @Test fun interruptedOperationMustRecoverSignedStateBeforeAnotherAdvance(){
        val pending=JSONObject().put("state","pending-native-inspection")
        rejects{NexusAcquisitionReceipts.requireRecoverableOperation(pending,"advance")}
        rejects{NexusAcquisitionReceipts.requireRecoverableOperation(pending,"candidate")}
        NexusAcquisitionReceipts.requireRecoverableOperation(pending,"inspect")
        NexusAcquisitionReceipts.requireRecoverableOperation(pending,"cancel")
        NexusAcquisitionReceipts.requireRecoverableOperation(pending,"start")
        NexusAcquisitionReceipts.requireRecoverableOperation(JSONObject().put("state","native-returned"),"advance")
    }
    @Test fun exactStartCannotBeReplacedByInspectOrAnotherOwnerObjective(){
        val scope="scope";val pin="request"
        val historical=JSONObject().put("state","native-returned")
        for(operation in listOf("advance","candidate","cancel"))
            rejects{NexusAcquisitionReceipts.requireExactNativeStart(historical,operation,pin,scope)}
        val bound=JSONObject().put("nativeStartBinding",JSONObject().put("requestPin",pin).put("scopeDigest",scope))
        for(operation in listOf("advance","candidate","cancel")){
            NexusAcquisitionReceipts.requireExactNativeStart(bound,operation,pin,scope)
            rejects{NexusAcquisitionReceipts.requireExactNativeStart(bound,operation,"different",scope)}
            rejects{NexusAcquisitionReceipts.requireExactNativeStart(bound,operation,pin,"renewed")}
        }
        rejects{NexusAcquisitionReceipts.requireExactNativeStart(bound,"start","different",scope)}
        NexusAcquisitionReceipts.requireExactNativeStart(bound,"start",pin,"renewed")
        NexusAcquisitionReceipts.requireExactNativeStart(bound,"inspect","different",scope)
    }
    @Test fun signedSummarySequenceCannotRegressOrChangePhaseWithoutCheckpoint(){
        fun stamp(sequence:Long,phase:String)=JSONObject().put("requestPin","request").put("sequence",sequence).put("phase",phase)
        val prior=stamp(10,"acquisition")
        NexusAcquisitionReceipts.requireMonotonicSummary(prior,stamp(10,"acquisition"))
        NexusAcquisitionReceipts.requireMonotonicSummary(prior,stamp(11,"fitting"))
        rejects{NexusAcquisitionReceipts.requireMonotonicSummary(prior,stamp(9,"acquisition"))}
        rejects{NexusAcquisitionReceipts.requireMonotonicSummary(prior,stamp(10,"complete"))}
    }
    @Test fun hostJobIdentitySeparatesBaselinesAndWorkingFiles(){
        val first=NexusAcquisitionReceipts.identity("source",revision,"job","first.asterion")
        assertNotEquals(first,NexusAcquisitionReceipts.identity("source",revision,"job","second.asterion"))
        assertNotEquals(first,NexusAcquisitionReceipts.identity("source","c".repeat(64),"job","first.asterion"))
    }
}
