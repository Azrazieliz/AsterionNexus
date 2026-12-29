package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusProjectScreenMotionTest {
    private val project="00000000-0000-0000-0000-000000000001"
    private val source="a".repeat(64)
    private val original=JSONObject().put("sha256","b".repeat(64)).put("bytes",99).put("width",100).put("height",100)
    private val pin=JSONObject().put("profile","K06").put("sha256","c".repeat(64)).put("namespace","motion")
        .put("revision","revision").put("manifestChunk","manifest")
    private fun field(value:Double)=arrayOfNulls<DoubleArray>(16).also{it[4]=doubleArrayOf(value,0.0)}
    @Test fun stationaryFieldIsNotAutonomousAnimation(){
        assertNull(NexusProjectScreenMotion.fieldDigest(listOf(field(.1),field(.1))))
        assertNull(NexusProjectScreenMotion.fieldDigest(listOf(field(.1),arrayOfNulls<DoubleArray>(16))))
        assertNotNull(NexusProjectScreenMotion.fieldDigest(listOf(field(.1),field(.2))))
        assertNotEquals(NexusProjectScreenMotion.fieldDigest(listOf(field(.1),field(.2))),NexusProjectScreenMotion.fieldDigest(listOf(field(.2),field(.1))))
    }
    @Test fun actualNativeClockAndLawProofNeeded(){
        val digest=checkNotNull(NexusProjectScreenMotion.fieldDigest(listOf(field(.1),field(.2))))
        val proof=NexusProjectScreenMotion.proof(project,source,original,pin,"content://exact",digest,2,24)
        val schema="asterion.e04-authored-screen-motion/1"
        val actual=JSONObject().put("schema",schema).put("originalSha256",original.getString("sha256")).put("restProjectionSha256","d".repeat(64))
            .put("fieldSha256",digest).put("motionSources",JSONArray().put(pin)).put("clock",JSONObject().put("frames",2).put("fps",24))
            .put("inventedSourcePixels",false)
        val record=JSONObject().put("projection",schema).put("project",project).put("frames",2).put("fps",24).put("exactTiming",true)
            .put("layout",JSONObject().put("width",100).put("height",100)).put("shotEvidence",JSONArray().put(JSONObject().put("frames",2).put("rgbaSha256","e".repeat(64)).put("authoredScreenMotion",actual)))
        assertTrue(NexusProjectScreenMotion.consumed(proof,source,record))
        assertFalse(NexusProjectScreenMotion.consumed(proof,"f".repeat(64),record))
        actual.put("fieldSha256","f".repeat(64))
        assertFalse(NexusProjectScreenMotion.consumed(proof,source,record))
        actual.put("fieldSha256",digest);actual.getJSONObject("clock").put("fps",30)
        assertFalse(NexusProjectScreenMotion.consumed(proof,source,record))
    }
}
