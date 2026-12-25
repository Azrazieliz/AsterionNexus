package com.asterion.nexus

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDirectReferenceCustodyTest {
    private val raw=byteArrayOf(1,2,3,4)
    private val sha=NexusCreatorIntake.hash(raw)
    private val chunk=NexusDirectWrittenCreator.chunkHash(raw)
    private val source=NexusDirectReferenceCreator.Source(File("unused-reference"),"Synthetic reference",sha,
        "image/png",raw.size.toLong(),JSONObject(),listOf(JSONObject().put("kind",6).put("offset",0)
            .put("length",raw.size).put("expectedDigest",chunk).put("expectedSha256",sha)))
    private val references=NexusDirectReferenceCreator.Sources("Synthetic","K04",null,null,listOf(source),emptyList())
    private fun candidate():JSONObject {
        val custody=JSONObject().put("source",sha).put("resource","resource").put("reference","reference").put("independentlyAccepted",false)
        val profile=JSONObject().put("payload",JSONObject().put("data",JSONObject().put("referenceCustody",JSONArray().put(custody))))
        val resource=JSONObject().put("type","native:resource").put("payload",JSONObject().put("sha256",sha)
            .put("size",raw.size).put("mime","image/png").put("chunks",JSONArray().put(JSONObject()
                .put("kind",6).put("bytes",raw.size).put("chunk",chunk))))
        val reference=JSONObject().put("type","knowledge:representation").put("payload",JSONObject().put("resource","resource"))
        return JSONObject().put("records",JSONObject().put("objects",JSONObject().put("profile",profile).put("resource",resource).put("reference",reference)))
            .put("exports",JSONObject().put("asterion.profile",JSONObject().put("object","profile")))
    }
    @Test fun exactResourceIsBoundWithoutClaimingIndependentAcceptance() {
        assertEquals(mapOf(sha to "resource"),references.resourceIds(candidate()))
    }
    @Test fun substitutionOfOriginalExtentIsRejected() {
        val fixture=candidate()
        fixture.getJSONObject("records").getJSONObject("objects").getJSONObject("resource").getJSONObject("payload").put("size",5)
        assertThrows(IllegalArgumentException::class.java){references.resourceIds(fixture)}
    }
    @Test fun stagedRootsAreRetainedNotInlinedAsInventedBytes() {
        val native=JSONObject().put("portableClosure",true).put("derivative","K04").put("assetTransfers",JSONArray())
            .put("ownedRoots",JSONArray()).put("chunks",JSONArray())
        val result=NexusDirectWrittenCreator.assembleEvidence(Json.parseToJsonElement(native.toString()).jsonObject,"K04",emptyList(),listOf(chunk))
        val row=JSONObject(result.toString())
        assertEquals(chunk,row.getJSONArray("ownedRoots").getString(0))
        assertEquals(chunk,row.getJSONArray("evidenceRoots").getString(0))
        assertEquals(0,row.getJSONArray("chunks").length())
    }
}
