package com.azrael.pixivdumpsync

import com.azrael.galleryflow.MediaKind
import java.net.URI
import java.util.Locale

/** Classification travels with the publisher, not the current shelf. The
 * owner's explicit display-module moves must not change a transfer recipe.
 * No lookup here creates a registration, authorizes a scan or resolves media. */
internal object RegistrationMedia {
    /** Canonicalize site aliases, not albums, pages, models or categories. */
    fun key(url:String):String {
        val host=runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }
            .getOrDefault("").removePrefix("www.").removePrefix("m.")
            .removePrefix("fr.").removePrefix("en.")
        // Both BuonDua domains refer to the same native provider. Keep
        // historical subscriptions but never show independent site switches.
        return when(host){
            "buondua.com"->"buondua.net"
            "omg.xxx"->"omg.porn"
            // JAVIDEO publishes javideo.si as its own regional backup.
            "javideo.si"->"javideo.net"
            "dsav.app"->"dsysav.com"
            "novelbuddy.com"->"novelbuddy.me"
            else->host
        }
    }

    private val photoHosts = setOf("pornpics.com", "girlstop.info", "erosberry.com")
    fun photoPublisher(url: String): Boolean = key(url) in photoHosts

    private val videoAreas = setOf("ADULT", "HENTAI", "VIDEOS")
    fun kind(url: String, area: String): MediaKind? = when {
        photoPublisher(url) -> MediaKind.IMAGE
        area in videoAreas -> MediaKind.VIDEO
        else -> null // A mixed/artwork module alone is not evidence of media kind.
    }

    fun label(kind: MediaKind?): String? = when(kind) {
        MediaKind.IMAGE -> "Image"
        MediaKind.VIDEO -> "Video"
        else -> null
    }

    // Only the root registrations mis-seeded by the legacy Aloha defaults.
    // Keep independently selected watch paths and every original transfer.
    fun legacyPhotoWatch(address: String): Boolean {
        val url = address.trim()
        if (!photoPublisher(url)) return false
        val uri = URI(url)
        return (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") && uri.rawQuery == null
    }
}
