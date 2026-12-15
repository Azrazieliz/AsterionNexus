package com.azrael.pixivdumpsync

import org.jsoup.nodes.Document
import java.net.URI

/** NHentai's two specifically approved gallery hosts. Preserve full page ordering
 * and use the existing native comics ZIP pipeline, never CBZ/PDF.
 */
object NhentaiChapters {
    private val hosts=setOf("nhentai.net","nhentai.xxx")
    private val galleryPath=Regex("""^/g/(\d{1,12})/?$""")
    internal fun galleryId(raw:String):String?=runCatching{
        val uri=URI(raw)
        val host=uri.host.lowercase().removePrefix("www.")
        if(uri.scheme!="https" || host !in hosts || uri.userInfo!=null || uri.port !in setOf(-1,443))null
        else galleryPath.matchEntire(uri.path)?.groupValues?.get(1)
    }.getOrNull()
    fun isGallery(url:String)=galleryId(url)!=null
    fun isOriginalImage(url:String):Boolean=runCatching{
        val uri=URI(url)
        uri.scheme=="https" && uri.userInfo==null && uri.port in setOf(-1,443) &&
            uri.host.lowercase() in setOf("i.nhentai.net") &&
            Regex("^/galleries/[0-9]{1,20}/[0-9]{1,6}\\.(jpg|png|webp|gif)$")
                .matches(uri.path)
    }.getOrDefault(false)
    fun isPage(url:String):Boolean=runCatching{
        val uri=URI(url)
        uri.scheme=="https" && uri.userInfo==null && uri.port in setOf(-1,443) &&
            uri.host.lowercase().removePrefix("www.") in hosts &&
            Regex("""^/g/\d{1,12}/\d{1,6}/?$""").matches(uri.path)
    }.getOrDefault(false)
    fun pageImage(doc:Document):List<String>{
        val image=doc.selectFirst("#image-container img#image,"+
            "#image-container img,.reader img#image,img#image")?:
            throw IllegalStateException("No full-resolution gallery page image")
        for(attr in listOf("data-original","data-src","data-lazy-src","src")){
            val url=image.absUrl(attr)
            if(SearchRanking.validUrl(url)&&url.startsWith("https://"))
                return listOf(url)
        }
        throw IllegalStateException("Full-resolution gallery page URL unavailable")
    }

    fun pages(doc:Document,seriesUrl:String):List<ChapterLink> {
        val series=URI(seriesUrl)
        val id=galleryId(seriesUrl)?:return emptyList()
        require(ChapterInventory.sameSelection(seriesUrl,doc.location())){"Gallery selection changed"}
        val byPage=sortedMapOf<Int,ChapterLink>()
        val declared=Regex("""(?i)([0-9]{1,6})\s+pages\b""")
            .find(doc.text())?.groupValues?.get(1)?.toIntOrNull()
        val embedded=doc.selectFirst("[data-gallery]")?.attr("data-gallery").orEmpty()
        val inventory=if(embedded.isBlank())null else runCatching{org.json.JSONObject(embedded)}.getOrNull()
        val exact=inventory?.optString("id")==id
        if(inventory!=null&&inventory.has("id"))require(exact){"Gallery metadata is for another selection"}
        val advertised=inventory?.optInt("num_pages",0)?.takeIf{exact&&it>0}
        val listed=inventory?.optJSONObject("images")?.optJSONArray("pages")?.length()?.takeIf{exact&&it>0}
        val expected=listOfNotNull(declared,advertised,listed).distinct()
        require(expected.size<=1){"Gallery page inventory changed; no partial archive saved"}
        // Reader links may be in a custom container or generated with a
        // different gallery stylesheet. The exact gallery ID/page path,
        // not a fragile class selector, decides whether a link is valid.
        for(anchor in doc.select("a[href]")){
            val dest=runCatching{series.resolve(anchor.attr("href"))}.getOrNull()
                ?:continue
            if(!isPage(dest.toString())||!dest.host.equals(series.host,true))continue
            val match=Regex("^/g/"+Regex.escape(id)+"/(\\d{1,6})/?$")
                .matchEntire(dest.path)?:continue
            val n=match.groupValues[1].toIntOrNull()?:continue
            if(n<1)continue
            val address=dest.toString().substringBefore('#')
            val previous=byPage.putIfAbsent(n,ChapterLink(address,"Page "+n))
            require(previous==null||ChapterInventory.linkKey(previous.url)==ChapterInventory.linkKey(address)){
                "The publisher lists conflicting links for the same page"
            }
        }
        // NHentai's gallery-data JSON is a canonical complete inventory of
        // image types. It can be used even when the thumbnail navigation is
        // rendered asynchronously, avoiding a false "no page listing" error.
        // Only the documented nhentai.net image endpoint is constructed;
        // clone/mirror CDNs are not guessed.
        if(byPage.isEmpty() && series.host.equals("nhentai.net",true)){
            if(exact){
                val data=inventory
                val media=data?.optString("media_id").orEmpty()
                val pages=data?.optJSONObject("images")?.optJSONArray("pages")
                val number=data?.optInt("num_pages",0)?:0
                if(media.matches(Regex("[0-9]{1,20}")) &&
                    pages!=null && pages.length()>0 &&
                    (number==0 || number==pages.length())){
                    val links=(0 until pages.length()).mapNotNull{i->
                        val type=pages.optJSONObject(i)?.optString("t")
                        val ext=when(type){
                            "j"->"jpg";"p"->"png";"g"->"gif";"w"->"webp"
                            else->null
                        } ?:return@mapNotNull null
                        ChapterLink(
                            "https://i.nhentai.net/galleries/"+media+"/"+
                                (i+1)+"."+ext,"Page "+(i+1))
                    }
                    if(links.size==pages.length())return links
                }
            }
        }
        if(byPage.isEmpty())return emptyList()
        require(byPage.firstKey()==1 && byPage.lastKey()==byPage.size){
            "Missing NHentai gallery page links; refusing incomplete ZIP"
        }
        val count=expected.singleOrNull()
        require(count!=null&&count==byPage.size){
            "The publisher did not confirm a complete gallery inventory"
        }
        return byPage.values.toList()
    }
}
