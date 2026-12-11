package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.widget.Toast
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine
import com.azrael.galleryflow.SiteLoginActivity
import com.azrael.galleryflow.SiteSession
import org.json.JSONObject
import kotlin.concurrent.thread

/** Shared authorized retrieval. Access checks never invent subscriber credentials. */
object AuthenticatedItemDownloader {
    private const val PREF="asterion_access_retry"
    private const val PENDING="pending_item"
    private fun preferences(a:android.content.Context)=a.getSharedPreferences(PREF,Activity.MODE_PRIVATE)
    private fun clearPending(context:android.content.Context,url:String){
        val prefs=preferences(context)
        val pending=prefs.getString(PENDING,null)?:return
        if(runCatching{JSONObject(pending).optString("url")==url}.getOrDefault(false))
            prefs.edit().remove(PENDING).apply()
    }
    /** A selected publisher watch page is NOT itself a direct video file.
     * The generic image/archive resolver previously looked for static <a
     * download> and emitted "No verified original" before VideoFlow was
     * reached. Only actual approved, explicit video-page records use this
     * source-specific download engine; cards/listings remain excluded.
     */
    internal fun usesVideoEngine(item:IndexedItem):Boolean =
        SelectedVideoRouter.isSelectedVideo(item.area,item.url,item.kind)

    fun download(a:Activity,item:IndexedItem){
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
            val wasNew=VideoDb(a).use{
                it.addVideo(item.url,item.title,origin="user")
            }
            if(wasNew)VideoEngine.launch(a,false)
            Toast.makeText(a,
                if(wasNew)"Selected video queued for provider extraction"
                else "Video already queued or saved",Toast.LENGTH_LONG).show()
            return
        }
        if(item.area=="COMICS" && (NhentaiChapters.isGallery(item.url) ||
                BookEntryPolicy.series(item.url))){
            val added=ChapterQueue(a).use{it.enqueue(item.url,item.title)}
            if(added)ChapterArchives.start(a)
            Toast.makeText(a,if(added)"Complete edition queued in reading order"
                else "Already in Links & queue · progress retained",Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(a,"Resolving accessible original…",Toast.LENGTH_SHORT).show()
        val app=a.applicationContext
        val selectedScope=com.asterion.nexus.NexusCloudPublication.uploadScope(app)
        val accepted=ModuleOriginalAgents.submitUser(app,item.area,item.url){
            val found=runCatching{AuthorizedOriginalResolver.resolve(item.url,item.area,app)}
            // Ordinary file submission belongs to the accepted request, not
            // the Activity. Navigating away must not discard the resolved file.
            val file=found.getOrNull()
            if(file!=null&&file.kind!="video"&&!file.filename.endsWith(".torrent",true)){
                val outcome=runCatching{
                    val area=SelectedOriginalDestination.areaForName(file.filename,item.area)
                        ?:item.area.takeIf{it in ModuleOriginalAgents.MODULES}
                        ?:error("Original destination could not be verified")
                    check(AppPower.enabled(app)){"Downloads paused"}
                    val id=NexusDownloadStaging.enqueue(app,file.url,ModuleOriginalAgents.folder(area),
                        file.filename,file.referer,uploadScope=selectedScope)
                    clearPending(app,item.url)
                    if(id!=null)"Acquisition queued for TeraBox" else "This original is already tracked"
                }
                a.runOnUiThread{
                    if(!a.isDestroyed&&!a.isFinishing)Toast.makeText(a,
                        outcome.getOrElse{"Acquisition could not be queued: "+it.message.orEmpty().take(120)},
                        Toast.LENGTH_LONG).show()
                }
                return@submitUser
            }
            a.runOnUiThread{
                if(a.isDestroyed||a.isFinishing)return@runOnUiThread
                found.onSuccess{file->
                    clearPending(a,item.url)
                    val area=SelectedOriginalDestination.areaForName(file.filename,item.area)
                        ?:item.area.takeIf{it in ModuleOriginalAgents.MODULES}
                    if(area==null){
                        Toast.makeText(a,"Original destination could not be verified",Toast.LENGTH_LONG).show()
                        return@onSuccess
                    }
                    val folder=ModuleOriginalAgents.folder(area)
                    if(file.kind=="video"){
                        val wasNew=VideoDb(a).use{it.addVideo(file.url,item.title)}
                        if(wasNew)VideoEngine.launch(a,false)
                        Toast.makeText(a,if(wasNew)"Video queued" else
                            "Already in downloads",Toast.LENGTH_SHORT).show()
                    }else if(file.filename.endsWith(".torrent",true)){
                        ResourceDownloads.route(a,file.url,folder)
                    }else{
                        ResourceDownloads.downloadFile(a,file.url,folder,
                            file.filename,file.referer)
                    }
                }.onFailure{error->
                    val message=error.message.orEmpty()
                    val failure=error as? OriginalAccessException
                    // A public gallery without a direct-file link is a
                    // parser gap, not proof the user needs an account.
                    // Only an explicit authentication response may prompt login.
                    val requiresLogin=failure?.reason==OriginalAccessCause.SIGN_IN
                    val restricted=failure?.reason==OriginalAccessCause.ENTITLEMENT
                    if((requiresLogin || restricted) && SourceIndexParser.safe(item.source)){
                        val data=JSONObject().apply{
                            put("url",item.url);put("source",item.source)
                            put("title",item.title);put("area",item.area)
                            put("kind",item.kind);put("preview",item.preview)
                        }
                        preferences(a).edit().putString(PENDING,data.toString()).apply()
                        AlertDialog.Builder(a).setTitle(if(restricted)
                            "Access not granted by provider" else "Account session required")
                            .setMessage(if(restricted)
                                "The current account has no permission for this original. "+
                                "Use an account with the appropriate subscription, "+
                                "purchase or creator permission.\n\n"+message.take(180)
                                else "Connect an authorized account and retry the "+
                                    "original-file retrieval.\n\n"+message.take(180))
                            .setPositiveButton("CONNECT ACCOUNT"){_,_->
                                a.startActivity(Intent(a,SiteLoginActivity::class.java)
                                    .putExtra(SiteLoginActivity.EXTRA_URL,item.source))
                            }
                            .setNegativeButton("Close"){_,_->
                                preferences(a).edit().remove(PENDING).apply()
                            }.show()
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
                            else->"Original unavailable: "+message.take(180)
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
    fun resumeIfConnected(a:Activity){
        val saved=preferences(a).getString(PENDING,null)?:return
        val item=runCatching{
            val v=JSONObject(saved)
            IndexedItem(v.getString("url"),v.getString("title"),
                v.optString("preview").takeIf{it.isNotBlank()},
                v.getString("source"),v.getString("area"),v.optString("kind"),
                System.currentTimeMillis(),false)
        }.getOrElse{
            preferences(a).edit().remove(PENDING).apply();return
        }
        if(!SiteSession.bound(a,item.source))return
        AlertDialog.Builder(a).setTitle("Account connected")
            .setMessage("Retry original-file retrieval for "+item.title+"?")
            .setPositiveButton("RETRY"){_,_->download(a,item)}
            .setNegativeButton("Later",null).show()
    }
}
