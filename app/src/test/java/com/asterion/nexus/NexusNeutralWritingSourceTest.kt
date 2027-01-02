package com.asterion.nexus

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNeutralWritingSourceTest {
    private val dir=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private fun course()=NexusNeutralWritingSource.read(File(dir,NexusNeutralWritingSource.ASSET).readBytes())
    @Test fun exactPublicDomainSourceReachesEveryNativeAcquisitionRoleWithoutHeldText() {
        val course=course()
        val refs=List(4){"local/neutral-original-$it"}
        val bytes=course.texts.map{it.toByteArray(Charsets.UTF_8)}
        val pin=NexusWritingIntake.inspect(refs,bytes,NexusNeutralWritingSource.BOUNDARY)
        assertEquals(course.constructionFamilies.size,pin.records)
        val q=NexusWritingIntake.request(File(dir,NexusWritingIntake.ASSET).readBytes(),refs,bytes,NexusNeutralWritingSource.BOUNDARY,pin)
        assertEquals(7*pin.records,q.getJSONArray("samples").length())
        val source=q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            .getJSONObject("ownedAssets").getJSONObject("initialWriting").getJSONObject("studies")
        assertTrue(source.getString("language").contains("Call me Ishmael."))
        for(held in course.held){
            assertFalse(q.toString().contains(held.literal))
            assertFalse(course.constructionFamilies.contains(held.family))
        }
        // The exact teaching roots are actual role bytes, not a purported
        // learned model or an independent quality certificate.
        assertEquals(pin.hashes,List(4){q.getJSONObject("authority").getJSONArray("originals").getString(it)})
        assertFalse(q.getJSONObject("authority").getBoolean("sealedTruth"))
        exportForNative(q,course)
    }
    @Test fun exactContrastSourceHasDistinctClaimsForEveryPremiseAndSeparateHeldAuthors(){
        val contrast=NexusNeutralWritingSource.read(File(dir,NexusNeutralWritingSource.CONTRAST_ASSET).readBytes())
        val original=course()
        assertEquals(36,contrast.records);assertEquals(12,contrast.constructionFamilies.size);assertEquals(9,contrast.held.size)
        assertTrue(contrast.held.none{candidate->original.held.any{it.literal==candidate.literal||it.family==candidate.family.substringBeforeLast('/') }})
        assertNotEquals(original.digest,contrast.digest)
        val continuity=contrast.texts[2].split('\n').chunked(3)
        assertEquals(36,continuity.size)
        for(group in continuity.groupBy{it[0]}.values){
            assertEquals(3,group.size);assertEquals(setOf("entailed","contradicted","unknown"),group.map{it[2]}.toSet())
            assertEquals(3,group.map{it[1]}.distinct().size)
        }
        val refs=List(4){"local/contrast-original-$it"};val bytes=contrast.texts.map{it.toByteArray(Charsets.UTF_8)}
        val pin=NexusWritingIntake.inspect(refs,bytes,contrast.boundaries)
        assertEquals(contrast.records,pin.records)
        val q=NexusWritingIntake.request(File(dir,NexusWritingIntake.ASSET).readBytes(),refs,bytes,contrast.boundaries,pin)
        assertEquals(7*contrast.records,q.getJSONArray("samples").length())
        for(held in contrast.held+original.held)assertFalse(q.toString().contains(held.literal))
        exportForNative(q,contrast,"NEXUS_NEUTRAL_WRITING_CONTRAST_EXPORT")
    }
    /** Explicit CI-only transfer of the exact production-composed source
     * request. No key, owner data or held label is added to its authority. */
    private fun exportForNative(q:JSONObject,course:NexusNeutralWritingSource.Course,environment:String="NEXUS_NEUTRAL_WRITING_EXPORT"){
        val configured=System.getenv(environment)?:return
        val root=File(configured).canonicalFile
        require(root.isAbsolute&&(!root.exists()||root.isDirectory&&root.list()?.isEmpty()==true))
        require(root.mkdirs()||root.isDirectory)
        val spans=File(root,"spans").also{require(it.mkdir())}
        val samples=q.getJSONArray("samples")
        val roster=org.json.JSONArray()
        for(i in 0 until samples.length()){
            val row=samples.getJSONObject(i)
            val bytes=java.io.ByteArrayOutputStream()
            val sample=NexusSymbolicRequest.sample(q,row,output=bytes)
            val file=File(spans,"sample-"+sample.sha+".json")
            if(file.exists())require(file.readBytes().contentEquals(bytes.toByteArray()))
            else file.writeBytes(bytes.toByteArray())
            roster.put(JSONObject().put("stage",row.getString("stage")).put("evidence",row.getJSONArray("evidence"))
                .put("sampleSha256",sample.sha).put("sampleBytes",sample.bytes))
        }
        // Preserve the graph's actual numeric kinds: the production V2
        // staging path uses this same original proposal object.
        val staged=JSONObject().put("schema",NexusCreatorSpans.SCHEMA).put("job",q.getString("job"))
            .put("profile",q.getString("profile")).put("authority",q.getJSONObject("authority"))
            .put("proposal",q.getJSONObject("proposal")).put("samples",roster)
        File(root,"request.json").writeBytes(NexusSymbolicRequest.encode(staged))
        File(root,"held.json").writeText(JSONObject().put("sourceCourse",course.digest)
            .put("cases",org.json.JSONArray(course.held.map{case->JSONObject().put("family",case.family)
                .put("input",case.input()).put("expected",case.label)})).toString(),Charsets.UTF_8)
    }
    @Test fun heldoutObserverSuppliesOnlyUnlabelledLiteralAndRetainsFailures() {
        val source=course()
        var i=0
        val report=NexusNeutralWritingSource.evaluate(source,"revision",{}){
            assertEquals(setOf("brief","argument","statement"),it.keys().asSequence().toSet())
            assertEquals(source.held[i].literal,it.getString("brief"));i++
            JSONObject().put("revision","revision").put("label","ambiguous")
                .put("logits",org.json.JSONArray().put(0).put(0).put(0)).put("outputDigest","a".repeat(64))
        }
        assertEquals(source.held.size,report.getInt("total"))
        assertEquals(source.held.size,report.getInt("ambiguous"))
        assertEquals(0,report.getInt("correct"))
        assertFalse(report.getBoolean("professionalQualityVerified"))
    }
    @Test fun measuredClassCollapseIsExposedWithoutChangingTruthOrCreatingConfidence(){
        val source=course()
        val report=NexusNeutralWritingSource.evaluate(source,"revision",{}){
            JSONObject().put("revision","revision").put("label","entailed")
                .put("logits",org.json.JSONArray().put(3).put(2).put(1)).put("outputDigest","a".repeat(64))
        }
        assertEquals(1,report.getInt("observedPredictedClasses"))
        val classes=report.getJSONObject("byClass")
        assertEquals(0.0,classes.getJSONObject("contradicted").getDouble("recall"),0.0)
        assertTrue(classes.getJSONObject("unknown").isNull("precision"))
        assertEquals(source.held.size,classes.getJSONObject("entailed").getInt("predicted"))
        assertFalse(report.getBoolean("professionalQualityVerified"))
        assertThrows(IllegalArgumentException::class.java){NexusNeutralWritingSource.evaluate(source,"revision",{}){
            JSONObject().put("revision","revision").put("label","unknown")
                .put("logits",org.json.JSONArray().put(3).put(2).put(1)).put("outputDigest","a".repeat(64))
        }}
    }
    @Test fun byteChangeCannotBeEnrolledAsAnExistingNeutralScope() {
        val bytes=File(dir,NexusNeutralWritingSource.ASSET).readBytes()
        bytes[bytes.lastIndex]=32
        assertThrows(IllegalArgumentException::class.java){NexusNeutralWritingSource.read(bytes)}
    }
}
