package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.videoflow.NetworkRoute
import com.azrael.galleryflow.SiteSession
import org.jsoup.Jsoup
import java.net.URI
import java.util.Locale

/** Extracts only ordinary download links exposed to the current authenticated session.
 * Never fabricates subscriber access, unwraps DRM, or impersonates authorization.
 */
data class AccessibleOriginal(val url:String,val filename:String,val kind:String,
    val referer:String)

enum class OriginalAccessCause { SIGN_IN, ENTITLEMENT, ACCESS_RESTRICTED, RATE_LIMIT, NOT_FOUND, NO_ORIGINAL }

class OriginalAccessException(val reason:OriginalAccessCause,message:String):
    IllegalStateException(message)

/** Metadata resolution is one read of the owner's selected publisher.
 * Canonical subdomain redirects cannot silently drop its saved proxy. */
internal class OriginalResolutionRoute(private val context:Context?,private val publisher:String){
    private val saved=NetworkRoute.configured(context,publisher)
    val proxy:java.net.Proxy?=NetworkRoute.javaProxy(context,publisher)
    fun check(address:String){
        if(context==null)return
        if(SiteSession.explicitlyDisconnected(context,publisher)||
            SiteSession.explicitlyDisconnected(context,address))
            throw OriginalAccessException(OriginalAccessCause.SIGN_IN,
                "Reconnect the selected publisher before retrieving its original")
        if(NetworkRoute.configured(context,publisher)!=saved)
            throw com.asterion.nexus.NexusDownloadBlocked(com.asterion.nexus.NexusDownloadRequirement.ROUTE_CHANGED)
        if(saved?.mode=="vpn")NetworkRoute.requireVpn(context,publisher)
    }
    fun cookie(address:String)=if(context==null)SiteSession.cookie(address) else SiteSession.cookie(context,address)
}
object AuthorizedOriginalResolver {
    private val extensions=mapOf(
        "epub" to setOf("epub"),
        "pdf" to setOf("pdf"),
        "audio" to setOf("mp3","flac","wav","ogg","opus","m4a"),
        "video" to setOf("mp4","webm","m4v","mov","mkv","avi"),
        "image" to setOf("jpg","jpeg","png","webp","gif","avif"),
        "model" to setOf("blend","fbx","obj","glb","gltf","stl","dae","usd","usdz","abc","ply","3mf","x3d","unitypackage","pmx","pmd","vmd","vpd","vrm","moc3",
            "gguf","safetensors","onnx","qnn","tflite","pte","ckpt","pt","pth"),
        "archive" to setOf("zip","7z","rar","cbz"),
        "game" to setOf("apk","torrent","zip","7z","rar")
    )
    internal fun mediaType(url:String):String {
        val path=if(url.contains("://"))
            runCatching{URI(url).path.orEmpty().lowercase(Locale.ROOT)}.getOrDefault("")
            else url.lowercase(Locale.ROOT)
        val ext=path.substringAfterLast('.',missingDelimiterValue="")
        return extensions.entries.firstOrNull{ext in it.value}?.key.orEmpty()
    }
    internal fun kindAccepts(hint:String,kind:String):Boolean{
        val type=hint.lowercase(Locale.ROOT)
        return when(type){
            "books","epub"->kind=="epub"
            "video","videos"->kind=="video"
            "adult","hentai"->kind in setOf("video","image","archive")
            "cosplay","artwork","images"->kind=="image"
            "assets","model","koikatsu","studio","mmd","live2d","animation"->kind in setOf("model","archive")
            "audio","music","voice"->kind in setOf("audio","archive")
            "games","torrent","mods"->kind in setOf("game","archive")
            "comics"->kind=="archive"
            else->kind.isNotBlank()
        }
    }
    /** URI.resolve drops the final path segment for a query-only reference.
     * Keep the selected raw path and the replacement query byte-for-byte. */
    internal fun resolveReference(current:String,raw:String):String?=runCatching{
        val value=raw.trim()
        if(value.isEmpty())return@runCatching null
        val base=URI(current)
        if(value.startsWith('?'))
            URI(base.toString().substringBefore('#').substringBefore('?')+value).toString()
        else base.resolve(value).toString()
    }.getOrNull()

    internal fun parse(html:String,page:String,hint:String):AccessibleOriginal?=
        linkedOriginal(Jsoup.parse(html,page),page,hint)

    private fun linkedOriginal(doc:org.jsoup.nodes.Document,page:String,hint:String):AccessibleOriginal?{
        val candidates=LinkedHashMap<String,Pair<Int,String>>()
        val filenames=HashMap<String,String>()
        fun add(raw:String,weight:Int,nameHint:String=""){
            val normalized=resolveReference(page,raw)?:return
            if(!SearchRanking.validUrl(normalized))return
            val fromUrl=mediaType(normalized)
            val fromName=mediaType(nameHint)
            if(fromUrl.isNotBlank()&&fromName.isNotBlank()&&fromUrl!=fromName)return
            val type=fromUrl.ifBlank{fromName}
            if(!kindAccepts(hint,type))return
            val path=URI(normalized).path.lowercase(Locale.ROOT)
            if(listOf("trailer","sample","preview","thumbnail","sprite","avatar","poster")
                    .any{it in path})return
            candidates[normalized]=maxOf(candidates[normalized]?.first?:0,weight) to type
            if(nameHint.isNotBlank())filenames[normalized]=nameHint
        }
        for(tag in doc.select("a[download][href],.download a[href],.attachment a[href],"+
            "a[href*=download],a[href$=.epub],a[href$=.zip],a[href$=.apk],"+
            "a[href$=.blend],a[href$=.fbx],a[href$=.mp4],a[href$=.webm]"))
            add(tag.attr("href"),if(tag.hasAttr("download"))100 else 75,
                tag.attr("download").ifBlank{tag.attr("data-filename")})
        for(tag in doc.select("a[data-download-url],button[data-download-url],"+
            "a[data-file-url],button[data-file-url]")){
            val url=tag.attr("data-download-url").ifBlank{tag.attr("data-file-url")}
            val name=tag.attr("download").ifBlank{tag.attr("data-filename")}
            add(url,85,name)
        }
        for(tag in doc.select("video[src],video source[src],source[type^=video][src]"))
            add(tag.attr("src"),90)
        for(tag in doc.select("meta[property=og:video],meta[property=og:video:url],"+
            "meta[itemprop=contentUrl]"))add(tag.attr("content"),70)
        for(tag in doc.select("a[href]")){
            val link=tag.attr("href")
            if(mediaType(link).isNotBlank())add(link,40)
        }
        val best=candidates.maxByOrNull{it.value.first}?:return null
        val path=filenames[best.key].orEmpty().ifBlank{
            URI(best.key).path.substringAfterLast('/')
        }
        val name=AuthorizedEndpointInspector.safeName(path)
        return AccessibleOriginal(best.key,name,best.value.second,page)
    }
    /** A publisher can mark a sole download explicitly while leaving the
     * type and name to Content-Disposition. Probe that endpoint, not
     * arbitrary navigation, preview or account links on the detail page. */
    internal fun resolvePageOriginal(doc:org.jsoup.nodes.Document,page:String,hint:String,
                                     inspect:(String)->AccessibleOriginal?):AccessibleOriginal?{
        linkedOriginal(doc,page,hint)?.let{return it}
        val declared=doc.select("a[download][href],a[data-download-url],button[data-download-url]," +
            ".attachment a[href]")
            .asSequence().filter{it.closest("nav,header,footer,aside,.related,.recommendations,.preview,.trailer,.teaser")==null}
            .map{it.attr("data-download-url").ifBlank{it.attr("href")}}
            .mapNotNull{resolveReference(page,it)}
            .filter{it!=page&&SourceIndexParser.safe(it)&&AuthorizedEndpointInspector.sameHttpsOrigin(page,it)}
            .filter{
                val path=URI(it).path.orEmpty().lowercase(Locale.ROOT)
                URI(it).rawFragment==null&&listOf("login","signin","auth","trailer","sample","preview",
                    "thumbnail","sprite","avatar","poster").none{part->
                    path.split('/', '-', '_', '.').any{token->token==part}
                }
            }.distinct().take(2).toList().singleOrNull()?:return null
        if(mediaType(declared).isNotBlank())return null
        val verified=inspect(declared)?:return null
        return verified.takeIf{kindAccepts(hint,it.kind)&&
            SourceIndexParser.safe(it.url)&&AuthorizedEndpointInspector.sameHttpsOrigin(page,it.url)}?.copy(referer=page)
    }

    fun resolve(pageOrFile:String,hint:String,context:Context?=null):AccessibleOriginal {
        require(SearchRanking.validUrl(pageOrFile)){"Invalid download source URL"}
        val route=OriginalResolutionRoute(context,pageOrFile)
        route.check(pageOrFile)
        val kind=mediaType(pageOrFile)
        if(kindAccepts(hint,kind)){
            val name=AuthorizedEndpointInspector.filename(null,pageOrFile)
            return AccessibleOriginal(pageOrFile,name,kind,pageOrFile)
        }
        // Session-authorized downloads may be signed URLs without an extension.
        // Inspect only response headers before treating them as HTML listings.
        try{
            AuthorizedEndpointInspector.inspect(pageOrFile,hint,route)?.let{return it}
        }catch(access:OriginalAccessException){
            throw access
        }catch(_:java.io.IOException){
            // A transport failure during a provisional probe does not establish
            // an access denial. The ordinary selected-page resolver reports it.
        }
        // Inspect each redirect explicitly. Preserve authorization only on
        // the approved first-party site; never forward account cookies to an
        // arbitrary destination or mislabel an unrelated provider as original.
        var address=pageOrFile
        var response:org.jsoup.Connection.Response?=null
        for(hop in 0 until 5){
            require(SourceIndexParser.safe(address) &&
                SourceIndexParser.sameSite(pageOrFile,address)){
                "Provider redirected outside its verified source; adapter update required"
            }
            val request=Jsoup.connect(address).timeout(17000)
                .maxBodySize(3_000_000)
                .userAgent("Mozilla/5.0 (Linux; Android 17) AsterionDownloader/1.3")
                .header("Accept","text/html,application/xhtml+xml")
                .ignoreHttpErrors(true).followRedirects(false)
            route.proxy?.let{request.proxy(it)}
            route.check(address)
            route.cookie(address)?.let{request.header("Cookie",it)}
            val r=request.execute()
            route.check(address)
            if(r.statusCode() in 300..399){
                val location=r.header("Location")?.takeIf{it.isNotBlank()}
                    ?:throw OriginalAccessException(OriginalAccessCause.NO_ORIGINAL,
                        "Provider redirect has no destination")
                val next=resolveReference(address,location)
                    ?:throw OriginalAccessException(OriginalAccessCause.NO_ORIGINAL,
                        "Provider redirect has no usable destination")
                if(!SourceIndexParser.safe(next) ||
                    !SourceIndexParser.sameSite(pageOrFile,next)){
                    throw OriginalAccessException(OriginalAccessCause.NO_ORIGINAL,
                        "Provider changed to an unrelated website; verify new original source")
                }
                address=next
            }else{
                response=r
                break
            }
        }
        val finalResponse=response
            ?:throw OriginalAccessException(OriginalAccessCause.NO_ORIGINAL,
                "Provider redirect limit reached")
        val destination=finalResponse.url().toString()
        require(SourceIndexParser.safe(destination) &&
            SourceIndexParser.sameSite(pageOrFile,destination)){
            "Untrusted provider URL after redirect"
        }
        when(finalResponse.statusCode()){
            401->throw OriginalAccessException(OriginalAccessCause.SIGN_IN,
                "Sign in with an account authorized to access this original")
            402->throw OriginalAccessException(OriginalAccessCause.ENTITLEMENT,
                "This file requires an active entitlement or purchase")
            403->throw OriginalAccessException(OriginalAccessCause.ACCESS_RESTRICTED,
                "Provider HTTP 403: IP, region, browser verification or account access restriction")
            404,410->throw OriginalAccessException(OriginalAccessCause.NOT_FOUND,
                "This original file is no longer available")
            429->throw OriginalAccessException(OriginalAccessCause.RATE_LIMIT,
                "Provider rate limit reached; try again later")
        }
        require(finalResponse.statusCode() in 200..299) {
            "Provider HTTP "+finalResponse.statusCode()
        }
        val target=java.net.URI(destination)
        val original=java.net.URI(pageOrFile)
        if(!target.host.equals(original.host,true) &&
            (target.path.orEmpty().contains("/login",true) ||
             target.path.orEmpty().contains("/signin",true) ||
             target.path.orEmpty().contains("/auth",true)))
            throw OriginalAccessException(OriginalAccessCause.SIGN_IN,
                "Provider redirected to account sign-in")
        if(target.path.orEmpty().matches(Regex("(?i).*/(?:login|signin|sign-in|auth|account/login)/?")))
            throw OriginalAccessException(OriginalAccessCause.SIGN_IN,
                "Session expired or account sign-in required")
        val doc=finalResponse.parse()
        return resolvePageOriginal(doc,destination,hint){address->
            AuthorizedEndpointInspector.inspect(address,hint,route,originalPage=destination)
        }
            ?:throw OriginalAccessException(OriginalAccessCause.NO_ORIGINAL,
                "This session exposes no downloadable original; check the account's access rights")
    }
}
