package com.azrael.pixivdumpsync

import android.webkit.CookieManager
import java.net.URI
import java.net.URLDecoder

/** A selected, observed post is not an implicit subscription.
 * Only retain the numeric account identity, never a credential. */
internal object XCaptureSelection {
    data class Observation(val owner:String,val route:String,val post:String,val photo:String)
    fun ownerFromCookie(cookie:String?):String?{
        val fields=cookie.orEmpty().split(';').map{it.trim()}.filter{it.contains('=')}
        if(fields.count{it.substringBefore('=')=="auth_token"&&it.substringAfter('=').isNotBlank()}!=1)return null
        val twid=fields.filter{it.substringBefore('=')=="twid"}.singleOrNull()?.substringAfter('=')?:return null
        return runCatching{URLDecoder.decode(twid.trim('"'),"UTF-8")}.getOrNull()
            ?.let{Regex("u=([0-9]+)").matchEntire(it)?.groupValues?.get(1)}
    }
    fun currentOwner():String?=runCatching{ownerFromCookie(CookieManager.getInstance().getCookie("https://x.com/"))}.getOrNull()
    fun route(address:String):String?{
        val uri=runCatching{URI(address)}.getOrNull()?:return null
        if(uri.scheme!="https"||uri.host!="x.com"||uri.userInfo!=null||uri.port !in setOf(-1,443))return null
        val path=uri.path.trimEnd('/')
        if(path!="/home"&&!path.matches(Regex("/i/lists/[0-9]{4,25}"))&&!path.matches(Regex("/[A-Za-z0-9_]{1,15}/media")))return null
        return "https://x.com"+path
    }
    fun post(address:String):String?{
        val uri=runCatching{URI(address)}.getOrNull()?:return null
        if(uri.scheme!="https"||uri.host!="x.com"||uri.userInfo!=null||uri.port !in setOf(-1,443))return null
        return Regex("/([A-Za-z0-9_]{1,15})/status/([0-9]+)").matchEntire(uri.path)
            ?.let{"https://x.com/"+it.groupValues[1]+"/status/"+it.groupValues[2]}
    }
}
