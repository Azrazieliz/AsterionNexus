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


    @Test fun deepShareAndLatePageBeyondHistoricalLimitsAreActuallyInspected(){
        val calls=mutableListOf<Pair<String,Int>>()
        val resolver=TeraBoxResolver(object:HttpClient(){
            override fun textResponse(url:String,referer:String?,accept:String,timeoutMs:Int):TextResponse{
                if(url==share)return TextResponse("""<script>window.jsToken="fixture-token";</script>""",share,"text/html")
                val query=URI(url).rawQuery.split('&').associate{val p=it.split('=',limit=2);p[0] to java.net.URLDecoder.decode(p[1],"UTF-8")}
                val directory=query["dir"].orEmpty();val page=query.getValue("page").toInt()
                calls.add(directory to page)
                val depth=directory.count{it=='/'}
                val list=JSONArray()
                if(depth<7){
                    val child=directory+"/nested"
                    list.put(JSONObject().put("fs_id","folder-$depth").put("path",child).put("server_filename","nested").put("isdir",1))
                }else if(page<=105){
                    list.put(item(1000+page,"row-$page.txt"))
                }else list.put(item(4000,"actual.zip",archive))
                return TextResponse(JSONObject().put("errno",0).put("list",list).put("has_more",depth==7&&page<=105).toString(),url,"application/json")
            }
        })
        assertEquals(archive,resolver.resolvePublicShareTarget(share,requireArchive=true).url)
        assertEquals(113,calls.size)
        assertEquals(106,calls.last().second)
    }

    @Test fun changedNonArchiveNameForSameIdentityCannotAuthorizeAnArchive(){
        val rows=JSONArray().put(item(5,"rename.txt")).put(item(5,"actual.zip",archive))
        assertThrows(AdapterException::class.java){
            TeraBoxResolver(fake(mapOf(1 to rows),mutableListOf())).resolvePublicShareTarget(share,requireArchive=true)
        }
    }

    @Test fun shareTraversalUsesOwningRequestCancellationAcrossPages(){
        var allow=true
        var fetched=0
        val resolver=TeraBoxResolver(object:HttpClient(){
            override fun metadataCheckpoint()=allow
            override fun metadataMessage(message:String)=Unit
            override fun textResponse(url:String,referer:String?,accept:String,timeoutMs:Int):TextResponse{
                if(url==share)return TextResponse("""<script>window.jsToken="fixture-token";</script>""",share,"text/html")
                fetched++;allow=false
                return TextResponse(JSONObject().put("errno",0).put("has_more",true).put("list",JSONArray().put(item(1,"not-selected.txt"))).toString(),url,"application/json")
            }
        })
        assertThrows(SyncCancelledException::class.java){resolver.resolvePublicShareTarget(share,requireArchive=true)}
        assertEquals(1,fetched)
    }
    @Test fun authorizedEmptyListingDoesNotTryAlternateHosts(){
        val calls=mutableListOf<Int>()
        assertThrows(InteractiveProviderRequiredException::class.java){
            TeraBoxResolver(fake(mapOf(1 to JSONArray()),calls)).resolvePublicShareTarget(share,requireArchive=true)
        }
        assertEquals(listOf(1),calls)
    }
}
