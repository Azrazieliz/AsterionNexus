package com.azrael.pixivdumpsync

import android.content.Context
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import java.util.Locale

/**
 * Multi-source video discovery. Providers may index ordinary websites, adult sites,
 * mirrors, and Tor-reachable sources. No preconfigured site-category blacklist.
 * Discovery is metadata-based; it does not bypass protected streams or DRM.
 */
enum class VideoSearchArea { HENTAI, PORN, PIRACY_DARKWEB, GENERAL }

/** Jsoup returns the prefix at maxBodySize, even for an HTTP 200 page.
 * The transport must allow one additional byte, never admit that byte,
 * and only compare Content-Length to decoded bytes on identity bodies. */
internal object DiscoveryPageBody {
    const val PROVIDER=4_000_000
    const val INDEX=3_000_000
    fun complete(status:Int,range:String?,length:String?,encoding:String?,bytes:Int,limit:Int):Boolean{
        if(status!=200||range!=null||bytes !in 1..limit)return false
        if(length==null)return true
        val extent=length.trim().toLongOrNull()?.takeIf{it>0L}?:return false
        return (!encoding.isNullOrBlank()&&!encoding.trim().equals("identity",true))||extent==bytes.toLong()
    }
    fun checked(response:org.jsoup.Connection.Response,limit:Int):org.jsoup.Connection.Response{
        check(response.statusCode()==200){"Search provider HTTP "+response.statusCode()}
        check(complete(response.statusCode(),response.header("Content-Range"),response.header("Content-Length"),
            response.header("Content-Encoding"),response.bodyAsBytes().size,limit)){
            "Incomplete or oversized provider page. Retry the same page."
        }
        return response
    }
}

internal enum class PublicWebProblem(val explanation: String) {
    ACCESS("The public index requires access verification. Nexus did not switch providers."),
    SIGN_IN("The public index requires sign-in. Nexus did not send an alternate request."),
    DNS("The public index address could not be resolved. Check your connection, then retry."),
    TIMEOUT("The public index did not finish in time. Retry this page."),
    CONNECTION("Nexus could not connect to the public index. Check your connection, then retry."),
    SECURE_CONNECTION("Nexus could not verify a secure connection to the public index."),
    RATE_LIMIT("The public index is limiting requests. Wait a little before retrying."),
    HTTP("The public index did not return an available search page."),
    INCOMPLETE_RESPONSE("The public index returned an incomplete or oversized response."),
    UNREADABLE_FIRST("Nexus could not read publisher links from the public index response."),
    UNREADABLE_NEXT("Nexus could not read publisher links from this continuation page."),
    INCOMPLETE_CONTINUATION("The next page could not be verified. Existing links remain available."),
    UNAVAILABLE("The public web page is unavailable. Retry the same page.");

    companion object {
        // Never expose arbitrary exception messages: they may contain the query,
        // full request URL, proxy address, authentication data or a local path.
        fun from(error: Throwable): PublicWebProblem {
            val causes = generateSequence(error) { it.cause }.take(8).toList()
            return causes.filterIsInstance<PublicWebFailure>().firstOrNull()?.problem
                ?: when {
                    causes.any { it is java.net.UnknownHostException } -> DNS
                    causes.any { it is java.net.SocketTimeoutException || it is java.util.concurrent.TimeoutException } -> TIMEOUT
                    causes.any { it is javax.net.ssl.SSLException } -> SECURE_CONNECTION
                    causes.any { it is java.net.ConnectException || it is java.net.NoRouteToHostException } -> CONNECTION
                    else -> UNAVAILABLE
                }
        }
    }
}

internal class PublicWebFailure(val problem: PublicWebProblem) : IllegalStateException(problem.explanation)

object KeywordSources {
    private const val PREFS="asterion_keyword_sources"
    // Retired dedicated entry discovery remains separate from the generic
    // public search. A result in public search is not registration or an
    // automatic acquisition obligation. Historical dedicated routes retain
    // their previous deliberate removal policy.
    private val rejectedDiscoveryHosts=setOf(
        "spankbang.com","thisvid.com","manyvids.com")
    internal fun eligibleDiscoveryUrl(value:String):Boolean {
        val uri=runCatching{URI(value)}.getOrNull()?:return false
        val host=uri.host.orEmpty().lowercase(java.util.Locale.ROOT)
            .removePrefix("www.")
        return SearchRanking.validUrl(value) &&
            rejectedDiscoveryHosts.none{host==it || host.endsWith("."+it)} &&
            !ProviderRetirement.isRetired(value)
    }
    private fun preferences(context:Context)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    fun endpoint(context:Context):String=preferences(context).getString("searxng","").orEmpty()
    fun setEndpoint(context:Context,address:String){
        preferences(context).edit().putString("searxng",address.trim()).apply()
    }
    /** Search video websites directly; never substitute a search-engine results page. */
    /** Separate actual search sources for each of the three requested categories. */
    private val hentaiSites=listOf(
        "html|https://hanime.tv/search?query={query}|Hanime",
        "html|https://hentai.tv/series?search={query}|HentaiTV"
    )
    private val pornSites=listOf(
        "html|https://watchporn.to/search/{query}/|WatchPorn",
        "html|https://www.pornhub.com/video/search?search={query}|Pornhub",
        "html|https://xhamster.com/search/{query}|xHamster",
        "html|https://www.eporner.com/search/{query}/|Eporner",
        "html|https://www.redtube.com/?search={query}|RedTube"
    )
    /** Indexed listings are not playable video files and open as source pages. */
    private val clearnetIndexes=listOf(
        "html|https://nyaa.si/?f=0&c=0_0&q={query}|Nyaa",
        "html|https://sukebei.nyaa.si/?page=rss&q={query}|Sukebei",
        "html|https://thepiratebay.org/search.php?q={query}|The Pirate Bay",
        "html|https://1337x.to/search/{query}/1/|1337x"
    )
    internal fun siteDefinitions(area:VideoSearchArea)=when(area){
        VideoSearchArea.HENTAI -> hentaiSites
        VideoSearchArea.PORN -> pornSites
        VideoSearchArea.PIRACY_DARKWEB -> clearnetIndexes
        // Internet-wide video discovery does not depend on configured sites.
        VideoSearchArea.GENERAL -> emptyList()
    }
    private fun isOldBrowser(line:String)=
        line.contains("www.bing.com/videos/search",true) ||
        line.contains("search.brave.com/search",true)
    fun sources(context:Context):String {
        // Search does not depend on choosing or configuring a search provider.
        return (hentaiSites+pornSites+clearnetIndexes)
            .joinToString("\n")+
            preferences(context).getString("providers","")
                .orEmpty().takeIf{it.isNotBlank()}?.let{"\n"+it}.orEmpty()
    }
    private fun searchProviders(context:Context,area:VideoSearchArea):List<SearchProvider> {
        val direct=SearchRanking.parseProviders(
            siteDefinitions(area).joinToString("\n")).toMutableList()
        val configured=endpoint(context).trim().trimEnd('/')
        if(SearchRanking.validUrl(configured) &&
            configured.startsWith("https://")){
            direct.add(SearchProvider(SearchProviderKind.SEARXNG,configured,
                "Federated web index"))
        }
        val torEnabled=context.getSharedPreferences(
            "video_options",Context.MODE_PRIVATE).getBoolean("tor_proxy",false)
        val extraTemplates=runCatching{
            SearchRanking.parseProviders(
                preferences(context).getString("providers","").orEmpty())
        }.getOrDefault(emptyList())
        // User-selected providers are SEARCHABLE in every category; the old
        // early return prevented saved sources from ever joining adult search.
        val saved=runCatching {com.asterion.videoflow.VideoDb(context).use{db->
            val watches=db.listWatches()
            SourceIndexDb(context).use{index->
                watches.filter{watch->
                    watch.enabled&&com.asterion.videoflow.VideoWatchCommands.registered(index,watch.address)
                        ?.let(RegistrationMedia::videoRecipe)!=false
                }.mapNotNull{watch->
                    val url=watch.address
                    val host=runCatching{URI(url.replace("{query}","test"))
                        .host.orEmpty().lowercase()}.getOrDefault("")
                    if(host.endsWith(".onion")&&!torEnabled)null
                    else runCatching{
                        SearchRanking.parseProviders("html|"+url+"|"+watch.label).first()
                    }.getOrNull()
                }
            }
        }}.getOrDefault(emptyList())
        val category=when(area){
            VideoSearchArea.PORN->AlohaArea.ADULT
            VideoSearchArea.HENTAI->AlohaArea.HENTAI
            else->null
        }
        val integrated=category?.let{AlohaSources.by(it).filter{
            site->site.videoDefault && site.host!="onejav.com" &&
                !ProviderRetirement.isRetired(site.url)
        }.map{SearchProvider(SearchProviderKind.HTML,
            it.url,it.name)}}.orEmpty()
        // Deduplicate identical source templates, not all hosts: one
        // publisher may expose independent video / gallery / search routes.
        return (direct+extraTemplates+saved+integrated).filter{provider->
            val host=runCatching{URI(provider.url.replace("{query}","sample")
                .replace("{name}","sample")).host.orEmpty().lowercase()}
                .getOrDefault("")
            val address=provider.url.replace("{query}","sample").replace("{name}","sample")
            host.isNotBlank() && (!host.endsWith(".onion") || torEnabled) &&
                RegistrationMedia.videoWatchAddress(address)&&eligibleDiscoveryUrl(address)
        }.distinctBy{it.kind.name+"|"+it.url.trimEnd('/')}
    }
    fun setSources(context:Context,lines:String){
        SearchRanking.parseProviders(lines) // Reject invalid values before persistence.
        preferences(context).edit().putString("providers",lines.trim()).apply()
    }
    private fun proxy(context:Context,url:String):Proxy? {
        if(!URI(url).host.orEmpty().endsWith(".onion",true))return null
        val settings=context.getSharedPreferences("video_options",Context.MODE_PRIVATE)
        if(!settings.getBoolean("tor_proxy",false))return null
        return Proxy(Proxy.Type.SOCKS,InetSocketAddress.createUnresolved(
            "127.0.0.1",settings.getInt("tor_port",9050).coerceIn(1,65535)))
    }
    // Search is interactive. A 25-second per-source socket timeout with
    // eight workers meant the first configured sites consumed the entire
    // global 38-second budget and all later owner-approved sources NEVER
    // got an attempt. Short source-local connect/read deadlines preserve
    // a multi-site result set while long downloads remain unaffected.
    internal const val SEARCH_SOURCE_TIMEOUT_MS=8_500

    private fun connection(context:Context,url:String):org.jsoup.Connection {
        require(SearchRanking.validUrl(url)){"Invalid search source address"}
        val host=URI(url).host.orEmpty().lowercase()
        val route=proxy(context,url)
        require(!host.endsWith(".onion")||route!=null){
            "Enable a running local SOCKS5/Tor proxy for .onion search sources"
        }
        val call=Jsoup.connect(url).timeout(SEARCH_SOURCE_TIMEOUT_MS)
            .maxBodySize(DiscoveryPageBody.PROVIDER+1)
            .followRedirects(true).userAgent("Mozilla/5.0 (Linux; Android 16; Mobile)")
        // Do not silently fall back to an unproxied request when the proxy is enabled.
        if(route!=null)call.proxy(route)
        return call
    }

    private fun htmlDocument(context:Context,url:String):Document =
        DiscoveryPageBody.checked(connection(context,url).execute(),DiscoveryPageBody.PROVIDER).parse()

    internal fun peerTubePage(context:Context,query:String,page:Int):JSONObject{
        val response=connection(context,PeerTubeResultPolicy.peerTubeSearchUrl(query,page))
            .followRedirects(false).ignoreContentType(true).timeout(18_000).maxBodySize(2_500_001).execute()
        return JSONObject(DiscoveryPageBody.checked(response,2_500_000).body())
    }
    internal fun federatedIndexUrl(base:String,keyword:String,page:Int):String {
        require(page>=0){"Negative search page"}
        val escaped=URLEncoder.encode(keyword,"UTF-8")
        return base.trimEnd('/')+
            "/search?q=$escaped&format=json&categories=videos,general&pageno="+
            (page.toLong()+1L)
    }
    private fun index(context:Context,provider:SearchProvider,keyword:String,
                      page:Int=0):List<RankedHit> {
        val address=federatedIndexUrl(provider.url,keyword,page)
        val response=connection(context,address).ignoreContentType(true).execute()
        val found=JSONObject(DiscoveryPageBody.checked(response,DiscoveryPageBody.PROVIDER).body()).optJSONArray("results")
            ?:error("Search index did not return JSON results")
        val results=ArrayList<RankedHit>()
        for(i in 0 until minOf(found.length(),250)){
            val row=found.optJSONObject(i)?:continue
            val url=row.optString("url")
            if(!eligibleDiscoveryUrl(url) ||
                !SearchRanking.isDiscoverablePage(url))continue
            val title=row.optString("title",url).take(220)
            val snippet=row.optString("content").take(500)
            val thumbnail=sequenceOf("thumbnail","img_src","thumbnail_src")
                .map{row.optString(it)}.firstOrNull{SearchRanking.validUrl(it)}
            val videoEvidence=row.optString("category").equals("videos",true) ||
                row.optString("template").equals("videos.html",true)
            results.add(RankedHit(title,url,provider.label,snippet,
                thumbnail=thumbnail,videoEvidence=videoEvidence))
        }
        return results
    }
    /** Hanime's search catalog is JSON, not a regular HTML list. */
    internal fun parseHanimeSearch(payload:String):List<RankedHit>{
        val response=JSONObject(payload)
        val value=response.opt("hits")
        val hits=when(value){
            is org.json.JSONArray -> value
            is String -> org.json.JSONArray(value)
            else -> org.json.JSONArray()
        }
        val found=ArrayList<RankedHit>()
        for(i in 0 until minOf(hits.length(),200)){
            val row=hits.optJSONObject(i)?:continue
            val slug=row.optString("slug").trim()
            val name=row.optString("name").ifBlank{row.optString("title")}.trim()
            if(!slug.matches(Regex("[a-zA-Z0-9_-]{3,150}"))||name.isBlank())continue
            found.add(RankedHit(name,"https://hanime.tv/hentai-videos/$slug",
                "Hanime","",thumbnail=row.optString("cover_url").takeIf{it.startsWith("https://")}))
        }
        return found
    }
    private fun hanimeApi(context:Context,keyword:String):List<RankedHit>{
        val request=JSONObject().apply{
            put("search_text",keyword)
            put("blacklist",org.json.JSONArray())
            put("brands",org.json.JSONArray())
            put("order_by","created_at_unix")
            put("ordering","desc")
            put("page",0)
            put("tags",org.json.JSONArray())
            put("tags_mode","AND")
        }
        val response=connection(context,"https://search.htv-services.com/")
            .ignoreContentType(true)
            .header("Content-Type","application/json;charset=UTF-8")
            .requestBody(request.toString())
            .method(org.jsoup.Connection.Method.POST)
            .execute()
        return parseHanimeSearch(DiscoveryPageBody.checked(response,DiscoveryPageBody.PROVIDER).body())
    }
    private fun sukebeiRss(context:Context,url:String):List<RankedHit>{
        val doc=connection(context,url).ignoreContentType(true).execute()
        DiscoveryPageBody.checked(doc,DiscoveryPageBody.PROVIDER)
        val xml=Jsoup.parse(doc.body(),url,org.jsoup.parser.Parser.xmlParser())
        return xml.select("item").take(200).mapNotNull { item->
            val title=item.selectFirst("title")?.text()?.trim().orEmpty()
            val guid=item.selectFirst("guid")?.text()?.trim().orEmpty()
            val link=item.selectFirst("link")?.text()?.trim().orEmpty()
            val detail=when{
                SearchRanking.isIndexPage(guid)->guid
                SearchRanking.isIndexPage(link)->link
                else->null
            }
            if(title.isBlank()||detail==null)null else RankedHit(
                title,detail,"Sukebei",item.selectFirst("description")?.text().orEmpty())
        }
    }
    /** Discover an actual GET search form on an approved source; never invent
     * a /search URL, redirect to a search-engine page, or send a keyword elsewhere. */
    internal fun searchFormUrl(html:String,base:String,keyword:String):String?{
        val origin=runCatching{URI(base)}.getOrNull()?:return null
        val doc=Jsoup.parse(html,base)
        val inputs="input[name=s],input[name=q],input[name=query],"+
            "input[name=search],input[name=keyword],input[name=k],"+
            "input[name=searchword],input[name=wd]"
        for(form in doc.select("form")){
            if(form.attr("method").isNotBlank() &&
                !form.attr("method").equals("get",true))continue
            val input=form.selectFirst(inputs)?:continue
            val action=form.attr("action").ifBlank{base}
            val url=runCatching{origin.resolve(action)}.getOrNull()?:continue
            if(url.scheme!="https" || url.host?.lowercase()!=origin.host?.lowercase())
                continue
            val params=ArrayList<String>()
            for(field in form.select("input[name]").take(30)){
                val name=field.attr("name")
                if(!name.matches(Regex("[a-zA-Z0-9_-]{1,40}")))continue
                if(field.attr("type").equals("submit",true) ||
                    field.attr("type").equals("password",true) ||
                    field.attr("type").equals("file",true))continue
                val value=if(field===input)keyword else field.attr("value")
                if(field===input || value.isNotBlank())params+=
                    URLEncoder.encode(name,"UTF-8")+"="+URLEncoder.encode(value,"UTF-8")
            }
            if(params.isEmpty())continue
            return url.toString()+(if(url.rawQuery.isNullOrBlank())"?" else "&")+
                params.joinToString("&")
        }
        return null
    }

    private fun html(context:Context,provider:SearchProvider,keyword:String,
                     area:VideoSearchArea):List<RankedHit> {
        val encoded=URLEncoder.encode(keyword,"UTF-8")
        val url=provider.url.replace("{query}",encoded).replace("{name}",encoded)
        if(!provider.url.contains("{query}") && !provider.url.contains("{name}")){
            val page=htmlDocument(context,url)
            val searchUrl=searchFormUrl(page.outerHtml(),page.location(),keyword)
                ?:error("No searchable GET form on this source; site-specific adapter needed")
            val results=htmlDocument(context,searchUrl)
            return htmlPageHits(results,searchUrl,provider,keyword,area)
        }
        if(area==VideoSearchArea.HENTAI && provider.label=="Hanime"){
            val direct=runCatching{hanimeApi(context,keyword)}
            if(direct.isSuccess && direct.getOrDefault(emptyList()).isNotEmpty())
                return direct.getOrThrow()
            // Older integrations use an API host that may no longer resolve.
            // Try the actual website HTML before declaring this source unavailable.
            val fallback="https://hanime.tv/search?query="+encoded
            val page=runCatching{htmlDocument(context,fallback)}
            if(page.isFailure)
                throw IllegalStateException("Hanime API and HTML search unavailable: "+
                    (page.exceptionOrNull()?.message?:direct.exceptionOrNull()?.message))
            return htmlPageHits(page.getOrThrow(),fallback,provider,keyword,area)
        }
        if(area==VideoSearchArea.PIRACY_DARKWEB && provider.label=="Sukebei")
            return sukebeiRss(context,url)
        val doc=htmlDocument(context,url)
        return htmlPageHits(doc,url,provider,keyword,area)
    }
    internal fun htmlPageHits(doc:Document,url:String,provider:SearchProvider,
        keyword:String,area:VideoSearchArea):List<RankedHit>{
        val found=ArrayList<RankedHit>()
        val selectors=".cat-card a[href], li.pcVideoListItem a[href], .videoBox a[href], "+
            ".thumb-block a[href], [class*=video-thumb] a[href], "+
            "[class*=video-card] a[href], [class*=thumb] a[href], "+
            "[class*=video] a[href], article a[href], "+
            "table.torrent-list a[href], .coll-1 a[href], tr a[href], a[href]"
        for(node in doc.select(selectors).take(5000)){
            if(node.closest("header,footer,nav,aside,.menu,.sidebar,.navigation")!=null)continue
            val absolute=runCatching{
                URI(doc.location()).resolve(node.attr("href")).toString()
            }.getOrNull()?:continue
            val indexedTorrent=area==VideoSearchArea.PIRACY_DARKWEB &&
                SearchRanking.isIndexPage(absolute)
            // Owner-supplied websites may publish relevant video DETAIL
            // pages without /video/ in their URL. The old "Custom site"
            // search dropped them before checking the selected card.
            // This exception is scoped ONLY to an explicit custom site,
            // not to all anchors on every configured provider.
            val customArticle=provider.label=="Custom site" &&
                SearchRanking.isDiscoverablePage(absolute) &&
                node.closest("article,.video-item,.video-card,.videoBox,"+
                    ".thumb-block,.post-card,li.pcVideoListItem,main")!=null
            if(!eligibleDiscoveryUrl(absolute)||RegistrationMedia.pictureResult(absolute) ||
                !(SearchRanking.isVideoUrl(absolute) || indexedTorrent ||
                    customArticle))continue
            val resultHost=runCatching{URI(absolute).host.orEmpty().removePrefix("www.")}.getOrDefault("")
            val searchHost=URI(url).host.orEmpty().removePrefix("www.")
            if(resultHost!=searchHost && !resultHost.endsWith("."+searchHost))continue
            val container=node.closest(
                ".cat-card, li.pcVideoListItem, .videoBox, .thumb-block, "+
                "[class*=video-thumb], [class*=video-card], article, "+
                "[class*=thumb], [class*=video]")
            val image=(node.selectFirst("img")?:container?.selectFirst("img"))
            val description=container?.text().orEmpty().take(500)
            val titles=listOf(
                container?.selectFirst(".cat-title,h3,h2,[class*=title]")?.text().orEmpty(),
                node.attr("title"),node.attr("aria-label"),
                image?.attr("alt").orEmpty(),node.text(),
                container?.attr("title").orEmpty()
            ).map{it.trim().take(220)}.filter{it.length>=5}
            val title=titles.maxByOrNull{
                SearchRanking.relevance(keyword,it,description)
            }?:continue
            if(SearchRanking.relevance(keyword,title,description)==0)continue
            val thumb=image?.let{img->
                listOf("data-thumb","data-thumb_url","data-preview",
                    "data-original","data-src","data-lazy-src","src")
                    .map{img.attr(it)}.firstOrNull{it.startsWith("http")||
                        it.startsWith("//")||it.startsWith("/")}
                    ?.let{runCatching{URI(doc.location()).resolve(it).toString()}.getOrNull()}
            }?.takeIf{SearchRanking.validUrl(it)}
            found.add(RankedHit(title,absolute,provider.label,description,
                thumbnail=thumb))
            if(found.size>=500)break
        }
        return found
    }
    /** Recover selected Bing organic publisher URLs, never index tracking URLs. */
    internal fun organicPublisherDestination(raw:String,label:String):String? {
        if(label!="Bing Web")return null
        val destination=unwrapOrganicLink(raw)?:return null
        val uri=runCatching{URI(destination)}.getOrNull()?:return null
        // A video discovery card links to the whole selection. Do not
        // remove a seek fragment or broaden configured publisher policy.
        if(uri.scheme!="https"||uri.host.isNullOrBlank()||uri.userInfo!=null||uri.port!=-1||uri.rawFragment!=null)return null
        val host=uri.host.lowercase(Locale.ROOT).trimEnd('.').removePrefix("www.")
        if(host=="bing.com"||host.endsWith(".bing.com")||host=="yahoo.com"||host.endsWith(".yahoo.com")||
            host in setOf("google.com","duckduckgo.com","brave.com"))return null
        return destination.takeIf{eligibleDiscoveryUrl(it)&&SearchRanking.isDiscoverablePage(it)}
    }

    /** Broad public video results are publisher candidates, not proof of a
     * playable original. Share the public organic heading boundary, then
     * require real markup rather than a generic metadata duration label. */
    internal fun parseWebIndex(html:String,base:String,label:String):List<RankedHit> =
        parseWebDocument(Jsoup.parse(html,base),base,label)

    private fun parseWebDocument(doc:Document,base:String,label:String):List<RankedHit>{
        if(label!="Bing Web")return emptyList()
        val hits=ArrayList<RankedHit>()
        for(card in organicCards(doc,120)){
            val (url,caption)=organicHeadline(card){literal->
                resolveLiteral(base,literal)?.let{organicPublisherDestination(it,label)}
            }?:continue
            val title=caption.trim().take(220)
            if(title.isBlank()||title.any{it.isISOControl()})continue
            val snippet=organicSnippet(card)
            val video=card.select("[itemtype],video[src],video[poster]").firstOrNull{node->
                ownCardPart(card,node)&&(node.tagName()=="video"||node.attr("itemtype").split(Regex("\\s+")).any{
                    it.equals("https://schema.org/VideoObject",true)||it.equals("http://schema.org/VideoObject",true)
                })
            }
            if(title.length<3&&!IndexedMediaQuality.visibleVideoTitle(title,url,video!=null))continue
            val poster=video?.let{node->
                sequenceOf(node.attr("poster"),node.select("[itemprop=thumbnailUrl]").firstOrNull{ownCardPart(card,it)}
                    ?.attr("content").orEmpty(),card.select("img[src]").firstOrNull{ownCardPart(card,it)}?.attr("src").orEmpty())
                    .filter{it.isNotBlank()}.mapNotNull{resolveLiteral(base,it)}.firstOrNull{SearchRanking.validUrl(it)}
            }
            hits+=RankedHit(title,url,label,snippet,thumbnail=poster,videoEvidence=video!=null)
        }
        return hits.distinctBy{SearchRanking.discoveryKey(it.url)}
    }
    /** Bing can answer HTTP 200 with a JS shell instead of organic links.
     * Its public first-party RSS response supplies real publisher links
     * without scraping unrelated site navigation. RSS is first-page ONLY:
     * do not mislabel identical items as a later search page.
     */
    internal fun parseBingRss(xml:String):List<RankedHit>{
        if(xml.length !in 80..3_000_000)return emptyList()
        val doc=Jsoup.parse(xml,"https://www.bing.com/",
            org.jsoup.parser.Parser.xmlParser())
        if(doc.selectFirst("rss > channel")==null)return emptyList()
        val found=LinkedHashMap<String,RankedHit>()
        for(item in doc.select("rss > channel > item").take(60)){
            val title=item.selectFirst("title")?.text()?.trim()?.take(220)
                ?.takeIf{it.isNotBlank()&&it.none(Char::isISOControl)}?:continue
            val link=item.selectFirst("link")?.text()?.trim().orEmpty()
            val url=organicPublisherDestination(link,"Bing Web")?:continue
            if(title.length<3&&!IndexedMediaQuality.visibleVideoTitle(title,url,false))continue
            val description=item.selectFirst("description")?.text().orEmpty()
                .take(400)
            found.putIfAbsent(SearchRanking.discoveryKey(url),
                RankedHit(title,url,"Bing Web",description))
        }
        return found.values.toList()
    }

    /** General public webpages are a separate search scope, not video discovery.
     * No registered-site allowlist, download suffix, account or local index is sent. */
    internal fun generalWebIndexUrl(query:String,page:Int):String {
        require(page>=0)
        return generalWebAddress(query,page.toLong()*30L+1L)
    }

    private fun generalWebAddress(query:String,first:Long):String {
        require(AsterionSearchHub.publicWebQuery(query.trim())&&first>0L)
        return "https://www.bing.com/search?q="+URLEncoder.encode(query.trim(),"UTF-8")+
            "&adlt=off&count=30&first="+first
    }

    /** Decode a first-party public result wrapper once, never follow it. */
    private fun unwrapOrganicLink(raw:String):String? {
        val outer=runCatching{URI(raw)}.getOrNull()?:return null
        val host=outer.host.orEmpty().lowercase(Locale.ROOT)
        return if(host=="bing.com"||host=="www.bing.com"){
            if(outer.scheme!="https"||outer.rawPath!="/ck/a"||outer.userInfo!=null||
                outer.port!=-1||outer.rawFragment!=null)return null
            val token=runCatching {
                val u=outer.rawQuery.orEmpty().split('&').filter{
                    java.net.URLDecoder.decode(it.substringBefore('='),"UTF-8")=="u"
                }.single()
                // The index may escape Base64URL padding in its HTML links.
                // Decode exactly one layer; never follow the wrapper itself.
                java.net.URLDecoder.decode(u.substringAfter('=',""),"UTF-8")
            }.getOrNull()?:return null
            if(!token.startsWith("a1")||token.length !in 14..4000||
                !token.drop(2).matches(Regex("[A-Za-z0-9_-]+={0,2}")))return null
            runCatching{
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(
                    Base64.getUrlDecoder().decode(token.drop(2)))).toString()
            }.getOrNull()?:return null
        }else raw
    }

    /** Organic links only; allow publisher home pages as well as articles. */
    internal fun generalPublisherUrl(raw:String):String? {
        val candidate=unwrapOrganicLink(raw)?:return null
        val uri=runCatching{URI(candidate)}.getOrNull()?:return null
        val domain=uri.host.orEmpty().lowercase(Locale.ROOT).trimEnd('.').removePrefix("www.")
        if(uri.scheme!="https"||uri.userInfo!=null||uri.port!=-1||
            !domain.contains('.')||domain.endsWith(".onion")||
            domain.endsWith(".local")||domain.endsWith(".localhost")||
            domain.endsWith(".internal")||domain.endsWith(".home.arpa")||
            domain.matches(Regex("[0-9.]+"))||
            domain in setOf("bing.com","google.com","duckduckgo.com","yahoo.com","brave.com")||
            (domain.endsWith(".bing.com")||domain.endsWith(".brave.com"))||!SearchRanking.validUrl(candidate))return null
        // The general index discovers public publisher pages, not enabled
        // entries. Legacy provider retirement remains authoritative for
        // automatic registration and retired dedicated workers; it cannot
        // erase a valid public search result or an explicitly chosen work.
        return candidate
    }

    internal fun parseGeneralWeb(html:String,base:String,rss:Boolean=false):List<RankedHit>{
        val doc=if(rss)Jsoup.parse(html,base,org.jsoup.parser.Parser.xmlParser()) else Jsoup.parse(html,base)
        return organicLinks(doc,base,rss)
    }

    // Public webpages are not download candidates. Their exact destination
    // is their identity: www and a bare host may differ, a slash may select
    // a separate resource, and a publisher may interpret query order.
    // URLs here were already checked, with any tracker wrapper unwrapped.
    internal fun publicPageKey(url:String):String=url

    private fun sponsored(node:Element)=node.hasClass("b_ad")||node.hasClass("b_sponsored")
    private fun organicCards(doc:Document,limit:Int)=doc.select(PUBLIC_ORGANIC).asSequence()
        .filterNot{card->sponsored(card)||card.parents().any(::sponsored)}.take(limit)
    private fun ownCardPart(card:Element,node:Element)=!sponsored(node)&&
        (node===card||!node.hasClass("b_algo"))&&
        node.parents().takeWhile{it!==card}.none{it.hasClass("b_algo")||sponsored(it)}
    private fun organicText(node:Element):String=node.clone().apply{
        select(".b_ad,.b_sponsored,.b_algo,[hidden],[aria-hidden=true]").remove()
    }.text()
    private fun organicSnippet(card:Element):String=
        card.select(".b_caption p,.compText").firstOrNull{ownCardPart(card,it)}
            ?.let(::organicText).orEmpty().take(400)
    private fun resolveLiteral(base:String,raw:String):String? =
        runCatching{URI(base).resolve(URI(raw)).toString()}.getOrNull()

    /** A title and its icon/accessibility link may use the same selected
     * publisher address, including one through an index wrapper. Compare
     * validated exact destinations, never canonical host/path/query aliases
     * and never nearby links belonging to a different result or ad. */
    private fun organicHeadline(card:Element,destination:(String)->String?):Pair<String,String>?{
        val candidates=linkedMapOf<String,String>()
        for(heading in card.select("h2")){
            if(!ownCardPart(card,heading))continue
            val inside=heading.select("a[href]").filter{ownCardPart(card,it)}
            val wrapper=heading.parents().takeWhile{it!==card}
                .firstOrNull{it.tagName()=="a"&&it.hasAttr("href")}
            val links=inside+listOfNotNull(wrapper)
            if(links.isEmpty())continue
            val title=organicText(if(wrapper!=null||inside.size>1)heading else inside.single())
            if(title.isBlank())continue
            val selected=links.map{link->
                val literal=link.attr("href").trim().takeIf{it.isNotEmpty()}?:return null
                destination(literal)?:return null
            }.distinct().singleOrNull()?:return null
            candidates.putIfAbsent(selected,title)
        }
        return candidates.entries.singleOrNull()?.let{it.key to it.value}
    }

    private fun organicLinks(doc:Document,base:String,rss:Boolean):List<RankedHit>{
        val hits=linkedMapOf<String,RankedHit>()
        val candidates=if(rss)doc.select("rss > channel > item").asSequence().take(60) else organicCards(doc,60)
        for(node in candidates){
            // Resolve the literal attribute: Jsoup normalization can
            // discard user-info before publisher validation.
            fun destination(raw:String)=raw.takeIf{it.isNotEmpty()}?.let{resolveLiteral(base,it)}?.let(::generalPublisherUrl)
            val (url,caption)=if(rss){
                val link=node.selectFirst("link")?:continue
                val selected=destination(link.text().trim())?:continue
                selected to node.selectFirst("title")?.text().orEmpty()
            }else organicHeadline(node,::destination)?:continue
            val title=caption.trim().take(220)
            if(title.isBlank()||title.any{it.isISOControl()})continue
            val snippet=if(rss)node.selectFirst("description")?.text().orEmpty().take(400) else organicSnippet(node)
            hits.putIfAbsent(publicPageKey(url),RankedHit(title,url,"Public web index",snippet))
        }
        return hits.values.toList()
    }

    private const val PUBLIC_ORGANIC="li.b_algo, #b_results .b_algo"
    private const val PUBLIC_CHALLENGE=
        "#b_captcha, #captcha, #challenge-form, form[action*=captcha], input[name=captcha]"
    private const val PUBLIC_NO_MATCH="#b_results > .b_no, #b_results > .b_noResults"

    /** A shell or a hidden empty-state template does not prove a terminal
     * search. A visible empty notice must not conflict with cards or paging. */
    private fun confirmedOrganicEmpty(doc:Document,step:SearchIndexStep):Boolean{
        fun hidden(element:Element)=element.hasAttr("hidden")||
            element.attr("aria-hidden").equals("true",true)||sponsored(element)
        return step.finished&&doc.selectFirst(PUBLIC_ORGANIC)==null&&doc.select(PUBLIC_NO_MATCH).any{
            !hidden(it)&&it.parents().none(::hidden)&&organicText(it).isNotBlank()
        }
    }

    internal data class GeneralWebPage(val hits:List<RankedHit>,val nextFirst:Long?,
                                       val incomplete:Boolean=false,val noMatch:Boolean=false,
                                       val provider:String="bing"){
        init { require(!noMatch||(hits.isEmpty()&&nextFirst==null&&!incomplete)) }
    }

    /** A public index can serve fewer rows than requested. Stepping by the
     * requested count skips actual results. Read only the validated ordinal;
     * never follow opaque attributes or send the query to a linked host. */
    internal fun publicWebPage(html:String,query:String,first:Long):GeneralWebPage{
        val base=generalWebAddress(query,first)
        val doc=Jsoup.parse(html,base)
        if(doc.selectFirst(PUBLIC_CHALLENGE)!=null)throw PublicWebFailure(PublicWebProblem.ACCESS)
        val hits=organicLinks(doc,base,false)
        // A regular results page may carry an unused account dialog.
        // On an otherwise empty response, don't try RSS past a sign-in form.
        if(hits.isEmpty()&&doc.selectFirst("input[type=password]")!=null)
            throw PublicWebFailure(PublicWebProblem.SIGN_IN)
        val step=indexStep(doc,base,query,first,30,PUBLIC_ORGANIC)
        // A 200 response, absent cards or a provider shell is not evidence
        // of a successful zero-result search. Require the index's empty state.
        val noMatch=hits.isEmpty()&&confirmedOrganicEmpty(doc,step)
        return GeneralWebPage(hits,step.next,step.incomplete,noMatch)
    }

    private fun indexStep(doc:Document,base:String,query:String,first:Long,window:Int,
                          organicSelector:String="li.b_algo"):SearchIndexStep{
        fun offset(href:String):Long?=runCatching{
            val link=if(href.startsWith('?'))URI(base.substringBefore('?')+href) else URI(base).resolve(URI(href))
            if(link.scheme!="https"||link.host?.lowercase(Locale.ROOT) !in setOf("www.bing.com","bing.com")||
                link.port!=-1||link.rawUserInfo!=null||link.rawPath!="/search"||link.rawFragment!=null)return@runCatching null
            fun decode(value:String)=java.net.URLDecoder.decode(value,"UTF-8")
            val args=link.rawQuery.orEmpty().split('&').groupBy(
                {decode(it.substringBefore('=')).lowercase(Locale.ROOT)},{decode(it.substringAfter('=',""))})
            if(args["q"]?.singleOrNull()!=query.trim())return@runCatching null
            val start=args["first"]?.singleOrNull()?.toLongOrNull()?:return@runCatching null
            start.takeIf{it>first&&it-first<=window.toLong()}
        }.getOrNull()
        val next=doc.select("a.sb_pagN, .b_pag a[rel~=next], link[rel~=next]")
            .filterNot{it.hasAttr("disabled")||it.attr("aria-disabled").equals("true",true)}
        if(next.isNotEmpty()){
            val ordinal=next.map{offset(it.attr("href"))}.distinct().singleOrNull()
            return SearchIndexStep(first,ordinal,ordinal==null)
        }
        val current=doc.selectFirst(".b_pag [aria-current=page],.b_pag .sb_pagS")?.text()?.trim()?.toLongOrNull()
            ?:if(first==1L)1L else null
        val numbered=doc.select(".b_pag a[href]").mapNotNull{node->
            node.text().trim().toLongOrNull()?.let{it to node.attr("href")}
        }
        val later=numbered.filter{current==null||it.first>current}
        val following=later.filter{current!=null&&it.first-current==1L}.map{offset(it.second)}.distinct().singleOrNull()
        return SearchIndexStep(first,following,following==null&&(later.isNotEmpty()||doc.select(organicSelector).size>=window))
    }

    /** The only alternate representation is the same public index's first
     * page RSS. An access/transport error, challenge, or later page never
     * switches providers or repeats an earlier page as the requested one. */
    internal fun readGeneralWeb(query:String,first:Long,fetch:(String,Boolean)->String):GeneralWebPage{
        val address=generalWebAddress(query,first)
        fun checkCancelled(){
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Public web search stopped")
        }
        checkCancelled()
        val results=publicWebPage(fetch(address,false),query,first)
        checkCancelled()
        if(results.noMatch||results.hits.isNotEmpty()||results.nextFirst!=null)return results
        if(first!=1L)throw PublicWebFailure(PublicWebProblem.UNREADABLE_NEXT)
        val rss=parseGeneralWeb(fetch(address+"&format=rss",true),address,true)
        checkCancelled()
        if(rss.isEmpty())throw PublicWebFailure(PublicWebProblem.UNREADABLE_FIRST)
        return GeneralWebPage(rss,null,incomplete=true)
    }

    private fun bingGeneralWeb(context:Context,query:String,first:Long):GeneralWebPage =
        readGeneralWeb(query,first){ address,rss->
            // The body is bounded and parsed only as the known HTML or RSS
            // shape. Some valid feeds are labelled application/octet-stream;
            // the declared MIME is not authority to execute or open any file.
            val response=connection(context,address).followRedirects(false).ignoreHttpErrors(true)
                .ignoreContentType(true)
                .header("Accept",if(rss)"application/rss+xml, application/xml;q=0.9, text/xml;q=0.8"
                    else "text/html, application/xhtml+xml;q=0.9")
                .maxBodySize(DiscoveryPageBody.INDEX+1).timeout(if(rss)10_000 else 12_000).execute()
            val status=response.statusCode()
            if(status!=200)throw PublicWebFailure(when(status){
                401->PublicWebProblem.SIGN_IN
                403->PublicWebProblem.ACCESS
                429->PublicWebProblem.RATE_LIMIT
                else->PublicWebProblem.HTTP
            })
            if(!DiscoveryPageBody.complete(status,response.header("Content-Range"),
                response.header("Content-Length"),response.header("Content-Encoding"),
                response.bodyAsBytes().size,DiscoveryPageBody.INDEX))
                throw PublicWebFailure(PublicWebProblem.INCOMPLETE_RESPONSE)
            response.body()
        }

    private fun braveGeneralWeb(query:String,first:Long):GeneralWebPage {
        require(AsterionSearchHub.publicWebQuery(query))
        val response=Jsoup.connect(PublicBraveSearch.address(query,first))
            .userAgent("Asterion Nexus").header("Accept","text/html, application/xhtml+xml")
            // The provider's documented anonymous display preference. No
            // sign-in, age verification or publisher gate is circumvented.
            .cookie("safesearch","off")
            .followRedirects(false).ignoreHttpErrors(true).ignoreContentType(true)
            .maxBodySize(DiscoveryPageBody.INDEX+1).timeout(9000).execute()
        val status=response.statusCode()
        if(status!=200)throw PublicWebFailure(when(status){
            401->PublicWebProblem.SIGN_IN
            403->PublicWebProblem.ACCESS
            429->PublicWebProblem.RATE_LIMIT
            else->PublicWebProblem.HTTP
        })
        if(!DiscoveryPageBody.complete(status,response.header("Content-Range"),
                response.header("Content-Length"),response.header("Content-Encoding"),
                response.bodyAsBytes().size,DiscoveryPageBody.INDEX))
            throw PublicWebFailure(PublicWebProblem.INCOMPLETE_RESPONSE)
        val page=PublicBraveSearch.parse(response.body(),query,first,::generalPublisherUrl)
        return GeneralWebPage(page.hits.map{RankedHit(it.title,it.url,"Brave Web",it.snippet)},
            page.next,provider="brave")
    }

    /** The independent index is admitted only after the first Bing page
     * is genuinely unreadable. Never switch past an access challenge,
     * rate limit or a failed continuation, and never replay earlier pages. */
    internal fun generalWeb(context:Context,query:String,first:Long,provider:String="bing"):GeneralWebPage {
        require(provider in setOf("bing","brave"))
        if(provider=="brave")return braveGeneralWeb(query,first)
        return try{bingGeneralWeb(context,query,first)}
        catch(failure:PublicWebFailure){
            if(first!=1L||failure.problem!=PublicWebProblem.UNREADABLE_FIRST||Thread.currentThread().isInterrupted)
                throw failure
            braveGeneralWeb(query,first)
        }
    }

    internal fun publicWebBrowserDestination(raw:String,source:String):String?=
        generalPublisherUrl(raw)?:if(source=="Brave Web")PublicBraveSearch.browserClick(raw) else null

    /** Bing organic web index, paged and never mistaken for original media. */
    internal fun webIndexUrl(keyword:String,area:VideoSearchArea,page:Int):String{
        require(page>=0){"Negative search page"}
        return webIndexAddress(keyword,area,page.toLong()*50L+1L)
    }
    private fun webQuery(keyword:String,area:VideoSearchArea):String=
        keyword.trim()+when(area){
            VideoSearchArea.HENTAI->" hentai animation video"
            VideoSearchArea.PORN->" adult video"
            VideoSearchArea.PIRACY_DARKWEB->" torrent download"
            VideoSearchArea.GENERAL->" video"
        }
    private fun webIndexAddress(keyword:String,area:VideoSearchArea,first:Long):String{
        require(first>=1L)
        return "https://www.bing.com/search?q="+URLEncoder.encode(webQuery(keyword,area),"UTF-8")+
            "&adlt=off&count=50&first="+first
    }
    internal data class WebIndexPage(val hits:List<RankedHit>,val paged:Boolean,val step:SearchIndexStep?=null,
                                    val noMatch:Boolean=false){
        init { require(!noMatch||(hits.isEmpty()&&!paged&&step?.finished==true)) }
    }
    internal fun videoIndexPage(html:String,keyword:String,area:VideoSearchArea,first:Long):WebIndexPage{
        val address=webIndexAddress(keyword,area,first)
        val doc=Jsoup.parse(html,address)
        if(doc.selectFirst(PUBLIC_CHALLENGE)!=null)throw PublicWebFailure(PublicWebProblem.ACCESS)
        val hits=parseWebDocument(doc,address,"Bing Web")
        if(hits.isEmpty()&&doc.selectFirst("input[type=password]")!=null)
            throw PublicWebFailure(PublicWebProblem.SIGN_IN)
        val step=indexStep(doc,address,webQuery(keyword,area),first,50,PUBLIC_ORGANIC)
        return WebIndexPage(hits,step.next!=null,step,hits.isEmpty()&&confirmedOrganicEmpty(doc,step))
    }

    internal fun readVideoWeb(keyword:String,area:VideoSearchArea,first:Long,
                              fetch:(String,Boolean)->String):WebIndexPage{
        val url=webIndexAddress(keyword,area,first)
        fun checkCancelled(){
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Public video search stopped")
        }
        checkCancelled()
        val result=videoIndexPage(fetch(url,false),keyword,area,first)
        checkCancelled()
        if(result.noMatch||result.hits.isNotEmpty()||result.paged)return result
        // Only a first-page shell may use the same index's RSS form.
        // Do not turn a later page into first-page results or a false end.
        if(first!=1L)throw PublicWebFailure(PublicWebProblem.UNREADABLE_NEXT)
        val hits=parseBingRss(fetch(url+"&format=rss",true))
        checkCancelled()
        if(hits.isEmpty())throw PublicWebFailure(PublicWebProblem.UNREADABLE_FIRST)
        return WebIndexPage(hits,false,SearchIndexStep(first,null,true))
    }

    private fun broadWebIndex(context:Context,keyword:String,
                              area:VideoSearchArea,first:Long):WebIndexPage=
        readVideoWeb(keyword,area,first){url,rss->
            // Both representations fit the same route deadline. No redirect
            // or alternate publisher is followed by the fallback.
            val response=connection(context,url).followRedirects(false).ignoreHttpErrors(true)
                .maxBodySize(DiscoveryPageBody.INDEX+1).timeout(if(rss)10_000 else 12_000).execute()
            DiscoveryPageBody.checked(response,DiscoveryPageBody.INDEX).body()
        }

    /** Broad web indexes must start in the FIRST search batch. The old
     * task order put them after every site (many of which had no form),
     * so an interactive search regularly returned zero useful results
     * even though the independent indexes had publisher results.
     */
    internal fun <T> prioritizedTasks(
        tasks:List<Pair<String,T>>):List<Pair<String,T>> =
        tasks.sortedWith(compareBy<Pair<String,T>>{
            if(it.first=="Bing Web")0 else 1
        })

    fun searchDetailed(context:Context,keyword:String,
                       area:VideoSearchArea=VideoSearchArea.PORN,
                       indexPage:Int=0,externalOnly:Boolean=false,
                       cursor:SearchIndexCursor=SearchIndexCursor(),
                       onFound:((List<RankedHit>)->Unit)?=null):SearchOutcome {
        require(keyword.trim().isNotBlank()){"Enter a search term"}
        require(indexPage>=0){"Negative search page"}
        val registered=if(externalOnly)NexusSourceScope.registeredHosts(context) else emptySet()
        val providers=searchProviders(context,area).filterNot{provider->
            externalOnly&&provider.kind==SearchProviderKind.HTML&&
                NexusSourceScope.covered(registered,provider.url.replace("{query}","sample").replace("{name}","sample"))
        }
        data class RouteTask(val id:String,val label:String,val fetch:()->WebIndexPage)
        val tasks=ArrayList<RouteTask>()
        fun routeId(address:String):String=area.name+":"+java.util.UUID.nameUUIDFromBytes(
            address.toByteArray(Charsets.UTF_8)).toString()
        // Internet indexes are PRIMARY. Individual provider adapters are
        // optional enrichment, never an allowlist or a prerequisite for search.
        val webId=routeId("Bing Web")
        val ordinal=runCatching{cursor.first(webId,indexPage)}
        if(ordinal.isFailure||ordinal.getOrNull()!=null)
            tasks+=RouteTask(webId,"Bing Web"){
                broadWebIndex(context,keyword,area,checkNotNull(ordinal.getOrThrow()))
            }
        // An independent configured index is a paged route, not a
        // first-page-only enrichment. Direct publisher searches are unchanged.
        for(provider in providers){
            if(indexPage>0 && provider.kind!=SearchProviderKind.SEARXNG)continue
            tasks+=RouteTask(routeId(provider.kind.name+"|"+provider.url),provider.label){
                when(provider.kind){
                    SearchProviderKind.SEARXNG->WebIndexPage(index(context,provider,keyword.trim(),indexPage),true)
                    SearchProviderKind.HTML->WebIndexPage(html(context,provider,keyword.trim(),area),false)
                }
            }
        }
        if(tasks.isEmpty())return SearchOutcome(emptyList(),0,emptyList())
        val scheduled=prioritizedTasks(tasks.map{it.label to it}).map{it.second}
        val pool=java.util.concurrent.Executors.newFixedThreadPool(
            minOf(12,scheduled.size))
        val completion=java.util.concurrent.ExecutorCompletionService<
            Triple<String,WebIndexPage?,String?>>(pool)
        val collected=ArrayList<RankedHit>()
        val errors=ArrayList<String>()
        val routePages=ArrayList<SearchRoutePage>()
        var finished=0
        var successful=0
        // Future identity is kept independently of the provider display name:
        // two configured sources may share a label.
        val outstanding=linkedMapOf<java.util.concurrent.Future<Triple<String,WebIndexPage?,String?>>,RouteTask>()
        fun consume(future:java.util.concurrent.Future<Triple<String,WebIndexPage?,String?>>){
            val route=outstanding.remove(future)?:return
            val label=route.label
            finished++
            try{
                val (_,page,error)=future.get()
                if(page!=null){
                    collected.addAll(page.hits)
                    if(onFound!=null&&page.hits.isNotEmpty()){
                        val admitted=SearchRanking.deduplicateDiscovery(keyword,page.hits.filter{eligibleDiscoveryUrl(it.url)})
                        if(admitted.isNotEmpty())runCatching{onFound(admitted)}
                    }
                    successful++
                    routePages+=SearchRoutePage.observed(route.id,page.paged,page.hits.map{it.url},label).copy(index=page.step)
                    if(page.step?.incomplete==true)errors.add(label+": results retained; next position not verified")
                }
                if(error!=null)errors.add(label+": "+error)
            }catch(interrupted:InterruptedException){throw interrupted}
            catch(error:Exception){errors.add(label+": "+(error.cause?.message?:error.message?:error.javaClass.simpleName))}
        }
        try {
            for(route in scheduled){
                val future=completion.submit(java.util.concurrent.Callable {
                    try {
                        Triple(route.label,route.fetch(),null)
                    }catch(t:Exception){
                        Triple(route.label,null,
                            t.message?:t.javaClass.simpleName)
                    }
                })
                outstanding[future]=route
            }
            // Search engines and direct publishers run in parallel. Results
            // are only source-page candidates until original resolution.
            val deadline=System.nanoTime()+
                java.util.concurrent.TimeUnit.SECONDS.toNanos(26)
            while(finished<tasks.size){
                val remaining=deadline-System.nanoTime()
                if(remaining<=0L)break
                val result=completion.poll(remaining,
                    java.util.concurrent.TimeUnit.NANOSECONDS)?:break
                consume(result)
            }
            // A provider can finish at the deadline while its completion
            // notification is still queued. Keep its actual result.
            for(future in outstanding.keys.toList()){
                if(future.isDone&&!future.isCancelled)consume(future)
            }
            outstanding.forEach{(future,route)->
                errors.add(route.label+": search deadline exceeded")
                future.cancel(true)
            }
        }finally{pool.shutdownNow()}
        return SearchOutcome(
            if(area==VideoSearchArea.PIRACY_DARKWEB)
                SearchRanking.deduplicateIndex(keyword,collected.filter{
                    eligibleDiscoveryUrl(it.url)})
            else SearchRanking.deduplicateDiscovery(keyword,collected.filter{
                eligibleDiscoveryUrl(it.url)}),
            finished,errors,successful,routePages)
    }
    /** Search one explicitly supplied site, including HTML sites with unusual page URLs. */
    fun searchCustom(context:Context,keyword:String,address:String):SearchOutcome {
        require(SearchRanking.validUrl(
            address.replace("{query}","sample").replace("{name}","sample"))) {
            "Invalid user-supplied source URL"
        }
        val provider=SearchProvider(SearchProviderKind.HTML,address,"Custom site")
        return try {
            val candidates=html(context,provider,keyword,
                VideoSearchArea.PIRACY_DARKWEB)
            val verifiedIndex=SearchRanking.deduplicateIndex(keyword,candidates)
            val publicArticles=SearchRanking.deduplicateDiscovery(keyword,candidates)
            SearchOutcome((publicArticles+verifiedIndex)
                .distinctBy{SearchRanking.discoveryKey(it.url)},1,emptyList())
        }catch(t:Exception) {
            SearchOutcome(emptyList(),1,listOf(
                "Custom site: ${t.message?:t.javaClass.simpleName}"),0)
        }
    }
    /** Compatibility entry point for older UI and stored creator watch records. */
    fun search(context:Context,keyword:String):List<Pair<String,String>> =
        searchDetailed(context,keyword).hits.map{it.title to it.url}
}
