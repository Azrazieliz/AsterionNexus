package com.asterion.nexus

import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/** Stable presentation identities only. None of these can authorize a
 * download, register a source, alter a rating, or change a follow. */
internal object NexusDownloadVisualPolicy {
    fun key(value:String):String=MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    fun rotation(day:Long,launch:String)="$day:$launch"
    fun bands(viewport:Float)=if(viewport.isFinite()&&viewport>0)viewPortBand(viewport) else 112f
    private fun viewPortBand(height:Float)=height/6f
    /** X explicitly offers named still renditions. The original URL stays
     * untouched in its acquisition record; preview fetch never asks for orig. */
    fun thumbnailAddress(address:String):String{
        val uri=runCatching{URI(address)}.getOrNull()?:return address
        if(!uri.host.orEmpty().equals("pbs.twimg.com",true)||!uri.path.orEmpty().startsWith("/media/"))return address
        val query=uri.rawQuery?:return address
        if(query.split('&').none{it.equals("name=orig",true)})return address
        return address.substringBefore('?')+"?"+query.split('&').joinToString("&"){
            if(it.equals("name=orig",true))"name=medium" else it
        }
    }
    fun discoveryDismissal(module:String,identity:String,edition:String)=key("work\u0000$module\u0000$identity\u0000$edition")
    fun reviewDismissal(key:String,evidence:List<String>)=key("review\u0000$key\u0000"+evidence.distinct().sorted().joinToString("\u0000"))
    fun suggestionKind(module:String,kind:String,meta:Map<String,String>):String=when(module){
        "Games"->meta["gameKind"]?.takeIf{it.isNotBlank()}?:kind.takeUnless{it=="original"}?:"Game"
        "Books"->when(meta["bookKind"]?.lowercase(Locale.ROOT)){"light-novel","light novel"->"Light novel";"web-novel","web novel"->"Web novel";else->meta["bookFormat"]?.takeIf{it.isNotBlank()}?: "Book"}
        "Audio"->meta["audioFormat"]?.takeIf{it.isNotBlank()}?: "Recording"
        else->kind.takeUnless{it=="original"}?.replaceFirstChar{it.uppercase()}.orEmpty()
    }
}
