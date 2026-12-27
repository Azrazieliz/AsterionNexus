package com.asterion.videoflow

/** Presentation recognizes only the app's retained destination and route
 * diagnostics. A publisher denial is not permission to change network routes. */
internal object VideoDownloadRemedy {
    const val MISSING_DESTINATION="Open Library to connect or resume uploads."
    private const val PREVIOUS_DESTINATION="Choose a TeraBox download destination. Browsing alone doesn’t select where this video is saved."
    private const val OLD_DESTINATION="Sign in · Connect a TeraBox upload destination, then retry this video. Browsing alone does not choose a destination."
    internal const val RETAINED_DESTINATION="Retained original has no upload destination. Select TeraBox and retry."
    internal const val RETAINED_UNAVAILABLE="Could not verify the retained video. Its receipt was kept; no publisher download started."
    fun retainedDestination(reason:String?)=reason==RETAINED_DESTINATION
    fun missingDestination(reason:String?)=reason==MISSING_DESTINATION||reason==PREVIOUS_DESTINATION||reason==OLD_DESTINATION||retainedDestination(reason)

    enum class RouteFailure(val guidance:String){
        PROXY_UNSUPPORTED("This downloader uses Android’s connection. Clear the saved site proxy to retry it."),
        SETTINGS("Check the authorized network route for this source before retrying.")
    }

    fun routeFailure(reason:String?):RouteFailure?{
        val recorded=reason?.trim()?:return null
        val detail=recorded.substringAfter("Video transfer: ").substringAfter("Python extractor: ")
        return when{
            detail=="Downloads require an authorized Android VPN here. Connect it and make sure it includes Nexus, then try again."||
                detail=="Active Android VPN required for this site; connect a remote VPN exit"||
                detail.startsWith("Acquisition requires an active authorized Android VPN or a supported configured ")||
                detail=="Acquisition requires an active authorized Android VPN"->RouteFailure.SETTINGS
            detail==com.asterion.nexus.NexusDownloadRequirement.SITE_PROXY_UNSUPPORTED.guidance||
                detail=="This download can’t use the saved site proxy. Select Android VPN in Network route, connect it, then try again."->
                RouteFailure.PROXY_UNSUPPORTED
            detail==com.asterion.nexus.NexusDownloadRequirement.ROUTE.guidance||
                detail=="Acquisition route unavailable. Check Network route for Android VPN or a supported proxy."||
                detail=="Acquisition route unavailable because it changed. Check Network route and retry the same download."||
                detail=="Stored network route is invalid; repair the site route"||
                detail=="Configured proxy is invalid; correct the route before connecting"->RouteFailure.SETTINGS
            else->null
        }
    }
}
