package com.asterion.nexus

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class NexusK07CatalogTest {
    private val p=NexusCorpusProtocol
    private val old="1".repeat(64)
    private val next="2".repeat(64)
    private val sha="3".repeat(64)
    private val digest="4".repeat(64)
    private fun row()=JSONObject().put("profile","K07").put("workingK07",true)
        .put("namespace","authority").put("revision",old).put("bytes",1024L).put("sha256",sha)
        .put("opening",JSONObject().put("trustedKeys",JSONObject()))
    private fun state()=JSONObject().put("phase","local-k07").put("catalog",row()).put("head",old)
        .put("ready",sha).put("freeze",old).put("review",next)
        .put("owner",JSONObject().put("namespace","authority").put("reviewer","independent").put("baseline",digest))
    private fun observed()=JSONObject().put("schema","asterion.k07-transfer-binding/1").put("ownerWrite",false)
        .put("namespace","authority").put("revision",next).put("bytes",2048L).put("sha256",digest)
        .put("issuer","independent").put("freezeReceipt",old).put("reviewDigest",next)
        .put("readyRevision",sha).put("baseline",digest).put("reconciliation",JSONObject.NULL)

    @Test fun historicalAddressNeverSelectsTheNewHeadOrIntroducesTrust(){
        val before=state()
        val pin=NexusK07Catalog.address(before,row())
        assertFalse(pin.has("opening"))
        val current=NexusK07Catalog.updated(before,row(),observed())
        val after=p.copy(before).put("head",next).put("catalog",current)
        val restored=NexusK07Catalog.restore(after,sha,pin)
        assertTrue(p.same(restored,row()))
        assertTrue(runCatching{NexusK07Catalog.restore(after,digest,pin)}.isFailure)
        assertTrue(runCatching{NexusK07Catalog.restore(p.copy(after).put("freeze",next),sha,pin)}.isFailure)
        for(key in listOf("namespace","baseline","freezeReceipt","reviewDigest","issuer","reconciliation","readyRevision"))
            assertTrue(runCatching{NexusK07Catalog.updated(before,row(),observed().put(key,"changed"))}.isFailure)
        assertTrue(runCatching{NexusK07Catalog.updated(before,row(),observed().put("bytes",50))}.isFailure)
        assertTrue(runCatching{NexusK07Catalog.updated(before,row(),observed().put("ownerWrite",true))}.isFailure)
    }
    @Test fun researchApprovalCannotOutliveAHoldOrChangeItsReviewedRevision(){
        val state=state()
        val selection=JSONObject().put("namespace","authority").put("revision",old)
        val scope=NexusK07Catalog.scope(state,selection)
        assertTrue(scope.isNull("reconciliation"))
        assertTrue(runCatching{NexusK07Catalog.scope(p.copy(state).put("phase","recovery-read-only"),selection)}.isFailure)
        assertFalse(p.same(scope,NexusK07Catalog.scope(p.copy(state).put("reconciliation",digest),selection)))
        assertFalse(p.same(scope,NexusK07Catalog.scope(state,p.copy(selection).put("revision",next))))
    }
    @Test fun researchCannotOverrideRevocationOrExpandPublisherKeys(){
        fun roots(vararg keys:String)=JSONObject().put("trustedKeys",JSONObject().put("authority",JSONArray(keys.toList())))
            .put("minimumEpochs",JSONObject().put("authority",7))
        val original=roots(old,next).put("revokedKeys",JSONArray().put(next))
        NexusK07Catalog.checkPublisher("authority",original,roots(old))
        assertTrue(runCatching{NexusK07Catalog.checkPublisher("authority",original,roots(old,next))}.isFailure)
        assertTrue(runCatching{NexusK07Catalog.checkPublisher("authority",original,roots(old,digest))}.isFailure)
        assertTrue(runCatching{NexusK07Catalog.checkPublisher("authority",original,roots(old).put("minimumEpochs",JSONObject()))}.isFailure)
    }
}
