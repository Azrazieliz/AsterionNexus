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
        com.asterion.nexus.NexusDownloadV11Ingress.review(a,url,com.asterion.nexus.NexusDownloadV11Ingress.module(area))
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
        // Explicit legacy caller is already reviewing this exact original.
        // Resolve through V11; an ambiguous source is not an admitted work.
        val module=if(HentaiHavenEpisodeSource.isSeries(url)||url.contains("hentai",true))"Hentai" else "Porn"
        val found=com.asterion.nexus.NexusDownloadV11Runtime.acquire(context,url,module,title){Thread.currentThread().isInterrupted}
        return if(found.size==1&&found.single().completeInventory)
            "Selected work admitted; verification and delivery pending"
        else "Choose the exact work in Download"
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
