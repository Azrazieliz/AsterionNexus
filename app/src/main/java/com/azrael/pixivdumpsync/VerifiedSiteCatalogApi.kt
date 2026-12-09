package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.videoflow.NetworkRoute
import com.asterion.videoflow.EpornerOriginalSource
import com.azrael.galleryflow.HttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder

/**
 * Real provider-published listing endpoints. These are catalog previews, NOT
 * proof of playable original files. Original acquisition always goes through
 * the existing verified original transfer engine and explicit user consent.
 */
internal object VerifiedSiteCatalogApi {
    data class Result(val media:List<IndexedItem>,val next:String?,val rawCount:Int=media.size)

    private fun host(source:IndexedSource)=URI(source.url).host.orEmpty().lowercase().removePrefix("www.")
    fun supports(source:IndexedSource)=source.area in setOf("ADULT","HENTAI")&&host(source) in
        setOf("eporner.com","hentaibros.net","3dhentaix.com")
    fun looksLikeApi(address:String):Boolean=runCatching{
        val path=URI(address).path.orEmpty()
        path.startsWith("/api/v2/video/search/")||path=="/wp-json/wp/v2/posts"
    }.getOrDefault(false)
    fun isContinuation(source:IndexedSource,address:String):Boolean{
        if(!supports(source)||!trusted(source.url,address))return false
        val uri=runCatching{URI(address)}.getOrNull()?:return false
        val expected=if(host(source)=="eporner.com")"/api/v2/video/search/" else "/wp-json/wp/v2/posts"
        return uri.scheme=="https"&&uri.path==expected&&Regex("(?:^|&)page=[1-9][0-9]*(?:&|$)").containsMatchIn(uri.rawQuery.orEmpty())
    }

    private fun trusted(source:String,target:String):Boolean =
        SourceIndexParser.safe(target) && SourceIndexParser.sameSite(source,target)

    internal fun eporner(json:String,source:String,area:String,
                         stamp:Long=System.currentTimeMillis()):Result {
        val data=JSONObject(json)
        val videos=data.getJSONArray("videos")
        require(videos.length()<=100){"Provider returned an unaccounted listing extent"}
        val results=LinkedHashMap<String,IndexedItem>()
        for(i in 0 until minOf(videos.length(),100)){
            val row=videos.optJSONObject(i)?:continue
            val url=row.optString("url")
            val title=Jsoup.parse(row.optString("title")).text().trim().take(180)
            // EPORNER publishes both /video-ID/ and /hd-porn/ID/title.
            // The previous catalog parser silently dropped all hd-porn cards,
            // although the native player route correctly recognized them.
            if(!trusted(source,url) ||
                !com.asterion.videoflow.VideoSiteProfiles.isVideoPage(url) ||
                IndexedMediaQuality.navigationTitle(title))continue
            val thumb=row.optJSONObject("default_thumb")?.optString("src")
                ?:row.optString("default_thumb")
            val image=thumb.takeIf{SearchRanking.validUrl(it)}
                ?:row.optJSONArray("thumbs")?.let{arr->
                    (0 until arr.length()).mapNotNull{idx->
                        arr.optJSONObject(idx)?.optString("src")
                            ?.takeIf{SearchRanking.validUrl(it)}
                    }.firstOrNull()
                }
            // Preserve an authentic video entry even when a provider chooses
            // not to supply a poster. The UI shows its native video icon
            // instead of pretending the video catalog is empty.
            // One publisher ID can appear under /hd-porn and /video aliases.
            // Preserve one identity; do not equate unrelated IDs by vague title.
            val identity=EpornerOriginalSource.canonicalUrl(url)?:url
            results.putIfAbsent(identity,IndexedItem(
                identity,title,image,source,area,"video",stamp,false))
        }
        val page=data.getInt("page")
        val total=data.getInt("total_pages")
        require(page>=1&&total>=0&&(page<=total||page==1&&total==0)){"Invalid provider page coverage"}
        val next=if(page<total)
            "https://www.eporner.com/api/v2/video/search/?per_page=50"+
                "&order=latest&thumbsize=big&query=all&page="+(page+1)
            else null
        return Result(results.values.toList(),next,videos.length())
    }

    internal fun hentaiBros(json:String,source:String,area:String,
                            stamp:Long=System.currentTimeMillis()):Result {
        val posts=JSONArray(json)
        val result=LinkedHashMap<String,IndexedItem>()
        for(i in 0 until minOf(posts.length(),100)){
            val obj=posts.optJSONObject(i)?:continue
            if(obj.optString("status")!="publish" ||
                obj.optString("type")!="post")continue
            val link=obj.optString("link")
            val title=Jsoup.parse(obj.optJSONObject("title")
                ?.optString("rendered").orEmpty()).text().take(180)
            if(!trusted(source,link) || IndexedMediaQuality.navigationTitle(title))continue
            val images=obj.optJSONObject("yoast_head_json")
                ?.optJSONArray("og_image")?:JSONArray()
            val image=(0 until images.length()).mapNotNull{j->
                images.optJSONObject(j)?.optString("url")
                    ?.takeIf{SearchRanking.validUrl(it)}
            }.firstOrNull()
                ?:obj.optString("jetpack_featured_media_url")
                    .takeIf{SearchRanking.validUrl(it)}
                ?:obj.optJSONObject("_embedded")
                    ?.optJSONArray("wp:featuredmedia")?.optJSONObject(0)
                    ?.let{media->
                        media.optString("source_url")
                            .takeIf{SearchRanking.validUrl(it)}
                            ?:media.optJSONObject("media_details")
                                ?.optJSONObject("sizes")?.optJSONObject("medium_large")
                                ?.optString("source_url")?.takeIf{SearchRanking.validUrl(it)}
                    }
                ?:run{
                    val html=obj.optJSONObject("content")
                        ?.optString("rendered").orEmpty()
                    org.jsoup.Jsoup.parse(html,link).selectFirst("img")
                        ?.let{SitePreviewImage.best(it)}
                }
            // This is an actual published post with a provider-owned cover.
            // The post may require its separate authorized video extractor.
            result[link]=IndexedItem(link,title,image,source,area,"video",stamp,false)
        }
        return Result(result.values.toList(),null,posts.length())
    }

    internal fun wordpressNext(current:Int,total:Int?,rawCount:Int):Int?{
        require(current>=1&&rawCount in 0..30)
        if(total!=null){
            require(total>=0&&(current<=total||current==1&&total==0)){"Invalid WordPress page coverage"}
            return if(current<total)Math.addExact(current,1)else null
        }
        return if(rawCount==30)Math.addExact(current,1)else null
    }

    fun fetch(context:Context,source:IndexedSource,cursor:String?=null):Result?{
        val host=host(source)
        if(!supports(source))return null
        require(cursor==null||isContinuation(source,cursor)){"Invalid retained API cursor"}
        val api=when(host){
            "eporner.com"->cursor?.takeIf{it.startsWith(
                "https://www.eporner.com/api/v2/video/search/?")} ?:
                "https://www.eporner.com/api/v2/video/search/"+
                    "?per_page=50&order=latest&thumbsize=big&query=all&page=1"
            "hentaibros.net"->cursor?.takeIf{it.startsWith(
                "https://hentaibros.net/wp-json/wp/v2/posts?")} ?:
                "https://hentaibros.net/wp-json/wp/v2/posts?per_page=30&page=1"
            // 3DHentai serves official public WordPress JSON with validated
            // full post URLs and Yoast source-owned poster URLs. Do not
            // mistake category tiles or movie advertisements for originals.
            "3dhentaix.com"->cursor?.takeIf{it.startsWith(
                "https://3dhentaix.com/wp-json/wp/v2/posts?")} ?:
                "https://3dhentaix.com/wp-json/wp/v2/posts?per_page=30&page=1"
            else->return null
        }
        require(SourceIndexParser.safe(api) &&
            SourceIndexParser.sameSite(source.url,api)){"Untrusted provider API"}
        val response=Jsoup.connect(api).userAgent(HttpClient.USER_AGENT)
            .ignoreContentType(true).ignoreHttpErrors(true)
            .followRedirects(false).timeout(14_000).maxBodySize(4_000_000)
            .apply{NetworkRoute.javaProxy(context,source.url)?.let{proxy(it)}}
            .execute()
        require(response.statusCode() in 200..299){
            "Provider catalog API HTTP "+response.statusCode()
        }
        return if(host=="eporner.com"){
            val parsed=eporner(response.body(),source.url,source.area)
            val requested=Regex("""[?&]page=(\d+)""").find(api)?.groupValues?.get(1)?.toIntOrNull()?:1
            check(JSONObject(response.body()).getInt("page")==requested){"Provider returned a different page"}
            parsed
        }else{
            val parsed=hentaiBros(response.body(),source.url,source.area)
            // WordPress API supports numbered catalog pages without requiring
            // a manually entered history floor. Never invent volume numbers.
            val current=Regex("""[?&]page=(\d+)""").find(api)
                ?.groupValues?.get(1)?.toIntOrNull()?:1
            // Provider-owned published posts, never navigation/category URLs.
            val verified=parsed.media.filter{
                com.asterion.videoflow.VideoSiteProfiles.isVideoPage(it.url)
            }
            val total=response.header("X-WP-TotalPages")?.toIntOrNull()
            val nextPage=wordpressNext(current,total,parsed.rawCount)
            parsed.copy(media=verified,next=nextPage?.let{"https://"+host+"/wp-json/wp/v2/posts?per_page=30&page="+it})
        }
    }
}
