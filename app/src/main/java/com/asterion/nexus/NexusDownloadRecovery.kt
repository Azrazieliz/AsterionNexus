package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.AppPower

/** Only fixed owner remedies cross the acquisition boundary. Do not copy
 * exception text, URLs, credentials or provider replies into job history. */
internal enum class NexusDownloadRequirement(val guidance:String,val needsNetwork:Boolean=false){
    POWER("Acquisition is paused. Resume it before submitting this download."),
    VPN("Acquisition requires an active authorized Android VPN. Connect it, then retry.",true),
    ROUTE("Acquisition route unavailable. Check Network route for Android VPN or a supported proxy.",true),
    ROUTE_CHANGED("Acquisition route unavailable because it changed. Check Network route and retry the same download.",true),
    DNS("The source or configured proxy could not be resolved. Check the saved network route and Android DNS, then retry the same download.",true),
    NETWORK("The source could not be reached on the saved network route. Check the connection, then retry the same download.",true),
    ACCOUNT("Check Downloads → Options → TeraBox account. Browsing alone doesn’t select a download account."),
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
            return NexusDownloadRequirement.VPN
        // Resolution and connection failures do not withdraw a saved account
        // or destination grant. Keep the route; never fall back to another
        // network, proxy or source while recovering the exact request.
        if(reasons.any{it is java.net.UnknownHostException})return NexusDownloadRequirement.DNS
        if(reasons.any{it is java.net.ConnectException||it is java.net.NoRouteToHostException||
                it is java.net.SocketTimeoutException})return NexusDownloadRequirement.NETWORK
        return null
    }
}
