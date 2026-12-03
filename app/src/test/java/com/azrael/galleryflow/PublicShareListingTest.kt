package com.azrael.galleryflow

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class PublicShareListingTest {
    private val share="https://www.terabox.com/s/FixtureShare"
    private val archive="https://files.example.org/fixture.zip"

    private fun item(id:Int,name:String,link:String=""):JSONObject =
        JSONObject().put("fs_id",id).put("server_filename",name)
            .put("path","/"+name).put("size",1024).put("dlink",link)

    private fun fake(pages:Map<Int,JSONArray>,calls:MutableList<Int>):HttpClient=object:HttpClient(){
        override fun textResponse(url:String,referer:String?,accept:String,timeoutMs:Int):TextResponse{
            if(url==share)return TextResponse("""<script>window.jsToken="fixture-token";</script>""",share,"text/html")
            assertEquals(share,referer)
            val uri=URI(url)
            assertEquals("www.terabox.com",uri.host)
            val page=uri.query.split('&').first{it.startsWith("page=")}.substringAfter('=').toInt()
            calls.add(page)
            val list=pages[page]?:error("Unexpected listing page $page")
            return TextResponse(JSONObject().put("errno",0).put("list",list).toString(),url,"application/json")
        }
    }

    @Test fun archiveOnSecondPageRetainsPublishedShareReference(){
        val first=JSONArray()
        for(i in 1..100)first.put(item(i,"item-$i.txt"))
        val calls=mutableListOf<Int>()
        val target=TeraBoxResolver(fake(mapOf(1 to first,2 to JSONArray().put(item(101,"fixture.zip",archive))),calls))
            .resolvePublicShareTarget(share,requireArchive=true)
        assertEquals(archive,target.url)
        assertEquals(share,target.publisherReferer)
        assertEquals(listOf(1,2),calls)
    }

    @Test fun unavailableSecondArchivePreventsAmbiguousSelection(){
        val first=JSONArray().put(item(1,"first.zip",archive))
        for(i in 2..100)first.put(item(i,"item-$i.txt"))
        val calls=mutableListOf<Int>()
        val resolver=TeraBoxResolver(fake(mapOf(1 to first,2 to JSONArray().put(item(101,"second.zip"))),calls))
        assertThrows(InteractiveProviderRequiredException::class.java){
            resolver.resolvePublicShareTarget(share,requireArchive=true)
        }
        assertEquals(listOf(1,2),calls)
    }

    @Test fun authorizedEmptyListingDoesNotTryAlternateHosts(){
        val calls=mutableListOf<Int>()
        assertThrows(InteractiveProviderRequiredException::class.java){
            TeraBoxResolver(fake(mapOf(1 to JSONArray()),calls)).resolvePublicShareTarget(share,requireArchive=true)
        }
        assertEquals(listOf(1),calls)
    }
}
