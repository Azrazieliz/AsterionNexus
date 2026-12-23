package com.azrael.pixivdumpsync

import org.jsoup.Jsoup
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/** Independent ordinary public web results. Brave's opaque click links
 * remain first-party browser actions. They are never decoded, fetched in
 * the background, saved as a publisher URL, or treated as download bytes. */
internal object PublicBraveSearch {
    private const val HOST="safe.search.brave.com"
    private val hosts=setOf(HOST,"search.brave.com")
    data class Hit(val title:String,val url:String,val snippet:String)
    data class Page(val hits:List<Hit>,val next:Long?)
    fun address(query:String,first:Long):String {
        require(first>=1)
        return "https://$HOST/search?q="+URLEncoder.encode(query,"UTF-8")+
            "&offset="+(first-1)
    }
    fun browserClick(raw:String):String?=runCatching{
        val value=URI(raw)
        raw.takeIf{value.scheme=="https"&&value.host.orEmpty().lowercase(Locale.ROOT) in hosts&&
            value.port==-1&&value.userInfo==null&&value.rawQuery==null&&value.rawFragment==null&&
            value.rawPath.orEmpty().matches(Regex("/go/v1/[A-Za-z0-9_-]{20,3000}"))}
    }.getOrNull()
    fun parse(html:String,query:String,first:Long,publisher:(String)->String?):Page {
        val base=address(query,first)
        val doc=Jsoup.parse(html,base)
        if(doc.selectFirst("form[action*=captcha], input[name=captcha], #challenge-form, input[type=password]")!=null)
            throw IllegalStateException("Public search requires access verification")
        fun resolve(raw:String)=runCatching{URI(base).resolve(URI(raw)).toString()}.getOrNull()
        val out=linkedMapOf<String,Hit>()
        for(card in doc.select("div.snippet[data-type=web]")){
            if(card.parents().any{it.hasAttr("hidden")||it.attr("aria-hidden")=="true"}||
                card.hasAttr("hidden")||card.attr("aria-hidden")=="true")continue
            val title=card.select("a[href] .search-snippet-title").singleOrNull()?:continue
            val text=title.text().trim().take(220)
            if(text.isBlank()||text.any(Char::isISOControl))continue
            val a=title.parents().firstOrNull{it.tagName()=="a"&&it.hasAttr("href")}?:continue
            val raw=resolve(a.attr("href"))?:continue
            val url=publisher(raw)?:browserClick(raw)?:continue
            val snippet=card.selectFirst(".generic-snippet .content")?.text().orEmpty().take(400)
            val site=card.selectFirst("cite.snippet-url")?.text().orEmpty().take(140)
            out.putIfAbsent(url,Hit(text,url,listOf(site,snippet).filter{it.isNotBlank()}.joinToString(" · ")))
        }
        check(out.isNotEmpty()){"No readable public result links"}
        val next=doc.select("a[href]").mapNotNull{node->
            val url=resolve(node.attr("href"))?:return@mapNotNull null
            runCatching{
                val uri=URI(url)
                if(uri.scheme!="https"||uri.host.orEmpty().lowercase(Locale.ROOT) !in hosts||
                    uri.userInfo!=null||uri.port!=-1||uri.rawFragment!=null||uri.rawPath!="/search")
                    return@runCatching null
                fun decode(value:String)=URLDecoder.decode(value,"UTF-8")
                val args=uri.rawQuery.orEmpty().split('&').groupBy({decode(it.substringBefore('='))},
                    {decode(it.substringAfter('=',""))})
                if(args["q"]?.singleOrNull()!=query)return@runCatching null
                val offset=args["offset"]?.singleOrNull()?.toLongOrNull()?:return@runCatching null
                (offset+1).takeIf{it>0&&it==first+1}
            }.getOrNull()
        }.distinct().singleOrNull()
        return Page(out.values.toList(),next)
    }
}
