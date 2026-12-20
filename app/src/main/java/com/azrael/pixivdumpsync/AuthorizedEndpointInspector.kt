package com.azrael.pixivdumpsync

import android.content.Context
import com.azrael.galleryflow.SiteSession
import com.asterion.videoflow.NetworkRoute
import java.net.HttpURLConnection
import java.net.URL
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Resolve a user-accessible signed file endpoint by its response headers.
 * A HEAD request does not download the file. No authentication or entitlement is forged.
 */
internal object AuthorizedEndpointInspector {
    internal fun filename(contentDisposition:String?,fallbackUrl:String):String {
        val header=contentDisposition.orEmpty()
        val encoded=Regex("""(?i)filename\*\s*=\s*(?:UTF-8''|"UTF-8'')([^;"\s]+)""")
            .find(header)?.groupValues?.get(1)
        val plain=Regex("""(?i)filename\s*=\s*(?:"([^"]+)"|([^;\s]+))""")
            .find(header)
        val chosen=encoded?.let{runCatching{URLDecoder.decode(it,"UTF-8")}.getOrNull()}
            ?:plain?.groupValues?.drop(1)?.firstOrNull{it.isNotBlank()}
            ?:URI(fallbackUrl).path.substringAfterLast('/')
        return safeName(chosen)
    }
    internal fun safeName(value:String):String{
        val clean=value.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^\\p{L}\\p{N}._-]"),"_").trim('.')
            .ifBlank{"original"}
        if(clean.length<=100)return clean
        val suffix=clean.substringAfterLast('.',missingDelimiterValue="")
        return if(suffix.length in 1..16&&clean.contains('.'))
            clean.substringBeforeLast('.').take(99-suffix.length)+"."+suffix
        else clean.take(100)
    }
    private fun extensionForMime(contentType:String?):String?{
        val mime=contentType.orEmpty().substringBefore(';').lowercase(Locale.ROOT).trim()
        return com.azrael.galleryflow.AdaptiveFileFormat.fromMime(mime)?.extension?:when(mime){
            "image/png"->"png";"image/jpeg"->"jpg";"image/webp"->"webp"
            "image/gif"->"gif";"image/avif"->"avif"
            "video/mp4"->"mp4";"video/webm"->"webm";"video/quicktime"->"mov"
            "video/x-matroska"->"mkv";"video/x-msvideo"->"avi"
            "application/x-bittorrent"->"torrent"
            "application/zip","application/x-zip-compressed"->"zip"
            "application/x-7z-compressed"->"7z"
            "application/vnd.rar","application/x-rar-compressed"->"rar"
            else->null
        }
    }

    /** Header evidence is provisional; preserve the real extension for the
     * post-download receipt instead of inventing one for an opaque URL. */
    internal fun resolvedFilename(contentType:String?,filename:String):String?{
        val mime=contentType.orEmpty().substringBefore(';').lowercase(Locale.ROOT).trim()
        if(mime.contains("html")||mime.contains("xml"))return null
        val named=AuthorizedOriginalResolver.mediaType(filename)
        val extension=extensionForMime(mime)
        val typed=extension?.let{AuthorizedOriginalResolver.mediaType("file."+it)}.orEmpty()
        if(named.isNotBlank()){
            if(typed.isNotBlank()&&typed!=named&&
                !(extension=="zip"&&filename.endsWith(".epub",true))&&
                !(extension=="zip"&&filename.endsWith(".apk",true)))return null
            if(mime.startsWith("text/")&&
                !(named=="model"&&mime in setOf("text/plain","text/x-wavefront-obj")))return null
            if(mime.contains("json")&&!filename.endsWith(".gltf",true))return null
            return filename
        }
        if(extension==null)return null
        return filename.trimEnd('.').take(90).ifBlank{"original"}+"."+extension
    }
    internal fun mediaType(contentType:String?,filename:String):String =
        resolvedFilename(contentType,filename)?.let(AuthorizedOriginalResolver::mediaType).orEmpty()

    fun inspect(url:String,hint:String,context:Context?=null):AccessibleOriginal? {
        if(!SourceIndexParser.safe(url))return null
        // Check the exact selected endpoint through the same configured
        // source route as the resolver. Never try another account or route
        // when a server explicitly denies access.
        var address=url
        var method="HEAD"
        repeat(6){
            val proxy=NetworkRoute.javaProxy(context,address)
            val conn=(if(proxy!=null)URL(address).openConnection(proxy)
                else URL(address).openConnection()) as HttpURLConnection
            try{
                conn.requestMethod=method
                conn.connectTimeout=9000
                conn.readTimeout=9000
                conn.instanceFollowRedirects=false
                conn.setRequestProperty("Accept","*/*")
                conn.setRequestProperty("Accept-Encoding","identity")
                conn.setRequestProperty("User-Agent","Mozilla/5.0 (Android) AsterionDownloader/1.3")
                val origin=URI(url)
                val target=URI(address)
                if(origin.scheme==target.scheme&&origin.host.equals(target.host,true)&&origin.port==target.port){
                    val cookie=if(context!=null)SiteSession.cookie(context,address) else SiteSession.cookie(address)
                    cookie?.let{conn.setRequestProperty("Cookie",it)}
                }
                if(method=="GET")conn.setRequestProperty("Range","bytes=0-4095")
                when(val code=conn.responseCode){
                    301,302,303,307,308->{
                        val location=conn.getHeaderField("Location")?:return null
                        val next=AuthorizedOriginalResolver.resolveReference(address,location)?:return null
                        if(!SourceIndexParser.safe(next)||!SourceIndexParser.sameSite(url,next))
                            return null
                        address=next
                    }
                    405,501->{
                        if(method!="HEAD")return null
                        // Method unsupported, not an access denial. Inspect
                        // ordinary GET headers without consuming the body.
                        method="GET"
                    }
                    401->throw OriginalAccessException(OriginalAccessCause.SIGN_IN,"Authorized account session required")
                    402->throw OriginalAccessException(OriginalAccessCause.ENTITLEMENT,"Provider entitlement required")
                    403->throw OriginalAccessException(OriginalAccessCause.ACCESS_RESTRICTED,"Provider HTTP 403")
                    404,410->throw OriginalAccessException(OriginalAccessCause.NOT_FOUND,"Selected original no longer available")
                    429->throw OriginalAccessException(OriginalAccessCause.RATE_LIMIT,"Provider rate limit reached")
                    in 200..299->{
                        val name=resolvedFilename(conn.contentType,
                            filename(conn.getHeaderField("Content-Disposition"),address))?:return null
                        val kind=AuthorizedOriginalResolver.mediaType(name)
                        if(!AuthorizedOriginalResolver.kindAccepts(hint,kind))return null
                        return AccessibleOriginal(address,name,kind,url)
                    }
                    else->return null
                }
            }finally{conn.disconnect()}
        }
        return null
    }
}
