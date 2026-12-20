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
    // GirlsTop's published image-original CDN is also picture-only.
    // Exclusion is broader than a gallery grant: never authorize an alias,
    // a sibling registration, or a new acquisition through this predicate.
    // Include the misspelt legacy registration for exclusion only. Never
    // rewrite its URL to a different host or grant a native gallery recipe.
    private val removedGalleryHosts = photoHosts + setOf("girlstop.top", "pirnpics.com")
    private val videoExcludedPhotoHosts = removedGalleryHosts + setOf("pixiv.net", "pximg.net")
    const val GALLERY_SOURCE_REMOVED="This website was removed. Saved originals and history are still available."
    fun removedGallerySource(vararg addresses:String?):Boolean = addresses.any{address->
        address?.let(::webUri)?.let{matchesHost(it,removedGalleryHosts)}==true
    }
    // Keep old registry keys and exact receipt identities after the active
    // default seed disappears. These names do not offer a new registration.
    val legacyGalleryPaths:Map<String,String> = photoHosts.associateWith{""}
    fun pictureOnlyPublisher(address:String?):Boolean =
        address?.let(::webUri)?.let{matchesHost(it,videoExcludedPhotoHosts)}==true
    fun mayUseModule(address:String,area:String):Boolean =
        !removedGallerySource(address)&&(!videoArea(area)||!pictureOnlyPublisher(address))
    fun mayRegisterWebsite(address:String,area:String):Boolean =
        !removedGallerySource(address)&&(!videoArea(area)||videoWatchAddress(address))

    private val cosplayHosts=setOf("buondua.net","buondua.com","everia.club","4khd.com",
        "4kgirl.com","kiutaku.com","cosplaytele.com")
    private val artworkHosts=setOf("pixiv.net","pximg.net")
    private fun webUri(address:String):URI?=runCatching{URI(address.trim())}.getOrNull()
        ?.takeIf{it.scheme?.lowercase(Locale.ROOT) in setOf("https","http")&&
            it.rawUserInfo==null&&!it.host.isNullOrBlank()}
    private fun matchesHost(uri:URI,domains:Set<String>):Boolean {
        val host=uri.host.lowercase(Locale.ROOT).trimEnd('.')
        return domains.any{host==it||host.endsWith("."+it)}
    }
    /** For presentation and exclusion only: this does not authorize an
     * account, a gallery scan or any sibling URL. Unlike the old root guard,
     * a known picture publisher's album, tag and pagination paths are not
     * video subscriptions. NotFans, PimpBunny, xChina and actual video
     * indices are not photo-only providers. */
    fun pictureWebsiteModule(address:String):String?=webUri(address)?.let(::pictureWebsiteModule)
    private fun pictureWebsiteModule(uri:URI):String?=when{
        matchesHost(uri,videoExcludedPhotoHosts)||matchesHost(uri,artworkHosts)->"ARTWORK"
        matchesHost(uri,cosplayHosts)->"COSPLAY"
        else->null
    }

    private val imageFiles=Regex("""(?i)\.(?:png|jpe?g|gif|webp|avif|bmp|heic|heif|tiff?|svg)$""")
    private val pictureKinds=setOf("image","gallery","album","cosplay","provider_album","xphoto")
    private val videoFiles=Regex("""(?i)\.(?:mp4|webm|mov|m4v|mkv|m3u8|mpd)$""")
    fun videoWatchAddress(address:String):Boolean = webUri(address)?.let{
        pictureWebsiteModule(it)==null&&!imageFiles.containsMatchIn(it.path.orEmpty())
    }==true

    /** A stale kind or movie suffix cannot override a picture-only publisher
     * or its exact recorded origin. Other mixed/gallery sites may still
     * publish legitimate direct video attachments. */
    fun pictureResult(address:String,kind:String?=null,origin:String?=null):Boolean{
        if(pictureOnlyPublisher(address)||pictureOnlyPublisher(origin))return true
        val uri=webUri(address)
        val path=uri?.path.orEmpty()
        if(imageFiles.containsMatchIn(path))return true
        if(videoFiles.containsMatchIn(path))return false
        return kind in pictureKinds||uri?.let(::pictureWebsiteModule)!=null||origin?.let(::pictureWebsiteModule)!=null
    }

    private val pictureAreas=setOf("ARTWORK","COSPLAY","COMICS","X")
    private val videoAreas=setOf("ADULT","HENTAI","VIDEOS")
    fun videoArea(area:String):Boolean=area in videoAreas
    private val monitorAreas=videoAreas+"CREATORS"
    fun cataloguePlacements(modules:Set<String>):Set<String> =
        if(modules.any{it in pictureAreas})modules+videoAreas else modules

    /** Scoped shelves show their own media. A mixed all-content listing is
     * not a video shelf; this test cannot create a route or a registration. */
    fun catalogueResult(source:String,placement:String?,address:String,kind:String?,origin:String?,videoOnly:Boolean):Boolean =
        !removedGallerySource(source,address,origin)&&
            (!(videoOnly||placement!=null&&videoArea(placement))||
                videoWatchAddress(source)&&!pictureResult(address,kind,origin))


    // Display placement is separate from route, receipts and scan grants.
    // Porn and Animation are video shelves too. Preserve non-video choices
    // and existing recipes, including explicit movie attachments to mixed sites.
    fun module(address:String,recipeArea:String,adapter:String,placement:String):String {
        if(!videoArea(placement))return placement
        pictureWebsiteModule(address)?.let{return it}
        return when{
            adapter==AdultGalleryActions.INDEX_ADAPTER->"ARTWORK"
            recipeArea in pictureAreas&&adapter!=AdaptiveProviderActions.PENDING->recipeArea
            webUri(address)?.let{imageFiles.containsMatchIn(it.path.orEmpty())}==true->"ARTWORK"
            else->placement
        }
    }
    fun mayPlace(site:IndexedSource,target:String):Boolean =
        !removedGallerySource(site.url)&&module(site.url,site.area,site.adapter,target)==target
    // An interrupted migration can still have a native album under
    // ADULT. No generic/video recipe inherits that album's authority.
    fun catalogueRecipe(site:IndexedSource):Boolean =
        !removedGallerySource(site.url)&&
            (site.adapter==AdultGalleryActions.INDEX_ADAPTER||mayUseModule(site.url,site.area))
    fun videoRecipe(site:IndexedSource):Boolean =
        site.area in monitorAreas&&site.adapter in setOf("native","generic")&&
            videoWatchAddress(site.url)
    fun videoPanel(site:IndexedSource):Boolean =
        videoRecipe(site)&&site.moduleArea in monitorAreas
    fun videoCatalogue(site:IndexedSource):Boolean =
        site.area in videoAreas&&videoWatchAddress(site.url)

    /** Keep source-backed photo catalogues reachable outside Video without
     * moving Pixiv account subscriptions to another workflow. */
    fun nativeArtworkWebsite(site:IndexedSource):Boolean =
        !removedGallerySource(site.url)&&site.moduleArea=="ARTWORK"&&!AdaptiveProviderActions.isRegistration(site.adapter)&&
            webUri(site.url)?.let{!matchesHost(it,artworkHosts)}==true

    fun kind(url: String, area: String): MediaKind? = when {
        pictureOnlyPublisher(url)||videoArea(area)&&pictureResult(url) -> MediaKind.IMAGE
        videoArea(area) -> MediaKind.VIDEO
        else -> null // A mixed/artwork module alone is not evidence of media kind.
    }

    fun label(kind: MediaKind?): String? = when(kind) {
        MediaKind.IMAGE -> "Image"
        MediaKind.VIDEO -> "Video"
        else -> null
    }

    const val PICTURE_WEBSITE="This is a picture source. Open Artwork, Cosplay, or its existing website controls."
}
