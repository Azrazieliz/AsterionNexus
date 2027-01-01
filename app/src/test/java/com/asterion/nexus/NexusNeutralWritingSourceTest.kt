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
    }
    @Test fun heldoutObserverSuppliesOnlyUnlabelledLiteralAndRetainsFailures() {
        val source=course()
        var i=0
        val report=NexusNeutralWritingSource.evaluate(source,"revision",{}){
            assertEquals(setOf("brief","argument","statement"),it.keySet())
            assertEquals(source.held[i].literal,it.getString("brief"));i++
            JSONObject().put("revision","revision").put("label","ambiguous")
                .put("logits",org.json.JSONArray().put(0).put(0).put(0)).put("outputDigest","a".repeat(64))
        }
        assertEquals(source.held.size,report.getInt("total"))
        assertEquals(source.held.size,report.getInt("ambiguous"))
        assertEquals(0,report.getInt("correct"))
        assertFalse(report.getBoolean("professionalQualityVerified"))
    }
    @Test fun byteChangeCannotBeEnrolledAsAnExistingNeutralScope() {
        val bytes=File(dir,NexusNeutralWritingSource.ASSET).readBytes()
        bytes[bytes.lastIndex]=32
        assertThrows(IllegalArgumentException::class.java){NexusNeutralWritingSource.read(bytes)}
    }
}
