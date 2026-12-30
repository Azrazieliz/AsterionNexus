package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDownloadV11AttachmentGraphTest{
    private val page="https://publisher.example/work"
    private fun doc()=Jsoup.parse("<main/>",page)
    private fun row(id:String,type:String)=JSONObject().put("@id",id).put("@type",type)
    private fun ref(id:String)=JSONObject().put("@id",id)
    @Test fun exactSelectedGraphTraversesDeclaredAttachmentOnly(){
        val root=row(page,"ImageGallery").put("hasPart",JSONArray().put(ref("#one")))
        val attached=row(page+"#one","ImageObject").put("contentUrl",JSONObject().put("@id","/original.png"))
        val unrelated=row(page+"#recommendation","ImageObject").put("contentUrl","/unrelated.png")
        val result=NexusDownloadV11AttachmentGraph.resolve(doc(),listOf(root,attached,unrelated))
        assertFalse(result.incomplete)
        val members=NexusDownloadV11Web.members(doc(),JSONObject(),result.rows,includeDom=false)
        assertEquals(listOf("https://publisher.example/original.png"),members.map{it.locator})
    }
    @Test fun nestedRecordingTrackListAndEncodingResolveInPublisherOrder(){
        val web=row(page,"WebPage").put("mainEntity",ref("#album"))
        val album=row(page+"#album","MusicAlbum").put("track",JSONObject().put("@list",JSONArray().put(ref("#r1")).put(ref("#r2"))))
        val r1=row(page+"#r1","MusicRecording").put("identifier","recording-one").put("name","First").put("encoding",ref("#audio1"))
        val r2=row(page+"#r2","MusicRecording").put("identifier","recording-two").put("name","Second").put("associatedMedia",ref("#audio2"))
        val a1=row(page+"#audio1","AudioObject").put("contentUrl","/first.wav")
        val a2=row(page+"#audio2","AudioObject").put("contentUrl","/second.wav")
        val result=NexusDownloadV11AttachmentGraph.resolve(doc(),listOf(web,album,r1,r2,a1,a2))
        assertFalse(result.incomplete)
        val members=NexusDownloadV11Web.members(doc(),JSONObject(),result.rows,includeDom=false)
        assertEquals(listOf("https://publisher.example/first.wav","https://publisher.example/second.wav"),members.map{it.locator})
        assertEquals(listOf("recording-one","recording-two"),members.map{JSONObject(checkNotNull(it.audioFacts)).getString("recordingId")})
    }
    @Test fun missingConflictAndCycleDoNotCertifyRoster(){
        val root=row(page,"ImageGallery").put("hasPart",JSONArray().put(ref("#missing")).put(ref("#one")))
        val one=row(page+"#one","ImageObject").put("contentUrl","/one.png")
        val missing=NexusDownloadV11AttachmentGraph.resolve(doc(),listOf(root,one))
        assertTrue(missing.incomplete)
        assertTrue(NexusDownloadV11AttachmentGraph.resolve(doc(),listOf(root,one,
            row(page+"#one","ImageObject").put("contentUrl","/different.png"))).incomplete)
        val cycle=row(page+"#missing","CreativeWork").put("hasPart",ref(page))
        assertTrue(NexusDownloadV11AttachmentGraph.resolve(doc(),listOf(root,one,cycle)).incomplete)
    }
}
