package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NexusControlKnowledgeTest {
    @get:Rule val folder=TemporaryFolder()
    private val api=NexusControlKnowledge
    private val p=NexusCorpusProtocol
    private val namespace="8ed2660b-668e-4965-a19f-db21c17d2a91"
    private val projection="7198547a-12ae-40a9-96ab-67c2cac02333"
    private val source=p.digest("container")
    private val selected=NexusControlKnowledge.Origin(namespace,source,projection,p.digest("closure"))
    private val pin=NexusControlSources.Pin(p.digest("revision"),"K01",65536,p.digest("portable"),
        NexusAsterionPackage.MIME,"Library",selected.locator,p.digest("metadata"),knowledge=selected)

    @Test fun portablePinRedactsAllPrivateLocatorsAndCannotParentAnotherRead(){
        assertEquals(pin,NexusControlSources.parse(pin.json()))
        val descriptor=pin.descriptor().toString()
        for(secret in listOf(namespace,selected.locator,selected.closure,projection,source))
            assertFalse(descriptor.contains(secret))
        assertTrue(runCatching{pin.copy(locator=p.digest(namespace))}.isFailure)
        val sha=p.digest("original")
        val revision=NexusRegisteredSource.revision(1,sha,1000)
        assertTrue(runCatching{NexusControlSources.Pin(revision,"original",1000,sha,"image/png","file",
            "1",p.digest("account"),pin)}.isFailure)
    }
    @Test fun microphoneAndPrivateOrAdditionalEvidenceCannotEnterTheGrant(){
        val declaration=JSONObject().put("producer",namespace).put("producerRevision",p.digest("e09"))
            .put("producerSha256",p.digest("compiled"))
        val evidence=JSONObject().put("namespace",namespace).put("revision",p.digest("e09"))
            .put("sha256",p.digest("compiled")).put("resultSha256",p.digest("result"))
        val disclosure=JSONObject().put("knowledgeProducer",evidence)
        api.producer(declaration,disclosure)
        api.producer(p.copy(declaration).put("resultSha256",p.digest("result")),disclosure)
        assertTrue(runCatching{api.producer(p.copy(declaration).put("resultSha256",p.digest("other")),disclosure)}.isFailure)
        assertTrue(runCatching{api.producer(p.copy(declaration).put("proposalId",namespace),disclosure)}.isFailure)
        assertTrue(runCatching{api.producer(declaration,p.copy(disclosure).put("privateClinicalDraft",JSONObject()))}.isFailure)
        assertTrue(runCatching{api.producer(declaration,disclosure.put("knowledgeProducer",evidence.put("revision",p.digest("different"))))}.isFailure)
        val voice=JSONObject().put("scope","actual-retained-content-and-bindings").put("sampleCount",0)
            .put("playbackAvailable",false).put("identityRealizationAvailable",false).put("canonicalIdentity","Study")
        val report=JSONObject().put("vocalAvailability",voice).put("state","structurally-admissible").put("failures",JSONArray())
        val status=JSONObject().put("character.voice.status",JSONObject())
        val metadata=JSONObject().put("exports",status).put("complete",true).put("canonicalMutation",false)
            .put("observation","actual-signed-manifest").put("dependencies",JSONArray())
        assertEquals("Study",api.admission(report,metadata))
        assertTrue(runCatching{api.admission(report,p.copy(metadata).put("dependencies",JSONArray().put("other")))}.isFailure)
        assertTrue(runCatching{api.admission(report,p.copy(metadata).put("exports",JSONObject().put("character.voice",JSONObject())))}.isFailure)
        voice.put("sampleCount",1)
        assertTrue(runCatching{api.admission(report,metadata)}.isFailure)
    }
    @Test fun revocationRetiresOnlyTheDisposableProjection(){
        val dir=folder.newFolder("control-character-projections")
        val staged=File(dir,projection+".asterion").apply{writeText("portable")}
        val retained=folder.newFile(source+".asterion").apply{writeText("original")}
        val grants=NexusControlGrants(folder.root){1000L}
        val item=ControlItem(pin.itemId,pin.revision,pin.sha256,pin.bytes,pin.type,pin.json().toString())
        val old=item.copy(itemId=p.digest("other"),sourcePin="other")
        assertThrows(ControlDenied::class.java){grants.issueRead(NexusControlGrants.OWNER,listOf(item,old),2000)}
        val token=grants.issueRead(NexusControlGrants.OWNER,listOf(item),2000)
        grants.revoke(token)
        assertFalse(staged.exists())
        assertEquals("original",retained.readText())
    }
}
