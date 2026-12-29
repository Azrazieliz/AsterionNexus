package com.asterion.nexus

import java.io.File
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11EnglishAdmissionTest {
    @Test fun translatedPageKeepsSourceAndActualReadingProofSeparate(){
        val sourceSha="a".repeat(64);val englishSha="b".repeat(64)
        val zip=File.createTempFile("english-admission-", ".zip")
        try{
            ZipOutputStream(zip.outputStream()).use{out->
                out.putNextEntry(ZipEntry("001/001.png"));out.write(byteArrayOf(1,2,3,4));out.closeEntry()
            }
            val raw=JSONObject().put("page",JSONObject().put("path","001/001.jpg").put("sha256",sourceSha).put("bytes",12L))
            val mapping=JSONObject().put("memberMap",JSONArray().put(JSONObject().put("sourcePath","001/001.jpg")
                .put("sourceSha256",sourceSha).put("sourceBytes",12L).put("outputPath","001/001.png")
                .put("outputSha256",englishSha).put("outputBytes",4L).put("changed",true)))
            val page=NexusDownloadV11EnglishAdmission.mappedMembers(raw,mapping,zip,"c".repeat(64),zip.length(),true).getJSONObject("page")
            assertEquals("001/001.png",page.getString("path"))
            assertEquals(englishSha,page.getString("sha256"))
            assertEquals(4L,page.getLong("bytes"))
            assertEquals(NexusDownloadV11EnglishAdmission.SourceProof(sourceSha,12),NexusDownloadV11EnglishAdmission.sourceProof(page))
            assertTrue(page.getBoolean("englishDerived"))
        }finally{zip.delete()}
    }
}
