package com.azrael.pixivdumpsync

import android.content.Context
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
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

object KeywordSources {
    private const val PREFS="asterion_keyword_sources"
    // The owner explicitly rejected these publishers. Discovery across the
    // open web must not add them back, even if a search index finds them.
    // Historical download records and unrelated video adapters are unchanged.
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
            db.listWatches().filter{it.enabled}.mapNotNull{watch->
                val url=watch.address
                val host=runCatching{URI(url.replace("{query}","test"))
                    .host.orEmpty().lowercase()}.getOrDefault("")
                if(host.endsWith(".onion") && !torEnabled)null
                else runCatching{
                    SearchRanking.parseProviders(
                        "html|"+url+"|"+watch.label).first()
                }.getOrNull()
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
            host.isNotBlank() && (!host.endsWith(".onion") || torEnabled) &&
                eligibleDiscoveryUrl(provider.url.replace("{query}","sample")
                    .replace("{name}","sample"))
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

    // URI.resolve("?page=…") drops the final path segment on Android/JVM.
    // Keep the literal selected route, repeated fields and encoded slashes.
    private fun reference(base:String,raw:String):URI?=runCatching{
        val target=raw.trim()
        if(target.isEmpty()||target.startsWith('#'))return@runCatching null
        if(target.startsWith('?'))URI(base.substringBefore('#').substringBefore('?')+target)
        else URI(base).resolve(URI(target))
    }.getOrNull()
    private fun endpoint(uri:URI)=when{
        uri.port!=-1->uri.port
        uri.scheme=="https"->443
        else->80
    }

    internal fun publisherRedirect(root:String,current:String,location:String):String?{
        val target=reference(current,location)?:return null
        val source=runCatching{URI(root)}.getOrNull()?:return null
        if(target.rawFragment!=null||!eligibleDiscoveryUrl(target.toString())||
            SiteControls.key(root).isBlank()||SiteControls.key(root)!=SiteControls.key(target.toString()))return null
        val same=source.scheme==target.scheme&&endpoint(source)==endpoint(target)
        val upgrade=source.scheme=="http"&&target.scheme=="https"&&endpoint(source)==80&&endpoint(target)==443
        if(!same&&!upgrade||current.startsWith("https:")&&target.scheme!="https")return null
        return target.toString()
    }

    private fun htmlDocument(context:Context,url:String):Document{
        var current=url
        val seen=hashSetOf<String>()
        repeat(6){
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            check(seen.add(current)){"Repeated publisher redirect"}
            val response=connection(context,current).followRedirects(false).ignoreHttpErrors(true).execute()
            if(response.statusCode() in setOf(301,302,303,307,308)){
                current=checkNotNull(publisherRedirect(url,current,response.header("Location").orEmpty())){
                    "Search redirected outside the selected publisher"
                }
            }else return DiscoveryPageBody.checked(response,DiscoveryPageBody.PROVIDER).parse()
        }
        error("Too many publisher redirects")
    }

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
        if(!eligibleDiscoveryUrl(base)||origin.scheme!="https"||keyword.isBlank()||
            !AsterionSearchHub.publicDraft(keyword))return null
        val doc=Jsoup.parse(html,base)
        val names=setOf("s","q","query","search","keyword","k","searchword","wd","search_query","searchterm")
        val validName=Regex("[a-zA-Z0-9_\\[\\]-]{1,80}")
        for(form in doc.select("form")){
            if(form.attr("method").isNotBlank() &&
                !form.attr("method").equals("get",true))continue
            if(form.selectFirst("input[type=password],input[type=file]")!=null)continue
            val fields=form.select("input[name],select[name]").filterNot{
                it.hasAttr("disabled")||it.closest("fieldset[disabled]")!=null
            }
            val input=fields.singleOrNull{field->
                field.normalName()=="input"&&field.attr("type").lowercase(Locale.ROOT) in setOf("","text","search")&&
                    field.attr("name").lowercase(Locale.ROOT) in names
            }?:continue
            val termName=input.attr("name")
            val action=form.attr("action").ifBlank{base}
            val url=reference(base,action)?:continue
            if(url.scheme!="https"||url.rawUserInfo!=null||url.rawFragment!=null||
                !url.host.equals(origin.host,true)||endpoint(url)!=endpoint(origin))continue
            val params=ArrayList<String>()
            val fixed=runCatching{
                url.rawQuery.orEmpty().split('&').filter{
                    it.isNotBlank()&&!java.net.URLDecoder.decode(it.substringBefore('='),"UTF-8").equals(termName,true)
                }
            }.getOrNull()?:continue
            params.addAll(fixed)
            for(field in fields){
                val name=field.attr("name")
                if(!validName.matches(name)||field!==input&&name.equals(termName,true))continue
                val type=field.attr("type").lowercase(Locale.ROOT)
                val values=when{
                    field===input->listOf(keyword)
                    field.normalName()=="select"->{
                        val options=field.select("option").filterNot{it.hasAttr("disabled")||it.closest("optgroup[disabled]")!=null}
                        val selected=options.filter{it.hasAttr("selected")}.ifEmpty{
                            if(field.hasAttr("multiple"))emptyList() else options.take(1)
                        }
                        selected.map{if(it.hasAttr("value"))it.attr("value") else it.text()}
                    }
                    type=="hidden"->listOf(field.attr("value"))
                    type in setOf("checkbox","radio")&&field.hasAttr("checked")->
                        listOf(if(field.hasAttr("value"))field.attr("value") else "on")
                    else->emptyList()
                }
                for(value in values)params+=URLEncoder.encode(name,"UTF-8")+"="+URLEncoder.encode(value,"UTF-8")
            }
            val result=url.toString().substringBefore('?')+"?"+params.joinToString("&")
            if(result.length<=8192)return result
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
            val absolute=reference(doc.location(),node.attr("href"))?.toString()?:continue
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
            if(!eligibleDiscoveryUrl(absolute) ||
                !(SearchRanking.isVideoUrl(absolute) || indexedTorrent ||
                    customArticle))continue
            val resultHost=runCatching{URI(absolute).host.orEmpty().removePrefix("www.")}.getOrDefault("")
            val searchHost=URI(url).host.orEmpty().removePrefix("www.")
            if(resultHost!=searchHost&&!resultHost.endsWith("."+searchHost)&&
                SiteControls.key(absolute)!=SiteControls.key(url))continue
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
        val outer=runCatching{URI(raw)}.getOrNull()?:return null
        val outerHost=outer.host.orEmpty().lowercase(Locale.ROOT)
        val destination=when {
            label=="Bing Web" &&
                outerHost in setOf("bing.com","www.bing.com") -> {
                if(outer.path!="/ck/a" || outer.rawFragment!=null)return null
                val tokens=outer.rawQuery.orEmpty().split('&').filter{
                    it.startsWith("u=")
                }
                if(tokens.size!=1)return null
                val encoded=tokens.single().removePrefix("u=")
                if(!encoded.startsWith("a1") ||
                    encoded.length !in 14..4000 ||
                    !encoded.drop(2).matches(Regex("""[A-Za-z0-9_-]+={0,2}""")))
                    return null
                runCatching {
                    String(Base64.getUrlDecoder().decode(encoded.drop(2)),
                        Charsets.UTF_8)
                }.getOrNull()?:return null
            }
            else -> raw
        }
        val uri=runCatching{URI(destination)}.getOrNull()?:return null
        if(uri.scheme!="https" || uri.host.isNullOrBlank() ||
            uri.userInfo!=null || uri.port!=-1 || uri.rawFragment!=null)
            return null
        val host=uri.host.lowercase(Locale.ROOT).removePrefix("www.")
        if(host=="bing.com" || host.endsWith(".bing.com") ||
            host=="yahoo.com" || host.endsWith(".yahoo.com") ||
            host in setOf("google.com","duckduckgo.com","brave.com"))
            return null
        return destination.takeIf{
            eligibleDiscoveryUrl(it) && SearchRanking.isDiscoverablePage(it)
        }
    }

    /**
     * Broad web discovery in addition to individual adapters. These results
     * are source-page candidates, never proof that a file is downloadable.
     * Bing discovery is enriched by existing publisher search adapters.
     */
    internal fun parseWebIndex(html:String,base:String,
                               label:String):List<RankedHit> =
        parseWebDocument(Jsoup.parse(html,base),label)
    private fun parseWebDocument(doc:Document,label:String):List<RankedHit>{
        val hits=ArrayList<RankedHit>()
        if(label!="Bing Web")return emptyList()
        val entries=doc.select("li.b_algo h2 a[href]")
        for(a in entries.take(120)){
            val href=a.absUrl("href").ifBlank{a.attr("href")}
            val url=organicPublisherDestination(href,label)?:continue
            val title=a.text().trim().take(220)
            if(title.length<3)continue
            val parent=a.closest("li.b_algo")
            val snippet=parent?.selectFirst(
                ".compText,.compText p,.b_caption p")
                ?.text().orEmpty().take(400)
            val video=parent?.selectFirst("[itemtype*=VideoObject],video[src],video[poster],[itemprop=duration]")
            val poster=video?.let{node->
                sequenceOf(node.attr("poster"),node.selectFirst("[itemprop=thumbnailUrl]")?.attr("content").orEmpty(),
                    parent?.selectFirst("img[src]")?.absUrl("src").orEmpty())
                    .firstOrNull{SearchRanking.validUrl(it)}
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
                ?.takeIf{it.length>=3}?:continue
            val link=item.selectFirst("link")?.text()?.trim().orEmpty()
            val url=organicPublisherDestination(link,"Bing Web")?:continue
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
        require(AsterionSearchHub.watchable(query.trim())&&first>0L)
        return "https://www.bing.com/search?q="+URLEncoder.encode(query.trim(),"UTF-8")+
            "&adlt=strict&count=30&first="+first
    }

    /** Organic links only; allow publisher home pages as well as articles. */
    internal fun generalPublisherUrl(raw:String):String? {
        val outer=runCatching{URI(raw)}.getOrNull()?:return null
        val host=outer.host.orEmpty().lowercase(Locale.ROOT)
        val candidate=if(host=="bing.com"||host=="www.bing.com"){
            if(outer.scheme!="https"||outer.path!="/ck/a"||outer.userInfo!=null||outer.port!=-1)return null
            val tokens=outer.rawQuery.orEmpty().split('&').filter{it.startsWith("u=")}
            if(tokens.size!=1)return null
            val token=tokens.single().removePrefix("u=")
            if(!token.startsWith("a1")||token.length !in 14..4000||
                !token.drop(2).matches(Regex("[A-Za-z0-9_-]+={0,2}")))return null
            runCatching{String(Base64.getUrlDecoder().decode(token.drop(2)),Charsets.UTF_8)}.getOrNull()?:return null
        }else raw
        val uri=runCatching{URI(candidate)}.getOrNull()?:return null
        val domain=uri.host.orEmpty().lowercase(Locale.ROOT).trimEnd('.').removePrefix("www.")
        if(uri.scheme!="https"||uri.userInfo!=null||uri.port!=-1||
            !domain.contains('.')||domain.endsWith(".onion")||
            domain.endsWith(".local")||domain.endsWith(".localhost")||
            domain.endsWith(".internal")||domain.endsWith(".home.arpa")||
            domain.matches(Regex("[0-9.]+"))||
            domain in setOf("bing.com","google.com","duckduckgo.com","yahoo.com","brave.com")||
            domain.endsWith(".bing.com")||!eligibleDiscoveryUrl(candidate))return null
        return candidate
    }

    internal fun parseGeneralWeb(html:String,base:String,rss:Boolean=false):List<RankedHit>{
        val doc=if(rss)Jsoup.parse(html,base,org.jsoup.parser.Parser.xmlParser()) else Jsoup.parse(html,base)
        return organicLinks(doc,base,rss)
    }

    internal fun publicPageKey(url:String):String=SearchRanking.discoveryKey(url)

    private fun organicLinks(doc:Document,base:String,rss:Boolean):List<RankedHit>{
        val hits=linkedMapOf<String,RankedHit>()
        for(node in doc.select(if(rss)"rss > channel > item" else "li.b_algo").take(60)){
            val link=node.selectFirst(if(rss)"link" else "h2 a[href]")?:continue
            // Jsoup's URL normalization can discard user-info before
            // validation. Resolve the literal attribute using URI instead,
            // so malformed or credential-bearing destinations fail closed.
            val raw=if(rss)link.text().trim() else link.attr("href").trim()
            if(raw.isEmpty())continue
            val resolved=runCatching{URI(base).resolve(URI(raw)).toString()}.getOrNull()?:continue
            val url=generalPublisherUrl(resolved)?:continue
            val title=(if(rss)node.selectFirst("title")?.text() else link.text()).orEmpty().trim().take(220)
            if(title.length<3)continue
            val snippet=node.selectFirst(if(rss)"description" else ".b_caption p,.compText")?.text().orEmpty().take(400)
            hits.putIfAbsent(publicPageKey(url),RankedHit(title,url,"Public web index",snippet))
        }
        return hits.values.toList()
    }

    internal data class GeneralWebPage(val hits:List<RankedHit>,val nextFirst:Long?,val incomplete:Boolean=false)

    /** A public index can serve fewer rows than requested. Stepping by the
     * requested count skips actual results. Read only the validated ordinal;
     * never follow opaque attributes or send the query to a linked host. */
    internal fun publicWebPage(html:String,query:String,first:Long):GeneralWebPage{
        val base=generalWebAddress(query,first)
        val doc=Jsoup.parse(html,base)
        val hits=organicLinks(doc,base,false)
        val step=indexStep(doc,base,query,first,30)
        return GeneralWebPage(hits,step.next,step.incomplete)
    }

    private fun indexStep(doc:Document,base:String,query:String,first:Long,window:Int):SearchIndexStep{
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
        return SearchIndexStep(first,following,following==null&&(later.isNotEmpty()||doc.select("li.b_algo").size>=window))
    }

    internal fun generalWeb(context:Context,query:String,first:Long):GeneralWebPage{
        val address=generalWebAddress(query,first)
        val response=connection(context,address).followRedirects(false).ignoreHttpErrors(true)
            .maxBodySize(DiscoveryPageBody.INDEX+1).timeout(12_000).execute()
        DiscoveryPageBody.checked(response,DiscoveryPageBody.INDEX)
        val results=publicWebPage(response.body(),query,first)
        if(results.hits.isNotEmpty()||results.nextFirst!=null)return results
        check(first==1L){"No additional organic page could be read"}
        val fallback=connection(context,address+"&format=rss").followRedirects(false)
            .ignoreHttpErrors(true).maxBodySize(DiscoveryPageBody.INDEX+1).timeout(10_000).execute()
        DiscoveryPageBody.checked(fallback,DiscoveryPageBody.INDEX)
        val rss=parseGeneralWeb(fallback.body(),address,true)
        check(rss.isNotEmpty()){"No organic results could be verified from the index response"}
        return GeneralWebPage(rss,null,incomplete=true)
    }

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
            "&count=50&first="+first
    }
    internal data class WebIndexPage(val hits:List<RankedHit>,val paged:Boolean,val step:SearchIndexStep?=null)
    internal fun videoIndexPage(html:String,keyword:String,area:VideoSearchArea,first:Long):WebIndexPage{
        val address=webIndexAddress(keyword,area,first)
        val doc=Jsoup.parse(html,address)
        val step=indexStep(doc,address,webQuery(keyword,area),first,50)
        return WebIndexPage(parseWebDocument(doc,"Bing Web"),step.next!=null,step)
    }
    private fun broadWebIndex(context:Context,keyword:String,
                              area:VideoSearchArea,first:Long):WebIndexPage{
        val url=webIndexAddress(keyword,area,first)
        // Both normal and fallback requests must fit the shared route
        // deadline, rather than letting the second request always expire.
        val response=connection(context,url).followRedirects(false).ignoreHttpErrors(true)
            .maxBodySize(DiscoveryPageBody.INDEX+1).timeout(12_000).execute()
        DiscoveryPageBody.checked(response,DiscoveryPageBody.INDEX)
        val result=videoIndexPage(response.body(),keyword,area,first)
        if(result.hits.isNotEmpty()||result.paged)return result
        // Bing's HTTP 200 JavaScript shell has no result cards. Retrying
        // the first page in supported RSS format is preferable to silently
        // reporting zero web results. Explicit later pages cannot reuse
        // first-page RSS results and must surface an index-shape failure.
        check(first==1L){"No parseable organic results at position "+first}
        val rssUrl=url+"&format=rss"
        val rss=connection(context,rssUrl).followRedirects(false).ignoreHttpErrors(true)
            .maxBodySize(DiscoveryPageBody.INDEX+1).timeout(10_000).execute()
        DiscoveryPageBody.checked(rss,DiscoveryPageBody.INDEX)
        val rssHits=parseBingRss(rss.body())
        check(rssHits.isNotEmpty()){
            "Bing returned no parseable publisher links in HTML or RSS"
        }
        return WebIndexPage(rssHits,false,SearchIndexStep(first,null,true))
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
                       cursor:SearchIndexCursor=SearchIndexCursor()):SearchOutcome {
        require(keyword.trim().isNotBlank()&&AsterionSearchHub.publicDraft(keyword.trim())){"Enter search text only"}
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
        require(keyword.trim().isNotBlank()&&AsterionSearchHub.publicDraft(keyword.trim())){"Enter search text only"}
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
