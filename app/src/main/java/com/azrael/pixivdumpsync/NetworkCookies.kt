package com.azrael.pixivdumpsync

import android.content.Context
import java.net.CookieHandler

object NetworkCookies {
    @Synchronized
    internal fun install(context:Context):PixivCookieHandler{
        val app=context.applicationContext
        val previous=CookieHandler.getDefault()
        val handler=previous as? PixivCookieHandler?:PixivCookieHandler(previous)
        handler.currentCookie={SessionStore.cookie(app)}
        if(previous!==handler)CookieHandler.setDefault(handler)
        return handler
    }
}
