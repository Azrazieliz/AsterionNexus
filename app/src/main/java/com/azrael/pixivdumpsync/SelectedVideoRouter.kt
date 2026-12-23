package com.azrael.pixivdumpsync

import com.asterion.videoflow.VideoSiteProfiles
import com.asterion.videoflow.WebDiscovery
import com.asterion.videoflow.HentaiHavenEpisodeSource
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine
import com.asterion.nexus.NexusCloudPublication
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.widget.Toast
import java.net.URI

/** Only an explicit selected page on an approved provider enters VideoFlow.
 * Index 'kind' is unreliable: a recognized video page may be labeled image.
 * Never submit a provider home/category listing as a video even if indexed
 * kind says video.
 */
internal object SelectedVideoRouter {
    /**
     * One selected-item entry point for catalog, search and public cards.
     * A HentaiHaven series contains multiple separate original episodes;
     * selecting it must show its actual published episodes instead of
     * queuing the series HTML as a failing video.
     */
    fun request(a:Activity,url:String,title:String,area:String):Boolean {
        if(!isSelectedVideo(area,url,"video"))return false
        val lane=when(area.uppercase()){
            "ADULT","PORN"->"ADULT"
            "HENTAI"->"HENTAI"
            else->"VIDEOS"
        }
        if(HentaiHavenEpisodeSource.isSeries(url)){
            val accepted=ModuleOriginalAgents.submitUser(a.applicationContext,lane,url){
                val result=runCatching {
                    check(AppPower.enabled(a)){"Resume downloads first"}
                    val doc=WebDiscovery.selectedDocument(url,a.applicationContext)
                    HentaiHavenEpisodeSource.episodes(doc,url)
                }
                a.runOnUiThread{
                    if(!PublisherAccessReview.foreground(a))return@runOnUiThread
                    result.onSuccess{episodes->
                        if(episodes.isEmpty()){
                            AlertDialog.Builder(a)
                                .setTitle("No accessible episodes")
                                .setMessage("The selected HentaiHaven series did "+
                                    "not publish an attributable episode list. "+
                                    "No unrelated video has been queued.")
                                .setPositiveButton("Close",null).show()
                        }else{
                            val labels=episodes.mapIndexed{index,episode->
                                "Episode "+(index+1)+" · "+
                                    episode.substringAfterLast('/').take(48)
                            }.toTypedArray()
                            AlertDialog.Builder(a)
                                .setTitle(title.take(90)+" · Select episode")
                                .setItems(labels){_,index->
                                    queueVideo(a,lane,episodes[index],title+" · "+
                                        labels[index].substringBefore(" · "))
                                }
                                .setNegativeButton("Cancel",null).show()
                        }
                    }.onFailure{
                        AlertDialog.Builder(a)
                            .setTitle("Episode list unavailable")
                            .setMessage("Check the publisher connection and retry the selected series.")
                            .setPositiveButton("Close",null).show()
                    }
                }
            }
            if(!accepted)busy(a)
            return true
        }
        queueVideo(a,lane,url,title)
        return true
    }
    private fun busy(a:Activity)=Toast.makeText(a,
        if(AppPower.enabled(a))"Request already in progress" else "Resume downloads first",Toast.LENGTH_SHORT).show()
    private fun queueVideo(a:Activity,lane:String,url:String,title:String){
        val app=a.applicationContext
        val selected=NexusCloudPublication.videoDestination(app)
        val accepted=ModuleOriginalAgents.submitUser(app,lane,url){
            val result=runCatching{
                check(AppPower.enabled(app)&&NexusCloudPublication.videoDestination(app)==selected)
                enqueueOriginal(app,url,title)
            }
            a.runOnUiThread{
                if(!a.isDestroyed&&!a.isFinishing)Toast.makeText(a,
                    result.getOrDefault("Could not confirm the selected video. Check Downloads and the TeraBox destination."),
                    Toast.LENGTH_LONG).show()
            }
        }
        if(!accepted)busy(a)
    }

    fun enqueueOriginal(context:Context,url:String,title:String):String{
        require(SourceIndexParser.safe(url)){"Invalid video source"}
        val (accepted,state)=VideoDb(context).use{db->
            val old=db.completedForUrl(url)
            if(old!=null){
                // A history flag is not Library custody. Reuse an actual
                // saved original; a genuinely missing original can be
                // selected again, but an unavailable connection cannot
                // authorize a duplicate acquisition.
                when(db.savedEvidence(old)){
                    com.asterion.videoflow.SavedVideoEvidence.ON_DEVICE,
                    com.asterion.videoflow.SavedVideoEvidence.CLOUD_RECEIPT->return "The exact original is already in Library"
                    com.asterion.videoflow.SavedVideoEvidence.MISSING->db.retryMissingSaved(old) to db.stateForUrl(url)
                    else->return "The saved original is still awaiting Library access verification"
                }
            }else db.addVideo(url,title,origin="user") to db.stateForUrl(url)
        }
        if(accepted){
            val started=VideoEngine.launch(context,false)
            return if(started)"Resolving the selected original" else "Selected video queued · waiting for the download worker"
        }
        return when(state){
            "publication_pending"->"Original verified · awaiting TeraBox publication"
            "cloud_pending"->"TeraBox acquisition awaiting verification"
            "done"->"Already acquired"
            null->error("Selected video is unavailable")
            else->"Selected video is already in activity"
        }
    }

    fun isSelectedVideo(area:String,url:String,kind:String?=null):Boolean {
        val validArea=area.uppercase() in setOf(
            "ADULT","HENTAI","VIDEOS","VIDEO","PORN")
        if(!SourceIndexParser.safe(url) || !validArea)return false
        // Legacy indexed rows may be labeled adult/hentai rather than video.
        // First-party selected-page recognition is stronger than the old
        // SourceIndex kind, but NEVER overrides a different content module.
        if(VideoSiteProfiles.isVideoPage(url))return true
        if(kind?.lowercase() !in setOf(
                "video","adult","hentai"))return false
        val uri=runCatching{URI(url)}.getOrNull()?:return false
        val path=uri.path.orEmpty().trim('/')
        if(path.isBlank())return false
        val parts=path.lowercase().split('/')
        if(parts.any{it in setOf("category","categories","tag","tags",
                "models","model","actors","actor","search","page","pages",
                "home","latest","popular","trending","privacy","login",
                "register","terms","about","contact","explore",
                "channels","channel","genres","genre","coming-soon",
                "uncensored","engsub","pornstar","pornstars",
                "torrents","downloads","trending-videos")})return false
        return VideoSiteProfiles.coveredHosts.any{known->
            VideoSiteProfiles.sameProvider("https://$known/",url)
        }
    }
}
