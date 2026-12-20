package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSurfacePublicationTest {
    private val proof=NexusSurfacePublication
    private val namespace="e03-owner"
    private val revision="a".repeat(64)
    private val producer="b".repeat(64)

    private fun plan(project:String="project",left:String="c".repeat(64),right:String="d".repeat(64))=JSONObject()
        .put("schema",proof.SCHEMA).put("revision",revision).put("executable",producer)
        .put("originals",JSONArray(listOf(left,right))).put("fullWidth",1024).put("fullHeight",512)
        .put("spacing",8).put("camera",JSONArray(listOf(120.0,0.12,512.0,256.0,0.25,8.0,1.0)))
        .put("cameraOrder","fPx baselineM cxPx cyPx nearM farM maxEdgeM")
        .put("calibration","user supplied, parallel pinholes").put("texture","left display image, includes lighting")
        .put("productionProject",project).put("hiddenGeometryConstructed",false).put("independentlyVerified",false)

    private fun binding(row:JSONObject=plan())=proof.work(namespace,revision,producer,row.getString("productionProject"),row)

    private fun receipt(work:NexusSurfacePublication.Work=binding()):JSONObject {
        val final=JSONObject(work.plan).put("surfaceWork",work.digest).put("maximumGlbBytes",8192)
            .put("vertices",3).put("triangles",1).put("gridSites",8).put("minimumVertexCorrelation",0.9)
        val file=JSONObject().put("file",proof.FILE).put("bytes",512).put("sha256","e".repeat(64)).put("mime",proof.MIME)
        return JSONObject().put("id",work.id).put("schema","nexus.generated-content/1").put("profile","E03")
            .put("namespace",namespace).put("revision",revision).put("executableSha256",producer).put("project",work.project)
            .put("qualityAccepted",false).put("knowledgeFile",false).put("nativeResult",final).put("files",JSONArray().put(file))
    }

    @Test fun exactOperationIdentityIsStableButDependsOnOrderedOriginalsCalibrationAndProject(){
        val stable=binding()
        assertEquals(stable,binding(JSONObject(plan().toString())))
        assertNotEquals(stable.id,binding(plan(left="d".repeat(64),right="c".repeat(64))).id)
        assertNotEquals(stable.id,binding(plan(project="other")).id)
        assertNotEquals(stable.id,binding(plan().put("spacing",16)).id)
        assertNotEquals(stable.id,proof.work("other-owner",revision,producer,"project",plan()).id)
        val otherRevision="f".repeat(64)
        assertNotEquals(stable.id,proof.work(namespace,otherRevision,producer,"project",plan().put("revision",otherRevision)).id)
        // The GLB allowance belongs to this retention attempt, not to the render identity.
        val wider=receipt(stable).getJSONObject("nativeResult").put("maximumGlbBytes",65536)
        assertEquals(stable,proof.workFromCompleted(namespace,revision,producer,"project",wider))
    }

    @Test fun refusesChangedReceiptOwnerAssetScopeApprovalOrOriginal(){
        val expected=binding()
        proof.receipt(expected,receipt(expected),512)
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("id",java.util.UUID.randomUUID().toString())},
            {it.put("namespace","other-owner")},
            {it.put("revision","f".repeat(64))},
            {it.put("executableSha256","f".repeat(64))},
            {it.put("project","other")},
            {it.put("qualityAccepted",true)},
            {it.put("knowledgeFile",true)},
            {it.getJSONObject("nativeResult").put("independentlyVerified",true)},
            {it.getJSONObject("nativeResult").put("originals",JSONArray(listOf("d".repeat(64),"c".repeat(64))))},
            {it.getJSONObject("nativeResult").put("surfaceWork","f".repeat(64))},
            {it.getJSONArray("files").getJSONObject(0).put("file","output-1.glb")},
            {it.getJSONArray("files").getJSONObject(0).put("sha256","unverified")},
            {it.getJSONArray("files").put(it.getJSONArray("files").getJSONObject(0))}
        )){
            assertThrows(IllegalArgumentException::class.java){
                proof.receipt(expected,receipt(expected).apply(change),512)
            }
        }
        assertThrows(IllegalArgumentException::class.java){proof.receipt(expected,receipt(expected),511)}
    }
}
