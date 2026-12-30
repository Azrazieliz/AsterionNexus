package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Specialist
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.zip.ZipFile

/** Qualify the current complete-title ZIP contract, not obsolete provider
 * source hashes or the retired CBZ route. No external media or credentials. */
class WorkingComicsZipFreezeTest {
    @get:Rule val folder=TemporaryFolder()
    @Test fun ordinaryZipPreservesEveryVerifiedPageInWholeTitleOrder(){
        val png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jf5sAAAAASUVORK5CYII=")
        fun page(id:String,chapter:Int,page:Int)=Member(id,"https://fixture.invalid/"+id,"$id.png","image/png",
            bytes=png.size.toLong(),metadata=JSONObject().put("chapterOrdinal",chapter).put("pageOrdinal",page).toString())
        val first=page("p1",1,1);val second=page("p2",1,2);val third=page("p3",2,1)
        val members=listOf(third,second,first)
        val work=Work("work","source","Books","Fixture","identity","edition",members,true,
            metadata=JSONObject().put("bookFormat","illustrated").toString())
        val root=folder.newFolder()
        val files=members.associate{it.id to File(root,it.name).apply{writeBytes(png)}}
        val result=NexusDownloadV11Specialist.assembleBook(work,files,root){false}.single()
        assertEquals("Fixture.zip",result.name)
        assertEquals(members.map{it.id}.toSet(),result.memberIds.toSet())
        ZipFile(result.file).use{archive->
            assertEquals(listOf("000001/000001.png","000001/000002.png","000002/000001.png"),
                archive.entries().toList().map{it.name})
            for(entry in archive.entries().toList())
                assertArrayEquals(png,archive.getInputStream(entry).use{it.readBytes()})
        }
        try{
            NexusDownloadV11Specialist.assembleBook(work,files-first.id,root){false}
            fail("Missing original must prevent a complete reading edition")
        }catch(expected:IllegalArgumentException){}
    }
}
