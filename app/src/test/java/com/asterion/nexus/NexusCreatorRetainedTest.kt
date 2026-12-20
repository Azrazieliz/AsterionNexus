package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorRetainedTest{
    private val p=NexusCorpusProtocol
    private val ns="creator-namespace"
    private val rev="a".repeat(64)
    private val proposal="owner:z-proposal"
    private val construction="owner:a-construction"
    private val instruction="A composition with the sky ahead of the tower."
    private val native=NexusCreatorRetained

    private fun scope(value:String)=JSONObject().put("object",value).put("namespace",ns).put("revision",rev)
        .put("state","retained-native-production").put("outputView",false)
    private fun output(reverse:Boolean=true):JSONObject{
        val link=scope(construction).put("id",construction).put("type",native.CONSTRUCTION)
        val primary=scope(proposal).put("id",proposal).put("type",native.PROPOSAL)
        val objects=if(reverse)JSONArray().put(link).put(primary)else JSONArray().put(primary).put(link)
        val request=JSONObject().put("sourceRevision",rev).put("resolver","b".repeat(64)).put("proposalKind","K03")
            .put("confirmation","c".repeat(64))
        val review=JSONObject().put("certificate","d".repeat(64)).put("resultQualified",false).put("zeroSeed",true)
            .put("operation","produce/knowledge-proposal").put("instructionDigest",p.digest(instruction))
            .put("requestDigest",p.digest("owner-selected request")).put("issued",false)
        return JSONObject().put("sourceRevision",rev).put("namespace",ns).put("revision",rev).put("operationDigest","e".repeat(64))
            .put("published",false).put("state","unaccepted-candidate").put("creatorRequest",request)
            .put("measuredProduction",review).put("artifacts",JSONArray()).put("outputs",JSONArray().put(scope(proposal)))
            .put("objects",objects).put("construction",construction)
    }
    private fun row(primary:Boolean):JSONObject{
        val payload=JSONObject().put("derivative","K03").put("admittedAsKnowledge",false).put("canonicalWrite",false)
        if(primary)payload.put("title",instruction).put("construction",construction)
        else payload.put("instruction",instruction).put("source_revision",rev).put("independentVerification","pending")
        return JSONObject().put("id",if(primary)proposal else construction)
            .put("type",if(primary)native.PROPOSAL else native.CONSTRUCTION).put("payload",payload)
    }
    private fun proof(o:JSONObject)=checkNotNull(native.primary(o,ns,rev))

    @Test fun directReviewOpensOnlyTheExactFocusedCreatorProposal() {
        val locator="prepared-output/output-0.json"
        fun opens(flag:Boolean,focus:String?,profile:String="E09",mime:String="application/json")=
            native.openReview(flag,focus,locator,profile,mime)
        assertTrue(opens(true,"m:"+locator))
        assertFalse(opens(false,"m:"+locator))
        assertFalse(opens(true,null))
        assertFalse(opens(true,"m:"+locator+"-another"))
        assertFalse(opens(true,"m:other-receipt/"+locator.substringAfterLast('/')))
        assertFalse(opens(true,"m:"+locator,"E08"))
        assertFalse(opens(true,"m:"+locator,mime="application/octet-stream"))
    }

    @Test fun exactProposalPageFollowsDeclaredNativeOutputRatherThanSortedObjectOrdinal(){
        for(reverse in listOf(true,false)){
            val checked=proof(output(reverse))
            assertEquals(if(reverse)1 else 0,checked.page)
            assertEquals(proposal,checked.proposal)
            val pages=NexusIntegratedResults.ObservationPages(java.io.File("not-opened"),0L,
                JSONArray().put(JSONObject()).put(JSONObject()),null,creator=checked)
            assertEquals(checked.page,pages.firstPage)
            native.record(checked,checked.page,row(true))
            native.record(checked,1-checked.page,row(false))
            assertThrows(IllegalArgumentException::class.java){native.record(checked,checked.page,row(false))}
        }
    }

    @Test fun cannotCarryAnotherObjectOrAlternativeAuthorityIntoASavedProposal(){
        val wrong=output()
        wrong.getJSONArray("outputs").put(0,scope(construction))
        val wrongAuthority=output()
        wrongAuthority.getJSONObject("measuredProduction").put("issued",true)
        val wrongViewer=output()
        wrongViewer.getJSONArray("outputs").getJSONObject(0).put("outputView",true)
        val wrongRev=output()
        wrongRev.getJSONArray("objects").getJSONObject(1).put("revision","f".repeat(64))
        for(bad in listOf(wrong,wrongAuthority,wrongViewer,wrongRev,output().put("published",true)))
            assertThrows(IllegalArgumentException::class.java){proof(bad)}
        assertNull(native.primary(output().apply{remove("creatorRequest")},ns,rev))
    }

    @Test fun exactConfirmedInstructionAndConstructionLinkAreRecheckedOnReopen(){
        val witness=proof(output())
        for((key,value) in listOf("construction" to "other","title" to "another instruction",
            "canonicalWrite" to true,"derivative" to "K01")){
            val changed=row(true)
            changed.getJSONObject("payload").put(key,value)
            assertThrows(IllegalArgumentException::class.java){native.record(witness,witness.page,changed)}
        }
        val changed=row(false)
        changed.getJSONObject("payload").put("instruction","A different composition")
        assertThrows(IllegalArgumentException::class.java){native.record(witness,1-witness.page,changed)}
    }

    @Test fun keptPairMustStillMatchAfterTheSameProposalWasOpened(){
        val receipt=output()
        val checked=proof(receipt)
        val file=java.nio.file.Files.createTempFile("creator-primary-", ".json").toFile()
        try {
            val spans=JSONArray()
            file.outputStream().use{out->
                out.write(32) // the indexed record spans begin after the envelope
                var offset=1L
                for(i in 0..1){
                    val bytes=p.utf8(row(i==checked.page).toString())
                    spans.put(JSONObject().put("offset",offset).put("bytes",bytes.size)
                        .put("sha256",p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))))
                    out.write(bytes);offset+=bytes.size
                }
            }
            val ranges=NexusIntegratedResults.ObservationPages(file,file.length(),spans,receipt.getJSONArray("objects"),creator=checked)
            assertEquals(proposal,ranges.verifiedCreator(checked.page){}.records.getJSONObject(0).getString("id"))
            assertEquals(construction,ranges.verifiedCreator(1-checked.page){}.records.getJSONObject(0).getString("id"))
            // The currently displayed proposal's bytes stay untouched: a
            // different linked construction must still prevent reopening it.
            java.io.RandomAccessFile(file,"rw").use{
                it.seek(spans.getJSONObject(1-checked.page).getLong("offset"))
                it.write('['.code)
            }
            assertThrows(IllegalArgumentException::class.java){ranges.verifiedCreator(checked.page){}}
            java.io.RandomAccessFile(file,"rw").use{it.setLength(1)}
            assertThrows(IllegalArgumentException::class.java){ranges.verifiedCreator(checked.page){}}
        } finally { file.delete() }
    }

    @Test fun heldCounterpartStopsTheReadBeforeTheRequestedProposalIsPublished(){
        val checked=proof(output())
        val cancelled=java.util.concurrent.CancellationException("review closed")
        var requested=false
        assertSame(cancelled,assertThrows(java.util.concurrent.CancellationException::class.java){
            native.readReview(checked,2,checked.page){page->
                if(page==1-checked.page)throw cancelled
                requested=true
            }
        })
        assertFalse(requested)
        for(count in listOf(0,1,3))assertThrows(IllegalArgumentException::class.java){
            native.readReview(checked,count,checked.page){error("should not read an incomplete result")}
        }
    }
}
