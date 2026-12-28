package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.zip.ZipFile

class NexusDownloadV11SpecialistTest {
    @get:Rule val folder=TemporaryFolder()
    @Test fun illustratedBookIsOneOrderedArchiveWithExactReusableMembers(){
        val png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jf5sAAAAASUVORK5CYII=")
        fun member(id:String,chapter:Int,page:Int)=NexusDownloadV11Contract.Member(id,"https://example.invalid/"+id,
            "$id.png","image/png",bytes=png.size.toLong(),
            metadata=JSONObject().put("chapterOrdinal",chapter).put("pageOrdinal",page).toString())
        val members=listOf(member("third",2,1),member("second",1,2),member("first",1,1))
        val root=folder.newFolder()
        val files=members.associate{it.id to File(root,it.name).apply{writeBytes(png)}}
        val work=NexusDownloadV11Contract.Work("work","source","Books","Original fixture","book-id","edition",
            members,true,metadata=JSONObject().put("bookFormat","illustrated").toString())
        val output=NexusDownloadV11Specialist.assembleBook(work,files,root){false}.single()
        assertEquals("Original fixture.zip",output.name)
        assertEquals(setOf("first","second","third"),output.memberIds.toSet())
        ZipFile(output.file).use{archive->
            assertEquals(listOf("000001/000001.png","000001/000002.png","000002/000001.png"),
                archive.entries().toList().map{it.name})
            val member=JSONObject(output.metadata).getJSONObject("archiveMembers").getJSONObject("third")
            assertEquals("000002/000001.png",member.getString("path"))
            assertArrayEquals(png,archive.getInputStream(archive.getEntry(member.getString("path"))).readBytes())
            assertEquals(png.size.toLong(),member.getLong("bytes"))
        }
        val incomplete=work.copy(members=members.filter{it.id!="first"})
        assertThrows(IllegalArgumentException::class.java){
            NexusDownloadV11Specialist.assembleBook(incomplete,files,root){false}
        }
    }
    @Test fun packagePathsCannotEscapeOrCollideWithParentSegments(){
        assertEquals("game/textures/a.png",NexusDownloadV11Specialist.path("game/textures/a.png"))
        for(path in listOf("../a","/a","game/../a","game//a","C:/secret","game\\a"))
            assertThrows(IllegalArgumentException::class.java){NexusDownloadV11Specialist.path(path)}
    }
}
