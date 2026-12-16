package com.azrael.pixivdumpsync

import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import com.asterion.videoflow.VideoSiteProfiles

/** Parsing and ranking are independent of Android and never remove user query terms. */
enum class SearchProviderKind { SEARXNG, HTML }
data class SearchProvider(val kind:SearchProviderKind,val url:String,val label:String)
data class RankedHit(val title:String,val url:String,val source:String,
    val description:String="",val score:Int=0,val thumbnail:String?=null,
    val videoEvidence:Boolean=false,val sources:List<String> = listOf(source))
data class SearchOutcome(val hits:List<RankedHit>,val checked:Int,val failures:List<String>,
    val successful:Int=checked,val routePages:List<SearchRoutePage> = emptyList())

/** Record raw publisher candidates before relevance filtering or merging results.
 * An empty/repeated route is not the same as a failed route or a filtered page. */
data class SearchRoutePage(val id:String,val paged:Boolean,val count:Int,val fingerprint:String,
    val label:String=id,val index:SearchIndexStep?=null){
    companion object{
        fun observed(id:String,paged:Boolean,urls:List<String>,label:String=id):SearchRoutePage{
            val keys=urls.map(SearchRanking::discoveryKey).distinct().sorted()
            val hash=java.security.MessageDigest.getInstance("SHA-256")
                .digest(keys.joinToString("\n").toByteArray(Charsets.UTF_8))
                .joinToString(""){ "%02x".format(it) }
            return SearchRoutePage(id,paged,keys.size,hash,label)
        }
    }
}

object SearchPageCoverage{
    /** A route must have provided a new nonempty raw page. Other routes
     * returning the same page cannot end an independently advancing route.
     * Failed routes have no observation and remain separately retryable. */
    fun hasMore(history:Map<Int,List<SearchRoutePage>>,page:Int):Boolean{
        val current=history[page].orEmpty()
        return current.any{route->
            // A publisher may return an organic page containing only
            // excluded links and still offer a verified advancing ordinal.
            if(route.count==0)return@any route.paged&&route.index?.next!=null
            route.paged && route.count>0 && history.entries.none{(number,older)->
                number<page && older.any{it.id==route.id&&it.fingerprint==route.fingerprint}
            }
        }
    }
}

object SearchRanking {
    private val tracking=setOf("fbclid","gclid","mc_cid","mc_eid")
    private val referenceHosts=setOf("reverso.net","reverso.com","wiktionary.org","wikipedia.org",
        "wordreference.com","dictionary.com","linguee.com","deepl.com","thesaurus.com",
        "merriam-webster.com","britannica.com","dictionary.cambridge.org","collinsdictionary.com",
        "thefreedictionary.com","vocabulary.com","oxfordlearnersdictionaries.com")
    fun validUrl(value:String):Boolean { return try {
        val uri=URI(value.trim())
        val host=uri.host?.lowercase(Locale.ROOT)?:return false
        if(uri.scheme !in setOf("http","https") || uri.userInfo!=null)return false
        if(host=="localhost"||host.endsWith(".localhost")||host.endsWith(".local")||
            host.endsWith(".internal")||host=="0.0.0.0"||host=="::1"||
            host.startsWith("127.")||host.startsWith("10.")||
            host.startsWith("192.168.")||host.startsWith("169.254.")||
            (host.startsWith("172.")&&host.split('.').getOrNull(1)?.toIntOrNull() in 16..31))
            return false
        true
    } catch(_:Exception){false} }
    fun parseProviders(lines:String):List<SearchProvider> {
        val parsed=ArrayList<SearchProvider>()
        for(raw in lines.lineSequence()){
            val line=raw.trim()
            if(line.isEmpty()||line.startsWith("#"))continue
            val parts=line.split('|',limit=3)
            require(parts.size>=2){"Source format: searxng|URL or html|URL-containing-{query}"}
            val kind=when(parts[0].trim().lowercase(Locale.ROOT)){
                "searxng","index"->SearchProviderKind.SEARXNG
                "html","site"->SearchProviderKind.HTML
                else->throw IllegalArgumentException("Unknown source type: ${parts[0].trim()}")
            }
            val address=parts[1].trim().trimEnd('/')
            val checked=address.replace("{query}","sample").replace("{name}","sample")
            require(validUrl(checked)){"Invalid source URL: $address"}
            if(kind==SearchProviderKind.HTML)
                require("{query}" in address||"{name}" in address){
                    "HTML search URL must contain {query}"}
            val label=parts.getOrNull(2)?.trim()?.take(60)
                ?.takeIf(String::isNotBlank)?:URI(checked).host.orEmpty()
            parsed.add(SearchProvider(kind,address,label))
        }
        return parsed.distinctBy{it.kind to it.url}
    }
    fun canonicalKey(raw:String):String { return try {
        val uri=URI(raw.trim())
        val host=uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.")?:return raw.trim()
        val path=uri.rawPath.orEmpty().trimEnd('/').ifEmpty{"/"}
        // Don't rewrite the actual URL sent to the downloader. This is only a deduplication key.
        val filtered=uri.rawQuery.orEmpty().split('&').filter{it.isNotBlank()}.filterNot{
            val key=it.substringBefore('=').lowercase(Locale.ROOT)
            key.startsWith("utm_")||key in tracking
        }.sorted().joinToString("&")
        val port=uri.port.takeIf{it>=0&&!(it==443&&uri.scheme=="https")&&
            !(it==80&&uri.scheme=="http")}?.let{":$it"}.orEmpty()
        "${uri.scheme?.lowercase(Locale.ROOT)}://$host$port$path"+
            (if(filtered.isNotBlank())"?$filtered" else "")+
            (uri.rawFragment?.takeIf{it.isNotBlank()}?.let{"#$it"}.orEmpty())
    }catch(_:Exception){raw.trim()} }
    /** Display merging and page fingerprints must not collapse ordered
     * selections such as ?part=a&part=b and ?part=b&part=a. Preserve the
     * existing canonical key used by durable queue/claim identifiers. */
    internal fun discoveryKey(raw:String):String{
        val query=runCatching{URI(raw.trim()).rawQuery}.getOrNull()
        if(query!=null){
            val seen=hashSetOf<String>()
            for(pair in query.split('&')){
                val name=runCatching{URLDecoder.decode(pair.substringBefore('='),"UTF-8")}.getOrNull()
                    ?:return raw.trim()
                if(!seen.add(name))return raw.trim()
            }
        }
        return canonicalKey(raw)
    }

    /** Search results are video pages, not browser searches, profiles or categories. */
    fun isVideoUrl(url:String):Boolean {
        // Old indexed links, external search engines and generic /video/
        // heuristics must never resurrect a provider deleted by the owner.
        if(ProviderRetirement.isRetired(url)||RegistrationMedia.pictureResult(url))return false
        val uri=runCatching{URI(url)}.getOrNull()?:return false
        val path=uri.path.orEmpty().lowercase(Locale.ROOT)
        val host=uri.host.orEmpty().lowercase(Locale.ROOT)
        val query=uri.query.orEmpty().lowercase(Locale.ROOT)
        if(isIndexPage(url))return false // Torrent detail pages are not video files.
        if(isReferencePage(url))return false
        if(path.matches(Regex("(?i).*/(?:search|category|categories|tag|tags|user|users|channel|channels|playlist|playlists)(?:/.*)?$")))return false
        if(host=="hanime.tv" &&
            (path.startsWith("/hentai-videos/") || path.startsWith("/hentai/")))return true
        if(host=="hentaihaven.xxx" &&
            (path.startsWith("/watch/") || path.startsWith("/video/")))return true
        if(host=="hentai.tv" &&
            (path.startsWith("/series/")||path.startsWith("/episode/")||path.startsWith("/watch/")||
             path.startsWith("/anime/")||path.startsWith("/hentai/")))return true
        if((host=="xvideos.com" || host.endsWith(".xvideos.com")) && Regex("^/video(?:[._0-9]|/)").containsMatchIn(path))return true
        if((host=="pornhub.com" || host.endsWith(".pornhub.com")) && path=="/view_video.php")
            return query.contains("viewkey=")
        if((host=="youtube.com" || host.endsWith(".youtube.com"))&&path=="/watch")
            return query.contains("v=")
        if(host=="youtu.be")return path.length>2
        if((host=="vimeo.com" || host.endsWith(".vimeo.com"))&&Regex("^/\\d+").containsMatchIn(path))return true
        // Approved publisher-selected articles need not contain /video:
        // JAV Guru WordPress posts and JAVIDEO FC2 identifiers are valid examples.
        // Reuse the SAME exact publisher route profiles as VideoFlow; do
        // not guess slug IDs or promote ads, category pages or site cards.
        if(VideoSiteProfiles.isVideoPage(url))return true
        return Regex("(?i)(/(?:watch|watch-video|watching|video|videos|view_video|viewkey|movie|movies|shorts|reel|reels|clip|clips|scene|scenes|embed|post|posts)(?:[/_-]|$)|\\.(?:mp4|webm|m3u8|mpd)$)")
            .containsMatchIn(path)
    }
    /**
     * Internet-wide discovery is not the same as provider-supported extraction.
     * A search index may know a publisher's article even when its URL has none
     * of the known /video/ patterns. Keep such candidates for human review;
     * a later original resolver must still verify actual media bytes.
     */
    fun isReferencePage(url:String):Boolean{
        val uri=runCatching{URI(url)}.getOrNull()?:return true
        val host=uri.host.orEmpty().lowercase(Locale.ROOT)
        if(referenceHosts.any{host==it||host.endsWith("."+it)})return true
        val path=uri.path.orEmpty().lowercase(Locale.ROOT)
        return Regex("""(?:^|/)(?:dictionary|glossary|encyclopedia|encyclopaedia|definitions?|translations?)(?:/|$)""")
            .containsMatchIn(path)
    }

    /** Organic web articles are candidates, not automatically videos. A
     * publisher can use opaque article URLs if the index returned explicit
     * video evidence; standard selected episode/recording URLs also qualify.
     * Do not turn unrelated reference definitions into media by title alone. */
    fun videoDiscoveryCandidate(hit:RankedHit):Boolean{
        if(!isDiscoverablePage(hit.url)||isReferencePage(hit.url)||RegistrationMedia.pictureResult(hit.url))return false
        if(hit.videoEvidence||isVideoUrl(hit.url))return true
        val path=runCatching{URI(hit.url).path.orEmpty().lowercase(Locale.ROOT)}.getOrDefault("")
        return Regex("""(?:^|/)(?:episodes?|recordings?|players?)/[^/]+""").containsMatchIn(path) ||
            Regex("""(?i)\b(?:watch\s+(?:the\s+)?(?:full\s+)?(?:video|episode|film)|(?:full|complete)\s+(?:video|episode|film)|video\s+(?:player|duration)|stream\s+(?:the\s+)?(?:full\s+)?(?:video|episode|film))\b""")
                .containsMatchIn(hit.title+" "+hit.description)
    }

    fun isDiscoverablePage(url:String):Boolean {
        if(!validUrl(url) || ProviderRetirement.isRetired(url) || isIndexPage(url))return false
        val uri=runCatching{URI(url)}.getOrNull()?:return false
        val host=uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.")
        if(host in setOf("bing.com","duckduckgo.com","google.com","yahoo.com",
                         "search.yahoo.com"))return false
        val path=uri.path.orEmpty().lowercase(Locale.ROOT).trimEnd('/')
        if(path.isBlank() || path=="/")return false
        if(Regex("(?i).*/(?:search|category|categories|tag|tags|browse|login|signup|account)(?:/.*)?$").matches(path))
            return false
        return true
    }

    /** Retain independent index hits from ANY public publisher, not only
     * providers known to VideoSiteProfiles. Preserve exact-match ranking and
     * retired-site protections. No candidate is labelled a verified original. */
    fun deduplicateDiscovery(query:String,hits:List<RankedHit>):List<RankedHit> {
        val unique=linkedMapOf<String,RankedHit>()
        for(hit in hits) {
            if(!isDiscoverablePage(hit.url))continue
            val score=relevance(query,hit.title,hit.description)
            if(score<=0)continue
            val normalized=hit.copy(score=score)
            val key=discoveryKey(hit.url)
            val previous=unique[key]
            // Retain a real poster supplied by another index for this exact
            // same result URL; ranking alone must not discard its metadata.
            unique[key]=mergeDiscoveryHit(previous,normalized)
        }
        return unique.values.sortedWith(compareByDescending<RankedHit>{it.score}
            .thenBy{it.title.lowercase(Locale.ROOT)})
    }
    internal fun mergeDiscoveryHit(previous:RankedHit?,candidate:RankedHit):RankedHit {
        if(previous==null)return candidate
        require(discoveryKey(previous.url)==discoveryKey(candidate.url))
        val winner=if(previous.score>=candidate.score)previous else candidate
        val other=if(winner===previous)candidate else previous
        val poster=winner.thumbnail?.takeIf{validUrl(it)}
            ?:other.thumbnail?.takeIf{validUrl(it)}
        return winner.copy(thumbnail=poster,videoEvidence=previous.videoEvidence||candidate.videoEvidence,
            sources=(previous.sources+candidate.sources+previous.source+candidate.source)
                .filter{it.isNotBlank()}.distinct())
    }

    /** Torrent-index detail pages can be discovered, but cannot be queued as videos. */
    fun isIndexPage(url:String):Boolean {
        val uri=runCatching{URI(url)}.getOrNull()?:return false
        val host=uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.")
        val path=uri.path.orEmpty()
        return (host in setOf("nyaa.si","sukebei.nyaa.si","sukebei.nyaa.net") &&
                Regex("^/view/\\d+/?$").matches(path)) ||
            (host in setOf("thepiratebay.org","thepiratebay10.org") &&
                Regex("^/description/\\d+/?$").matches(path)) ||
            (host in setOf("1337x.to","1337x.st") &&
                Regex("^/torrent/\\d+/[^/]+/?$").matches(path))
    }
    fun deduplicateIndex(query:String,hits:List<RankedHit>):List<RankedHit> {
        val stored=linkedMapOf<String,RankedHit>()
        for(hit in hits){
            if(!validUrl(hit.url) ||
                !(isVideoUrl(hit.url)||isIndexPage(hit.url)))continue
            val score=relevance(query,hit.title,hit.description)
            if(score==0)continue
            val normalized=hit.copy(score=score)
            val key=discoveryKey(hit.url)
            if(stored[key]?.score?.let{it>=score}==true)continue
            stored[key]=normalized
        }
        return stored.values.sortedByDescending{it.score}
    }
    /** Every significant term is mandatory. A description may rank a matching
     * title, but never turn an unrelated title into a match. */
    fun relevance(query:String,title:String,description:String):Int {
        val words=SearchExactness.terms(query).distinct()
        val actual=SearchExactness.terms(title).toSet()
        if(words.isEmpty()||!actual.containsAll(words))return 0
        val body=SearchExactness.terms(description).toSet()
        return words.size*30+
            (if(SearchExactness.matchesPhrase(query,title))150 else 0)+
            words.count{it in body}*3
    }
    fun deduplicate(query:String,hits:List<RankedHit>):List<RankedHit> {
        val unique=linkedMapOf<String,RankedHit>()
        for(hit in hits){
            if(!validUrl(hit.url)||!isVideoUrl(hit.url))continue
            val normalized=hit.copy(score=relevance(query,hit.title,hit.description))
            if(normalized.score==0)continue
            val key=discoveryKey(hit.url)
            val previous=unique[key]
            if(previous==null || normalized.score>previous.score)unique[key]=normalized
        }
        return unique.values.sortedWith(compareByDescending<RankedHit>{it.score}
            .thenBy{it.title.lowercase(Locale.ROOT)}).toList()
    }
}
