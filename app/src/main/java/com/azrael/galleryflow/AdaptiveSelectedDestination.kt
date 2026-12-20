package com.azrael.galleryflow

import android.content.Context
import com.asterion.nexus.GalleryDestinationDeferred
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRequirement
import com.asterion.nexus.NexusPublicationFolders
import com.asterion.nexus.NexusRegistry
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONObject
import java.util.UUID

internal class AdaptiveGalleryAccountRequired(cause:Throwable?=null):java.io.IOException(
    "Reconnect the original TeraBox account before retrying this selection",cause)

/** An explicitly selected registered image/video album uses one immutable
 * account/folder object for all its originals, including after process death. */
internal data class AdaptiveSelectedDestination(val browser:String,val upload:String,
    val category:String,val path:String,val folder:Long){
    init{
        require(listOf(browser,upload).all{UUID.fromString(it).toString()==it})
        require(category in setOf("images","videos")&&folder>0L&&path==NduSettings.validateDirectory(path))
    }
    fun encode()=JSONObject().put("browser",browser).put("upload",upload).put("category",category)
        .put("path",path).put("folder",folder)
    fun identity()=listOf(browser,upload,category,path,folder.toString()).joinToString(""){"${it.length}:$it"}

    fun account(context:Context):NduSettings.UploadAccount{
        val found=NduSettings.uploadAccount(context,browser)
        if(found==null||found.scope!=upload||found.browserScope!=browser||
            !NduSettings.stillAuthorized(context,found)||NduSettings.browserForReceipt(context,upload)!=browser)
            throw AdaptiveGalleryAccountRequired()
        return found
    }
    fun requireFolder(context:Context){
        val expected=account(context)
        val cloud=FgTeraboxClient.forScope(context,browser)
        val observed=try{cloud.directoryIdentity(browser,path)}catch(problem:FgTeraboxClient.MetadataFailure){
            if(problem.sessionExpired)throw AdaptiveGalleryAccountRequired(problem)
            throw problem
        }
        if(observed!=folder)
            throw GalleryDestinationDeferred("The selected TeraBox folder was replaced or moved; no original was redirected")
        if(!NduSettings.stillAuthorized(context,expected)||NduSettings.browserForReceipt(context,upload)!=browser)
            throw AdaptiveGalleryAccountRequired()
    }

    fun matches(route:NexusRegistry.GalleryRoute?)=route!=null&&route.category==category&&
        route.accountScope==upload&&route.destination==path&&route.folderObject==folder

    fun reserve(context:Context,origin:String,actualCategory:String):NexusRegistry.GalleryRoute{
        if(actualCategory!=category)throw GalleryDestinationDeferred("Selected media no longer matches its download category")
        account(context)
        val registry=NexusRegistry(context)
        val route=registry.reserveAdaptiveGalleryMember(origin,category,upload,path,folder,browser)
        if(!matches(route)||registry.adaptiveGalleryBrowser(route.originKey)!=browser)
            throw GalleryDestinationDeferred("A different retained destination already owns this original")
        return route
    }
    companion object{
        fun decode(obj:JSONObject)=AdaptiveSelectedDestination(obj.getString("browser"),obj.getString("upload"),
            obj.getString("category"),obj.getString("path"),obj.getLong("folder"))

        /** Resolve with the authorized metadata API, off main, before
         * acknowledging an acquisition or opening publisher bytes. */
        fun capture(context:Context,category:String):AdaptiveSelectedDestination{
            val scope=NexusCloudPublication.directDestination(context)
                ?:throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
            val account=NduSettings.uploadAccounts(context).singleOrNull{it.scope==scope}
                ?:throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
            fun current(){
                if(NexusCloudPublication.directDestination(context)!=scope||
                    !NduSettings.stillAuthorized(context,account)||NduSettings.browserForReceipt(context,scope)!=account.browserScope)
                    throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
            }
            current()
            val explicit=NexusPublicationFolders.configuredForJob(context,scope,category)
            val path=NexusPublicationFolders.resolveForAccount(context,account,category)
            val cloud=FgTeraboxClient.forScope(context,account.browserScope)
            val folder=cloud.directoryIdentity(account.browserScope,path)
            if(folder<=0L||NexusPublicationFolders.configuredForJob(context,scope,category)!=explicit||
                explicit!=null&&explicit!=path)throw NexusDownloadBlocked(NexusDownloadRequirement.FOLDER)
            current()
            return AdaptiveSelectedDestination(account.browserScope,scope,category,path,folder)
        }
    }
}
