package com.azrael.pixivdumpsync

import com.azrael.galleryflow.SiteSession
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
        return chosen.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^\\p{L}\\p{N}._-]"),"_").take(100)
            .ifBlank{"original"}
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

    fun inspect(url:String,hint:String):AccessibleOriginal? {
        if(!SourceIndexParser.safe(url))return null
        val connection=(URL(url).openConnection() as HttpURLConnection).apply{
            requestMethod="HEAD"
            connectTimeout=9000
            readTimeout=9000
            instanceFollowRedirects=false
            setRequestProperty("Accept","*/*")
            setRequestProperty("User-Agent","Mozilla/5.0 (Android) AsterionDownloader/1.3")
            SiteSession.cookie(url)?.let{setRequestProperty("Cookie",it)}
        }
        return try{
            when(connection.responseCode){
                // HEAD may be unsupported even while an authorized GET works.
                // Do not infer account access from these provisional responses.
                401,402,403,404,405,410,429->null
                in 200..299->{
                    val name=resolvedFilename(connection.contentType,
                        filename(connection.getHeaderField("Content-Disposition"),url))?:return null
                    val type=AuthorizedOriginalResolver.mediaType(name)
                    if(!AuthorizedOriginalResolver.kindAccepts(hint,type))return null
                    AccessibleOriginal(url,name,type,url)
                }
                else->null
            }
        }finally{connection.disconnect()}
    }
}
