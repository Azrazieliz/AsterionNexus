package com.asterion.videoflow

import android.content.Context
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRecovery
import com.asterion.nexus.NexusDownloadRequirement
import com.asterion.nexus.NexusRegistry
import com.azrael.galleryflow.SiteSession
import com.azrael.pixivdumpsync.AlohaSources
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.SiteControls
import com.azrael.pixivdumpsync.SourceIndexDb
import com.openlocal.office.core.FgTeraboxClient
import java.util.UUID

/** Both selected surfaces must opt in with the same positive proof.
 * Existing VideoFlow and generic Direct receipts are never looked up by
 * URL or assigned a new destination. */
internal object SharedDirectVideo {
    private fun plainVideo(app:Context,address:String,title:String):Boolean{
        val host=SiteControls.key(address)
        return WebDiscovery.normalize(address)==address && PublicVideoConnection.samePublicOrigin(address,address) &&
            VideoCandidatePlan.exactManualAttachment(address,title,true) &&
            !FullLengthVideoPolicy.knownFullReferenceHost(address) &&
            VideoSiteProfiles.coveredHosts.none{VideoSiteProfiles.sameProvider("https://$it/",address)} &&
            AlohaSources.all.none{SiteControls.key(it.url)==host} &&
            !SourceIndexDb(app).use{it.hasRegisteredVideoPublisher(address)} &&
            SiteSession.mayUseAnonymousDirect(app,address)
    }

    /** Null is positively a different or unsupported selection; once the
     * known common route is being proven, unknown/failed evidence must
     * not fall through to a second scheduler. */
    private fun videoOutput(app:Context,fromSearch:Boolean)=!fromSearch||
        app.getSharedPreferences("video_options",Context.MODE_PRIVATE).getString("quality","")!="bestaudio/best"

    fun prepare(app:Context,address:String,title:String,referer:String?,filename:String?,
                fromSearch:Boolean):SharedDirectVideoPlan?{
        val video=videoOutput(app,fromSearch)
        if(!SharedDirectVideoPlan.compatible(address,referer,filename,anonymous=true,video=video)||
            !plainVideo(app,address,title))return null
        val power=NexusDownloadRecovery.power(app)
        val configured=NetworkRoute.configured(app,address)?:return null
        if(NetworkRoute.acquisitionMode(configured.mode)!="vpn")return null
        val scope=NexusCloudPublication.directDestination(app)?:return null
        val selection=NexusCloudPublication.videoDestination(app)?:return null
        val path=selection.second?:return null // a default/title guess is not folder ownership
        if(selection.first!=scope||path=="/"||NduSettings.validateDirectory(path)!=path)return null
        val owner=NduSettings.uploadAccounts(app).singleOrNull{it.scope==scope}
            ?:throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
        val browser=owner.browserScope
        if(NduSettings.browserForReceipt(app,scope)!=browser||
            !NduSettings.stillAuthorized(app,owner))throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
        val edge=NetworkRoute.bindSharedPublic(app,address)
        val cloud=FgTeraboxClient.forScope(app,browser)
        val id=try{
            cloud.requireScope(browser)
            check(cloud.sameAuthorizedSession(browser,owner.token))
            cloud.directoryIdentity(browser,path).also{
                check(cloud.sameAuthorizedSession(browser,owner.token))
            }
        }catch(interrupted:InterruptedException){throw interrupted}
        catch(failed:Exception){throw NexusDownloadBlocked(NexusDownloadRequirement.FOLDER,failed)}
        if(id<=0L||NexusCloudPublication.videoDestination(app)!=selection||
            NexusCloudPublication.directDestination(app)!=scope)
            throw NexusDownloadBlocked(NexusDownloadRequirement.FOLDER)
        check(NduSettings.stillAuthorized(app,owner)&&
            NduSettings.browserForReceipt(app,scope)==browser){"Video upload account changed"}
        if(!AppPower.current(app,power))throw NexusDownloadBlocked(NexusDownloadRequirement.POWER)
        check(plainVideo(app,address,title)&&videoOutput(app,fromSearch)){"Video selection changed while preparing"}
        edge.second.checkCurrent()
        return SharedDirectVideoPlan(address,browser,scope,path,id,edge.first)
    }

    fun recheckNewAdmission(app:Context,plan:SharedDirectVideoPlan,fromSearch:Boolean){
        if(NexusCloudPublication.directDestination(app)!=plan.upload||
            NexusCloudPublication.videoDestination(app)!=(plan.upload to plan.path))
            throw NexusDownloadBlocked(NexusDownloadRequirement.FOLDER)
        check(plainVideo(app,plan.url,checkNotNull(SharedDirectVideoPlan.publicLeaf(plan.url)))&&
            videoOutput(app,fromSearch)){"Video selection changed while preparing"}
        bind(app,plan,false).checkCurrent()
    }

    fun route(app:Context,job:UUID,plan:SharedDirectVideoPlan,sealed:String,owner:NexusRegistry.SharedPublicVideo,
              dispatched:Boolean=true):NexusRegistry.GalleryRoute{
        check((!dispatched||owner.phase()>0)&&owner.job()==job.toString()&&owner.key()==plan.key()&&owner.seal()==sealed)
        check(NduSettings.browserForReceipt(app,plan.upload)==plan.browser){"The original video account changed"}
        val origin=NexusDirectAcquisitionWorker.origin(job,plan.url)
        return checkNotNull(NexusRegistry(app).galleryRoute(origin)).also{
            check(it.originKey==owner.originKey()&&it.category=="videos"&&it.accountScope==plan.upload&&
                it.destination==plan.path&&it.folderObject==plan.folder){"The original video folder changed"}
        }
    }

    /** Do not change the stored output mode or acquire using a successor
     * account or route. Verified old bytes can still be recovered locally. */
    fun bind(app:Context,plan:SharedDirectVideoPlan,verifyFolder:Boolean):NetworkRoute.AcquisitionBinding{
        val account=NduSettings.uploadAccounts(app).singleOrNull{it.scope==plan.upload&&it.browserScope==plan.browser}
            ?:throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
        if(!NduSettings.cloudOnly(app)||!NduSettings.enabled(app)||!NduSettings.stillAuthorized(app,account)||
            !SiteSession.mayUseAnonymousDirect(app,plan.url))
            throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
        val (key,route)=NetworkRoute.bindSharedPublic(app,plan.url)
        if(key!=plan.egress)throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)
        if(verifyFolder){
            val current=try{
                val cloud=FgTeraboxClient.forScope(app,plan.browser)
                cloud.requireScope(plan.browser)
                check(cloud.sameAuthorizedSession(plan.browser,account.token))
                cloud.directoryIdentity(plan.browser,plan.path).also{
                    check(cloud.sameAuthorizedSession(plan.browser,account.token))
                }
            }catch(interrupted:InterruptedException){throw interrupted}
            catch(failed:Exception){throw NexusDownloadBlocked(NexusDownloadRequirement.FOLDER,failed)}
            if(current!=plan.folder)throw NexusDownloadBlocked(NexusDownloadRequirement.FOLDER)
            if(!NduSettings.stillAuthorized(app,account))throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
        }
        route.checkCurrent()
        return route
    }
}
