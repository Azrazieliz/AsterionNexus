package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationPublicationTest{
    @Test fun missingOrReplacedCaptureNeverAllowsOverwritingAnExistingPlan(){
        val root=java.nio.file.Files.createTempDirectory("director").toFile().canonicalFile
        try{
            val base=java.io.File(root,pin.sha).also{assertTrue(it.mkdir())}
            val marker=java.io.File(java.io.File(base,"published").also{assertTrue(it.mkdir())},key)
            assertFalse(NexusAnimationTakes.published(base,key))
            marker.writeText(java.util.UUID.nameUUIDFromBytes(p.utf8("E04/"+base.name+"/"+key)).toString())
            assertTrue(NexusAnimationTakes.published(base,key))
            marker.writeText(java.util.UUID.nameUUIDFromBytes(p.utf8("E04/"+base.name+"/other")).toString())
            assertTrue(runCatching{NexusAnimationTakes.published(base,key)}.isFailure)
            assertTrue(NexusAnimationTakes.State.UNAVAILABLE.locked)
            assertTrue(NexusAnimationTakes.State.RETAINED.locked)
            assertFalse(NexusAnimationTakes.State.FINISHING.locked)
        }finally{root.deleteRecursively()}
    }
    private val pin=NexusPrivateReviewSource.Binding("integrated","1".repeat(64),
        "ec16ff62-da2b-491f-b58d-e8b947969a02","E04","2".repeat(64),"1".repeat(64),201)
    private val p=NexusCorpusProtocol
    private val take=E04Take("local",name="A lantern",shots=listOf(E04Shot(instruction="Turn toward the light")))
    private val key=p.digest(take.json())
    private fun envelope():JSONObject{
        val result=JSONObject().put("schema",NexusAnimationTakes.SCHEMA)
            .put("plan",key).put("project",take.project).put("sequence",take.sequence)
            .put("revision",pin.revision).put("executable",pin.sha)
            .put("frames",take.check()).put("fps",take.fps).put("exactTiming",true)
            .put("qualityAccepted",false).put("shotEvidence",JSONArray().put(JSONObject()))
            .put("encodedApngSha256",p.digest("apng")).put("orderedRgbaSha256",p.digest("pixels"))
            .put("maximumApngBytes",123L).put("identityReference",p.digest("appearance"))
        return JSONObject().put("schema","nexus.e04-publication/1").put("namespace",pin.namespace)
            .put("result",result).put("bytes",123L)
    }

    @Test fun exactEditionPlanClockAndExtentAreRequiredBeforePictureRecovery(){
        val recovery=NexusAnimationPublication
        assertEquals(123L,recovery.bound(envelope(),pin,take,key).extent)
        assertTrue(runCatching{recovery.bound(envelope(),pin,take.copy(name="Changed"),key)}.isFailure)
        assertTrue(runCatching{recovery.bound(envelope(),pin.copy(revision="9".repeat(64)),take,key)}.isFailure)
        assertTrue(runCatching{recovery.bound(envelope().put("bytes",124),pin,take,key)}.isFailure)
        for((name,bad) in listOf("qualityAccepted" to true,"exactTiming" to false,"fps" to 12,
            "frames" to 25,"identityReference" to "bad","movie" to JSONObject(),
            "shotEvidence" to JSONArray(),"project" to "foreign","encodedApngSha256" to "missing")){
            val trial=envelope()
            trial.getJSONObject("result").put(name,bad)
            assertTrue(name,runCatching{recovery.bound(trial,pin,take,key)}.isFailure)
        }
    }
}
