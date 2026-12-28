package com.azrael.pixivdumpsync

import android.app.Activity
import android.widget.Toast
import com.asterion.nexus.NexusCloudPublication
import kotlin.concurrent.thread

/** Shared authorized retrieval. Access checks never invent subscriber credentials. */
object AuthenticatedItemDownloader {
    /** A selected publisher watch page is NOT itself a direct video file.
     * The generic image/archive resolver previously looked for static <a
     * download> and emitted "No verified original" before VideoFlow was
     * reached. Only actual approved, explicit video-page records use this
     * source-specific download engine; cards/listings remain excluded.
     */
    internal fun usesVideoEngine(item:IndexedItem):Boolean =
        SelectedVideoRouter.isSelectedVideo(item.area,item.url,item.kind)

    fun download(a:Activity,item:IndexedItem){
        val module=com.asterion.nexus.NexusDownloadV11Ingress.module(item.area)
        val target=if(XXXClubTorrentSource.isDetail(item.url))"Torrents" else module
        // Exact publisher work or gallery, never a preview URL guessed by
        // a competing transport. New Download owns discovery and delivery.
        com.asterion.nexus.NexusDownloadV11Ingress.review(a,item.url,target)
    }

    internal fun retry(a:Activity,request:PublisherAccessReview.Request,ticket:PublisherAccessReview.Ticket){
        // Retry remains an explicit review of the same selected work; this
        // does not silently reuse a different Library account or destination.
        com.asterion.nexus.NexusDownloadV11Ingress.review(a,request.item.url,
            com.asterion.nexus.NexusDownloadV11Ingress.module(request.item.area))
    }

    private fun resolve(a:Activity,item:IndexedItem,expectedScope:String?,retry:PublisherAccessReview.Ticket?){
        val app=a.applicationContext
        // The resolver and byte transfer do not obtain cloud write authority.
        // Carry the existing explicit destination even through a temporary
        // browser disconnect; publication revalidates the same binding.
        val selectedScope=try{NexusCloudPublication.directDestination(app)}catch(_:Exception){
            Toast.makeText(a,"Check your TeraBox connection first.",Toast.LENGTH_LONG).show();return
        }
        if(expectedScope!=null&&expectedScope!=selectedScope){
            Toast.makeText(a,"Waiting for the original destination.",Toast.LENGTH_LONG).show()
            return
        }
        val pending=retry?:PublisherAccessReview.capture(app,item,selectedScope)
        val videoDestination=NexusCloudPublication.videoDestination(app)
        Toast.makeText(a,"Resolving accessible original…",Toast.LENGTH_SHORT).show()
        val accepted=ModuleOriginalAgents.submitUser(app,item.area,item.url){
            val found=runCatching{
                check(AppPower.enabled(app))
                if(item.kind=="pdf"&&item.area in setOf("BOOKS","COMICS")){
                    check(SourceIndexDb(app).use{it.retainedPublisherPdf(item)}){"Selected publisher file changed"}
                    checkNotNull(BookEntryPolicy.selectedPublisherPdf(item)){"Selected publisher file changed"}
                }else AuthorizedOriginalResolver.resolve(item.url,item.area,app)
            }
            // Ordinary file submission belongs to the accepted request, not
            // the Activity. Navigating away must not discard the resolved file.
            val file=found.getOrNull()
            if(file!=null&&(file.kind=="video"||!file.filename.endsWith(".torrent",true))){
                val outcome=runCatching{
                    val area=SelectedOriginalDestination.areaForName(file.filename,item.area)
                        ?:item.area.takeIf{it in ModuleOriginalAgents.MODULES}
                        ?:error("Original destination could not be verified")
                    check(AppPower.enabled(app)){"Downloads paused"}
                    if(file.kind=="video"){
                        check(NexusCloudPublication.videoDestination(app)==videoDestination){"Video destination changed"}
                        val status=SelectedVideoRouter.enqueueOriginal(app,file.url,item.title)
                        PublisherAccessReview.remove(app,pending)
                        return@runCatching status
                    }
                    val id=NexusDownloadStaging.enqueue(app,file.url,ModuleOriginalAgents.folder(area),
                        file.filename,file.referer,uploadScope=selectedScope)
                    PublisherAccessReview.remove(app,pending)
                    if(id!=null)"Acquisition queued for TeraBox" else "This original is already tracked"
                }
                a.runOnUiThread{
                    if(!a.isDestroyed&&!a.isFinishing)Toast.makeText(a,
                        outcome.getOrElse{"Could not confirm this acquisition. Check Downloads and the TeraBox destination."},
                        Toast.LENGTH_LONG).show()
                }
                return@submitUser
            }
            val failure=found.exceptionOrNull() as? OriginalAccessException
            val accountRequired=(failure?.reason==OriginalAccessCause.SIGN_IN||failure?.reason==OriginalAccessCause.ENTITLEMENT)&&
                SourceIndexParser.safe(item.source)&&SourceIndexParser.safe(item.url)
            val ticket=if(accountRequired)runCatching{
                PublisherAccessReview.save(app,PublisherAccessReview.Request(
                    item,selectedScope,failure?.reason==OriginalAccessCause.ENTITLEMENT))
            }.getOrNull() else null
            a.runOnUiThread{
                if(a.isDestroyed||a.isFinishing)return@runOnUiThread
                found.onSuccess{file->
                    val area=SelectedOriginalDestination.areaForName(file.filename,item.area)
                        ?:item.area.takeIf{it in ModuleOriginalAgents.MODULES}
                    if(area==null){
                        Toast.makeText(a,"Original destination could not be verified",Toast.LENGTH_LONG).show()
                        return@onSuccess
                    }
                    val folder=ModuleOriginalAgents.folder(area)
                    if(!AppPower.enabled(app)||!PublisherAccessReview.foreground(a))return@onSuccess
                    runCatching{ResourceDownloads.route(a,file.url,folder)}.onFailure{
                        Toast.makeText(a,"Could not open this torrent selection.",Toast.LENGTH_LONG).show()
                    }
                }.onFailure{
                    // A public gallery without a direct-file link is a
                    // parser gap, not proof the user needs an account.
                    // Only an explicit authentication response may prompt login.
                    if(accountRequired){
                        if(ticket!=null&&a.hasWindowFocus())PublisherAccessReview.open(a,ticket)
                        else Toast.makeText(a,if(ticket==null)"Could not retain the publisher sign-in request. Select the item again."
                            else "Sign-in needed · Downloads → Options → Publisher sign-ins",Toast.LENGTH_LONG).show()
                    }else{
                        val summary=when(failure?.reason){
                            OriginalAccessCause.RATE_LIMIT->
                                "Provider rate-limited this request. Try again later."
                            OriginalAccessCause.ACCESS_RESTRICTED->
                                "HTTP 403: check the site's network route or connected account."
                            OriginalAccessCause.NOT_FOUND->
                                "Original no longer exists on the provider."
                            OriginalAccessCause.NO_ORIGINAL->
                                "No verified original found on this page; provider adapter needs a gallery/original parser."
                            else->"Original unavailable. Check your connection and try again."
                        }
                        Toast.makeText(a,summary,Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        if(!accepted)Toast.makeText(a,
            "Original already being retrieved or this module is unavailable",
            Toast.LENGTH_SHORT).show()
    }
    fun resumeIfConnected(a:Activity)=PublisherAccessReview.resume(a)
}
