package com.azrael.pixivdumpsync

import android.content.Context
import android.webkit.WebSettings
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.SiteSession
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRequirement
import com.asterion.videoflow.NetworkRoute

data class ChapterLink(val url:String,val title:String,val declaredPages:Int?=null)

/** Chapter lists and readers: preserve chapter numbers, fractions and original page order. */
object ChapterScraper {
    // Avoid repeating a guaranteed-to-fail non-browser request for every chapter.
    private val browserOnlyUntil=java.util.concurrent.ConcurrentHashMap<String,Long>()
    private val chapterNumber=Regex(
        "(?i)(?:chapter|chapitre|episode|volume|vol[.-]?|ch[.-]?|ep[.-]?)[\\s_/-]*(\\d+(?:[._]\\d+)?)"
    )
    private val pathChapter=Regex("(?i)/(?:chapter|chapitre|chap|ch|episode)[-_]?(\\d+(?:[._]\\d+)?)")
    private fun numberFrom(text:String):Double? =
        chapterNumber.find(text)?.groupValues?.get(1)?.replace('_','.')
            ?.toDoubleOrNull()
    fun naturalKey(text:String):Double=
        numberFrom(text)?:pathChapter.find(text)?.groupValues?.get(1)
            ?.replace('_','.')?.toDoubleOrNull()?:Double.MAX_VALUE
    fun sort(items:List<ChapterLink>):List<ChapterLink>{
        val unique=items.distinctBy{ChapterInventory.linkKey(it.url)}
        // Some publishers restart chapter numbering in each volume. Never
        // interleave Volume 2 Chapter 1 before Volume 1 Chapter 2.
        val qualified=Regex("""(?i)\bvol(?:ume)?[. ]*([0-9]+(?:[._][0-9]+)?).*?\bch(?:apter|apitre)?[. ]*([0-9]+(?:[._][0-9]+)?)""")
        val keyed=unique.map{link->
            val match=qualified.find(link.title)?:return SequenceOrder.arrange(unique,
                SequenceOrder.Kind.CHAPTER,{it.title},{it.url})
            Triple(match.groupValues[1].replace('_','.').toBigDecimal(),
                match.groupValues[2].replace('_','.').toBigDecimal(),link)
        }
        return keyed.sortedWith(compareBy({it.first},{it.second})).map{it.third}
    }
    fun isSingleChapter(url:String):Boolean =
        pathChapter.containsMatchIn(URI(url).path.orEmpty()) ||
            SushiScanChapters.isReader(url) ||
            MangaDexChapters.isReader(url)
    private fun read(url:String,context:Context?=null,redirects:Set<String> = emptySet(),
                     routeOwner:String=url,initialRoute:NetworkRoute.Route?=null):Document{
        require(AdaptiveProviderUrl.parse(url)!=null){"Comic pages require a valid HTTPS URL"}
        val selected=context?.let{app->
            check(!SiteSession.explicitlyDisconnected(app,url)){
                "Reconnect the selected comic source before retrying"
            }
            checkNotNull(initialRoute?:NetworkRoute.configured(app,routeOwner))
        }
        fun checkRoute(){
            if(context==null)return
            check(!SiteSession.explicitlyDisconnected(context,url)){
                "Reconnect the selected comic source before retrying"
            }
            if(selected!=NetworkRoute.configured(context,routeOwner))
                throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)
            if(selected?.mode=="vpn"&&!NetworkRoute.isVpnActive(context))
                throw NexusDownloadBlocked(NexusDownloadRequirement.VPN)
        }
        checkRoute()
        val proxy=NetworkRoute.javaProxy(context,routeOwner)
        checkRoute()
        val agent=context?.let{runCatching{WebSettings.getDefaultUserAgent(it)}
            .getOrNull()}?.takeIf{it.isNotBlank()}
            ?: "Mozilla/5.0 (Linux; Android 17; Mobile) AppleWebKit/537.36 Chrome/131.0"
        val host=URI(url).host.orEmpty().lowercase().removePrefix("www.")
        // The embedded browser cannot honor a per-site proxy. A failure on
        // an explicitly selected route must not trigger an ordinary request.
        val session=context!=null && SiteSession.bound(context,url)
        val browserEligible=session&&proxy==null
        if(browserEligible && (browserOnlyUntil[host]?:0L)>System.currentTimeMillis())
            return Jsoup.parse(BrowserPageFetch.html(requireNotNull(context),url),url).also{checkRoute()}
        val capacity=(Runtime.getRuntime().maxMemory()/24).coerceIn(64*1024L,16_000_000L).toInt()
        val connection=Jsoup.connect(url)
            .userAgent(agent)
            .header("Accept","text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language","en-US,en;q=0.9")
            .timeout(30000).maxBodySize(capacity+1).followRedirects(false)
            .ignoreHttpErrors(true)
        proxy?.let{connection.proxy(it)}
        (if(context==null)SiteSession.cookie(url) else SiteSession.cookie(context,url))?.let{
            connection.header("Cookie",it)
        }
        checkRoute()
        val result=try { connection.execute() }catch(network:Exception){
            checkRoute()
            if(browserEligible){
                browserOnlyUntil[host]=System.currentTimeMillis()+600_000L
                return Jsoup.parse(BrowserPageFetch.html(requireNotNull(context),url),url).also{checkRoute()}
            }
            throw network
        }
        checkRoute()
        if(result.statusCode() in setOf(301,302,303,307,308)){
            val redirect=AdaptiveProviderUrl.resolve(url,result.header("Location").orEmpty())
            require(redirect!=null&&ChapterInventory.sameSelection(url,redirect)&&redirect !in redirects&&redirect!=url&&redirects.size<6){
                "Comic selection redirected outside its original title or page"
            }
            return read(redirect,context,redirects+url,routeOwner,selected)
        }
        require(result.bodyAsBytes().size<=capacity){"Comic page exceeds available parser memory; no partial archive saved"}
        val doc=result.parse()
        val accessible=result.statusCode()==200 &&
            !doc.title().contains("Just a moment",true) &&
            !doc.title().contains("Attention required",true) &&
            !doc.text().contains("Enable JavaScript and cookies to continue",true)
        if(accessible)return doc
        if(browserEligible){
            checkRoute()
            browserOnlyUntil[host]=System.currentTimeMillis()+600_000L
            return Jsoup.parse(BrowserPageFetch.html(requireNotNull(context),url),url).also{checkRoute()}
        }
        if(result.statusCode()==403||doc.title().contains("Just a moment",true))
            throw IllegalStateException("Browser verification required (HTTP "+
                result.statusCode()+"). Open source browser and save a valid session.")
        throw IllegalStateException("Series page returned HTTP "+result.statusCode())
    }
    private fun allowed(raw:String):Boolean=SearchRanking.validUrl(raw)
    private fun chapterTitle(anchor:org.jsoup.nodes.Element,url:String):String{
        val label=anchor.text().trim().ifBlank{anchor.attr("title").trim()}
        if(SequenceOrder.index(SequenceOrder.Kind.VOLUME,label)!=null&&
            Regex("""(?i)\bch(?:apter|apitre)?[. ]*[0-9]""").containsMatchIn(label))return label.take(180)
        val num=numberFrom(label) ?: pathChapter.find(URI(url).path.orEmpty())
            ?.groupValues?.get(1)?.replace('_','.')?.toDoubleOrNull()
        return if(num!=null) "Chapter "+num.toString().removeSuffix(".0") else label.ifBlank{"Chapter"}
    }
    fun chapters(seriesUrl:String,context:Context?=null,stop:()->Boolean={false}):List<ChapterLink>{
        require(allowed(seriesUrl)&&BookEntryPolicy.host(seriesUrl)!=null){"Provide a secure chapter or series URL"}
        if(stop())throw java.util.concurrent.CancellationException("Archive paused")
        if(NhentaiChapters.isGallery(seriesUrl)){
            val gallery=read(seriesUrl,context)
            val full=NhentaiChapters.pages(gallery,seriesUrl)
            require(full.isNotEmpty()){
                "NHentai gallery has no complete page listing; no ZIP will be written"
            }
            return full
        }
        if(MangaDexChapters.isSeries(seriesUrl))
            return MangaDexChapters.chapters(seriesUrl,stop,context)
        if(MangaDexChapters.isReader(seriesUrl))
            return listOf(ChapterLink(seriesUrl,"Selected English chapter"))
        if(isSingleChapter(seriesUrl))
            return listOf(ChapterLink(seriesUrl,"Chapter "+
                (pathChapter.find(URI(seriesUrl).path.orEmpty())
                    ?.groupValues?.get(1)?.replace('_','.')?:"1")))
        return ChapterInventory.series(seriesUrl,stop){read(it,context)}
    }
    internal fun seriesLinks(doc:Document,prefix:String):List<ChapterLink>{
        val root=BookEntryPolicy.host(doc.location())?:return emptyList()
        val collected=linkedMapOf<String,ChapterLink>()
        for(a in doc.select("a[href], option[value]")){
            if(a.closest("aside,.related,.recommendations,.ads,.advertisement")!=null)continue
            val href=if(a.tagName()=="option")a.attr("value")else a.attr("href")
            val link=AdaptiveProviderUrl.resolve(doc.location(),href.trim())?:continue
            if(!allowed(link)||BookEntryPolicy.host(link)!=root)continue
            val uri=URI(link)
            val path=uri.rawPath.orEmpty()
            if(!path.startsWith(prefix)||!pathChapter.containsMatchIn("/"+path.removePrefix(prefix)))continue
            collected.putIfAbsent(ChapterInventory.linkKey(link),ChapterLink(link,chapterTitle(a,link)))
        }
        return collected.values.toList()
    }
    fun parsePageImages(doc:Document):List<String>{
        val nodes=doc.select(".reading-content img, .chapter-content img, #reader img, "+
            ".page-chapter img, .container-chapter-reader img, #readerarea img, "+
            ".chapter-images img, img.wp-manga-chapter-img")
        // Do not silently append a cover, related titles and navigation
        // artwork merely because they also use a lazy image attribute.
        val fallback=if(nodes.isEmpty())doc.select(
            "article img, main img, img[data-original], img[data-src], img[data-lazy-src]") else nodes
        val urls=ArrayList<String>()
        val numbered=sortedMapOf<Int,String>()
        val decoration=Regex("""(?i)(?:^|[./_-])(?:avatar|icon|emoji|logo|loading|spinner|placeholder|thumb(?:nail)?s?|banner|preview)(?:[./_-]|$)""")
        val responsive=Regex("""^(\S+)\s+([0-9]+(?:\.[0-9]+)?)(w|x)$""")
        for(node in fallback){
            if(node.closest("aside,nav,header,footer,.related,.recommendations,.preview,.ads,.advertisement,.thumbnail,.cover,[data-ad]")!=null)continue
            fun source(raw:String):String?{
                val resolved=AdaptiveProviderUrl.resolve(doc.location(),raw.trim())?:return null
                return resolved.takeIf{allowed(it)&&!decoration.containsMatchIn(URI(it).path.orEmpty())}
            }
            val explicit=listOf("data-original","data-full-src","data-full").firstNotNullOfOrNull{source(node.attr(it))}
            val variant=listOf("data-srcset","srcset").flatMap{node.attr(it).split(',')}.mapNotNull{raw->
                val match=responsive.matchEntire(raw.trim())?:return@mapNotNull null
                val width=match.groupValues[2].toDoubleOrNull()?.takeIf{it.isFinite()&&it>0}?:return@mapNotNull null
                source(match.groupValues[1])?.let{width to it}
            }.maxByOrNull{it.first}?.second
            val resolved=explicit?:variant?:listOf("data-src","data-lazy-src","data-lazy","data-cfsrc","src")
                .firstNotNullOfOrNull{source(node.attr(it))}
            val ordinal=node.attr("data-page-number").ifBlank{node.attr("data-page")}.trim().toIntOrNull()
            if(resolved==null){
                val raw=node.attr("src").trim().substringBefore('?')
                if(ordinal!=null||nodes.isNotEmpty()&&(!decoration.containsMatchIn(raw)||
                        raw.contains("loading",true)||raw.contains("placeholder",true)||raw.contains("thumb",true)))
                    error("A comic page has no accessible original; archive incomplete")
                continue
            }
            if(ordinal!=null){
                require(ordinal>=0){"Invalid reader page number"}
                val previous=numbered.putIfAbsent(ordinal,resolved)
                require(previous==null||previous==resolved){"Conflicting originals for one comic page"}
                if(previous!=null)continue
            }
            urls.add(resolved)
        }
        if(numbered.isNotEmpty()&&numbered.size==urls.size){
            require(numbered.lastKey().toLong()-numbered.firstKey()+1L==numbered.size.toLong()){
                "Reader omitted a numbered comic page; archive incomplete"
            }
            return numbered.values.toList()
        }
        return SequenceOrder.comicPages(urls)
    }
    fun pageImages(chapterUrl:String,context:Context?=null,stop:()->Boolean={false}):List<String>{
        if(stop())throw java.util.concurrent.CancellationException("Archive paused")
        // Canonical NHentai gallery metadata may already list full original
        // image files: do not treat them as HTML chapter-reader pages.
        if(NhentaiChapters.isOriginalImage(chapterUrl))
            return listOf(chapterUrl)
        if(MangaDexChapters.isReader(chapterUrl))
            return MangaDexChapters.pageImages(chapterUrl,context)
        if(NhentaiChapters.isPage(chapterUrl))return NhentaiChapters.pageImage(read(chapterUrl,context))
        return ChapterInventory.reader(chapterUrl,stop){read(it,context)}
    }
}
