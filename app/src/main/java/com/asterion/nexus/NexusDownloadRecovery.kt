package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.AppPower

/** Only fixed owner remedies cross the acquisition boundary. Do not copy
 * exception text, URLs, credentials or provider replies into job history. */
internal enum class NexusDownloadRequirement(val guidance:String,val needsNetwork:Boolean=false){
    POWER("Acquisition is paused. Resume it before submitting this download."),
    SITE_PROXY_UNSUPPORTED("This download can’t use the saved site proxy. Choose Android connection in Network route, then retry.",true),
    ROUTE("Acquisition route unavailable. Check Android’s connection and the saved Network route.",true),
    TORRENT_ROUTE("Control’s current Tor route carries TCP only; native torrent peers require a verified UDP-capable Control route. Existing pieces are retained.",true),
    WEBVIEW_ROUTE("Authenticated site sessions require Control’s verified Android always-on block-without-VPN protection; other downloads can continue.",true),
    ROUTE_CHANGED("Acquisition route unavailable because it changed. Check Network route and retry the same download.",true),
    ACCOUNT("Open Library to connect or resume uploads."),
    FOLDER("Check Downloads → Options → Download destinations. Existing requests keep their original folder."),
    ANDROID("Android didn’t confirm the transfer service. Keep Nexus open and retry this download.")
}
internal class NexusDownloadBlocked(val requirement:NexusDownloadRequirement,cause:Throwable?=null):
    IllegalStateException(requirement.guidance,cause)

internal object NexusDownloadRecovery {
    fun power(context:Context):AppPower.Ticket{
        val power=AppPower.ticket(context)
        if(!AppPower.current(context,power))throw NexusDownloadBlocked(NexusDownloadRequirement.POWER)
        return power
    }
    fun requirement(failure:Throwable):NexusDownloadRequirement?{
        val reasons=generateSequence(failure){it.cause}.take(8).toList()
        reasons.filterIsInstance<NexusDownloadBlocked>().firstOrNull()?.let{return it.requirement}
        if(reasons.any{it is DestinationMappingRequired||it is DestinationMappingPending})
            return NexusDownloadRequirement.FOLDER
        if(reasons.any{it is GalleryDestinationDeferred})return NexusDownloadRequirement.ACCOUNT
        if(reasons.any{it is com.asterion.videoflow.NexusDirectAcquisition.RouteRequired})return NexusDownloadRequirement.ROUTE
        // Historical worker paths have a few fixed, app-authored failures.
        // Match their complete known messages, not the word VPN in an
        // arbitrary provider diagnostic.
        if(reasons.any{it.message=="Active Android VPN required for this site; connect a remote VPN exit"})
            return NexusDownloadRequirement.ROUTE
        return null
    }
}
