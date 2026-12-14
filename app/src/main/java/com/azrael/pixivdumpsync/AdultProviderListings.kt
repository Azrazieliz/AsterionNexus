package com.azrael.pixivdumpsync

import com.asterion.videoflow.VideoSiteProfiles
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.util.Locale

/**
 * Publisher-specific *catalog* parsing. A listing card is never a verified
 * downloadable video. Use the actual article watch URL for VideoFlow, and
 * retain failures when an upstream site exposes only an age/JS shell.
 */
internal object AdultProviderListings {
    private val hosts=setOf("jav.guru","cums.net","archivebate.com","javideo.net","xchina.co","dsysav.com")

    private fun host(url:String)=VideoSiteProfiles.selectedPublisher(url)?:runCatching {
        URI(url).host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.")
    }.getOrDefault("")

    fun owns(base:String,area:String):Boolean =
        area in setOf("ADULT","VIDEOS","HENTAI") && host(base) in hosts

    internal fun isListingPage(source:String,candidate:String):Boolean {
        if(!SourceIndexParser.safe(candidate) ||
            !SourceIndexParser.sameSite(source,candidate))return false
        return when(host(source)) {
            "jav.guru","javideo.net","xchina.co","dsysav.com" ->
                VideoSiteProfiles.selectedPublisher(source)==VideoSiteProfiles.selectedPublisher(candidate) &&
                    VideoSiteProfiles.selectedIdentity(candidate)!=null
            "cums.net" -> VideoSiteProfiles.isVideoPage(candidate)
            "archivebate.com" -> runCatching {
                val path=URI(candidate).path.orEmpty()
                Regex("""^/(?:u/)?watch/[0-9]{1,16}/?$""").matches(path)
            }.getOrDefault(false)
            else -> false
        }
    }

    private fun title(anchor:Element):String {
        val parent=anchor.closest(
            "article,.post,.video-item,.video-card,.video-block,.video-thumb,"+
            ".video-box,.thumb,.item,.card,.entry,.grid-item")
        return listOf(
            anchor.attr("title"),
            parent?.selectFirst("h2,h3,h4,.entry-title,.video-title,.title")?.text().orEmpty(),
            anchor.selectFirst("img[alt]")?.attr("alt").orEmpty(),
            anchor.text(),
            parent?.selectFirst("img[alt]")?.attr("alt").orEmpty()
        ).map{it.trim().take(220)}
            .firstOrNull{it.length>=5 && !IndexedMediaQuality.navigationTitle(it)}
            .orEmpty()
    }

    /**
     * A title and poster can be different anchors or different approved
     * regional aliases. Reunite them only on the exact post/watch identity,
     * retaining the first observed address rather than inventing a canonical
     * endpoint. Never credit a neighbouring video as the selected preview.
     */
    private fun selectedEntries(doc:Document,source:String,area:String,time:Long):List<IndexedItem>{
        val results=LinkedHashMap<String,IndexedItem>()
        val named=HashSet<String>()
        val cardSelector="article,.post,.video-item,.video-card,.video-block,.video-thumb,"+
            ".video-box,.thumb,.item,.card,.entry,.grid-item"
        val excluded="aside,nav,footer,.ads,.advertisement,.sidebar,.related,.recommended,[data-ad]"
        val parentKeys=java.util.IdentityHashMap<Element,String?>()
        val anchors=doc.select("a[href]")
        require(anchors.size<=10_000){"Publisher listing exceeds one review page; cursor retained"}
        for(anchor in anchors){
            if(anchor.closest(excluded)!=null)continue
            val url=anchor.absUrl("href").substringBefore('#')
            if(!isListingPage(source,url))continue
            val key=VideoSiteProfiles.selectedIdentity(url)?:continue
            val group=anchor.closest(cardSelector)?.takeIf{parent->
                if(!parentKeys.containsKey(parent)){
                    parentKeys[parent]=parent.select("a[href]").asSequence()
                        .mapNotNull{VideoSiteProfiles.selectedIdentity(it.absUrl("href").substringBefore('#'))}
                        .distinct().take(2).toList().singleOrNull()
                }
                parentKeys[parent]==key
            }
            val label=sequenceOf(anchor.attr("title"),anchor.text(),
                anchor.selectFirst("img[alt]")?.attr("alt").orEmpty(),
                group?.selectFirst("h1,h2,h3,h4,.entry-title,.video-title,.title")?.text().orEmpty())
                .map{it.trim().take(180)}.firstOrNull{it.length>=3&&!IndexedMediaQuality.navigationTitle(it)}
            val images=sequenceOf(anchor,group).filterNotNull().distinct().flatMap{it.select("img,video[poster]").asSequence()}
                .filter{image->
                    val owner=image.closest("a[href]")
                    image.closest(excluded)==null && (owner==null ||
                        VideoSiteProfiles.selectedIdentity(owner.absUrl("href").substringBefore('#'))==key)
                }
            val cover=images.mapNotNull{
                if(it.tagName()=="img")SitePreviewImage.best(it) else it.absUrl("poster")
            }.firstOrNull{SourceIndexParser.safe(it)}
            val current=results[key]
            val fallback=if(key.startsWith("dsysav.com:"))"DSYSAV watch "+key.substringAfter(':')
                else key.substringBefore(':')+" · "+key.substringAfter(':')
            val name=if(label!=null&&named.add(key))label else current?.title?:fallback
            results[key]=IndexedItem(current?.url?:url,name,current?.preview?:cover,source,area,"video",time,false)
            require(results.size<=5000){"Publisher listing needs a smaller review page; cursor retained"}
        }
        return results.values.toList()
    }

    fun entries(doc:Document,source:String,area:String,time:Long):List<IndexedItem> {
        if(!owns(source,area))return emptyList()
        if(VideoSiteProfiles.selectedPublisher(source)!=null)return selectedEntries(doc,source,area,time)
        val host=host(source)
        val selector=when(host){
            "jav.guru" ->
                // Real Jav Guru markup uses listing wrappers that are not
                // consistently article/post elements. Select anchors first,
                // then admit ONLY strict publisher watch URLs below.
                "a[href]"
            "cums.net" ->
                "a[href*='/video/'],.video-item a[href],.video-card a[href]"
            else ->
                "a[href*='/watch/'],article a[href],.video-item a[href],main a[href]"
        }
        val found=LinkedHashMap<String,IndexedItem>()
        for(link in doc.select(selector).take(5000)){
            val url=link.absUrl("href").substringBefore('#')
            if(!isListingPage(source,url))continue
            // Archivebate's real post-Continue catalog exposes verified
            // /watch/<numeric ID> anchors without article/card wrappers or
            // descriptive anchor text. Chrome on 2026-11-13 returned 36 of
            // these links, including /watch/16458050, and played one.
            // Keep an observed ID as the neutral label rather than dropping
            // all entries or inventing a scene/performer title.
            val name=title(link).ifBlank {
                if(host=="archivebate.com"){
                    val id=runCatching{URI(url).path.orEmpty().trimEnd('/')
                        .substringAfterLast('/')}.getOrDefault("")
                    if(id.matches(Regex("[0-9]{1,16}")))
                        "Archivebate recording #"+id else ""
                }else ""
            }
            if(name.isBlank())continue
            val parent=link.closest("article,.post,.video-item,.video-card,.video-block,.thumb,.item,.card")
            val image=link.selectFirst("img")?:parent?.selectFirst("img")
            val publisherPoster=(link.selectFirst("video[poster]")
                ?:parent?.selectFirst("video[poster]"))
                ?.absUrl("poster")?.takeIf{SearchRanking.validUrl(it)}
            val cover=image?.let{SitePreviewImage.best(it)}
                ?.takeIf{SearchRanking.validUrl(it)}?:publisherPoster
            val current=found[url]
            if(current==null || (current.preview.isNullOrBlank() && cover!=null)){
                found[url]=IndexedItem(url,name,cover,source,area,"video",time,false)
            }
            if(found.size>=500)break
        }
        return found.values.toList()
    }
}
