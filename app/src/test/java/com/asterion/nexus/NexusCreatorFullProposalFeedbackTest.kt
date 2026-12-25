package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorFullProposalFeedbackTest {
    private val source="""{"derivative":"K04","objects":[{"key":"study","type":"style:identity","payload":{"title":"Authored"}}],"mechanisms":[]}"""
    private fun record()=JSONObject().put("namespace","fixture").put("fileSha256","a".repeat(64))
        .put("revision","b".repeat(64)).put("observationSha256","c".repeat(64)).put("ownerRating",4)
        .put("structure",JSONObject().put("native","retained operation and content role summary"))
    @Test fun exactCompleteProposalIsPreferredOverHeadings(){
        val item=record().put("fullProposal",source).put("proposalSha256",NexusCreatorIntake.hash(NexusCorpusProtocol.utf8(source)))
        val sample=checkNotNull(NexusCreatorStructureLab.testedSample(item))
        assertEquals(source,sample.getString("text"))
        assertEquals("reopened-complete-native-proposal",sample.getString("source"))
        assertEquals(4,sample.getInt("ownerRating"))
    }
    @Test fun modifiedProposalCannotBecomeATeachingExample(){
        val item=record().put("fullProposal",source).put("proposalSha256","d".repeat(64))
        assertThrows(IllegalArgumentException::class.java){NexusCreatorStructureLab.testedSample(item)}
    }
    @Test fun olderVerifiedOutputKeepsItsActualStructure(){
        val sample=checkNotNull(NexusCreatorStructureLab.testedSample(record()))
        assertEquals("native-tested-output",sample.getString("source"))
        assertTrue(sample.getString("text").contains("retained operation"))
    }
}
