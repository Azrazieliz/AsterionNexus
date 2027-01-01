package com.azrael.galleryflow

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

internal data class ResolvedGalleryOriginal(
    val url:String,val publisherReferer:String?=null,
    val expectedBytes:Long?=null,val expectedMd5:String?=null
)

class TeraBoxResolver(private val http: HttpClient) {
    fun resolvePublicShare(url: String, referer: String? = null,
                           requireArchive:Boolean=false): String =
        resolvePublicShareTarget(url,referer,requireArchive).url

    internal fun resolvePublicShareTarget(url:String,referer:String?=null,
                                          requireArchive:Boolean=false,
                                          openedLanding:HttpClient.TextResponse?=null):ResolvedGalleryOriginal {
        // Each request still has its ordinary finite timeout and cancellation.
        // A complete large share is not an error merely because its inventory
        // takes longer than one foreground metadata window.
        val budget=GalleryAcquisitionBudget(durationMs=Long.MAX_VALUE,cancelled={!http.metadataCheckpoint()})
        val landing=openedLanding?:http.textResponse(url,referer,timeoutMs=budget.nextTimeoutMs())
        if(!http.isTeraBoxHost(runCatching{URI(landing.finalUrl).host}.getOrNull().orEmpty()) ||
            !secureFileUrl(landing.finalUrl) || (requireArchive && !http.isReal4khdBridge(landing.finalUrl)))
            throw InteractiveProviderRequiredException("TeraBox",url,
                "Selected share requires normal website access or a fresh public link")
        val html=unescape(landing.body)

        // A selected 4KHD album must resolve an actual archive, not a
        // share landing page's generic direct URL or promotional video.
        if(!requireArchive)extractDirect(html)?.let { return ResolvedGalleryOriginal(it,landing.finalUrl) }
        // Do not short-circuit a complete publisher listing just because
        // one download URL (possibly a different archive) is present in HTML.
        val jsToken=extractJsToken(html)
        if(jsToken==null){
            if(requireArchive)uniqueArchiveLandingLink(html)?.let{
                return ResolvedGalleryOriginal(it,landing.finalUrl)
            }
            throw InteractiveProviderRequiredException(
                "TeraBox",
                landing.finalUrl,
                "TeraBox did not publish a usable share listing; check the selected link"
            )
        }
        val shortUrl = extractShortUrl(landing.finalUrl, html)
            ?: throw InteractiveProviderRequiredException(
                "TeraBox",
                landing.finalUrl,
                "TeraBox share id could not be resolved automatically."
            )

        val files = listFiles(
            sharePage = landing.finalUrl,
            jsToken = jsToken,
            shortUrl = shortUrl,
            logId = publishedLogId(html),
            budget = budget,
            requireArchive=requireArchive
        )
        if (files.isEmpty()) {
            throw InteractiveProviderRequiredException(
                "TeraBox",
                landing.finalUrl,
                "TeraBox share exposed no downloadable files."
            )
        }

        val preferred = if(requireArchive){
            // A second archive without a usable link is still a second
            // candidate. Do not silently choose another file from the share.
            // Duplicate rows across pages can expose the link only on a later
            // observation. Merge solely when all available identity facts agree.
            val candidates=files.groupBy{it.identity}.values.mapNotNull{versions->
                if(versions.none{isArchive(it.name)})return@mapNotNull null
                val names=versions.map{it.name}.distinct()
                val sizes=versions.map{it.size}.filter{it>0}.distinct()
                val paths=versions.mapNotNull{it.path}.distinct()
                val digests=versions.mapNotNull{it.md5}.distinct()
                if(names.size!=1||sizes.size>1||paths.size>1||digests.size>1)
                    throw AdapterException("TeraBox archive changed during inspection; reopen this album")
                val candidate=versions.lastOrNull{secureFileUrl(it.url)}?:versions.last()
                candidate.copy(size=sizes.singleOrNull()?:0L,md5=digests.singleOrNull())
            }
            if(candidates.size!=1)
                throw InteractiveProviderRequiredException(
                    "TeraBox",landing.finalUrl,
                    if(candidates.isEmpty())"Selected share exposed no complete archive"
                    else "Selected share contains multiple archives; choose the matching file")
            candidates.single().takeIf{it.size>0}
        }else files.filter{it.url.isNotBlank()}.let{available->
            available.firstOrNull { isArchive(it.name) }
                ?: available.firstOrNull { isMedia(it.name) }
                ?: available.maxByOrNull { it.size }
        }

        val direct = preferred?.url?.takeIf {
            if(requireArchive)secureFileUrl(it)
            else it.startsWith("http://") || it.startsWith("https://")
        }
        if(!direct.isNullOrBlank()){
            val original=checkNotNull(preferred)
            return ResolvedGalleryOriginal(direct,landing.finalUrl,
                original.size.takeIf{requireArchive&&it>0},original.md5.takeIf{requireArchive})
        }

        throw InteractiveProviderRequiredException(
            "TeraBox",
            landing.finalUrl,
            "TeraBox returned file metadata but no direct download URL."
        )
    }

    private data class ListRoute(val base:String,val variant:Int)

    private fun listFiles(
        sharePage: String,
        jsToken: String,
        shortUrl: String,
        logId: String?,
        budget:GalleryAcquisitionBudget,
        requireArchive:Boolean
    ): List<RemoteFile> {
        // Iterative physical directory traversal, exact page-loop detection,
        // and bounded per-page memory. Neither depth nor page count determines
        // completeness. The available heap remains a genuine safety limit.
        val visitedDirectories=HashSet<String>().apply{add("")}
        val pending=java.util.ArrayDeque<String>().apply{add("")}
        data class Candidate(var row:RemoteFile,var archive:Boolean,var conflict:Boolean=false)
        val observations=HashMap<String,Candidate>()
        var firstArchive:RemoteFile?=null
        var firstMedia:RemoteFile?=null
        var biggest:RemoteFile?=null
        var knownRoute:ListRoute?=null
        var lastError="Share listing unavailable"
        while(pending.isNotEmpty()){
            budget.nextTimeoutMs()
            val directory=pending.removeFirst().ifBlank{null}
            val queries=shareListQueries(jsToken,shortUrl,directory,logId)
            val hosts=linkedSetOf(apiBase(sharePage),"https://www.1024tera.com",
                "https://www.terabox.com","https://www.terabox.app")
            var pageCharacters=0
            fun fetch(route:ListRoute,page:Int):JSONObject?{
                val query=shareListQueries(jsToken,shortUrl,directory,logId,page)[route.variant]
                val response=try{
                    http.textResponse("${route.base}/share/list?$query",sharePage,
                        "application/json,text/plain,*/*",timeoutMs=budget.nextTimeoutMs())
                }catch(t:Exception){
                    if(t is SyncCancelledException||t is InterruptedException||
                        t is GalleryMetadataTimeoutException||Thread.currentThread().isInterrupted||
                        com.asterion.nexus.NexusDownloadRecovery.requirement(t)!=null)throw t
                    if(t is HttpStatusException&&t.code in setOf(401,403,429))throw t
                    lastError="Share-list request failed: "+t.javaClass.simpleName
                    return null
                }
                if(response.finalUrl!=route.base+"/share/list?"+query)
                    throw AdapterException("Share listing redirected; reopen the publisher link")
                pageCharacters=response.body.length
                val json=try{JSONObject(response.body)}catch(_:org.json.JSONException){
                    lastError="Share-list response was not JSON";return null
                }
                val errno=json.optInt("errno",-1)
                if(errno!=0){
                    if(errno in setOf(400141,4000020,400210))throw InteractiveProviderRequiredException(
                        "TeraBox",sharePage,"Share requires its normal website verification.")
                    lastError="Public share-list error $errno"
                    return null
                }
                if(json.optJSONArray("list")==null){
                    lastError="Share-list response omitted file metadata";return null
                }
                return json
            }

            // Discover the supported first-party request form once. Once a
            // directory's page 1 succeeds, keep its route for all later pages.
            // An authorized empty page is not a reason to try other hosts.
            var route:ListRoute?=null
            var first:JSONObject?=null
            val candidates=linkedSetOf<ListRoute>()
            knownRoute?.takeIf{it.variant in queries.indices}?.let(candidates::add)
            for(base in hosts)for(variant in queries.indices)candidates.add(ListRoute(base,variant))
            for(candidate in candidates){
                val page=fetch(candidate,1)?:continue
                route=candidate;first=page
                break
            }
            val selected=route?:throw AdapterException(lastError)
            knownRoute=selected
            var json=checkNotNull(first)
            val seenPages=HashSet<String>()
            var pageNumber=1
            while(true){
                budget.nextTimeoutMs()
                val runtime=Runtime.getRuntime()
                val available=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())
                // The currently loaded publisher response and its next decoded
                // page need heap simultaneously. Retain the working edition and
                // fail recoverably on real memory pressure rather than OOM.
                val nextPageReserve=32L*pageCharacters.coerceAtLeast(1)
                if(available<nextPageReserve)throw AdapterException("Share continuation awaits more working memory")
                val list=json.getJSONArray("list")
                val fingerprint=ArrayList<String>()
                for(i in 0 until list.length()){
                    val item=list.optJSONObject(i)?:throw AdapterException("Invalid share file metadata")
                    val isDir=item.optInt("isdir",0)==1||item.optString("isdir")=="1"
                    val path=item.optString("path")
                    val name=item.optString("server_filename").ifBlank{path.substringAfterLast('/')}
                    val id=item.optString("fs_id").takeIf{it.isNotBlank()&&it!="0"}
                        ?:path.takeIf{it.isNotBlank()}
                        ?: (directory.orEmpty()+"/"+name)
                    fingerprint.add((if(isDir)"directory:" else "file:")+id)
                    if(isDir){
                        if(path.isBlank())throw AdapterException("Share directory metadata is incomplete")
                        if(visitedDirectories.add(path))pending.addLast(path)
                    }else{
                        val size=when(val value=item.opt("size")){
                            is Number->value.toLong()
                            is String->value.toLongOrNull()?:0L
                            else->0L
                        }
                        // Retain unavailable files as metadata so uniqueness is
                        // established over the complete share, not usable links.
                        if(name.isBlank())throw AdapterException("Share file name is missing; cannot verify the selected archive")
                        val link=sequenceOf("dlink","downloadUrl","download_url","directUrl","direct_url")
                            .map{item.optString(it)}.firstOrNull(::secureFileUrl).orEmpty()
                        val md5=item.optString("md5").lowercase(Locale.ROOT)
                            .takeIf{it.matches(Regex("[0-9a-f]{32}"))}
                        val row=RemoteFile(name,link,size,id,path.takeIf{it.isNotBlank()},md5)
                        if(requireArchive){
                            // A repeated exact identity can expose its link later.
                            // Preserve all conflicting name/extent/path/digest
                            // facts, even if an earlier row was a nonarchive.
                            val observed=observations[id]
                            if(observed==null)observations[id]=Candidate(row,isArchive(name))
                            else{
                                val old=observed.row
                                observed.archive=observed.archive||isArchive(name)
                                observed.conflict=observed.conflict||old.name!=name||
                                    old.size>0&&size>0&&old.size!=size||
                                    old.path!=null&&row.path!=null&&old.path!=row.path||
                                    old.md5!=null&&md5!=null&&old.md5!=md5
                                observed.row=old.copy(url=row.url.ifBlank{old.url},size=old.size.takeIf{it>0}?:size,
                                    path=old.path?:row.path,md5=old.md5?:md5)
                            }
                        }else if(link.isNotBlank()){
                            if(firstArchive==null&&isArchive(name))firstArchive=row
                            if(firstMedia==null&&isMedia(name))firstMedia=row
                            if(biggest==null||size>checkNotNull(biggest).size)biggest=row
                        }
                    }
                }
                val pageHash=java.security.MessageDigest.getInstance("SHA-256")
                for(identity in fingerprint){
                    val data=identity.toByteArray(Charsets.UTF_8)
                    pageHash.update(java.nio.ByteBuffer.allocate(4).putInt(data.size).array());pageHash.update(data)
                }
                val key=java.util.Base64.getEncoder().encodeToString(pageHash.digest())
                if(list.length()>0&&!seenPages.add(key))
                    throw AdapterException("Share listing repeated a page; original identity is incomplete")
                val more=when(val flag=json.opt("has_more")?:json.opt("hasMore")){
                    is Boolean->flag
                    is Number->flag.toInt()!=0
                    is String->when(flag.lowercase(Locale.ROOT)){"1","true"->true;"0","false"->false;else->list.length()>=100}
                    else->list.length()>=100
                }
                if(!more)break
                if(list.length()==0)throw AdapterException("Share announced more pages without file metadata")
                pageNumber=Math.addExact(pageNumber,1)
                http.metadataMessage("Reading publisher share · page "+pageNumber)
                json=fetch(selected,pageNumber)?:throw AdapterException("Share page $pageNumber unavailable: $lastError")
            }
        }
        return if(requireArchive)observations.values.filter{it.archive}.map{
            if(it.conflict)throw AdapterException("TeraBox archive changed during inspection; reopen this album")
            it.row
        } else listOfNotNull(firstArchive,firstMedia,biggest).distinct()
    }

    /** Equivalent first-party public-share forms, in conservative order.
     * Do not derive a guessed access token or send a private account cookie to
     * third-party domains. Only the public share's actual jsToken is reused. */
    internal fun shareListQueries(
        token:String,shortUrl:String,dir:String?,publishedLogId:String?=null,page:Int=1
    ):List<String> {
        require(token.length in 4..512 && shortUrl.length in 3..250 && page>=1)
        val standard=linkedMapOf(
            "app_id" to "250528",
            "jsToken" to token,
            "shorturl" to shortUrl,
            "page" to page.toString(),
            "num" to "100"
        )
        standard[if(dir.isNullOrBlank())"root" else "dir"]=
            dir?.takeIf{it.isNotBlank()}?:"1"
        publishedLogId?.takeIf{
            it.matches(Regex("[A-Za-z0-9_-]{6,160}"))
        }?.let{standard["dp-logid"]=it}
        fun build(extra:Map<String,String>):String =
            (standard+extra).entries.joinToString("&"){
                enc(it.key)+"="+enc(it.value)
            }
        return listOf(
            build(emptyMap()),
            build(mapOf("web" to "1","channel" to "0",
                "clienttype" to "0","by" to "name","order" to "asc")),
            build(mapOf("web" to "1","channel" to "dubox",
                "clienttype" to "0","by" to "name","order" to "asc"))
        ).distinct()
    }

    /** Optional, publisher-rendered public-share request identifier.
     * Never synthesize a log id or mix it with a different share.
     * When absent, the exact old three request forms are preserved.
     */
    internal fun publishedLogId(html:String):String? {
        val pattern=Regex(
            """(?i)["']?dp[-_]?logid["']?\s*[:=]\s*["']?([A-Za-z0-9_-]{6,160})""")
        return pattern.find(html)?.groupValues?.getOrNull(1)
    }

    private fun extractJsToken(html: String): String? {
        val patterns = listOf(
            Regex("""fn%28%22([^%"]+)%22%29""", RegexOption.IGNORE_CASE),
            Regex("""window\.jsToken\s*=\s*["']([^"']+)""", RegexOption.IGNORE_CASE),
            Regex("""["']jsToken["']\s*[:=]\s*["']([^"']+)""", RegexOption.IGNORE_CASE)
        )
        return patterns.asSequence()
            .mapNotNull { it.find(html)?.groupValues?.getOrNull(1) }
            .map { decodePercent(it) }
            .firstOrNull { it.isNotBlank() }
    }

    private fun extractShortUrl(finalUrl: String, html: String): String? {
        val uri = runCatching { URI(finalUrl) }.getOrNull()
        queryValue(uri?.rawQuery, "surl")?.let { return it }

        uri?.path?.let { path ->
            Regex("""/s/([^/?#]+)""").find(path)?.groupValues?.getOrNull(1)?.let { return it }
        }

        val patterns = listOf(
            Regex("""[?&]surl=([^&"'<>]+)""", RegexOption.IGNORE_CASE),
            Regex("""["']shorturl["']\s*[:=]\s*["']([^"']+)""", RegexOption.IGNORE_CASE),
            Regex("""/s/([A-Za-z0-9_-]+)""")
        )
        return patterns.asSequence()
            .mapNotNull { it.find(html)?.groupValues?.getOrNull(1) }
            .map { decodePercent(it) }
            .firstOrNull { it.isNotBlank() }
    }

    internal fun secureFileUrl(url:String):Boolean=runCatching{
        val uri=URI(url)
        uri.scheme=="https" && !uri.host.isNullOrBlank() &&
            uri.userInfo==null && uri.port==-1 && uri.rawFragment==null
    }.getOrDefault(false)

    internal fun uniqueArchiveLandingLink(html:String):String? {
        // Only explicit file-valued metadata, not arbitrary .zip text or
        // unrelated page resources. Ambiguous metadata falls through to
        // the normal published share file list.
        val field=Regex("""["'](?:dlink|downloadUrl|download_url|directUrl|direct_url)["']\s*[:=]\s*["'](https?://[^"']+)""",
            RegexOption.IGNORE_CASE)
        return field.findAll(html).map{unescape(it.groupValues[1])}
            .filter{secureFileUrl(it) && isArchive(URI(it).path.orEmpty())}
            .distinct().toList().singleOrNull()
    }

    private fun extractDirect(html: String): String? {
        val patterns = listOf(
            Regex("""["'](?:dlink|downloadUrl|download_url|directUrl|direct_url)["']\s*[:=]\s*["'](https?://[^"']+)""", RegexOption.IGNORE_CASE),
            Regex("""https?://[^"'<>\s]+(?:\.zip|\.rar|\.7z|\.mp4|\.webm)(?:\?[^"'<>\s]*)?""", RegexOption.IGNORE_CASE)
        )
        return patterns.asSequence()
            .mapNotNull { regex ->
                val match = regex.find(html) ?: return@mapNotNull null
                if (match.groupValues.size > 1) match.groupValues[1] else match.value
            }
            .map(::unescape)
            .firstOrNull { it.startsWith("http") }
    }

    private fun apiBase(url: String): String {
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")
        return when {
            host.endsWith("terabox.app") -> "https://www.terabox.app"
            host.endsWith("1024tera.com") -> "https://www.1024tera.com"
            else -> "https://www.terabox.com"
        }
    }

    private fun queryValue(query: String?, name: String): String? {
        if (query.isNullOrBlank()) return null
        return query.split('&').firstNotNullOfOrNull { pair ->
            val p = pair.split('=', limit = 2)
            if (p.firstOrNull() == name) decodePercent(p.getOrElse(1) { "" }) else null
        }
    }

    private fun isArchive(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z")
    }

    private fun isMedia(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".avif", ".mp4", ".webm", ".mov")
            .any(lower::endsWith)
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun decodePercent(value: String): String =
        runCatching { java.net.URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)

    private fun unescape(value: String): String = value
        .replace("&amp;", "&")
        .replace("\\u002F", "/")
        .replace("\\u002f", "/")
        .replace("\\/", "/")
        .replace("&quot;", "\"")

    private data class RemoteFile(
        val name: String,
        val url: String,
        val size: Long,
        val identity:String,
        val path:String?,
        val md5:String?
    )
}
