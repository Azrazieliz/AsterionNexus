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
        if(!AppPower.enabled(a)){
            Toast.makeText(a,"Resume Nexus before adding a download",Toast.LENGTH_SHORT).show()
            return
        }
        if(XXXClubTorrentSource.isDetail(item.url)){
            ResourceDownloads.openTorrentSource(a,item.url,"Videos")
            return
        }
        // All Cosplay entry points must use the proven Kyora gallery
        // transaction. The generic original resolver extracted an isolated
        // JPEG and handed it to Android DownloadManager (provider-wide 403).
        if(item.area=="COSPLAY"){
            val owner=AlohaSources.by(AlohaArea.COSPLAY).firstOrNull{
                SiteControls.key(it.url)==SiteControls.key(item.source)
            }
            val album=owner?.let{site->
                when{
                    SiteBackfillProfiles.recognizesGalleryPage(site.url,item.url)->
                        item.url
                    SiteBackfillProfiles.recognizesGalleryPage(site.url,item.source)->
                        item.source
                    else->null
                }
            }
            if(owner==null || album==null){
                Toast.makeText(a,
                    "Choose a publisher gallery, not an isolated preview image",
                    Toast.LENGTH_LONG).show()
            }else thread(name="asterion-cosplay-native-original"){
                val ok=runCatching{
                    ApprovedCosplayActions.enqueueExactOriginal(
                        a,owner.url,album,item.title)
                }.getOrDefault(false)
                a.runOnUiThread{
                    if(!a.isDestroyed && !a.isFinishing)
                        Toast.makeText(a,
                            if(ok)"Kyora album queued; originals tracked in Downloads"
                            else "Selected album could not be queued",
                            Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        if(usesVideoEngine(item)){
            SelectedVideoRouter.request(a,item.url,item.title,item.area)
            return
        }
        if(item.area=="COMICS" && (NhentaiChapters.isGallery(item.url) ||
                BookEntryPolicy.series(item.url))){
            val app=a.applicationContext
            val selected=NexusCloudPublication.acquisitionDestination(app,"comics")
            val accepted=ModuleOriginalAgents.submitUser(app,item.area,item.url){
                val result=runCatching{
                    check(AppPower.enabled(app)&&NexusCloudPublication.acquisitionDestination(app,"comics")==selected)
                    require(com.azrael.galleryflow.GalleryListing.retainable(item.url.trim()))
                    val added=ChapterQueue(app).use{it.enqueue(item.url,item.title)}
                    if(added)ChapterArchives.start(app)
                    if(added)"Complete edition queued in reading order" else "Already in Links & queue · progress retained"
                }
                a.runOnUiThread{
                    if(!a.isDestroyed&&!a.isFinishing)Toast.makeText(a,
                        result.getOrDefault("Could not confirm the edition. Check Downloads and the selected destination."),
                        Toast.LENGTH_LONG).show()
                }
            }
            if(!accepted)Toast.makeText(a,"Edition request busy or downloads paused",Toast.LENGTH_SHORT).show()
            return
        }
        resolve(a,item,null,null)
    }

    internal fun retry(a:Activity,request:PublisherAccessReview.Request,ticket:PublisherAccessReview.Ticket){
        resolve(a,request.item,request.scope,ticket)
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
            Toast.makeText(a,"Reconnect the originally selected TeraBox account before retrying.",Toast.LENGTH_LONG).show()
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
