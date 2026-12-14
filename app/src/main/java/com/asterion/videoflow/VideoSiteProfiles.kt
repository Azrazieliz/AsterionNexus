package com.asterion.videoflow

import org.jsoup.nodes.Document
import java.net.URI
import java.util.Locale

/** Provider-specific video-page recognition on already approved sources.
 * Recognizing a video PAGE is not proof of a downloadable original: VideoFlow
 * still resolves, validates and rejects previews before completing transfers.
 */
internal object VideoSiteProfiles {
    private data class Route(val domain:String,val video:Regex,
                             val listing:String="a[href]")
    private val routes=listOf(
        Route("pornhub.com",Regex("""(?i)^/view_video\.php\?[^#]*\bviewkey=[^&#]+""")),
        // Explicit user removal: XNXX is not an approved video source.
        Route("eporner.com",Regex("""(?i)^/(?:hd-porn/[a-z0-9]+|video-[a-z0-9]+)(?:/|$)""")),
        Route("hqpornerxxx.com",Regex("""(?i)^/(?:hdporn|video|videos)/[^/?#]+""")),
        Route("jav.guru",Regex("""(?i)^/[0-9]{4,10}/[a-z0-9][a-z0-9_-]{3,240}/?$""")),
        Route("javideo.net",Regex("""(?i)^/(?:en/)?[a-z0-9]{1,20}-[0-9]{2,9}(?:-[a-z0-9][a-z0-9-]{0,90})?/?$""")),
        Route("roshy.tv",Regex("""(?i)^/(?:video|videos|watch)/[^/?#]+""")),
        Route("cums.net",Regex("""(?i)^/(?:video|watch|v)/[^/?#]+""")),
        Route("watchporn.to",Regex("""(?i)^/(?:video|videos)/[^/?#]+""")),
        // /2257 is Archivebate's USC 2257 LEGAL statement, not a video.
        // Admit media only on verified descriptive media routes; a public
        // homepage without content is not proof of available originals.
        Route("archivebate.com",Regex("""(?i)^/(?:(?:u/)?watch|videos?|recordings?|v)/[^/?#]+""")),
        // Model directories and categories are not recordings.
        Route("livecamrips.to",Regex("""(?i)^/video/[0-9]{5,12}/?$""")),
        // Owner-supplied real DSYSAV.com, never conflated with dsav123.wiki.
        // A selected English watch requires one exact opaque v= ID.
        Route("dsysav.com",Regex("""^/en/watch\?v=[A-Za-z0-9_-]{8,45}$""")),
        Route("xxxi.porn",Regex("""(?i)^/(?:videos?|watch|v)/[^/?#]+""")),
        // Real HelloPorn selected videos are /video-<id>-<slug>, NOT
        // /video/<slug>. The former route dropped every live catalog card.
        Route("notfans.com",Regex("""(?i)^/(?:videos?|watch|posts?|v)/[^/?#]+""")),
        Route("fullporner.com",Regex("""(?i)^/watch/[a-f0-9]{24}/?$""")),

        Route("freepornvideos.xxx",Regex("""(?i)^/(?:video|videos|watch)/[^/?#]+""")),
        // Porneec's real posts are root-level multiword scene slugs, not /video.
        // Never admit ordinary category, performer, tracking or menu paths.
        Route("porneec.com",Regex("""(?i)^/[a-z0-9]{2,40}(?:-[a-z0-9]{2,45}){3,12}/?$""")),
        // PornBuz selected article IDs end in a unique numeric release key.
        Route("pornbuz.com",Regex("""(?i)^/video/[a-z0-9][a-z0-9-]{7,190}-[0-9]{3,10}/?$""")),
        // TaiAV publishes identifiable Mandarin studio movies under /cn/movie/<hex>.
        // Public site listing routes checked 2026-11-20. Only selected
        // articles are videos; creator profiles, categories and searches
        // remain excluded. These paths are NOT proof of full downloadable
        // originals: the selected player must independently validate.
        Route("pimpbunny.com",Regex("""(?i)^/videos/[a-z0-9][a-z0-9-]{2,200}/?$""")),
        Route("xchina.co",Regex("""(?i)^/video/(?:id-)?[a-f0-9]{10,32}(?:\.html)?/?$""")),
        Route("bubblecum.lol",Regex("""(?i)^/video/[a-z0-9][a-z0-9-]{5,220}/?$""")),
        // Avple is presently HTTP 403 to an unconnected public client.
        // Admit only a plausible user-selected watch page; do not infer
        // search, channel, premium or model pages as public originals.
        Route("avple.tv",Regex("""(?i)^/(?:video|videos|watch)/[a-z0-9][a-z0-9_-]{2,200}/?$""")),
                Route("taiav.com",Regex("""(?i)^/(?:cn|tw|en)/movie/[a-f0-9]{24}/?$""")),
        Route("omg.porn",Regex("""(?i)^/(?:[a-z]{2}/)?(?:(?:video|videos|watch)/[^/?#]+|[0-9]{2,10}/?$)""")),
        // Keep native title slugs and /watch/ routes in one provider profile.
        Route("hentaibros.net",Regex("""(?i)^/(?:[a-z0-9][a-z0-9_-]{5,180}/?|(?:videos|video|watch)/[a-z0-9][a-z0-9_-]{2,180}/?)$""")),
        // MP4Hentai actually publishes WordPress /YYYY/MM/post-slug/
        // pages; the old route only matched /video/... and missed everything.
        Route("onlyhentaistuff.com",Regex("""(?i)^/(?:videos|video|watch)/[^/?#]+""")),
        Route("uncensoredhentai.xxx",Regex("""(?i)^/(?:videos|video|watch)/[^/?#]+""")),
        // Actual 3DHentai video pages use a single top-level title slug.
        Route("3dhentaix.com",Regex("""(?i)^/(?:[a-z0-9][a-z0-9_-]{2,180}/?|(?:videos|video|watch)/[^/?#]+)$""")),
        Route("rule34video.com",Regex("""(?i)^/(?:video|videos)/[^/?#]+""")),
        // Selected CosplayTele article, never its category or gallery index.
        // Only user-selected missing videos enter this fallback engine.
        Route("cosplaytele.com",Regex("""(?i)^/[a-z0-9][a-z0-9_-]{2,180}/?$"""))

    ).associateBy{it.domain}
    private fun domain(raw:String):String=runCatching{
        var host=URI(raw).host.orEmpty().lowercase(Locale.ROOT)
        while(listOf("www.","m.","fr.","en.").any{host.startsWith(it)}){
            val prefix=listOf("www.","m.","fr.","en.")
                .first{host.startsWith(it)}
            host=host.removePrefix(prefix)
        }
        when(host){
            "omg.xxx"->"omg.porn"
            "javideo.si"->"javideo.net" // Publisher-announced regional backup.
            "dsav.app"->"dsysav.com" // Verified first-party redirect.
            else->host
        }
    }.getOrDefault("")
    /** A provider may redirect between its own mobile, language and www host
     * without changing source ownership. Never treat unrelated domains or
     * deceptive suffixes as the same provider.
     */
    fun sameProvider(a:String,b:String):Boolean{
        val first=domain(a)
        val second=domain(b)
        return first.isNotBlank() && first==second
    }
    // For these publishers a watch page and a directly playable listing
    // clip are different things. Match only aliases with an existing native
    // resolver. Neither a hostname suffix nor a broad /video/ route qualifies.
    internal fun selectedPublisher(address:String):String?{
        val uri=runCatching{URI(address)}.getOrNull()?:return null
        if(uri.scheme!="https"||uri.userInfo!=null||uri.port!=-1)return null
        return when(uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.")){
            "dsysav.com","dsav.app"->"dsysav.com"
            "xchina.co","en.xchina.co"->"xchina.co"
            "jav.guru"->"jav.guru"
            "javideo.net","javideo.si"->"javideo.net"
            else->null
        }
    }
    internal fun selectedIdentity(address:String):String?{
        val publisher=selectedPublisher(address)?:return null
        if(!isVideoPage(address))return null
        val uri=URI(address)
        if(uri.rawFragment!=null)return null
        val path=uri.rawPath.orEmpty().trim('/')
        val identifier=when(publisher){
            "dsysav.com"->uri.rawQuery?.removePrefix("v=")?:return null
            "xchina.co"->path.substringAfter('/').lowercase(Locale.ROOT)
                .removePrefix("id-").removeSuffix(".html")
            "jav.guru"->path.substringBefore('/')
            "javideo.net"->path.removePrefix("en/")
            else->return null
        }
        return publisher+":"+identifier
    }
    internal fun sameSelectedItem(requested:String,actual:String):Boolean =
        selectedIdentity(requested)?.let{it==selectedIdentity(actual)}==true

    fun isVideoPage(url:String):Boolean{
        val uri=runCatching{URI(url)}.getOrNull()?:return false
        if(uri.scheme !in setOf("https","http") || uri.userInfo!=null)return false
        val rule=routes[domain(url)]?:return false
        val path=uri.rawPath.orEmpty()+uri.rawQuery?.let{"?"+it}.orEmpty()
        if(Regex("""(?i)/(?:category|categories|tag|tags|models?|actors?|search|page)/""")
                .containsMatchIn(uri.path.orEmpty()))return false
        val cleanPath=uri.path.orEmpty().trim('/').lowercase(Locale.ROOT)
        if(domain(url)=="cosplaytele.com" && cleanPath in setOf(
                "home","page","category","categories","tag","tags","search",
                "model","models","gallery","galleries","video","videos",
                "comments","login","register","about","contact","privacy",
                "terms","wp-admin","wp-login","wp-content","wp-includes",
                "wp-json"))return false
        if(domain(url)=="porneec.com" && cleanPath in setOf(
                "privacy-policy","contact-us","terms-and-conditions",
                "all-videos","all-categories","video-collection",
                "latest-videos","full-length-videos"))return false
        if(domain(url)=="mp4hentai.com" &&
            cleanPath.contains("upcoming-") &&
            cleanPath.contains("-hentai-release"))return false
        if(domain(url)=="3dhentaix.com" &&
            (cleanPath.startsWith("explore/") ||
                cleanPath in setOf("anal","creampie","pov","futanari",
                    "gangbang","uncensored","rape","ahegao","bondage",
                    "monster","succubus","incest","public-sex","tentacles",
                    "inflation",
                    "fantasy","cosplay","school-girls","dark-skin",
                    "ugly-bastard","yuri","categories","studios")))return false
        if(domain(url)=="hentaibros.net" &&
            uri.path.orEmpty().trim('/') in setOf(
                "latest-videos","longest-videos","random-videos",
                "register","login","about","privacy","contact"))return false
        return rule.video.containsMatchIn(path)
    }
    fun next(doc:Document,source:String,current:String):String? {
        val host=domain(source)
        if(host !in routes)return null
        val now=runCatching{URI(current)}.getOrNull()?:return null
        // FullPorner's actual home and performer pagination uses numbered
        // links rather than rel=next or the usual CSS "next" class. Select
        // only the exact immediate next page under the same approved listing.
        if(host=="fullporner.com"){
            val sourcePath=runCatching{URI(source).path.orEmpty().trimEnd('/')}
                .getOrDefault("")
            val onPerformer=Regex("""^/pornstar/[a-z0-9-]+$""")
                .matches(sourcePath.lowercase(Locale.ROOT))
            val base=if(onPerformer)sourcePath else "/home"
            val currentPath=now.path.orEmpty().trimEnd('/')
            val index=when {
                currentPath=="/" || currentPath==sourcePath ->1
                currentPath==base ->1
                currentPath.startsWith(base+"/") ->
                    currentPath.removePrefix(base+"/").toIntOrNull()
                else ->null
            }
            if(index!=null && index in 1..99999){
                val expected="$base/${index+1}"
                val link=doc.select("a[href]").firstOrNull{a->
                    val u=runCatching{URI(doc.location()).resolve(a.attr("href"))}
                        .getOrNull()
                    u?.scheme=="https" && u.host.orEmpty().lowercase(Locale.ROOT)
                        .removePrefix("www.")=="fullporner.com" &&
                        u.path.orEmpty().trimEnd('/')==expected &&
                        u.query.isNullOrBlank() && u.userInfo==null
                }
                if(link!=null)return "https://fullporner.com"+expected
            }
        }
        val choices=doc.select("a[rel=next][href],.pagination a.next[href],"+
            "a.next[href],.pagenavi a.next[href],.pagination-next a[href],"+
            ".wp-pagenavi a.nextpostslink[href],.pagination a[aria-label=Next][href]")
        for(a in choices){
            val target=runCatching{URI(doc.location()).resolve(a.attr("href"))}
                .getOrNull()?:continue
            if(target.scheme !in setOf("https","http") ||
                target.host==null || domain(target.toString())!=host ||
                target.userInfo!=null || target.toString()==current)continue
            val sourcePath=URI(source).path.orEmpty().trimEnd('/')
            if(sourcePath.isNotBlank() &&
                !target.path.startsWith(sourcePath) &&
                !target.path.contains("/page/") &&
                !target.query.orEmpty().contains("page="))continue
            if(target.path==now.path && target.query==now.query)continue
            return target.toString()
        }
        return null
    }
    val coveredHosts: Set<String> get()=routes.keys
}
