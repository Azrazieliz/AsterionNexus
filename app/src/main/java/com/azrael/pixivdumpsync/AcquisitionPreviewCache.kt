package com.azrael.pixivdumpsync

import android.content.Context
import com.azrael.galleryflow.SiteSession
import com.openlocal.office.core.FgDerivedPreviewCache
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/** Acquisition previews are private derived images, not original downloads.
 * Include the publisher origin and the currently connected account in their
 * identity. Never persist raw cookies or use a cached login's pixels for
 * another connection. Compute access on the preview worker, not the UI. */
internal object AcquisitionPreviewCache {
    data class Access(val namespace:String,val isPublic:Boolean)

    private fun origin(url:String):String=runCatching{
        val uri=URI(url)
        val scheme=uri.scheme.orEmpty().lowercase(Locale.ROOT)
        val host=uri.host.orEmpty().lowercase(Locale.ROOT)
        if(scheme !in setOf("https","http")||host.isBlank()||uri.userInfo!=null)""
        else scheme+"://"+host+if(uri.port<0)"" else ":"+uri.port
    }.getOrDefault("")

    private fun hash(value:String):String=MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}

    private fun pixiv(url:String):Boolean{
        val host=runCatching{URI(url).host.orEmpty().lowercase(Locale.ROOT)}.getOrDefault("")
        return host=="pixiv.net"||host.endsWith(".pixiv.net")||host=="pximg.net"||host.endsWith(".pximg.net")
    }

    fun access(context:Context,url:String,referer:String?):Access {
        val publisher=referer.orEmpty()
        require(origin(url).isNotBlank()||origin(publisher).isNotBlank()){ "Invalid preview source" }
        val sites=listOf(publisher,url).filter{SiteSession.validLoginUrl(it)}
            .distinctBy{origin(it)}
        // A disconnected publisher may still have browser-owned cookies
        // in Android storage. They are not permission to display another
        // account's retained or freshly fetched authenticated preview.
        require(sites.none{SiteSession.explicitlyDisconnected(context,it)}){
            "Preview source disconnected"
        }
        val scopes=sites.map{site->
            val connected=SiteSession.bound(context,site)
            val cookie=SiteSession.cookie(context,site)
            origin(site)+":"+connected+":"+(cookie?.let(::hash)?:"none") to
                (connected||!cookie.isNullOrBlank())
        }
        // Pixiv's stable account identifier is sufficient when a verified
        // session rotates its token. Logout/reconnect changes access scope.
        val pixivAccount=if(pixiv(url)||pixiv(publisher))
            SessionStore.cookie(context)?.let{cookie->
                if(SessionStore.isLoggedIn(context))
                    SessionStore.pixivUserIdFromCookie(context)?.let{"account:"+it}?:hash(cookie)
                else hash(cookie)
            } else null
        val privateScope=pixivAccount!=null||scopes.any{it.second}
        val namespace=if(!privateScope)"public" else hash(
            scopes.joinToString("|"){it.first}+"|"+pixivAccount.orEmpty())
        return Access(namespace,!privateScope)
    }

    fun stillCurrent(context:Context,url:String,referer:String?,access:Access):Boolean=
        runCatching{this.access(context,url,referer)==access}.getOrDefault(false)

    fun identity(kind:String,url:String,referer:String?,access:Access):String=
        FgDerivedPreviewCache.identity("acquisition",kind,origin(referer.orEmpty()),
            url,access.namespace)
}
