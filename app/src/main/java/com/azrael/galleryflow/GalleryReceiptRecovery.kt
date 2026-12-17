package com.azrael.galleryflow

/**
 * A verified transport receipt is local evidence, not publication. Only
 * the miss branch may open a publisher or verify a live cloud folder.
 * A validation or cancellation exception is not a cache miss.
 */
internal object GalleryReceiptRecovery {
    inline fun <T : Any> resume(recover: () -> T?, beforeFetch: () -> Unit, fetch: () -> T): T {
        val retained = recover()
        if (retained != null) return retained
        beforeFetch()
        return fetch()
    }
}
