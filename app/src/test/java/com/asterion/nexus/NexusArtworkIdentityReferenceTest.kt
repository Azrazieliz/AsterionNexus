package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.RandomAccessFile

class NexusArtworkIdentityReferenceTest {
    @Test fun originalReferenceExtentUsesActualHeadAndWireRatherThanStudySize(){
        val wire=4L*1024*1024
        val side=NexusArtworkIdentityReference.originalSide(256,384,wire,100_000,2,wire)
        assertTrue(side>64&&side<=256)
        assertTrue(side.toLong()*side*128<=wire)
        assertTrue(side.toLong()*side*8*3+100_000<=wire)
        val many=NexusArtworkIdentityReference.originalSide(256,384,wire,100_000,200,wire)
        assertTrue(many<side&&many.toLong()*many*8*201+100_000<=wire)
        assertEquals(48,NexusArtworkIdentityReference.originalSide(48,512,wire,100_000,2,wire))
        assertEquals(0,NexusArtworkIdentityReference.originalSide(256,384,wire,wire,2,wire))
    }
    @Test fun exactSelectedReferencesAndAuthoredCropDoNotMixOverlappingSubjects(){
        val pin=JSONObject().put("profile","K01").put("namespace","asterion:K01/A").put("revision","aa".repeat(32)).put("sha256","bb".repeat(32)).put("manifestChunk","cc".repeat(32))
        val first="01".repeat(32);val second="02".repeat(32)
        val originals=JSONArray().put(JSONObject().put("sha256",first).put("canonicalResourceSha256",first).put("rgba","ff0000ff".repeat(32*32)))
            .put(JSONObject().put("sha256",second).put("rgba","0000ffff".repeat(32*32)))
            .put(JSONObject().put("sha256","03".repeat(32)).put("rgba","0000ffff".repeat(32*32)))
        val source=checkNotNull(NexusArtworkIdentityReference.source("A",pin,JSONObject().put("schema","asterion.character-regions/1").put("originals",originals)))
        assertEquals(2,source.getJSONArray("views").length())
        assertFalse(NexusArtworkIdentityReference.manifest(JSONArray().put(source)).getJSONObject(0).getJSONArray("views").getJSONObject(0).has("rgba"))
        val construction=JSONObject("""{"characters":[{"id":"A"},{"id":"B"}],"scene":{"subjects":[{"characterIdentity":"A","bounds":[0,0,0.75,1]},{"characterIdentity":"B","bounds":[0.25,0,1,1]}],"artworkObservation":{"subject":"A","bounds":[0.1,0.1,0.2,0.2]}}}""")
        val subjects=checkNotNull(NexusArtworkIdentityReference.subjects(construction));assertEquals(2,subjects.size)
        val file=File.createTempFile("k01-parent",".rgba");try{
            file.writeBytes(ByteArray(8*2*4){255.toByte()})
            val parent=RandomAccessFile(file,"r").use{NexusArtworkIdentityReference.parent(it,8,2,subjects[0],subjects,4,"ab".repeat(32)) {}}
            val rgba=checkNotNull(parent).getString("rgba");assertTrue(rgba.contains("00000000"));assertTrue(rgba.contains("ffffffff"))
            val ambiguous=JSONObject(construction.toString());ambiguous.getJSONObject("scene").getJSONArray("subjects").put(JSONObject("""{"characterIdentity":"A","bounds":[0,0,0.5,0.5]}"""));assertNull(NexusArtworkIdentityReference.subjects(ambiguous))
        }finally{file.delete()}
    }
    @Test fun localPlanNeedsDistinctActualViewsAndCanGuideWhenGlobalDirectionIsZero(){
        val pin=JSONObject().put("profile","K01").put("namespace","asterion:K01/A").put("revision","aa".repeat(32)).put("sha256","bb".repeat(32)).put("manifestChunk","cc".repeat(32))
        val originals=JSONArray().put(JSONObject().put("sha256","01".repeat(32)).put("canonicalResourceSha256","01".repeat(32)).put("rgba","ff0000ff".repeat(32*32)))
            .put(JSONObject().put("sha256","02".repeat(32)).put("rgba","0000ffff".repeat(32*32)))
        val source=checkNotNull(NexusArtworkIdentityReference.source("A",pin,JSONObject().put("schema","asterion.character-regions/1").put("originals",originals)))
        val subject=NexusArtworkIdentityReference.Subject("A",listOf(0.0,0.0,1.0,1.0))
        val parent="ab".repeat(32);val revision="cd".repeat(32);val views=NexusArtworkIdentityReference.manifest(JSONArray().put(source)).getJSONObject(0).getJSONArray("views")
        val plan=JSONObject().put("schema",NexusArtworkIdentityReference.SCHEMA).put("identity","A").put("parentRasterSha256",parent)
            .put("producerRevision",revision).put("artworkHead","E01").put("identityEstablished",false).put("digest","ac".repeat(32))
            .put("knowledge",pin).put("bounds",JSONArray(subject.box)).put("referenceViews",views).put("delta",JSONArray(listOf(0.0,0.0)))
            .put("local",JSONObject("""{"schema":"asterion.artwork-k01-local-latent-consensus/1","status":"measured","grid":[2,2],"referenceGrids":[[2,2],[2,2]],"cells":[{"index":1,"delta":[0.125,0],"witnesses":[[0,2],[1,1]]}],"claimsNamedPart":false,"claimsIdentity":false}"""))
        NexusArtworkIdentityReference.verifyPlan(plan,source,subject,parent,revision,"E01")
        assertTrue(NexusArtworkIdentityReference.hasDirection(plan))
        val bad=JSONObject(plan.toString());bad.getJSONObject("local").getJSONArray("cells").getJSONObject(0).put("witnesses",JSONArray("[[0,2],[0,1]]"))
        assertTrue(runCatching{NexusArtworkIdentityReference.verifyPlan(bad,source,subject,parent,revision,"E01")}.isFailure)
    }

    @Test fun curvedReferencePlanRequiresExactMeasuredIndependentAnchors(){
        val pin=JSONObject().put("profile","K01").put("namespace","asterion:K01/A").put("revision","aa".repeat(32)).put("sha256","bb".repeat(32)).put("manifestChunk","cc".repeat(32))
        val originals=JSONArray().put(JSONObject().put("sha256","01".repeat(32)).put("canonicalResourceSha256","01".repeat(32)).put("rgba","ff0000ff".repeat(32*32)))
            .put(JSONObject().put("sha256","02".repeat(32)).put("rgba","0000ffff".repeat(32*32)))
        val source=checkNotNull(NexusArtworkIdentityReference.source("A",pin,JSONObject().put("schema","asterion.character-regions/1").put("originals",originals)))
        val subject=NexusArtworkIdentityReference.Subject("A",listOf(0.0,0.0,1.0,1.0))
        val parent="ab".repeat(32);val revision="cd".repeat(32)
        val views=NexusArtworkIdentityReference.manifest(JSONArray().put(source)).getJSONObject(0).getJSONArray("views")
        val anchors=JSONArray("[[6,6],[7,7],[8,8],[11,11],[13,13],[16,16],[17,17],[18,18]]")
        val recovery=JSONObject().put("schema","asterion.artwork-k01-local-perspective-recovery/1").put("status","measured")
            .put("perspectiveStatus","measured").put("curvedStatus","measured").put("witnesses",JSONArray().put(JSONObject()
                .put("index",12).put("view",0).put("cell",12).put("model","curved").put("heldOutResidualCells",0).put("anchors",anchors)))
        val plan=JSONObject().put("schema",NexusArtworkIdentityReference.SCHEMA).put("identity","A").put("parentRasterSha256",parent)
            .put("producerRevision",revision).put("artworkHead","E02").put("identityEstablished",false).put("digest","ac".repeat(32))
            .put("knowledge",pin).put("bounds",JSONArray(subject.box)).put("referenceViews",views).put("delta",JSONArray(listOf(0.0)))
            .put("local",JSONObject("""{"schema":"asterion.artwork-k01-local-latent-consensus/1","status":"measured","grid":[5,5],"referenceGrids":[[5,5],[5,5]],"cells":[{"index":12,"delta":[0.125],"witnesses":[[0,12],[1,12]]}],"claimsNamedPart":false,"claimsIdentity":false}""")
                .put("recovery",recovery))
        NexusArtworkIdentityReference.verifyPlan(plan,source,subject,parent,revision,"E02")
        recovery.put("curvedStatus","resource-deferred")
        assertTrue(runCatching{NexusArtworkIdentityReference.verifyPlan(plan,source,subject,parent,revision,"E02")}.isFailure)
        recovery.put("curvedStatus","measured");anchors.remove(0);anchors.remove(0)
        assertTrue(runCatching{NexusArtworkIdentityReference.verifyPlan(plan,source,subject,parent,revision,"E02")}.isFailure)
    }

    @Test fun acquiredFeedbackRequiresExactSameSupportAndNoTradeAcrossSubjects(){
        fun row(id:String,distance:Double,support:String="a")=JSONObject().put("identity",id).put("planDigest",id)
            .put("stableChannels",2).put("normalizedObservedDistance",distance).put("supportSha256",support)
        fun pair(a:Double,b:Double,support:String="a")=JSONArray().put(row("A",a,support)).put(row("B",b))
        val old=pair(2.0,2.0)
        assertEquals(-1,NexusArtworkIdentityReference.compareFeedback(pair(1.0,2.0),old))
        assertEquals(1,NexusArtworkIdentityReference.compareFeedback(pair(3.0,2.0),old))
        assertNull(NexusArtworkIdentityReference.compareFeedback(pair(1.0,3.0),old))
        assertNull(NexusArtworkIdentityReference.compareFeedback(pair(1.0,2.0,"changed"),old))
        assertNull(NexusArtworkIdentityReference.compareFeedback(JSONArray().put(row("A",1.0)),old))
    }

    @Test fun fineRecoveryNeedsMeasuredLocalSupportAndActualCurrentParentObservation(){
        val plan=JSONObject().put("schema",NexusArtworkIdentityReference.FEEDBACK_PLAN).put("parentRasterSha256","ab".repeat(32))
            .put("delta",JSONArray(listOf(10.0))).put("local",JSONObject().put("status","measured").put("cells",JSONArray()))
        assertFalse(NexusArtworkIdentityReference.hasLocalDirection(plan))
        plan.getJSONObject("local").getJSONArray("cells").put(JSONObject().put("index",1))
        assertTrue(NexusArtworkIdentityReference.hasLocalDirection(plan))
        val source=JSONObject().put("views",JSONArray().put(JSONObject()).put(JSONObject()))
        val receipt=JSONObject().put("schema",NexusArtworkIdentityReference.ACQUISITION).put("bankKey","cd".repeat(32))
            .put("actualIndependentViews",2).put("sourceEncoderCallsThisRun",0).put("currentParentEncoderCalls",1)
            .put("actualRetainedReferenceReuse",true).put("parentRasterSha256","ab".repeat(32))
        assertSame(receipt,NexusArtworkIdentityReference.verifyAcquisition(plan,source,receipt))
        receipt.put("currentParentEncoderCalls",0)
        assertTrue(runCatching{NexusArtworkIdentityReference.verifyAcquisition(plan,source,receipt)}.isFailure)
    }

}
