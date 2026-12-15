package com.azrael.pixivdumpsync

import com.azrael.galleryflow.AdaptiveProviderEngine
import com.azrael.galleryflow.AdaptiveProviderUrl
import java.net.URI
import java.util.concurrent.CancellationException
import org.jsoup.nodes.Document

/** Publisher pagination for one selected title or reader only. Chapter
 * navigation is never a reader-page cursor. An advertised but inaccessible
 * continuation, a repeated page or a changed identity is not exhaustion. */
internal object ChapterInventory {
    /** Two simultaneous titles share the app heap with parser DOMs and ZIP
     * buffers. Refuse unbounded metadata growth before it consumes that heap.
     * A failed reservation never turns a prefix into an accepted inventory. */
    internal class Allowance{
        private var available=Runtime.getRuntime().let{
            minOf(it.maxMemory()/24,(it.maxMemory()-it.totalMemory()+it.freeMemory()).coerceAtLeast(0L)/8)
        }
        fun add(url:String,title:String=""){
            val bytes=256L+4L*(url.length.toLong()+title.length)
            check(bytes<=available){"Not enough memory to verify the complete comic inventory; retry with fewer active transfers"}
            available-=bytes
        }
    }
    private fun cursor(url:String):String{
        val address=URI(url)
        val host=address.host.lowercase().removePrefix("www.")
        val path=address.rawPath.orEmpty().trimEnd('/').let{
            if(host=="toonily.com"&&it.startsWith("/series/"))"/serie/"+it.removePrefix("/series/") else it
        }
        return host+"\n"+path+"\n"+address.rawQuery.orEmpty()
    }

    fun sameSelection(expected:String,actual:String):Boolean=
        AdaptiveProviderUrl.parse(expected)!=null&&AdaptiveProviderUrl.parse(actual)!=null&&
            cursor(expected)==cursor(actual)

    /** Keep the original query intact, including its order and any trailing
     * slash in a parameter value. Only the path's trailing slash is cosmetic. */
    fun linkKey(url:String)=url.substringBefore('?').trimEnd('/')+
        (if('?' in url)"?"+url.substringAfter('?') else "")

    private fun count(doc:Document,chapterList:Boolean):Int?{
        val names=if(chapterList)listOf("data-total-chapters","data-chapter-count")
            else listOf("data-total-pages","data-page-count")
        val values=linkedSetOf<Int>()
        for(name in names){
            for(node in doc.select("[$name]")){
                if(node.closest("aside,.related,.recommendations,.advertisement,.ads,footer")!=null)continue
                val raw=node.attr(name).trim()
                if(raw.isBlank())continue
                val number=raw.replace(",","").toIntOrNull()
                require(number!=null&&number>0){"Publisher returned an invalid inventory count"}
                values.add(number)
            }
        }
        require(values.size<=1){"Publisher returned conflicting inventory counts"}
        return values.singleOrNull()
    }

    private fun enumerate(address:String,chapterList:Boolean,load:(String)->Document,
                          stop:()->Boolean,consume:(Document)->Int):Int?{
        val host=BookEntryPolicy.host(address)?:error("The selected comic needs a secure publisher URL")
        val seen=HashSet<String>()
        val allowance=Allowance()
        var selected=address
        var total:Int?=null
        while(true){
            if(stop()||Thread.currentThread().isInterrupted)throw CancellationException("Archive paused")
            allowance.add(selected)
            require(seen.add(cursor(selected))){"Publisher repeated a comic index page; archive incomplete"}
            val doc=load(selected)
            require(sameSelection(selected,doc.location())){"Publisher returned another title or page; archive incomplete"}
            val declared=count(doc,chapterList)
            require(total==null||declared==null||total==declared){"Publisher inventory changed during enumeration"}
            if(declared!=null)total=declared
            val added=consume(doc)
            require(added>0){"No new readable entries on the selected page; archive incomplete"}
            val next=AdaptiveProviderEngine.continuation(doc,chapterList,{BookEntryPolicy.host(it)==host},native=true)
            require(!next.blocked){"Publisher continuation is unavailable or unsupported; archive incomplete"}
            val successor=next.address
            if(successor==null){
                val truncated=doc.select("[data-has-more=true],[data-has-more=1],.load-more-chapters,.load-more-pages")
                    .any{!it.hasAttr("disabled")&&!it.hasClass("disabled")&&!it.attr("aria-disabled").equals("true",true)}
                require(!truncated){"Publisher still advertises more entries; archive incomplete"}
                break
            }
            selected=successor
        }
        return total
    }

    fun series(address:String,stop:()->Boolean,load:(String)->Document):List<ChapterLink>{
        val links=linkedMapOf<String,ChapterLink>()
        val allowance=Allowance()
        val sushi=SushiScanChapters.isSeries(address)
        var prefix:String?=null
        val total=enumerate(address,true,load,stop){doc->
            val before=links.size
            if(prefix==null)prefix=URI(doc.location()).rawPath.orEmpty().trimEnd('/')+"/"
            val candidates=if(sushi)SushiScanChapters.chapters(doc,address)
                else ChapterScraper.seriesLinks(doc,checkNotNull(prefix))
            for(chapter in candidates){
                if(links.putIfAbsent(linkKey(chapter.url),chapter)==null)allowance.add(chapter.url,chapter.title)
            }
            links.size-before
        }
        require(total==null||total==links.size){"Publisher lists $total chapters; only ${links.size} were available"}
        return ChapterScraper.sort(links.values.toList())
    }

    fun reader(address:String,stop:()->Boolean,load:(String)->Document):List<String>{
        val pages=ArrayList<String>()
        val windows=HashSet<String>()
        val allowance=Allowance()
        val total=enumerate(address,false,load,stop){doc->
            val retrieved=ChapterScraper.parsePageImages(doc)
            // URL repetition inside a drawing sequence is legal. Repetition
            // of an entire continuation response isn't progress.
            val digest=java.security.MessageDigest.getInstance("SHA-256")
            for(url in retrieved){
                allowance.add(url)
                digest.update(url.toByteArray(Charsets.UTF_8))
                digest.update(0.toByte())
            }
            val key=digest.digest().joinToString(""){"%02x".format(it)}
            require(windows.add(key)){"Reader repeated the same page selection; archive incomplete"}
            pages.addAll(retrieved)
            retrieved.size
        }
        require(total==null||total==pages.size){"Publisher lists $total pages; only ${pages.size} were readable"}
        return pages
    }
}
