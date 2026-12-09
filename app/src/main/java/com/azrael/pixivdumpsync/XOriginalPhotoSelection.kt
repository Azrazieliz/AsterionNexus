package com.azrael.pixivdumpsync

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Resolve the original CDN representation of a provider-observed photo.
 * Never reinterpret a profile image, advertisement, foreign origin or video
 * thumbnail as a selected post photo. */
internal object XOriginalPhotoSelection{
    private val formats=setOf("jpg","jpeg","png","webp","gif","avif")
    fun format(address:String):String?{
        val uri=URI(address)
        val fields=uri.rawQuery.orEmpty().split('&').filter{it.isNotEmpty()}.map{
            URLDecoder.decode(it.substringBefore('='),"UTF-8") to URLDecoder.decode(it.substringAfter('=',""),"UTF-8")
        }
        val explicit=fields.filter{it.first=="format"}.map{it.second.lowercase(Locale.ROOT)}.distinct()
        require(explicit.size<=1){"Conflicting X photo format"}
        val named=explicit.singleOrNull()
        if(named!=null){require(named in formats){"Unknown X photo format"};return named}
        return uri.path.substringAfterLast('/').substringAfterLast('.',"").lowercase(Locale.ROOT).takeIf{it in formats}
    }
    fun original(address:String):String{
        val uri=URI(address)
        require(uri.scheme=="https"&&uri.host=="pbs.twimg.com"&&uri.userInfo==null&&
            uri.port in setOf(-1,443)&&uri.fragment==null&&uri.path.startsWith("/media/")&&
            uri.path.substringAfter("/media/").matches(Regex("[A-Za-z0-9_-]+(?:[.][A-Za-z0-9]+)?"))){"Invalid X original photo identity"}
        val fmt=format(address)
        return "https://pbs.twimg.com"+uri.rawPath+"?"+(fmt?.let{"format="+it+"&"}.orEmpty())+"name=orig"
    }
    fun mime(format:String?):String?=when(format){
        "jpg","jpeg"->"image/jpeg";"png"->"image/png";"webp"->"image/webp"
        "gif"->"image/gif";"avif"->"image/avif";else->null
    }
    fun extension(mime:String):String=when(mime){
        "image/jpeg"->"jpg";"image/png"->"png";"image/webp"->"webp"
        "image/gif"->"gif";"image/avif"->"avif";else->error("Unsupported original photo media type")
    }
}
