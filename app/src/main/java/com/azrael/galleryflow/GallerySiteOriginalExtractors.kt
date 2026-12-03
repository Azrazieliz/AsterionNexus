package com.azrael.galleryflow

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.util.Locale

/** Exact gallery-page original selectors for hosts previously dropped into a
 * generic thumbnail scraper. Uses the integrated GalleryFlow queue/storage,
 * not another application or independent downloads list.
 */
internal object GallerySiteOriginalExtractors {
    private fun host(url:String):String = runCatching{
        URI(url).host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.").removePrefix("en.")
    }.getOrDefault("")

    fun isSpecial(url:String)=host(url) in setOf("pornpics.com","celeb.st","girlstop.info","erosberry.com")
    /** PornPics has direct gallery originals; missing originals must fail
     * closed rather than following links to unrelated galleries. */
    fun isStrictAlbum(url:String)=host(url) in setOf("pornpics.com","girlstop.info","erosberry.com")


    /** ErosBerry's selected album is an index of one-photo HTML pages.
     * Each page must belong to this exact selected gallery, never to related posts.
     */
    internal fun isErosberryAlbum(address:String):Boolean {
        val uri=runCatching{URI(address)}.getOrNull()?:return false
        return host(address)=="erosberry.com" && uri.scheme=="https" &&
            uri.userInfo==null && uri.port==-1 &&
            uri.rawQuery==null && uri.rawFragment==null &&
            com.azrael.pixivdumpsync.SiteBackfillProfiles
                .recognizesGalleryPage(address,address)
    }

    internal fun erosberryPhotoPages(doc:Document,album:String):List<String> {
        if(!isErosberryAlbum(album))return emptyList()
        val slug=URI(album).path.orEmpty().trim('/')
        val page=Regex("^/"+Regex.escape(slug)+"-([0-9]{2,3})\\.html$",
            RegexOption.IGNORE_CASE)
        val found=sortedMapOf<Int,String>()
        for(link in doc.select("#eb-gallery a.thumb-card[href]").take(300)){
            val uri=runCatching{
                URI(doc.baseUri().ifBlank{album}).resolve(link.attr("href"))
            }.getOrNull()?:continue
            if(uri.scheme!="https" || uri.userInfo!=null || uri.port!=-1 ||
                uri.rawQuery!=null || uri.rawFragment!=null ||
                host(uri.toString())!="erosberry.com")continue
            val index=page.matchEntire(uri.path.orEmpty())
                ?.groupValues?.getOrNull(1)?.toIntOrNull()?:continue
            if(index in 0..200)found.putIfAbsent(index,uri.toString())
        }
        return found.values.toList()
    }

    /** The detail page exposes its actual full file with a first-party CDN
     * download button and displayed image. Its thumb is not an original.
     */
    internal fun erosberryPhotoOriginal(doc:Document,album:String,
                                        photo:String):AlbumImageExtractor.Item? {
        if(!isErosberryAlbum(album))return null
        val uri=runCatching{URI(photo)}.getOrNull()?:return null
        if(uri.scheme!="https" || uri.userInfo!=null || uri.port!=-1 ||
            uri.rawQuery!=null || uri.rawFragment!=null ||
            host(photo)!="erosberry.com")return null
        val slug=URI(album).path.orEmpty().trim('/')
        val page=Regex("^/"+Regex.escape(slug)+"-([0-9]{2,3})\\.html$",
            RegexOption.IGNORE_CASE)
        val index=page.matchEntire(uri.path.orEmpty())
            ?.groupValues?.getOrNull(1)?.toIntOrNull()?:return null
        if(index !in 0..200)return null
        val candidates=doc.select("a.btn[href]").mapNotNull{link->
            val source=runCatching{
                URI(doc.baseUri().ifBlank{photo}).resolve(link.attr("href"))
            }.getOrNull()?:return@mapNotNull null
            val publisher=source.host.orEmpty().lowercase(Locale.ROOT)
            if(source.scheme!="https" || source.userInfo!=null ||
                source.port!=-1 || source.rawQuery!=null ||
                source.rawFragment!=null ||
                !Regex("""^content[0-9]{1,3}\.erosberry\.com$""")
                    .matches(publisher) ||
                !Regex("""(?i)\.(?:jpe?g|png|webp|avif)$""")
                    .containsMatchIn(source.path.orEmpty()) ||
                source.path.orEmpty().substringAfterLast('/')
                    .substringBeforeLast('.').toIntOrNull()!=index)
                return@mapNotNull null
            // A download button on an unrelated advertisement is not proof.
            val sameImage=doc.select("img[src]").any{img->
                runCatching{
                    URI(doc.baseUri().ifBlank{photo})
                        .resolve(img.attr("src"))==source
                }.getOrDefault(false)
            }
            if(!sameImage)return@mapNotNull null
            AlbumImageExtractor.Item(source.toString(),photo)
        }.distinctBy{it.url}
        return candidates.singleOrNull()
    }

    fun originals(doc:Document,selectedUrl:String):List<AlbumImageExtractor.Item>?{
        val source=host(selectedUrl)
        if(source !in setOf("pornpics.com","celeb.st","girlstop.info","erosberry.com"))
            return null
        if(source in setOf("girlstop.info","erosberry.com") &&
            !com.azrael.pixivdumpsync.SiteBackfillProfiles
                .recognizesGalleryPage(selectedUrl,selectedUrl))
            return emptyList()
        // PornPics category/channel/search cards are not albums. Accept only
        // the selected /galleries/<slug> page; never download other results.
        if(source=="pornpics.com" &&
            !runCatching{URI(selectedUrl).path.orEmpty().matches(
                Regex("""(?i)/galleries/[^/]+/?"""))}.getOrDefault(false))
            return emptyList()
        // Only selected media containers; sidebars, creator recommendations,
        // avatars and site thumbnails are not actual original photographs.
        val selectors=when(source){
            "pornpics.com" ->
                "#gallery,.gallery-images,.gallery-content,.gallery-photos,"+
                ".photos-gallery,.gallery-pics,.gallery-wrapper"
            "celeb.st" ->
                "main .creator-gallery,main .post-gallery,main .image-viewer,"+
                "main .media-gallery,article .post-images,main .gallery-grid"
            "girlstop.info" ->
                "td#main_body_psto ul#wookmark1,"+
                "main .gallery,main .photoset,main .photo-set,"+
                "#gallery,.gallery-photos,.gallery-images,.photos-gallery"
            "erosberry.com" ->
                "main .gallery,main .post-gallery,main .gallery-images,"+
                "main .post-content,article .gallery,article .post-content,"+
                "#gallery,.gallery-content"
            else->return emptyList()
        }
        val exact=doc.select(selectors)
            .filter{it.closest("aside,.related,.recommended,.sidebar,nav,footer")==null}
        // When an exact gallery container exists, never ALSO inspect the
        // entire main/article document where unrelated recommendations live.
        // Only a publisher page without those selectors uses the conservative
        // main/article fallback.
        val containers=if(exact.isNotEmpty())exact else if(source in setOf("pornpics.com","girlstop.info","erosberry.com"))
            doc.select("main,article")
                .filter{it.closest("aside,.related,.recommended,.sidebar,nav,footer")==null}
        else emptyList()
        val seen=LinkedHashMap<String,AlbumImageExtractor.Item>()
        for(container in containers.take(12)){
            val isolated=Jsoup.parse(container.outerHtml(),selectedUrl)
            // The general <main> may include other galleries. Remove them
            // before resolving the publisher's original-image links.
            isolated.select("aside,.related,.recommended,.recommendations,"+
                ".you-may-like,.sidebar,nav,header,footer,.advertisement,.ads").remove()
            for(media in AlbumImageExtractor.originals(isolated,selectedUrl)){
                val link=runCatching{URI(media.url)}.getOrNull()?:continue
                if(link.scheme!="https" || link.host.isNullOrBlank() ||
                    link.userInfo!=null)continue
                if(!Regex("""(?i)\.(?:jpe?g|png|webp|avif|gif)$""")
                        .containsMatchIn(link.path.orEmpty()))continue
                val path=link.path.lowercase(Locale.ROOT)
                if(listOf("/thumb/","/thumbs/","thumbnail","-thumb",
                    "_small.","/preview/","/ads/","/avatars/").any{it in path})
                    continue
                seen.putIfAbsent(media.url,media)
            }
            // PornPics publishes original JPG links as anchors on the selected
            // gallery page; they are not always wrapped around a thumbnail.
            // Exact image URLs inside the scoped gallery are valid originals.
            if(source in setOf("pornpics.com","girlstop.info","erosberry.com")){
                for(anchor in isolated.select("a[href]")){
                    val href=anchor.absUrl("href")
                    val uri=runCatching{URI(href)}.getOrNull()?:continue
                    if(uri.scheme!="https" || uri.host.isNullOrBlank() ||
                        uri.userInfo!=null ||
                        !Regex("""(?i)\.(?:jpe?g|png|webp|avif)$""")
                            .containsMatchIn(uri.path.orEmpty()))continue
                    val p=uri.path.lowercase(Locale.ROOT)
                    if(listOf("/thumb/","/thumbs/","thumbnail","-thumb",
                        "_small.","/preview/","/ads/","/avatars/").any{it in p})
                        continue
                    seen.putIfAbsent(href,AlbumImageExtractor.Item(href,selectedUrl))
                }
            }
        }
        return seen.values.toList()
    }
}
