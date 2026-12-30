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
            val page=NexusDownloadV11EnglishAdmission.mappedMembers(null,raw,mapping,zip,"c".repeat(64),zip.length(),true){false}.getJSONObject("page")
            assertEquals("001/001.png",page.getString("path"))
            assertEquals(englishSha,page.getString("sha256"))
            assertEquals(4L,page.getLong("bytes"))
            assertEquals(NexusDownloadV11EnglishAdmission.SourceProof(sourceSha,12),NexusDownloadV11EnglishAdmission.sourceProof(page))
            assertTrue(page.getBoolean("englishDerived"))
        }finally{zip.delete()}
    }
    @Test fun writtenPdfMappedPagesNeverBecomeTheOriginalPdfProof(){
        val sourceSha="a".repeat(64);val renderedSha="b".repeat(64);val outputSha="c".repeat(64)
        val epub=File.createTempFile("written-pdf-admission-", ".epub")
        try{
            ZipOutputStream(epub.outputStream()).use{out->
                out.putNextEntry(ZipEntry("page-00001.xhtml"));out.write(byteArrayOf(1,2,3,4));out.closeEntry()
            }
            val raw=JSONObject().put("original-pdf",JSONObject().put("kind","whole-archive-v1").put("sha256",sourceSha).put("bytes",900L))
            val mapping=JSONObject().put("sourceMappingKind","rendered-written-pdf-pages").put("memberMap",JSONArray().put(JSONObject()
                .put("sourcePath","page-00001.png").put("sourceSha256",renderedSha).put("sourceBytes",12L)
                .put("outputPath","page-00001.xhtml").put("changed",true)))
            val binding=NexusDownloadV11EnglishAdmission.mappedMembers(null,raw,mapping,epub,outputSha,epub.length(),true){false}.getJSONObject("original-pdf")
            assertEquals("english-whole-archive-v1",binding.getString("kind"))
            assertEquals(outputSha,binding.getString("sha256"))
            assertEquals(epub.length(),binding.getLong("bytes"))
            assertEquals(NexusDownloadV11EnglishAdmission.SourceProof(sourceSha,900),NexusDownloadV11EnglishAdmission.sourceProof(binding))
            assertNotEquals(renderedSha,binding.getString("sourceSha256"))
        }finally{epub.delete()}
    }
    @Test fun standaloneProjectionRequiresExactGeneratedReadingMemberMapping(){
        val sourceSha="a".repeat(64);val outputSha="b".repeat(64)
        val epub=File.createTempFile("standalone-source-admission-", ".epub")
        try{
            ZipOutputStream(epub.outputStream()).use{out->
                out.putNextEntry(ZipEntry("EPUB/reading.xhtml"));out.write(byteArrayOf(1,2,3));out.closeEntry()
            }
            val row=JSONObject().put("path","EPUB/reading.xhtml").put("sha256",sourceSha).put("bytes",4L)
            val projection=JSONObject().put("generatedSourceMembers",JSONArray().put(row))
            val member=JSONObject().put("sourcePath","EPUB/reading.xhtml").put("sourceSha256",sourceSha).put("sourceBytes",4L)
                .put("outputPath","EPUB/reading.xhtml").put("outputSha256",outputSha).put("outputBytes",3L)
            val final=JSONObject().put("memberMap",JSONArray().put(member))
            NexusDownloadV11EnglishAdmission.verifyStandaloneMapping(null,projection,final,epub){false}
            member.put("sourceSha256","c".repeat(64))
            assertTrue(runCatching{NexusDownloadV11EnglishAdmission.verifyStandaloneMapping(null,projection,final,epub){false}}.isFailure)
        }finally{epub.delete()}
    }

}
