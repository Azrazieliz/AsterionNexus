package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusProposalTest {
    private val p=NexusCorpusProtocol
    private val first="b42c332e-875a-4be7-bdb3-b4bedbe568da"
    private val second="849c4628-0b49-46c8-9b82-93c75059d332"
    private val saved=NexusIntegratedResults.Saved(first,"E09","Proposal","application/json","output.json",128,
        p.digest("file"),1,"",second,p.digest("producer-revision"),p.digest("producer"))
    private val span=p.digest("record")
    private val result=p.digest("raw result")
    private fun row()=JSONObject().put("proposalId",first).put("proposalOrdinal",2).put("proposalSha256",span)
        .put("resultSha256",result).put("producer",second).put("producerRevision",saved.revision)
        .put("producerSha256",saved.producer).put("project","")

    @Test fun aMatchingProducerAloneIsNotAnIssueLink(){
        val matched=checkNotNull(NexusProposal.origin(saved,2,span,result))
        assertEquals(matched,NexusProposal.origin(row()))
        assertNotEquals(matched,NexusProposal.origin(saved,1,span,result))
        assertNotEquals(matched,NexusProposal.origin(saved.copy(id=second),2,span,result))
        assertNotEquals(matched,NexusProposal.origin(saved.copy(project="A"),2,span,result))
        assertNotEquals(matched,NexusProposal.origin(row().put("producerSha256",span)))
        assertNotEquals(matched,NexusProposal.origin(row().put("producerRevision",span)))
        assertNotEquals(matched,NexusProposal.origin(row().put("resultSha256",span)))
        assertNotEquals(matched,NexusProposal.origin(row().put("proposalSha256",result)))
        assertNull(NexusProposal.origin(row().apply{remove("project")}))
        assertNull(NexusProposal.origin(saved.copy(project=null),2,span,result))
        assertNull(NexusProposal.origin(saved.copy(profile="E08"),2,span,result))
        assertNull(NexusProposal.origin(row().put("workingK07",true)))
        assertNull(NexusProposal.origin(row().put("proposalOrdinal","2")))
    }

    @Test fun candidateProseCannotBecomeAdmissionAndTheShelfDoesNotEchoSourceInputs(){
        val body=JSONObject("""{"derivative":"K06","instruction":"private prompt","title":"private prompt",
            "proposedKnowledge":{"nativeCandidate":{"derivative":"K06","records":{"objects":{"secret":{}}}}},
            "canonicalWrite":true,"admittedAsKnowledge":true}""")
        val summary=NexusCreatorObservation.inspect(body)
        assertTrue(summary.candidate)
        assertTrue(summary.title.contains("Motion"))
        assertTrue(summary.lines.any{it.startsWith("Incomplete")})
        assertTrue(summary.lines.any{it.contains("does not prove")})
        assertFalse(summary.toString().contains("private prompt"))
        assertFalse(summary.toString().contains("secret"))
        assertFalse(NexusCreatorObservation.inspect(body.put("derivative","K05")).title.contains("Motion"))
    }
}
