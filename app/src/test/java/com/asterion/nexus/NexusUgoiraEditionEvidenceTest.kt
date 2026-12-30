package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NexusUgoiraEditionEvidenceTest {
    private val publisher=JSONObject().put("frames",JSONArray()
        .put(JSONObject().put("file","000000.png").put("delay",70))
        .put(JSONObject().put("file","000001.png").put("delay",130))).put("sourceMime","image/png").toString()
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    private fun original(marker:Int=0):ByteArray {
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use{zip->
            zip.setLevel(0)
            for(name in listOf("000000.png","000001.png")){
                zip.putNextEntry(ZipEntry(name));zip.write(ByteArray(4096){marker.toByte()});zip.closeEntry()
            }
        }
        // This pure envelope fixture uses opaque member bytes. Actual
        // Android admission additionally reopens the native image and
        // validates every nested frame member; mere equality isn't that gate.
        return out.toByteArray()
    }
    private fun wrapper(file:File,payload:ByteArray,level:Int,metadata:String=publisher,extra:Boolean=false){
        val timing=JSONObject(metadata).put("schema","nexus.pixiv-ugoira/1")
            .put("originalSha256",hash(payload)).put("originalBytes",payload.size.toLong()).toString()
        ZipOutputStream(file.outputStream()).use{zip->
            zip.setLevel(level)
            zip.putNextEntry(ZipEntry("original.zip"));zip.write(payload);zip.closeEntry()
            zip.putNextEntry(ZipEntry("timing.json"));zip.write(timing.toByteArray());zip.closeEntry()
            if(extra){zip.putNextEntry(ZipEntry("unreviewed.txt"));zip.write(byteArrayOf(1));zip.closeEntry()}
        }
    }
    private fun run(f:(File,File)->Unit){
        val dir=Files.createTempDirectory("ugoira-proof-test").toFile()
        try{f(dir.resolve("old.ugoira.zip"),dir.resolve("new.ugoira.zip"))}finally{dir.deleteRecursively()}
    }
    @Test fun exactPublisherAndOriginalPermitOnlySmallerOuterCompression()=run{old,next->
        val payload=original()
        wrapper(old,payload,0);wrapper(next,payload,9)
        val proof=NexusUgoiraEditionEvidence.improvement(old,next,publisher,payload.size.toLong(),hash(payload)){false}
        assertNotNull(proof);assertEquals(2,proof!!.frames);assertEquals(200L,proof.durationMs)
        assertNull(NexusUgoiraEditionEvidence.improvement(next,old,publisher,null,null){false})
    }
    @Test fun changedTimingOrPayloadOrCatalogueNeverQualify()=run{old,next->
        val payload=original();wrapper(old,payload,0)
        val changed=JSONObject(publisher).apply{getJSONArray("frames").getJSONObject(1).put("delay",140)}.toString()
        wrapper(next,payload,9,changed)
        assertNull(NexusUgoiraEditionEvidence.improvement(old,next,publisher,null,null){false})
        wrapper(next,original(1),9)
        assertNull(NexusUgoiraEditionEvidence.improvement(old,next,publisher,null,null){false})
        wrapper(next,payload,9)
        assertNull(NexusUgoiraEditionEvidence.improvement(old,next,changed,null,null){false})
    }
    @Test fun unknownOuterMemberOrTrailerCannotBeSilentlyDiscarded()=run{old,next->
        val payload=original();wrapper(old,payload,0);wrapper(next,payload,9,extra=true)
        assertThrows(Exception::class.java){NexusUgoiraEditionEvidence.improvement(old,next,publisher,null,null){false}}
        wrapper(next,payload,9);next.appendBytes(byteArrayOf(1))
        assertThrows(Exception::class.java){NexusUgoiraEditionEvidence.improvement(old,next,publisher,null,null){false}}
    }
}
