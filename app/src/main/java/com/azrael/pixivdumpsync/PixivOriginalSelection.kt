package com.azrael.pixivdumpsync

import java.net.URI

/** Pixiv's original artwork CDN route and exact artwork identity.
 * Use provider-returned originals; never manufacture a URL from a preview. */
internal object PixivOriginalSelection{
    fun isOriginal(address:String,artwork:String,page:Int?=null):Boolean{
        if(!artwork.matches(Regex("[0-9]+")))return false
        val uri=runCatching{URI(address)}.getOrNull()?:return false
        val host=uri.host?.lowercase(java.util.Locale.ROOT)?:return false
        val path=uri.path.orEmpty()
        return uri.scheme=="https"&&uri.userInfo==null&&uri.port in setOf(-1,443)&&
            uri.fragment==null&&(host=="pximg.net"||host.endsWith(".pximg.net"))&&
            path.startsWith("/img-original/")&&
            path.substringAfterLast('/').matches(Regex(Regex.escape(artwork)+"_p"+(page?.toString()?:"[0-9]+")+"[.][A-Za-z0-9]+"))
    }
}
