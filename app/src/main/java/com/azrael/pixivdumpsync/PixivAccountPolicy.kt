package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusDownloadRecovery
import com.asterion.nexus.NexusDownloadRequirement
import com.asterion.videoflow.NetworkRoute
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException

/** These codes, not provider error text, can appear in the private import
 * receipt. A DNS failure is not proof of logout or a working VPN/proxy. */
internal enum class PixivAccountIssue(val guidance:String,val needsRoute:Boolean=false){
    DNS("Pixiv’s host or its configured proxy could not be resolved. Check the saved route and Android connection or DNS, then retry.",true),
    NETWORK("Pixiv could not be reached on the saved route. Check the Android connection or configured proxy, then retry.",true),
    ROUTE("Check Android’s network and the saved Pixiv route, then retry.",true),
    ACCOUNT("Verify the original Pixiv sign-in before resuming the import."),
    THROTTLED("Pixiv is rate limiting this request. Resume later."),
    RESPONSE("Pixiv did not confirm this request. The last confirmed progress is unchanged.")
}
internal class PixivAccountRequestException(val issue:PixivAccountIssue):IOException(issue.guidance)

internal object PixivAccountPolicy{
    private val origin=URI("https://www.pixiv.net")
    private val localeLanding=Regex("/[a-z]{2}/?")
    fun landing(selected:URI,next:URI?):Boolean=
        selected==origin.resolve("/")&&next!=null&&NetworkRoute.exactMetadataOrigin(origin,next)&&
            next.rawQuery==null&&localeLanding.matches(next.rawPath.orEmpty())

    fun loginRedirect(target:URI):Boolean{
        if(!target.scheme.equals("https",true)||target.rawUserInfo!=null||target.port !in setOf(-1,443))return false
        if(target.host.equals("accounts.pixiv.net",true))return true
        return NetworkRoute.exactMetadataOrigin(origin,target)&&target.path.orEmpty().let{
            it=="/login"||it=="/login.php"||it.endsWith("/login")
        }
    }

    fun cancelled(failure:Throwable):Boolean= failure is SyncCancelledException||failure is InterruptedException||
        failure is java.util.concurrent.CancellationException||
        failure is java.io.InterruptedIOException&&failure !is SocketTimeoutException

    fun issue(failure:Throwable):PixivAccountIssue{
        val reasons=generateSequence(failure){it.cause}.take(8).toList()
        reasons.filterIsInstance<PixivAccountRequestException>().firstOrNull()?.let{return it.issue}
        if(NexusDownloadRecovery.requirement(failure) in setOf(NexusDownloadRequirement.SITE_PROXY_UNSUPPORTED,NexusDownloadRequirement.ROUTE,
                NexusDownloadRequirement.ROUTE_CHANGED))return PixivAccountIssue.ROUTE
        if(reasons.any{it is UnknownHostException||it is IOException&&it !is HttpStatusException&&
                it.message.orEmpty().startsWith("Unable to resolve host ")})return PixivAccountIssue.DNS
        if(reasons.any{it is ConnectException||it is SocketTimeoutException||it is NoRouteToHostException})
            return PixivAccountIssue.NETWORK
        return when(reasons.filterIsInstance<HttpStatusException>().firstOrNull()?.code){
            401,403->PixivAccountIssue.ACCOUNT
            429->PixivAccountIssue.THROTTLED
            else->PixivAccountIssue.RESPONSE
        }
    }
}
