package com.asterion.videoflow

import org.jsoup.Jsoup
import android.content.Context
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import com.azrael.galleryflow.SiteSession
import com.azrael.pixivdumpsync.RegistrationMedia
import java.net.URI

data class VideoHit(val title:String, val url:String, val preview:String?=null)
data class VideoPage(val hits:List<VideoHit>,val next:String?,
                     val continuationBlocked:Boolean=false,val explicitEnd:Boolean=false)

/** Exact-page discovery only. No keyword search, indexing, Tor, or source expansion. */
object WebDiscovery {
    private val videoPaths = listOf(
        Regex("view_video\\.php\\?[^#]*viewkey=",RegexOption.IGNORE_CASE),
        Regex("/videos?/[^/?#]+",RegexOption.IGNORE_CASE),
        Regex("/watch(?:/[^/?#]+|\\?v=[^&#]+)",RegexOption.IGNORE_CASE),
        Regex("/shorts/[^/?#]+",RegexOption.IGNORE_CASE),
        Regex("/(?:post|clip|v)/[^/?#]+",RegexOption.IGNORE_CASE)
    )
    private val mediaFiles=Regex("\\.(mp4|webm|mov|m3u8|mpd)(?:[?#]|$)",RegexOption.IGNORE_CASE)
    private fun privateHost(host:String):Boolean {
        val h=host.lowercase()
        return h=="localhost"||h.endsWith(".local")||
            h=="127.0.0.1"||h=="0.0.0.0"||h=="::1"||h.startsWith("127.")||
            h.startsWith("192.168.")||h.startsWith("10.")||h.startsWith("169.254.")||
            (h.startsWith("172.") && (h.split('.').getOrNull(1)?.toIntOrNull()?.let{it in 16..31}==true))
    }
    fun isUrl(address:String):Boolean = try {
        val u=URI(address.trim())
        u.scheme in listOf("https","http") && !u.host.isNullOrBlank() && !privateHost(u.host) &&
            u.userInfo==null
    } catch(_:Exception){false}
    fun normalize(address:String):String?=try{
        if(!isUrl(address))null
        else {
            val u=URI(address.trim())
            // Preserve complete source URL, including signed media query params and host.
            EpornerOriginalSource.canonicalUrl(u.toASCIIString().substringBefore('#'))
                ?:u.toASCIIString().substringBefore('#')
        }
    } catch(_:Exception){null}
    fun isVideoPage(address:String):Boolean = !RegistrationMedia.pictureResult(address)&&(
        mediaFiles.containsMatchIn(address) ||
        videoPaths.any { it.containsMatchIn(address) } ||
        VideoSiteProfiles.isVideoPage(address))
    /** Reject navigational category/tags/ad links from 3DHentaiX listings.
     * A category with a top-level slug is not an episode just because the
     * URL resembles the site's flat /video-title/ post routes.
     * Explicit user taps on a real page remain independently inspectable.
     */
    internal fun listingAnchorEligible(source:String,anchor:Element):Boolean {
        val host=runCatching{URI(source).host.orEmpty()
            .lowercase().removePrefix("www.")}.getOrDefault("")
        if(host!="3dhentaix.com")return true
        return anchor.closest("header,nav,footer,aside,.menu,.menu-item,"+
            ".categories,.category-list,.category-grid,.tag-cloud,"+
            ".ads,.advertisement,.banner,[data-ad]")==null
    }
    /** Redirects are bounded to the same approved provider. Site cookies are
     * attached afresh to each same-provider request, never forwarded through
     * an automatic third-party redirect.
     */
    /** Some publishers return HTTP 200 with only an age/region gateway.
     * Such pages contain no playable source, and yt-dlp then misleadingly
     * reports a Python "No video formats" error.
     */
    internal fun epornerAccessGate(doc:Document):Boolean {
        val host=runCatching{URI(doc.location()).host.orEmpty()
            .lowercase().removePrefix("www.")}.getOrDefault("")
        if(host!="eporner.com")return false
        if(doc.outerHtml().length>16_000)return false
        if(doc.select("video[src],video source[src],iframe[src][allowfullscreen]").isNotEmpty())
            return false
        val text=(doc.title()+" "+doc.text()).lowercase()
        return listOf("parental control","age verification","over 18",
            "must be 18","only for adults","restricted access",
            "access not available").any{it in text}
    }

    /** A verification shell may return HTTP 200 with no real player. */
    internal fun accessChallenge(doc:Document):Boolean {
        if(doc.select("video[src],video source[src]").isNotEmpty())return false
        val title=doc.title().lowercase()
        val text=doc.text().take(1200).lowercase()
        return title.contains("just a moment") ||
            title.contains("attention required") ||
            text.contains("verify you are human") ||
            text.contains("checking your browser before accessing") ||
            text.contains("enable javascript and cookies to continue")
    }

    /** Avple's public watch endpoint now returns HTTP 402 from some
     * networks. This is an authorization response, not an absent original.
     * Retry only the very same selected page in the already allowed public
     * or user-authorized browser. Never convert a payment/verification page
     * into a video source or follow a third-party redirect. */
    internal fun selectedBrowserFallbackAllowed(url:String,status:Int):Boolean =
        status in setOf(401,403) ||
            (status==402 &&
                NetworkRoute.siteKey(url)=="avple.tv" &&
                VideoSiteProfiles.isVideoPage(url))

    /** DSYSAV's Next.js /en catalog returns HTTP 200 before publishing
     * any video cards. An empty server-rendered shell is not a successful
     * catalog. Only a unique first-party /en/watch?v=<ID> link counts. */
    internal fun dsysavCatalogNeedsBrowser(
        address:String,document:Document
    ):Boolean {
        val root=runCatching{URI(address)}.getOrNull()?:return false
        if(root.scheme!="https" ||
            VideoSiteProfiles.selectedPublisher(address)!="dsysav.com" ||
            root.userInfo!=null || root.port!=-1 ||
            root.rawQuery!=null || root.rawFragment!=null ||
            root.path.orEmpty().trimEnd('/')!="/en")return false
        return com.azrael.pixivdumpsync.AdultProviderListings
            .entries(document,address,"VIDEOS",0L).isEmpty()
    }

    private fun requirePublisherDestination(address:String,destination:String){
        val publisher=VideoSiteProfiles.selectedPublisher(address)?:return
        require(publisher==VideoSiteProfiles.selectedPublisher(destination) &&
            (VideoSiteProfiles.selectedIdentity(address)==null ||
                VideoSiteProfiles.sameSelectedItem(address,destination))){
            "The site opened a different item. Choose the intended video from the listing."
        }
    }

    /** Use exactly the same card and alias rules as the persistent index.
     * A selected watch is a single item, never a feed of its recommendations. */
    internal fun selectedCatalog(address:String,document:Document):List<VideoHit>?{
        if(VideoSiteProfiles.selectedPublisher(address)==null)return null
        requirePublisherDestination(address,document.location())
        if(VideoSiteProfiles.selectedIdentity(address)!=null)
            return listOf(VideoHit(document.title().trim().take(180).ifBlank{"Selected video"},address))
        return com.azrael.pixivdumpsync.AdultProviderListings.entries(document,address,"VIDEOS",0L)
            .map{VideoHit(it.title,it.url,it.preview)}
    }

    private fun rendered(context:Context,address:String,wholeListing:Boolean)=
        com.azrael.pixivdumpsync.BrowserPageFetch.html(context,address,null,null,exactAdaptivePage=wholeListing)

    private fun open(url:String,context:Context?=null,wholeListing:Boolean=false):Document{
        require(isUrl(url)){"Invalid public provider URL"}
        var current=url
        repeat(5){
            require(isUrl(current) && VideoSiteProfiles.sameProvider(url,current)){
                "Provider redirected outside its approved website"
            }
            requirePublisherDestination(url,current)
            if(wholeListing)require(VideoCatalogContinuation.samePage(url,current)){
                "The provider changed the selected catalogue page. Cursor retained."
            }
            val response=Jsoup.connect(current)
                .userAgent("Mozilla/5.0 (Linux; Android 17; Mobile) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
                .timeout(14_000).followRedirects(false).maxBodySize(2_500_000)
                .ignoreHttpErrors(true)
                .apply{
                    NetworkRoute.javaProxy(context,current)?.let{proxy(it)}
                    (context?.let{SiteSession.cookie(it,current)}
                        ?:SiteSession.cookie(current))?.let{header("Cookie",it)}
                }
                .execute()
            if(response.statusCode() in 300..399){
                val redirect=response.header("Location")
                    ?.takeIf{it.isNotBlank()}?:error("Provider redirect has no destination")
                val target=if(redirect.startsWith('?'))current.substringBefore('?')+redirect
                    else URI(current).resolve(redirect).toString()
                require(target.startsWith("https://") &&
                    isUrl(target) && VideoSiteProfiles.sameProvider(url,target)){
                    "Provider redirected to a different website; review source URL"
                }
                current=target
            }else{
                if(selectedBrowserFallbackAllowed(current,response.statusCode()) &&
                    context!=null &&
                    (SiteSession.bound(context,current) ||
                        com.azrael.pixivdumpsync.BrowserPageFetch.publicEligible(current))){
                    val html=rendered(context,current,wholeListing)
                    return org.jsoup.Jsoup.parse(html,current)
                }
                require(response.statusCode() in 200..299){
                    "Provider HTTP "+response.statusCode()+
                        if(response.statusCode() in setOf(401,402,403))
                            " · authorized login or browser verification needed"
                        else " · request unsuccessful"
                }
                if(wholeListing)check(response.statusCode()==200&&response.header("Content-Range")==null&&
                    response.bodyAsBytes().size<2_500_000){
                    "Incomplete or truncated listing. Cursor retained."
                }
                val document=response.parse()
                val sourceHost=runCatching{URI(url).host.orEmpty()
                    .lowercase().removePrefix("www.")}.getOrDefault("")
                if(context!=null &&
                    dsysavCatalogNeedsBrowser(current,document) &&
                    (SiteSession.bound(context,current) ||
                        com.azrael.pixivdumpsync.BrowserPageFetch.publicEligible(current))){
                    // A genuine JS-rendered watch card, not the HTTP 200
                    // Next.js empty shell or an invented first-party API.
                    val catalogue=Jsoup.parse(rendered(context,current,wholeListing),current)
                    check(!dsysavCatalogNeedsBrowser(current,catalogue)){
                        "DSYSAV public catalog still exposes no publisher-owned "+
                        "watch cards after browser rendering; verify normal "+
                        "website access before retrying this source"
                    }
                    return catalogue
                }
                if(sourceHost=="hentaihaven.xxx" && accessChallenge(document)){
                    if(context!=null &&
                        (SiteSession.bound(context,current) ||
                            com.azrael.pixivdumpsync.BrowserPageFetch.publicEligible(current))){
                        val html=rendered(context,current,wholeListing)
                        val rendered=Jsoup.parse(html,current)
                        check(!accessChallenge(rendered)){
                            "HentaiHaven selected episode remains behind site verification"
                        }
                        return rendered
                    }
                    throw IllegalStateException(
                        "HentaiHaven selected episode requires verified site access")
                }
                // Archivebate's public homepage legitimately returns HTTP 200
                // with an 18+ Continue gateway and ZERO /watch/ links. Chrome
                // observed 36 genuine watch links only AFTER the user's
                // normal Continue action, and a real MP4 playback response.
                // For an already-connected site, read the owner's WebView
                // session instead of accepting a successful-but-empty shell.
                if(epornerAccessGate(document)){
                    if(context!=null && SiteSession.bound(context,current)){
                        val html=rendered(context,current,wholeListing)
                        val browser=Jsoup.parse(html,current)
                        require(!epornerAccessGate(browser)){
                            "Eporner authorized browser still exposes only an "+
                                "access gateway; complete the normal site "+
                                "verification in CONNECT ACCOUNT"
                        }
                        return browser
                    }
                    throw IllegalStateException(
                        "Eporner website returned an age/region access gateway, "+
                            "not a video player. Connect an authorized browser "+
                            "session; no extractor can download this shell.")
                }
                if(sourceHost=="archivebate.com" && context!=null &&
                    SiteSession.bound(context,current) &&
                    document.select("a[href*='/watch/']").isEmpty() &&
                    document.text().contains(
                        "Explore the world's largest webcam archive",true)){
                    val html=rendered(context,current,wholeListing)
                    val browser=Jsoup.parse(html,current)
                    require(browser.select("a[href*='/watch/']").isNotEmpty()){
                        "Archivebate connected browser still has no recordings; "+
                            "complete the site's public Continue step in CONNECT ACCOUNT"
                    }
                    return browser
                }
                val title=document.title().lowercase()
                val challenge=title.contains("just a moment") ||
                    title.contains("access denied") ||
                    title.contains("verify you are human")
                if(challenge && context!=null && (
                    SiteSession.bound(context,current) ||
                    com.azrael.pixivdumpsync.BrowserPageFetch.publicEligible(current))){
                    // A JS-rendered publisher may return HTTP 200 with just a
                    // browser gate. Use only an already-authorized in-app
                    // session or its explicitly public browser reader; never
                    // treat the gateway HTML as a playable video.
                    val html=rendered(context,current,wholeListing)
                    val browser=Jsoup.parse(html,current)
                    val renderedTitle=browser.title().lowercase()
                    require(!renderedTitle.contains("just a moment") &&
                        !renderedTitle.contains("verify you are human") &&
                        !renderedTitle.contains("access denied")){
                        "Publisher browser session still requires ordinary site verification"
                    }
                    return browser
                }
                require(!challenge){
                    "Provider browser verification required; connect an authorized account"
                }
                return document
            }
        }
        error("Provider exceeded five same-site redirects")
    }
    /** One exact selected page for its site-specific original extractor. */
    internal fun selectedDocument(address:String,context:Context,wholeListing:Boolean=false):Document =
        open(address,context,wholeListing)

    fun findOnPage(address:String,limit:Int=15):List<VideoHit> {
        require(isUrl(address)){"Invalid public HTTP(S) page"}
        val root=open(address)
        selectedCatalog(address,root)?.let{return it.take(limit.coerceIn(1,350))}
        val origin=address
        val found=linkedMapOf<String,VideoHit>()
        fun add(raw:String,title:String){
            val url=runCatching{URI(root.location()).resolve(raw).toString()}.getOrNull()?:return
            val normalized=normalize(url)?:return
            if(!VideoSiteProfiles.sameProvider(origin,normalized))return
            if(!isVideoPage(normalized))return
            found.putIfAbsent(normalized,VideoHit(title.trim().ifEmpty{"Video"}.take(180),normalized))
        }
        if(isVideoPage(root.location()))add(root.location(),root.title())
        root.select("a[href]").forEach {a->
            if(!listingAnchorEligible(origin,a))return@forEach
            add(a.attr("abs:href"),a.attr("title").ifBlank{a.text()})
        }
        return found.values.take(limit.coerceIn(1,350))
    }

    /** If the title anchor occurs before the poster anchor for the same
     * selected video, preserve the first card and enrich its missing cover.
     * Never replace a genuine thumbnail with a later placeholder.
     */
    internal fun withDiscoveredPreview(first:VideoHit,later:VideoHit):VideoHit =
        if(first.preview.isNullOrBlank() && !later.preview.isNullOrBlank())
            first.copy(preview=later.preview)
        else first

    /** These sites embed unrelated media in page cards; only their verified
     * selected-item adapter may expose an original download. */
    internal fun requiresSelectedPlayerForListing(source:String):Boolean =
        VideoSiteProfiles.selectedPublisher(source)!=null || runCatching {
            URI(source).host.orEmpty().lowercase().removePrefix("www.") in
                setOf("archivebate.com","helloporn.com","hentaihaven.xxx",
                    "javideo.net")
        }.getOrDefault(false)

    /** One bounded source-page traversal. Caller saves 'next' before marking the page done. */
    fun page(address:String,root:String,context:Context?=null):VideoPage {
        require(isUrl(address)&&isUrl(root)){"Invalid source URL"}
        require(RegistrationMedia.videoWatchAddress(root)){RegistrationMedia.PICTURE_WEBSITE}
        require(VideoSiteProfiles.sameProvider(root,address)){
            "Source pagination crossed providers"
        }
        requirePublisherDestination(root,address)
        val doc=try{
            open(address,context,wholeListing=true)
        }catch(error:Exception){
            if(error is java.util.concurrent.CancellationException ||
                error is InterruptedException || Thread.currentThread().isInterrupted)throw error
            // Retry as an authenticated WebView only after the user connected
            // this exact site. Do not bypass access controls on public sources.
            if(context==null || (
                !SiteSession.bound(context,address) &&
                !com.azrael.pixivdumpsync.BrowserPageFetch.publicEligible(address)))
                throw error
            val html=rendered(context,address,wholeListing=true)
            Jsoup.parse(html,address)
        }
        require(VideoSiteProfiles.sameProvider(root,doc.location())&&VideoCatalogContinuation.samePage(address,doc.location())){
            "The provider changed the selected catalogue page. Cursor retained."
        }
        requirePublisherDestination(root,doc.location())
        val found=linkedMapOf<String,VideoHit>()
        val strict=selectedCatalog(address,doc)
        if(strict!=null){
            if(VideoSiteProfiles.selectedIdentity(address)!=null)return VideoPage(strict,null)
            for(item in strict)found[item.url]=item
        }
        val anchors=if(strict==null)doc.select("a[href]").toList() else emptyList()
        require(anchors.size<=10_000){"Large provider page needs pagination. Cursor retained."}
        for(a in anchors){
            if(!listingAnchorEligible(root,a))continue
            val url=normalize(a.absUrl("href"))?:continue
            val uri=URI(url)
            if(!VideoSiteProfiles.sameProvider(root,url))continue
            if(!isVideoPage(url))continue
            val title=a.attr("title").ifBlank{a.text()}
                .ifBlank{a.selectFirst("img[alt]")?.attr("alt").orEmpty()}
                .ifBlank{"Video"}.take(180)
            val thumbnail=a.selectFirst("img")?.let{
                com.azrael.pixivdumpsync.SitePreviewImage.best(it)
            }
            val candidate=VideoHit(title,url,thumbnail)
            val previous=found[url]
            if(previous==null)found[url]=candidate
            else found[url]=withDiscoveredPreview(previous,candidate)
            check(found.size<=5_000){"Large provider page needs pagination. Cursor retained."}
        }
        // Some sites put the accessible video original only in a native HTML
        // <video> element. Preserve the distinct page/source and thumbnail.
        // On Archivebate the <video> elements shown around /watch/ID
        // are previews of OTHER recordings. Chrome confirmed that the
        // selected player is a separate Mixdrop iframe. Never publish these
        // preview clips as full downloadable originals.
        // These publishers put playable but UNRELATED recommendation or
        // advert clips in their watch pages. Only an explicit selected-item
        // resolver may create a download, never a loose listing <video>.
        val exactPlayerCatalog=requiresSelectedPlayerForListing(root)
        for(node in (if(exactPlayerCatalog)emptyList()
            else doc.select("main video[src],main video source[src],"+
                "article video[src],article video source[src],"+
                ".post video[src],.post video source[src]"))){
            val candidate=normalize(node.absUrl("src"))?:continue
            if(!mediaFiles.containsMatchIn(candidate))continue
            val video=node.closest("video")?:node
            val title=node.closest("article")?.selectFirst("h1,h2,h3")?.text()
                ?.takeIf{it.length>=3} ?: doc.title().takeIf{it.length>=3}
                ?: "Video"
            val poster=video.absUrl("poster").takeIf{isUrl(it)}
            found.putIfAbsent(candidate,VideoHit(title.take(180),candidate,poster))
            check(found.size<=5_000){"Large provider page needs pagination. Cursor retained."}
        }
        return VideoCatalogContinuation.resolve(doc,root,address,found.values.toList())
    }

    /** Extracts only original public-site MP4 links from the source page, not trailers. */
    internal fun watchPornDirect(html:String):String?{
        val regex=Regex("""(?:video_alt_url|video_url)\s*:\s*'([^']+)'""")
        return regex.findAll(html).map{it.groupValues[1].replace("&amp;","&")}
            .filter{
                val u=runCatching{URI(it)}.getOrNull()
                u?.scheme=="https" &&
                    u.host.orEmpty().lowercase(java.util.Locale.ROOT) in
                        setOf("watchporn.to","www.watchporn.to") &&
                    u.path.orEmpty().contains("/get_file/") &&
                    u.path.orEmpty().contains(".mp4") &&
                    !u.path.orEmpty().contains("preview",true)
            }.lastOrNull()
    }


    /** One independently resumable WatchPorn performer page.
     * Each next cursor is an exact subpath of the approved performer profile.
     * Video pages and previews are never confused with pagination links.
     */
    fun watchPornArtistPage(profile:String,address:String,context:Context?=null):VideoPage {
        val first=URI(profile)
        require(first.scheme=="https" && first.host=="watchporn.to" &&
            Regex("^/models/[a-zA-Z0-9_-]+/?$").matches(first.path)){
            "Expected a WatchPorn performer URL"
        }
        val target=URI(address)
        require(target.scheme=="https" && target.host=="watchporn.to" &&
            target.userInfo==null&&target.port==-1&&target.rawQuery==null&&target.rawFragment==null&&
            (target.path==first.path.trimEnd('/') ||
             target.path==first.path.trimEnd('/')+"/" ||
             Regex("^"+Regex.escape(first.path.trimEnd('/'))+"/[0-9]+/?$")
                 .matches(target.path))) {
            "Performer page crossed to a different source"
        }
        val doc=open(address,context,wholeListing=true)
        val location=URI(doc.location())
        require(location.scheme=="https" && location.host=="watchporn.to" &&
            location.userInfo==null&&location.port==-1&&location.rawQuery==null&&
            location.rawFragment==null&&location.rawPath.trimEnd('/')==target.rawPath.trimEnd('/')) {
            "Performer page redirected"
        }
        val found=LinkedHashMap<String,VideoHit>()
        val cards=doc.select("a[href*=/video/]")
        require(cards.size<=5_000){"Large performer page needs pagination. Cursor retained."}
        for(a in cards){
            val url=runCatching{location.resolve(a.attr("href")).toString()}
                .getOrNull()?:continue
            val u=runCatching{URI(url)}.getOrNull()?:continue
            if(u.scheme!="https" || u.host!="watchporn.to" ||
                !Regex("^/video/[0-9]+/[^?#]*$").matches(u.path))continue
            val title=a.attr("title").ifBlank{
                a.selectFirst("img[alt]")?.attr("alt").orEmpty()
            }.ifBlank{a.text()}.ifBlank{"WatchPorn video"}
            val thumb=a.selectFirst("img")?.let{img->
                listOf("data-original","data-src","src")
                    .map{img.absUrl(it)}.firstOrNull{isUrl(it)}
            }
            found.putIfAbsent(url,VideoHit(title.take(180),url,thumb))
        }
        return VideoCatalogContinuation.resolve(doc,profile,address,found.values.toList())
    }

    /** Compatibility API for existing callers; backfill uses watchPornArtistPage
     * with persisted cursor instead of silently stopping after 80 pages.
     */
    fun findWatchPornArtist(address:String,full:Boolean):List<VideoHit>{
        val found=LinkedHashMap<String,VideoHit>()
        val visited=HashSet<String>()
        var cursor:String?=address
        repeat(if(full)8 else 1){
            val current=cursor?:return@repeat
            if(!visited.add(current))return@repeat
            val page=watchPornArtistPage(address,current)
            for(item in page.hits)found.putIfAbsent(item.url,item)
            cursor=page.next
        }
        return found.values.toList()
    }

    /** Official embedded-player link advertised by the selected, approved
     * publisher page. This is NOT an extra catalog provider or a downloader
     * for arbitrary third-party advertising iframes. No authentication is
     * bypassed; provider access errors remain errors.
     */
    internal fun publishedEmbeds(doc:Document,source:String,
                                 explicitlySelected:Boolean=false):List<String> {
        val origin=runCatching{URI(source)}.getOrNull()?:return emptyList()
        val host=origin.host.orEmpty().lowercase().removePrefix("www.")
        // A verified user tap on a site's media card may use a slug that its
        // old provider route no longer recognizes. The caller already checks
        // it is an approved provider; keep the same player-provenance checks.
        if(!VideoSiteProfiles.isVideoPage(source) && !explicitlySelected)
            return emptyList()
        val authorizedArchivebate=host=="archivebate.com" &&
            Regex("^/watch/[0-9]{1,16}/?$").matches(origin.path.orEmpty())
        val uncensored=host=="uncensoredhentai.xxx"
        val result=LinkedHashSet<String>()
        // Older code ignored published players on every other video site.
        // Read only video-player iframes from the selected publisher's page:
        // never blanket-follow ad/analytics iframes or promote a catalog card
        // as a verified original. Extractor and final file checks still apply.
        val selectors="iframe[src][allowfullscreen],iframe[src][allow*=fullscreen],"+
            "#player iframe[src],.video-player iframe[src],"+
            ".player iframe[src],iframe[src*='mixdrop.ag/e/']"
        for(iframe in doc.select(selectors).take(30)){
            val url=runCatching{
                URI(doc.location()).resolve(iframe.attr("src"))
            }.getOrNull()?:continue
            if(url.scheme!="https" || url.userInfo!=null || url.host==null)
                continue
            val embedHost=url.host.lowercase().removePrefix("www.")
            val path=url.path.orEmpty().lowercase()
            val accepted=when {
                authorizedArchivebate -> embedHost=="mixdrop.ag" &&
                    Regex("""^/e/[A-Za-z0-9_-]{5,64}/?$""")
                        .matches(url.path.orEmpty())
                uncensored -> embedHost=="nhplayer.com" &&
                    Regex("""^/v/[A-Za-z0-9]{8,40}/?$""")
                        .matches(url.path.orEmpty())
                else -> {
                    val advertisedPlayer=iframe.hasAttr("allowfullscreen") ||
                        iframe.attr("allow").contains("fullscreen",true) ||
                        iframe.parents().take(3).any{
                            (it.id()+" "+it.className()).contains("player",true)
                        }
                    val adPath=Regex("""(?i)(?:^|/)(?:ads?|banner|popunder|tracking|analytics|click|redirect)(?:/|$)""")
                    // These two players have source-specific provenance
                    // checks above. An unrelated site's fullscreen advert
                    // must not be mistaken for the selected publisher video.
                    // Reject lookalike specialist domains too: an iframe
                    // pointing at nhplayer.com.evil.example is not NHPlayer.
                    // A cross-provider iframe titled as advertising is also
                    // never evidence of the selected video.
                    val specialistElsewhere=listOf(
                        "nhplayer.com","mixdrop.ag").any{
                        embedHost==it || embedHost.contains("."+it+".") ||
                            embedHost.startsWith(it+".")
                    }
                    val advertisedAsAd=listOf("advertisement","banner","sponsored")
                        .any{iframe.attr("title").contains(it,true)}
                    advertisedPlayer && !specialistElsewhere &&
                        !advertisedAsAd && !adPath.containsMatchIn(path) &&
                        url.toString()!=source
                }
            }
            if(!accepted)continue
            result+=url.toString().substringBefore('#')
            if(result.size>=5)break
        }
        return result.toList()
    }
    fun embeddedCandidates(address:String,context:Context?=null,
                           explicitlySelected:Boolean=false):List<String> {
        if(!isUrl(address) ||
            (!VideoSiteProfiles.isVideoPage(address) && !explicitlySelected))
            return emptyList()
        // The user clicked this provider's actual media card even if the
        // publisher has changed its slug pattern. Inspect its selected page
        // rather than dropping every player because the old route mismatched.
        if(explicitlySelected &&
            !VideoSiteProfiles.coveredHosts.any{host->
                val actual=runCatching{
                    java.net.URI(address).host.orEmpty().lowercase()
                        .removePrefix("www.").removePrefix("m.")
                }.getOrDefault("")
                actual==host
            })return emptyList()
        val doc=open(address,context)
        return publishedEmbeds(doc,address,explicitlySelected)
    }

    /** Real 2026-11-13 Chrome tests proved these public pages display 5–30s
     * teasers but no publicly verified full recording. Only accept a REAL
     * rendered video.currentSrc with a publisher-visible duration >=90s;
     * never promote poster URLs, recommendations or ad/trailer clips.
     */
    internal data class SelectedBrowserMedia(
        val original:String?,val previewOnly:Boolean
    )
    internal fun selectedBrowserMedia(html:String,pageUrl:String):SelectedBrowserMedia {
        val document=org.jsoup.Jsoup.parse(html,pageUrl)
        var preview=false
        for(video in document.select("main .video-player video[src][data-duration]")){
            val duration=video.attr("data-duration").toLongOrNull()?:continue
            val value=video.attr("abs:src").ifBlank{
                runCatching{URI(pageUrl).resolve(video.attr("src")).toString()}
                    .getOrDefault("")
            }
            if(!isUrl(value) || !mediaFiles.containsMatchIn(value))continue
            if(duration in 1..89)preview=true
            if(duration in 90..(24L*3600))
                return SelectedBrowserMedia(value,preview)
        }
        return SelectedBrowserMedia(null,preview)
    }

    /** Standard publisher-declared files on the exact selected page.
     * No guessed player URLs, probing of private endpoints, or arbitrary
     * recommendation/ad links. Ambiguous independent players are left to
     * the existing provider extractor. */
    internal fun standardOriginal(document:Document,address:String):String?{
        if(accessChallenge(document)||epornerAccessGate(document))return null
        val base=runCatching{URI(address)}.getOrNull()?:return null
        if(base.scheme!="https")return null
        fun media(raw:String,type:String=""):String?{
            if(raw.isBlank())return null
            val resolved=runCatching{base.resolve(raw).toString()}.getOrNull()?:return null
            val parsed=runCatching{URI(resolved)}.getOrNull()?:return null
            val fileType=type.substringBefore(';').trim().lowercase()
            val explicitFile=fileType in setOf("video/mp4","video/webm","video/quicktime","video/x-matroska")
            if(parsed.scheme!="https"||!com.azrael.pixivdumpsync.SourceIndexParser.safe(resolved)||parsed.userInfo!=null||
                (!mediaFiles.containsMatchIn(resolved)&&!explicitFile)||parsed.port !in setOf(-1,443))return null
            return resolved
        }
        fun excluded(node:Element):Boolean{
            if(node.closest("header,nav,footer,aside,[data-ad],.ad,.ads,.advertisement,.recommendations,.related,.trailer,.teaser,.preview")!=null)return true
            val label=(node.id()+" "+node.className()+" "+node.attr("title")).lowercase()
            return Regex("(?:^|[^a-z])(?:preview|teaser|trailer|advertisement|sponsor|preroll|related)(?:[^a-z]|$)").containsMatchIn(label)
        }
        val players=document.select("video").filter{!excluded(it)}
        if(players.size>1)return null
        val candidates=linkedSetOf<String>()
        val video=players.singleOrNull()
        if(video!=null){
            media(video.attr("src"))?.let{candidates.add(it)}
            for(source in video.select("source[src]")){
                if(!excluded(source))media(source.attr("src"),source.attr("type"))?.let{candidates.add(it)}
            }
        }
        if(candidates.size==1)return candidates.first()
        // More than one media URL may denote different recordings, not just
        // quality variants. Only an explicit publisher download link with
        // corroboration or a single unambiguous original is accepted here.
        val downloads=document.select("a[download][href]").filter{!excluded(it)}
            .mapNotNull{media(it.attr("href"),it.attr("type"))}.distinct()
        val matching=downloads.filter{it in candidates}
        if(matching.size==1)return matching.single()
        if(candidates.isNotEmpty())return null
        // Page-level metadata is useful only when it names exactly one
        // playable file, not a generic embedded player or preview.
        val metadata=document.select("meta[property=og:video],meta[property=og:video:url],meta[property=og:video:secure_url],meta[itemprop=contentUrl]")
            .mapNotNull{media(it.attr("content"))}.toMutableSet()
        // Standard JSON-LD can describe a downloadable video without a
        // provider-specific URL pattern. Only use records that explicitly
        // identify this page, not an arbitrary video in a recommendation list.
        fun samePage(value:String):Boolean=runCatching{
            base.resolve(value).normalize().toString().substringBefore('#').trimEnd('/')==
                base.normalize().toString().substringBefore('#').trimEnd('/')
        }.getOrDefault(false)
        fun inspect(record:org.json.JSONObject){
            val type=record.opt("@type")
            val isVideo=type=="VideoObject"||
                (type is org.json.JSONArray&&(0 until type.length()).any{type.optString(it)=="VideoObject"})
            if(!isVideo)return
            val main=record.opt("mainEntityOfPage")
            val target=when(main){
                is org.json.JSONObject->main.optString("@id").ifBlank{main.optString("url")}
                is String->main
                else->""
            }.ifBlank{record.optString("url")}
            if(target.isNotBlank()&&samePage(target))
                media(record.optString("contentUrl"),record.optString("encodingFormat"))?.let{metadata.add(it)}
        }
        for(script in document.select("script[type=application/ld+json]").take(20)){
            val raw=script.data()
            if(raw.length>256_000)continue
            val root=runCatching{org.json.JSONTokener(raw).nextValue()}.getOrNull()
            when(root){
                is org.json.JSONObject->{
                    inspect(root)
                    val graph=root.optJSONArray("@graph")
                    if(graph!=null)for(i in 0 until minOf(graph.length(),100))graph.optJSONObject(i)?.let(::inspect)
                    root.optJSONObject("mainEntity")?.let(::inspect)
                }
                is org.json.JSONArray->for(i in 0 until minOf(root.length(),100))root.optJSONObject(i)?.let(::inspect)
            }
        }
        if(metadata.size==1&&(downloads.isEmpty()||downloads.singleOrNull()==metadata.single()))return metadata.single()
        // An explicitly downloadable video file is valid without a player
        // when there is exactly one publisher-declared file on this page.
        if(metadata.isEmpty()&&downloads.size==1&&document.select("a[download][href]").size==1)return downloads.single()
        return null
    }

    fun directMedia(address:String,context:Context?=null):String? {
        require(isUrl(address)){"Invalid public HTTP(S) URL"}
        if(mediaFiles.containsMatchIn(address))return address
        // A selected Archivebate /watch/<ID> page has recommendation MP4s
        // beside its real embedded watch player. The former is not the
        // selected original and must NEVER be saved under its title.
        if(runCatching{
            val uri=URI(address)
            uri.host.orEmpty().lowercase().removePrefix("www.")=="archivebate.com" &&
                Regex("""^/watch/[0-9]{1,16}/?$""").matches(uri.path.orEmpty())
        }.getOrDefault(false))return null
        val page=open(address,context)
        if(URI(address).host.orEmpty().endsWith("watchporn.to")){
            watchPornDirect(page.html())?.let{return it}
        }
        // For these selected JS-driven sites, an HTML video element may be
        // ONLY a 5–30s preview. It must pass the rendered duration gate below.
        val selectedBrowserHost=runCatching{URI(address).host.orEmpty()
            .lowercase().removePrefix("www.")}.getOrDefault("")
        if(selectedBrowserHost !in setOf("hentaibros.net","3dhentaix.com")){
            standardOriginal(page,page.location().ifBlank{address})?.let{return it}
        }
        // Public Chrome renders a genuine HTML5 player only AFTER JavaScript
        // execution for these two publishers. Never mistake their teaser clips
        // (observed 5–30 seconds) for the requested full-length original.
        val selectedHost=runCatching{URI(address).host.orEmpty()
            .lowercase().removePrefix("www.")}.getOrDefault("")
        if(context!=null &&
            selectedHost in setOf("hentaibros.net","3dhentaix.com")){
            val rendered=com.azrael.pixivdumpsync.BrowserPageFetch
                .html(context,address)
            val inspected=selectedBrowserMedia(rendered,address)
            if(inspected.original!=null)return inspected.original
            if(inspected.previewOnly)throw IllegalStateException(
                "Publisher only exposed short preview clips; full video "+
                    "authentication required. Connect your authorized site "+
                    "session before retrying, or use the publisher's genuine "+
                    "original media URL.")
        }
        return null
    }
}
