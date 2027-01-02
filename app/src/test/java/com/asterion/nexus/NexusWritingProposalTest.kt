package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusWritingProposalTest {
    @get:Rule val folder=TemporaryFolder()
    @Test fun exactPrivateProposalReopensByPageAndNeverLosesUnicode(){
        val base=folder.newFolder().canonicalFile
        val text="a".repeat(2047)+"界😀"+"b".repeat(4090)
        val sha=NexusCorpusProtocol.digest(text);val bytes=text.toByteArray()
        val source=JSONObject().put("literalSha256",sha).put("bytes",bytes.size)
        val impact=JSONObject().put("schema","nexus.writing-impact/2").put("decision","unresolved")
            .put("independentlyVerified",false).put("draftEligible",true)
        val result=JSONObject().put("propagatedSections",JSONArray().put(JSONObject().put("section",2).put("pendingDraft",source).put("impact",impact)))
        assertNull(NexusWritingProposal.source(result,0))
        val file=NexusWritingSectionScratch.location(base,sha);file.writeBytes(bytes)
        val candidate=NexusWritingProposal.open(base,checkNotNull(NexusWritingProposal.source(result,1))){}
        val first=candidate.read(0){}
        assertEquals(text,(0L until first.parts).joinToString(""){candidate.read(it){}.text})
        file.writeBytes(ByteArray(bytes.size){1})
        assertThrows(IllegalArgumentException::class.java){NexusWritingProposal.open(base,source){}}
        impact.put("decision","affected")
        assertThrows(IllegalArgumentException::class.java){NexusWritingProposal.source(result,1)}
    }
}
