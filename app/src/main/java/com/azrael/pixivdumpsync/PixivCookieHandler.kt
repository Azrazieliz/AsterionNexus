package com.azrael.pixivdumpsync

import java.net.CookieHandler
import java.net.URI

/** A request keeps its original session even if another screen reconnects Pixiv. */
internal class PixivCookieHandler(private val delegate:CookieHandler?):CookieHandler(){
    @Volatile var currentCookie:()->String?={null}
    private val requestCookie=ThreadLocal<String>()
    fun <T> withSession(cookie:String,block:()->T):T{
        val previous=requestCookie.get()
        requestCookie.set(cookie)
        return try{block()}finally{if(previous==null)requestCookie.remove() else requestCookie.set(previous)}
    }
    private fun pixiv(uri:URI):Boolean{
        val host=uri.host?.lowercase(java.util.Locale.ROOT)?:return false
        return host=="pixiv.net"||host.endsWith(".pixiv.net")
    }
    override fun get(uri:URI,requestHeaders:MutableMap<String,MutableList<String>>):MutableMap<String,MutableList<String>>{
        if(!pixiv(uri))return delegate?.get(uri,requestHeaders)?:linkedMapOf()
        if(uri.scheme!="https")return linkedMapOf()
        val cookie=requestCookie.get()?:currentCookie()
        return if(cookie.isNullOrBlank())linkedMapOf() else linkedMapOf("Cookie" to mutableListOf(cookie))
    }
    override fun put(uri:URI,responseHeaders:MutableMap<String,MutableList<String>>){
        // Login owns Pixiv credential changes. A response for account A cannot
        // replace account B's session after an account switch.
        if(!pixiv(uri))delegate?.put(uri,responseHeaders)
    }
}
