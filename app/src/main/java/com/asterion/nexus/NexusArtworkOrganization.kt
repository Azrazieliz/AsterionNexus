package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.ailm.android.runtime.NexusArtworkCatalogStore
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.InterruptedIOException

/** Host adapter for the retained Core artwork pipeline, not a second
 * classifier. Only independently verified Core decisions can reach it. */
object NexusArtworkOrganization{
    data class Settings(val source:String,val destination:String,val enabled:Boolean,
                        val ticket:String="",val sourceId:Long=0,val destinationId:Long=0){
        internal val identified get()=ticket.isNotBlank()&&sourceId>0&&destinationId>0&&sourceId!=destinationId
        internal fun admits(current:Settings,sourceObject:Long,destinationObject:Long)=
            enabled&&this==current&&identified&&sourceId==sourceObject&&destinationId==destinationObject
    }
    internal fun matchesCatalogue(source:StandaloneRuntime.NexusRatingSource,
        uri:String,sha:String,remote:NexusCloudOperations.Remote,revision:FgCloudRevision.Selection)=
        source.uri==uri&&source.sha256==sha&&source.account==remote.account&&
            source.path==remote.path&&source.remoteId==remote.fsId&&source.bytes==remote.bytes&&
            remote.md5.isNotEmpty()&&remote.md5.equals(source.checksum,true)&&
            FgCloudRevision.canonicalMillis(source.modified?:0L)==revision.modified&&
            revision.path==remote.path&&revision.objectId==remote.fsId&&revision.size==remote.bytes&&
            revision.md5==remote.md5
    private val configuration=Any()
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_artwork_organization_v1",Context.MODE_PRIVATE)
    fun settings(c:Context,account:String)=synchronized(configuration){
        val saved=prefs(c)
        Settings(saved.getString("$account:source","").orEmpty(),
            saved.getString("$account:destination","").orEmpty(),
            saved.getBoolean("$account:enabled",false),
            saved.getString("$account:ticket","").orEmpty(),saved.getLong("$account:source_id",0),
            saved.getLong("$account:destination_id",0))
    }
    internal fun inside(path:String,root:String)=root.isNotBlank()&&root!="/"&&path.startsWith(root+"/")
    internal fun validateRoots(source:String,destination:String){
        fun checkPath(p:String){
            require(p.startsWith("/")&&p.length in 2..512&&!p.endsWith("/")&&!p.contains('\\')&&p.drop(1).split('/').all{it.isNotBlank()&&it!="."&&it!=".."&&it.none{c->c.isISOControl()}}){"Choose an existing, dedicated cloud folder"}
        }
        checkPath(source);checkPath(destination)
        require(source!=destination&&!inside(destination,source)){"Destination cannot be inside the ingress folder"}
    }
    fun configure(c:Context,account:String,source:String,destination:String,enabled:Boolean,
                  power:Any=com.azrael.pixivdumpsync.AppPower.ticket()){
        val p=prefs(c)
        val ticket=java.util.UUID.randomUUID().toString()
        synchronized(configuration){
            check(!enabled||com.azrael.pixivdumpsync.AppPower.current(c,power)){
                "Resume Nexus and confirm the folders again"
            }
            check(p.edit().putBoolean("$account:enabled",false).putString("$account:ticket",ticket).commit())
        }
        if(!enabled)return
        check(com.azrael.pixivdumpsync.AppPower.current(c,power)){"Resume Nexus before enabling artwork organization"}
        validateRoots(source,destination)
        val cloud=FgTeraboxClient.forScope(c,account)
        val sourceId=cloud.directoryIdentity(account,source)
        val destinationId=cloud.directoryIdentity(account,destination)
        check(sourceId>0&&destinationId>0&&sourceId!=destinationId){"Select distinct, verified folders"}
        cloud.listPage(source,1);cloud.listPage(destination,1)
        check(cloud.directoryIdentity(account,source)==sourceId&&cloud.directoryIdentity(account,destination)==destinationId){
            "Artwork folders changed while enabling"
        }
        synchronized(configuration){
            check(p.getString("$account:ticket",null)==ticket&&com.azrael.pixivdumpsync.AppPower.current(c,power)){
                "Artwork routing was paused or superseded"
            }
            check(p.edit().putString("$account:source",source).putString("$account:destination",destination)
                .putLong("$account:source_id",sourceId).putLong("$account:destination_id",destinationId)
                .putBoolean("$account:enabled",true).commit())
        }
    }
    fun install(c:Context){
        val app=c.applicationContext
        StandaloneRuntime.installNexusCloudArtworkMover{request->route(app,request)}
    }
    internal fun sequence(names:List<String>,prefix:String,extension:String):Int{
        val counter=NexusCanonicalNaming.Numbering(prefix,extension,true)
        names.forEach(counter::accept)
        return counter.next()
    }
    private data class Destination(val path:String,val objectId:Long)
    private fun existingFolder(c:Context,cloud:FgTeraboxClient,scope:String,parent:Destination,segment:String,stop:()->Boolean):Destination?{
        require(segment.isNotBlank()&&segment.length<=96&&!segment.contains('/')&&!segment.contains('\\')&&segment!="."&&segment!="..")
        var found:Destination?=null
        NexusOrganizationListing.walk(c,cloud,scope,parent.path,stop,parent.objectId){_,row->
            if(row.name.equals(segment,true)){
                check(found==null&&row.folder){"Destination folder conflicts with existing content"}
                found=Destination(row.path,row.id)
            }
        }
        return found
    }
    private fun verifyBytes(cloud:FgTeraboxClient,selected:FgCloudRevision.Selection,
        remote:NexusCloudOperations.Remote,sha:String,stop:()->Boolean,confirm:()->Unit){
        val checked=NexusCloudReadback.retryFresh(
            remote.bytes<=com.openlocal.office.core.FgRounderOriginalPreviews.MAX_ORIGINAL_PREVIEW_BYTES,
            stop,confirm){complete->
                val stream=if(complete)cloud.openCompleteVerificationStream(remote.path,selected)
                    else cloud.openVerificationStream(remote.path,remote.bytes,selected)
                stream.use{input->
                    var last=0L
                    NexusCloudReadback.read(input,remote.bytes,remote.md5,null,stop){bytes->
                        if(bytes-last>=4L*1024*1024){
                            cloud.requireScope(remote.account)
                            last=bytes
                        }
                    }
                }
            }
        confirm()
        check(checked==sha){"Cloud bytes no longer match the verified artwork"}
    }
    @Synchronized private fun route(c:Context,r:StandaloneRuntime.NexusCloudArtworkRequest):Map<String,Any>{
        fun blocked(reason:String)=mapOf("ok" to false,"status" to "cloud_review_required","message" to reason)
        val selected=runCatching{FgTeraboxDocumentsProvider.scopedFile(Uri.parse(r.sourceUri))}.getOrElse{return blocked("Explicitly scoped artwork source required")}
        val config=settings(c,selected.scope)
        if(!config.enabled)return blocked("Cloud artwork organization is not enabled")
        if(!config.identified)return blocked("Re-enable artwork routing to verify both saved folders")
        val inSource=inside(selected.path,config.source)
        if(!inSource&&!inside(selected.path,config.destination))return blocked("Artwork outside the configured source and destination")
        val power=com.azrael.pixivdumpsync.AppPower.ticket()
        fun stop()=Thread.currentThread().isInterrupted||!com.azrael.pixivdumpsync.AppPower.current(c,power)||
            (r.automationGeneration?.let{!StandaloneRuntime.automationRunIsCurrent(it)} ?: false)||
            settings(c,selected.scope)!=config
        return try{
            validateRoots(config.source,config.destination)
            check(r.bytes==selected.size&&r.bytes>0){"Artwork source size changed"}
            check(r.extension.isNotBlank()&&selected.path.substringAfterLast('.').equals(r.extension,true)){"Source extension changed"}
            check(r.folders.isNotEmpty()&&r.folders.size<=8&&r.prefix.isNotBlank()){"Incomplete canonical route"}
            val cloud=FgTeraboxClient.forScope(c,selected.scope)
            fun checkRoots(){
                check(!stop()){"Artwork organization paused"}
                val sourceObject=cloud.directoryIdentity(selected.scope,config.source)
                val destinationObject=cloud.directoryIdentity(selected.scope,config.destination)
                check(!stop()&&config.admits(settings(c,selected.scope),sourceObject,destinationObject)){
                    "Artwork folder changed. Verify both folders before enabling routing again."
                }
            }
            checkRoots()
            val evidence=checkNotNull(StandaloneRuntime.nexusRatingSource(r.imageId)){
                "Artwork source disabled or not in the current catalogue"
            }
            val pin=NexusViewerOriginalPin()
            val requested=FgTeraboxDocumentsProvider.revisionForUri(Uri.parse(r.sourceUri))
            fun current():NexusViewerOriginalPin.Bound{
                if(stop())throw InterruptedIOException("Artwork organization paused")
                cloud.requireScope(selected.scope)
                val row=cloud.selectedFileDetails(selected.path)
                cloud.requireScope(selected.scope)
                if(stop())throw InterruptedIOException("Artwork organization paused")
                return pin.bind(selected.scope,selected.path,r.bytes,requested,row)
            }
            val version=current().deferredRevision()
            val remote=NexusCloudOperations.Remote(selected.scope,version.objectId,selected.path,r.bytes,
                version.md5.orEmpty())
            check(matchesCatalogue(evidence,r.sourceUri,r.sha,remote,version)){
                "Cloud object or revision differs from its catalogue. Refresh artwork and review."
            }
            fun authorized()=!stop()&&StandaloneRuntime.nexusRatingSource(r.imageId)==evidence
            val parent=selected.path.substringBeforeLast('/').ifEmpty{"/"}
            val sourceId=if(parent==config.source)config.sourceId else cloud.directoryIdentity(selected.scope,parent)
            if(inSource){
                check(remote.fsId !in NexusCloudOperations.priorMoves(c,selected.scope,setOf(remote.fsId),::stop)){
                    "Prior move requires review"
                }
                verifyBytes(cloud,version,remote,r.sha,::stop){current()}
            }
            check(authorized()){"Artwork catalogue changed"}
            val destination=run{
                var target=Destination(config.destination,config.destinationId)
                for((index,segment) in r.folders.withIndex()){
                    val existing=existingFolder(c,cloud,selected.scope,target,segment,::stop)
                    if(existing==null){
                        check(authorized()){"Artwork catalogue changed"}
                        val proposed=r.folders.drop(index).fold(target.path,NexusCloudOperations::target)
                        return mapOf("ok" to true,"status" to "destination_missing","folder" to proposed,
                            "message" to "Proposed folder "+proposed+". The original stays in its current folder.")
                    }
                    target=existing
                }
                target
            }
            val target=destination.path
            if(!inSource){
                val name=selected.path.substringAfterLast('/')
                val counter=name.removePrefix(r.prefix+" ").removeSuffix("."+r.extension).toIntOrNull()
                check(counter!=null&&counter>0&&selected.path==NexusCloudOperations.target(target,r.prefix+" "+counter+"."+r.extension)){
                    "Existing organized artwork does not match the requested route"
                }
                check(!stop()){"Artwork organization paused"}
                val id=NexusCloudOperations.artworkReceipt(c,remote,r.imageId,r.sha,config.source)
                    ?:return blocked("No matching verified artwork move. Reconcile move history first.")
                verifyBytes(cloud,version,remote,r.sha,::stop){current()}
                check(authorized()&&sourceId==destination.objectId&&
                    cloud.directoryIdentity(selected.scope,target)==sourceId&&
                    NexusCloudOperations.artworkReceipt(c,remote,r.imageId,r.sha,config.source)==id){
                    "Prior artwork move is no longer current"
                }
                check(!stop()){"Artwork organization paused"}
                return mapOf("ok" to true,"status" to "already_organized","move_id" to id,"uri" to r.sourceUri,
                    "filename" to name,"sequence" to counter,"folder" to r.folders.joinToString("/"),"source_cleanup_pending" to false)
            }
            val sequence=NexusCanonicalNaming.Numbering(r.prefix,r.extension,true)
            NexusOrganizationListing.walk(c,cloud,selected.scope,target,::stop,destination.objectId){_,row->sequence.accept(row.name)}
            val counter=sequence.next()
            val filename=r.prefix+" "+counter+"."+r.extension
            check(filename.length<=255&&filename.toByteArray(Charsets.UTF_8).size<=255){"Canonical filename exceeds provider limit"}
            val targetPath=NexusCloudOperations.target(target,filename)
            check(!inside(targetPath,config.source)){"Destination overlaps ingress"}
            check(!stop()){"Artwork organization paused"}
            val binding=NexusCloudOperations.ArtworkBinding(r.imageId,r.sourceUri,r.sha,r.sourceFolder,r.sourceRelative,
                targetPath.removePrefix(config.destination+"/"))
            val folderUri=FgTeraboxDocumentsProvider.folderUriForAccount(selected.scope,target).toString()
            val targetUri=FgTeraboxDocumentsProvider.uriForAccount(selected.scope,targetPath,r.bytes).toString()
            val relocation=NexusArtworkCatalogStore.Relocation(r.imageId,selected.scope,remote.fsId,r.bytes,
                remote.md5,r.sha,r.sourceUri,targetUri,folderUri,folderUri)
            val catalogue=StandaloneRuntime.nexusArtworkCatalogStore()
            fun allowed()=authorized()&&catalogue.permitsRelocation(relocation)&&!stop()
            checkRoots()
            check(allowed()){"Artwork source or destination unavailable. Review the catalogue."}
            val receipt=NexusCloudOperations.move(c,remote,target,filename,true,binding,selected=version,
                destinationId=destination.objectId,expectedSourceId=sourceId,canProceed=::allowed)
            if(receipt.state!="MOVED")blocked("Remote move requires reconciliation: "+receipt.state)
            else mapOf("ok" to true,"status" to "organized","move_id" to receipt.id,"uri" to targetUri,
                "folder" to r.folders.joinToString("/"),"filename" to filename,"sequence" to counter,"source_cleanup_pending" to false)
        }catch(e:Exception){blocked(e.message?.take(160)?:e.javaClass.simpleName)}
    }
}
