package com.asterion.videoflow

/** Try the selected source first; iframe discovery may be empty, stale, or
 * blocklisted by a publisher without invalidating the user's source URL.
 * Alternatives retain their original order, and duplicates never rerun.
 */
internal object VideoCandidatePlan {
    private val wholeVideoExtensions=setOf("mp4","m4v","mkv","webm","mov")

    internal fun attachmentHttps(address:String):Boolean =
        address.startsWith("https://")&&WebDiscovery.isUrl(address)&&
            com.azrael.galleryflow.AdaptiveProviderUrl.parse(address)!=null

    /** A manually selected file is not a request to find similar files, a
     * playable fragment, or the HTML description of a media attachment. */
    internal fun exactManualAttachment(address:String,title:String,userRequested:Boolean):Boolean {
        if(!userRequested||!attachmentHttps(address))return false
        val uri=java.net.URI(address)
        if(uri.rawFragment!=null)return false
        val filename=uri.path.orEmpty().substringAfterLast('/')
        if(filename.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) !in wholeVideoExtensions)
            return false
        return NativeMediaDownloader.isNativeEligible(address,address)&&
            !VideoSiteProfiles.isVideoPage(address)&&
            !com.azrael.pixivdumpsync.AdaptiveProviderActions.isMediaDescription(address)&&
            !com.azrael.pixivdumpsync.ProviderRetirement.isRetired(address)&&
            !com.azrael.pixivdumpsync.RegistrationMedia.pictureOnlyPublisher(address)&&
            !FullLengthVideoPolicy.isExplicitPreview(title,address)
    }

    fun referer(selected:String,candidate:String):String? =
        selected.takeIf{it!=candidate}

    /** A configured, working per-site proxy permits publisher page discovery.
     * The legacy bare toggle without a relay must not send direct requests.
     */
    fun mayInspectPublisher(legacyProxy:Boolean,hidden:Boolean,
                            verifiedExitConfigured:Boolean):Boolean =
        !hidden && (!legacyProxy || verifiedExitConfigured)

    fun ordered(selected:String,providerAlternatives:List<String>,
                embeddedAlternatives:List<String>):List<String> {
        val preferred=EpornerOriginalSource.officialEmbed(selected)
        // Only Eporner uses the publisher-authorized embed FIRST: its
        // upstream watch-player hash parser is known broken. Every other
        // provider preserves the exact selected URL as its first candidate.
        return (listOfNotNull(preferred,selected)+
            providerAlternatives+embeddedAlternatives)
            .filter{it.isNotBlank()}.distinct()
    }
}
