package com.azrael.galleryflow

import java.net.URI

/** Encode Unicode photo filenames only at the HTTP request boundary.
 * Keep the source's logical URL and stable database IDs unchanged.
 * toASCIIString preserves existing percent escapes and signed queries.
 */
internal object GalleryOriginalUrl {
    fun requestTarget(source:String):String {
        val uri=URI(source)
        require(uri.scheme in setOf("https","http") &&
            !uri.host.isNullOrBlank() &&
            uri.userInfo==null){"Expected public HTTP(S) gallery original"}
        return uri.toASCIIString()
    }

    /** Use HTTP URL resolution for query-only Location fields. A fragment
     * cannot select different file bytes, and two destinations are ambiguous. */
    fun redirect(current:String,locations:List<String>):String? {
        val location=locations.singleOrNull()?.trim()?:return null
        if('#' in location)return null
        return AdaptiveProviderUrl.resolve(current,location)?.takeUnless{it==current}
    }

    fun redirectReferer(referer:String?):String?=referer?.let{
        AdaptiveProviderUrl.parse(it)?.newBuilder()?.encodedPath("/")?.query(null)?.build()?.toString()
    }
}
