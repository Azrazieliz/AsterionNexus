package com.asterion.nexus

import com.asterion.nexus.NexusCreatorPersonalLesson.Basis
import com.asterion.nexus.NexusCreatorPersonalLesson.Point
import com.asterion.nexus.NexusCreatorPersonalLesson.Recipe
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Collections
import java.util.zip.GZIPInputStream

/** Host source-composition test for actual owner-authored compiled source,
 * not a fabricated owner-signed carrier. The separate host native runner
 * signs only the disposable acquisition using a fresh temporary local key.
 * Other seven E09 role observations remain explicitly analytic. */
class NexusCreatorMethodologyIntelligenceTest {
    private val p=NexusCorpusProtocol
    private val assets=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private val graph=NexusCreatorIntake.Graph.DETAIL
    private fun sha(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun source(reserved:Boolean,sectionRole:String?=null):JSONObject {
        val root=File(assets,"nexus-owner-methodologies")
        val roster=JSONObject(File(root,"manifest.json").readText()).getJSONArray("packages")
        val row=(0 until roster.length()).map(roster::getJSONObject).sortedBy{it.getString("namespace")}
            .first{NexusCreatorMethodologyLessons.reserved(it.getString("namespace"))==reserved}
        val namespace=row.getString("namespace")
        val chunks=row.getJSONArray("chunks")
        val raw=GZIPInputStream(java.io.SequenceInputStream(Collections.enumeration((0 until chunks.length()).map{j->
            File(root,chunks.getJSONObject(j).getString("asset")).inputStream() as java.io.InputStream
        }))).use{it.readBytes()}
        val digest=sha(raw);assertEquals(row.getString("sha256"),digest)
        val compiled=JSONObject(raw.toString(Charsets.UTF_8))
        val id=compiled.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
        val source=compiled.getJSONObject("records").getJSONObject("objects").getJSONObject(id)
            .getJSONObject("payload").getJSONObject("data").getJSONObject("methodology")
        val observed=JSONObject().apply{for(section in listOf("controls","selectionPolicy","integration"))put(section,source.getJSONObject(section))}
        val projection=NexusCreatorMethodologyLessons.sourceProjection(namespace,observed,sectionRole)
        val receipt=JSONObject().put("schema","nexus.test-owner-compiled-methodology-source/1")
            .put("namespace",namespace).put("compiledSha256",digest).put("sourceSemanticSha256",projection.source)
            .put("ownerSignedCarrierClaim",false).put("ownerWrite",false).put("operationalQualityAccepted",false)
        if(sectionRole!=null)receipt.put("sectionRole",sectionRole).put("originalSourceSemanticSha256",projection.originalSource)
            .put("independentOriginal",false).put("targetSemanticSha256",projection.targetSha256)
        return NexusCreatorFullPair.wrap(projection.raw,projection.source,projection.work,p.digest(receipt)).put("hostSourceReceipt",receipt)
    }
    private fun slides(held:Boolean)=List(4){i->IntArray(graph.side*graph.side){j->
        val x=if(held)36-i else 11+i;val y=if(held)31 else 11
        if(j%graph.side in x until x+5&&j/graph.side in y until y+5)
            if(held)0xff88aacc.toInt() else 0xff62aa44.toInt()
        else 0xff000000.toInt()
    }}
    private fun request(pair:JSONObject,held:Boolean):JSONObject {
        val frames=slides(held);val independent=slides(!held)
        val audio=ByteBuffer.allocate(NexusCreatorIntake.bytes(1,graph)).order(ByteOrder.LITTLE_ENDIAN).apply{
            for(channel in 0..1)for(i in 0 until graph.audioSamples)putFloat((0.2*kotlin.math.sin(
                2*kotlin.math.PI*(if(held)5 else 3)*i/graph.audioSamples.toDouble())).toFloat())
        }.array()
        val roots=frames.map{frame->sha(ByteBuffer.allocate(frame.size*4).order(ByteOrder.LITTLE_ENDIAN).apply{frame.forEach{putInt(it)}}.array())}+sha(audio)
        val reserved=sha(NexusCreatorPersonalLesson.planes(independent,graph.side))
        val points=List(4){i->Point(if(held)36-i else 11+i,if(held)31 else 11)}
        val marker=if(held)"held-mark" else "study-mark"
        val recipe=Recipe(roots.map{p.digest("local-analytic:$it")},roots,reserved,graph.side,graph.side,points,8,0,8000,
            Basis.START,marker,"Track $marker","Analytic five-pixel $marker","Measured analytic stereo tone for $marker","One pixel ${if(held)"left" else "right"} each frame",
            System.currentTimeMillis(),1L shl 30,p.digest("host-owner-k02-source:${pair.getString("sourceSha256")}"))
        val keys=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val owner=NexusCreatorIntake.hash(keys.public.encoded)
        val lesson=NexusCreatorPersonalLesson.prepare(recipe,frames,audio,owner,true,pair,graph)
        val signature=Signature.getInstance("SHA256withECDSA").run{initSign(keys.private);update(p.utf8(lesson.signed));sign()}
        val auth=NexusCreatorApproval.read(lesson.envelope(keys.public.encoded,signature),owner,recipe.start,NexusLocalCreatorGenesis.envelopeCapacity())
        val pin=NexusCreatorIntake.inspect(lesson.media,auth)
        val request=NexusCreatorIntake.request(File(assets,graph.asset).readBytes(),lesson.media,auth,pin)
        // Match ordinary production's signed resource-derived numerical
        // allowance. Host evidence uses reference CPU, not a fictional phone
        // accelerator or the obsolete 16B unconfigured compatibility cap.
        if(!held)NexusLearningExperiment.ensureTextCapacityWork(request,false)
        NexusFullAcquisition.admit(request,checkNotNull(NexusFullAcquisition.route("E09")),pin.job,false,pin.binding)
        return request
    }
    @Test fun realOwnerMethodologySourceAndDisjointHoldoutReachActualCreatorAcquisition() {
        // Explicit test-only source subset selection. The default complete
        // methodology course and its original consent remain unchanged.
        val sectionRole=System.getenv("NEXUS_CREATOR_SECTION_ROLE")?.also{require(it in listOf("controls","selectionPolicy","integration"))}
        val train=source(false,sectionRole);val held=source(true,sectionRole)
        assertNotEquals(train.getString("workSha256"),held.getString("workSha256"))
        assertNotEquals(train.getString("sourceSha256"),held.getString("sourceSha256"))
        val construction=request(train,false);val independent=request(held,true)
        fun roots(q:JSONObject)=q.getJSONObject("authority").getJSONArray("originals").let{a->(0 until a.length()).map(a::getString).toSet()}
        assertTrue(roots(construction).intersect(roots(independent)).isEmpty())
        assertFalse(construction.toString().contains(held.getString("sourceSha256")))
        if(sectionRole!=null){
            val trainReceipt=train.getJSONObject("hostSourceReceipt");val heldReceipt=held.getJSONObject("hostSourceReceipt")
            val trainOriginal=trainReceipt.getString("originalSourceSemanticSha256");val heldOriginal=heldReceipt.getString("originalSourceSemanticSha256")
            assertNotEquals(trainOriginal,heldOriginal);assertFalse(construction.toString().contains(heldOriginal))
            require(trainReceipt.getString("targetSemanticSha256")!=heldReceipt.getString("targetSemanticSha256")){
                "A distinct original methodology family contains the identical section target; this is not an independent semantic qualification."
            }
        }
        assertEquals(8,construction.getJSONArray("samples").length())
        assertEquals(16,construction.getJSONObject("proposal").getJSONObject("acquisition").getInt("steps"))
        val samples=independent.getJSONArray("samples");independent.remove("samples")
        val authority=independent.getJSONObject("authority").put("partition","sealed").put("learningAllowed",false).put("sealedTruth",true)
        val holdout=JSONObject().put("schema","asterion.local-laboratory-holdout/1").put("profile","E09")
            .put("authority",p.copy(authority)).put("sourceRequest",independent).put("samples",samples)
        val configured=System.getenv("NEXUS_CREATOR_METHOD_EXPORT")?:return
        val dir=File(configured).canonicalFile
        require(dir.isAbsolute&&(!dir.exists()||dir.isDirectory&&dir.list()?.isEmpty()==true))
        require(dir.mkdirs()||dir.isDirectory)
        val spans=File(dir,"spans").also{require(it.mkdir())}
        val rows=construction.getJSONArray("samples")
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val out=java.io.ByteArrayOutputStream()
            val pin=NexusSymbolicRequest.sample(construction,row,output=out)
            val file=File(spans,"sample-${pin.sha}.json")
            if(file.exists())require(file.readBytes().contentEquals(out.toByteArray()))else file.writeBytes(out.toByteArray())
        }
        File(dir,"request.json").writeBytes(NexusFullAcquisition.manifest(construction))
        File(dir,"held-creator.json").writeBytes(NexusSymbolicRequest.value(holdout))
        File(dir,"source-identities.json").writeText(JSONObject().put("construction",train.getJSONObject("hostSourceReceipt"))
            .put("held",held.getJSONObject("hostSourceReceipt")).put("constructionPair",train.getString("pair"))
            .put("heldPair",held.getString("pair")).toString())
    }
}
