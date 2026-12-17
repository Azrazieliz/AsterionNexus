package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.AppPower

/** Only fixed owner remedies cross the acquisition boundary. Do not copy
 * exception text, URLs, credentials or provider replies into job history. */
internal enum class NexusDownloadRequirement(val guidance:String,val needsNetwork:Boolean=false){
    POWER("Acquisition is paused. Resume it before submitting this download."),
    VPN("Downloads require an authorized Android VPN here. Connect it and make sure it includes Nexus, then try again.",true),
    VPN_ONLY_TRANSPORT("This download can’t use the saved site proxy. Select Android VPN in Network route, connect it, then try again.",true),
    ROUTE("Acquisition route unavailable. Check Network route for Android VPN or a supported proxy.",true),
    ROUTE_CHANGED("Acquisition route unavailable because it changed. Check Network route and retry the same download.",true),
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
        return null
    }
}
