package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.AppPower
import android.net.Uri
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Locale

/** Host adapter for the retained Core artwork pipeline, not a second
 * classifier. Only independently verified Core decisions can reach it. */
object NexusArtworkOrganization{
    data class Settings(val source:String,val destination:String,val enabled:Boolean,
                        val ticket:String="",val sourceId:Long=0,val destinationId:Long=0){
        internal fun admits(current:Settings,sourceObject:Long,destinationObject:Long)=
            enabled&&this==current&&ticket.isNotEmpty()&&sourceId>0&&destinationId>0&&
                sourceId!=destinationId&&sourceId==sourceObject&&destinationId==destinationObject
    }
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
    internal fun configure(c:Context,account:String,previous:Settings,
                           from:NexusOrganizationFolders.Folder?,to:NexusOrganizationFolders.Folder?,
                           power:AppPower.Ticket){
        require((from==null)==(to==null))
        val p=prefs(c)
        val ticket=java.util.UUID.randomUUID().toString()
        synchronized(configuration){
            if(from!=null){
                check(AppPower.current(c,power)){"Resume Nexus and review these folders again."}
                check(previous==settings(c,account)){"Artwork settings changed. Open them again."}
            }
            check(p.edit().putBoolean("$account:enabled",false).putString("$account:ticket",ticket).commit())
        }
        if(from==null||to==null)return
        val source=from.path
        val destination=to.path
        fun current()=check(AppPower.current(c,power)){"Resume Nexus and review these folders again."}
        current()
        validateRoots(source,destination)
        val cloud=FgTeraboxClient.forScope(c,account)
        val sourceId=cloud.directoryIdentity(account,source)
        current()
        val destinationId=cloud.directoryIdentity(account,destination)
        check(from.matches(account,source,sourceId)&&to.matches(account,destination,destinationId)&&sourceId!=destinationId){
            "Artwork folders changed. Choose them again."
        }
        current();cloud.listPage(source,1);current();cloud.listPage(destination,1);current()
        check(cloud.directoryIdentity(account,source)==sourceId&&cloud.directoryIdentity(account,destination)==destinationId){
            "Artwork folders changed while enabling"
        }
        synchronized(configuration){
            check(p.getString("$account:ticket",null)==ticket&&AppPower.current(c,power)){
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
    private fun existingFolder(c:Context,cloud:FgTeraboxClient,scope:String,parent:String,segment:String,stop:()->Boolean):String?{
        require(segment.isNotBlank()&&segment.length<=96&&!segment.contains('/')&&!segment.contains('\\')&&segment!="."&&segment!="..")
        var found:String?=null
        NexusOrganizationListing.walk(c,cloud,scope,parent,stop){_,row->
            if(row.name.equals(segment,true)){
                check(found==null&&row.folder){"Destination folder conflicts with existing content"}
                found=row.path
            }
        }
        return found
    }
    private fun shaAndMd5(cloud:FgTeraboxClient,remote:NexusCloudOperations.Remote,stop:()->Boolean):Pair<String,String>{
        val sha=MessageDigest.getInstance("SHA-256");val md5=MessageDigest.getInstance("MD5")
        var count=0L
        cloud.open(remote.path).use{input->
            val b=ByteArray(131072)
            while(true){
                if(stop())throw InterruptedIOException("Artwork organization paused")
                val n=input.read(b);if(n<0)break;if(n==0)continue
                check(n<=remote.bytes-count){"Remote source exceeded expected length"}
                sha.update(b,0,n);md5.update(b,0,n);count+=n
            }
        }
        check(count==remote.bytes){"Remote source incomplete"}
        fun hex(md:MessageDigest)=md.digest().joinToString(""){String.format(Locale.ROOT,"%02x",it.toInt() and 255)}
        return hex(sha) to hex(md5)
    }
    @Synchronized private fun route(c:Context,r:StandaloneRuntime.NexusCloudArtworkRequest):Map<String,Any>{
        fun blocked(reason:String)=mapOf("ok" to false,"status" to "cloud_review_required","message" to reason)
        val selected=runCatching{FgTeraboxDocumentsProvider.scopedFile(Uri.parse(r.sourceUri))}.getOrElse{return blocked("Explicitly scoped artwork source required")}
        val config=settings(c,selected.scope)
        if(!config.enabled)return blocked("Cloud artwork organization is not enabled")
        val reviewed=r.reviewedSource
        if (reviewed != null && (reviewed.account != selected.scope || reviewed.path != selected.path ||
                reviewed.uri != r.sourceUri || reviewed.sha256 != r.sha || reviewed.bytes != r.bytes ||
                config.ticket.isBlank() || r.decisionCurrent?.invoke() != true))
            return blocked("The reviewed source or destination has changed. Check both folders.")
        val inSource=inside(selected.path,config.source)
        if(!inSource&&!inside(selected.path,config.destination))return blocked("Artwork outside the configured source and destination")
        val power=com.azrael.pixivdumpsync.AppPower.ticket(c)
        fun stop()=Thread.currentThread().isInterrupted||!com.azrael.pixivdumpsync.AppPower.current(c,power)||
            (r.automationGeneration?.let{!StandaloneRuntime.automationRunIsCurrent(it)} ?: false)||
            settings(c,selected.scope)!=config||r.decisionCurrent?.invoke()==false
        return try{
            validateRoots(config.source,config.destination)
            check(r.bytes==selected.size&&r.bytes in 1..(256L*1024*1024)){"Artwork source size not supported"}
            check(r.extension.isNotBlank()&&selected.path.substringAfterLast('.').equals(r.extension,true)){"Source extension changed"}
            check(r.folders.isNotEmpty()&&r.folders.size<=8&&r.prefix.isNotBlank()){"Incomplete canonical route"}
            val cloud=FgTeraboxClient.forScope(c,selected.scope)
            fun checkRoots(){
                check(!stop()){"Artwork organization paused"}
                if(config.ticket.isNotEmpty()){
                    val sourceObject=cloud.directoryIdentity(selected.scope,config.source)
                    val destinationObject=cloud.directoryIdentity(selected.scope,config.destination)
                    check(config.admits(settings(c,selected.scope),sourceObject,destinationObject)){
                        "Artwork folder changed. Verify both folders before enabling routing again."
                    }
                }
            }
            checkRoots()
            val remote=NexusCloudOperations.inspect(c,selected.scope,selected.path)
            check(remote.bytes==r.bytes&&remote.md5.isNotEmpty()){"Remote identity or checksum unavailable"}
            if (reviewed != null) {
                check(remote.fsId==reviewed.remoteId && remote.md5.equals(reviewed.checksum,true)) {
                    "TeraBox object differs from the reviewed original"
                }
                val name=selected.path.substringAfterLast('/')
                val parent=selected.path.substringBeforeLast('/').ifEmpty { "/" }
                val companions=NexusAutomaticOrganization.Companions(listOf(name))
                NexusOrganizationListing.walk(c,cloud,selected.scope,parent,::stop,refresh=true) { _,row ->
                    if (!row.folder && row.id!=remote.fsId) companions.observe(row.name)
                }
                if (companions.protects(name)) return blocked("This original has companion files. Review them together.")
            }
            if(inSource)check(remote.fsId !in NexusCloudOperations.priorMoves(c,selected.scope,setOf(remote.fsId),::stop)){"Prior move requires review"}
            if(inSource){
                val (sha,md5)=shaAndMd5(cloud,remote,::stop)
                check(sha==r.sha&&md5==remote.md5){"Cloud bytes no longer match Core analysis"}
            }
            var target=config.destination
            for((index,segment) in r.folders.withIndex()){
                val existing=existingFolder(c,cloud,selected.scope,target,segment,::stop)
                if(existing==null){
                    val proposed=r.folders.drop(index).fold(target,NexusCloudOperations::target)
                    return mapOf("ok" to true,"status" to "destination_missing","folder" to proposed,
                        "message" to "Proposed folder "+proposed+". The original stays in its current folder.")
                }
                target=existing
            }
            if(!inSource){
                val name=selected.path.substringAfterLast('/')
                val counter=name.removePrefix(r.prefix+" ").removeSuffix("."+r.extension).toIntOrNull()
                check(counter!=null&&counter>0&&selected.path==NexusCloudOperations.target(target,r.prefix+" "+counter+"."+r.extension)){
                    "Existing organized artwork does not match the requested route"
                }
                check(!stop()){"Artwork organization paused"}
                val id=NexusCloudOperations.artworkReceipt(c,remote,r.imageId,r.sha,config.source)
                    ?:return blocked("No matching verified artwork move. Reconcile move history first.")
                val (actualSha,actualMd5)=shaAndMd5(cloud,remote,::stop)
                check(actualSha==r.sha&&actualMd5==remote.md5&&
                    NexusCloudOperations.artworkReceipt(c,remote,r.imageId,r.sha,config.source)==id){
                    "Prior artwork move is no longer current"
                }
                check(!stop()){"Artwork organization paused"}
                return mapOf("ok" to true,"status" to "already_organized","move_id" to id,"uri" to r.sourceUri,
                    "filename" to name,"sequence" to counter,"folder" to r.folders.joinToString("/"),"source_cleanup_pending" to false)
            }
            val sequence=NexusCanonicalNaming.Numbering(r.prefix,r.extension,true)
            NexusOrganizationListing.walk(c,cloud,selected.scope,target,::stop){_,row->sequence.accept(row.name)}
            val counter=sequence.next()
            val filename=r.prefix+" "+counter+"."+r.extension
            check(filename.length<=255&&filename.toByteArray(Charsets.UTF_8).size<=255){"Canonical filename exceeds provider limit"}
            val targetPath=NexusCloudOperations.target(target,filename)
            check(!inside(targetPath,config.source)){"Destination overlaps ingress"}
            check(!stop()){"Artwork organization paused"}
            val binding=NexusCloudOperations.ArtworkBinding(r.imageId,r.sourceUri,r.sha,r.sourceFolder,r.sourceRelative,
                targetPath.removePrefix(config.destination+"/"))
            checkRoots()
            val receipt=NexusCloudOperations.move(c,remote,target,filename,true,binding,canProceed={
                !stop() && (reviewed == null || r.decisionCurrent?.invoke() == true)
            })
            if(receipt.state!="MOVED")blocked("Remote move requires reconciliation: "+receipt.state)
            else mapOf("ok" to true,"status" to "organized","move_id" to receipt.id,"uri" to FgTeraboxDocumentsProvider.uriForAccount(selected.scope,targetPath,r.bytes).toString(),
                "folder" to r.folders.joinToString("/"),"filename" to filename,"sequence" to counter,"source_cleanup_pending" to false)
        }catch(e:Exception){blocked(e.message?.take(160)?:e.javaClass.simpleName)}
    }
}
