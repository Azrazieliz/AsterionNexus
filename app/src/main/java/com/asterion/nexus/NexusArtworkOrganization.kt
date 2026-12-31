package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.AppPower
import android.net.Uri
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.util.Locale

/** Host adapter for the retained Core artwork pipeline, not a second
 * classifier. Only independently verified Core decisions can reach it. */
object NexusArtworkOrganization{
    internal fun inside(path:String,root:String)=root.isNotBlank()&&root!="/"&&path.startsWith(root+"/")
    fun install(c:Context){
        val app=c.applicationContext
        StandaloneRuntime.installNexusCloudArtworkMover{request->route(app,request)}
        StandaloneRuntime.installNexusArtworkCategoryEvidence{pin->NexusArtworkCategoryEvidence.category(app,pin)
            ?:NexusAcquiredOrganization.acquiredArtworkCategory(app,pin)}
        StandaloneRuntime.installNexusArtworkCategoryPrediction{pin,ref,evidence->NexusE08CategoryReadout.observe(app,pin,ref,evidence)}
    }
    internal fun sequence(names:List<String>,prefix:String,extension:String):Int{
        val counter=NexusCanonicalNaming.Numbering(prefix,extension,true)
        names.forEach(counter::accept)
        return counter.next()
    }
    /** Canonical numbering is local to the actual physical parent. Virtual
     * series/character membership never requires a directory or a second file. */
    internal fun canonicalCounter(name:String,prefix:String,extension:String):Int? =
        Regex("^"+Regex.escape(prefix)+" ([1-9][0-9]*)\\."+Regex.escape(extension)+"$",RegexOption.IGNORE_CASE)
            .matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()?.takeIf{it>0}

    internal fun physicalTarget(currentParent:String,artworkRoot:String?,cosplayRoot:String?,category:String?):String {
        val root=when(category){"artwork"->artworkRoot;"cosplay"->cosplayRoot;else->null}
        // Retain already organized physical subfolders. Unknown media type
        // does not imply a category mismatch or authorize a guessed move.
        return if(category=="cosplay"&&root!=null)root else if(root==null||currentParent==root||inside(currentParent,root))currentParent else root
    }

    @Synchronized private fun route(c:Context,r:StandaloneRuntime.NexusCloudArtworkRequest):Map<String,Any>{
        fun blocked(reason:String,requiresReview:Boolean=false)=mapOf("ok" to false,"status" to if(requiresReview)"cloud_review_required" else "cloud_retry_required","message" to reason)
        val selected=runCatching{FgTeraboxDocumentsProvider.scopedFile(Uri.parse(r.sourceUri))}
            .getOrElse{return blocked("Explicitly scoped artwork source required")}
        val power=AppPower.ticket(c)
        fun stopFast()=Thread.currentThread().isInterrupted||!AppPower.current(c,power)||
            (r.automationGeneration?.let{!StandaloneRuntime.automationRunIsCurrent(it)} ?: false)
        fun stop()=stopFast()||r.decisionCurrent?.invoke()==false
        return try{
            check(!stop()){"Artwork organization paused"}
            check(r.bytes==selected.size&&r.bytes>0){"Artwork extent changed"}
            check(r.extension.isNotBlank()&&selected.path.substringAfterLast('.').equals(r.extension,true)){"Source extension changed"}
            check(r.folders.isNotEmpty()&&r.prefix.isNotBlank()){"Incomplete canonical route"}
            val pin=checkNotNull(StandaloneRuntime.nexusRatingSource(r.imageId)){"Artwork source is unavailable"}
            val reviewed=r.reviewedSource
            check((reviewed==null||reviewed==pin)&&pin.account==selected.scope&&pin.path==selected.path&&
                pin.uri==r.sourceUri&&pin.sha256==r.sha&&pin.bytes==r.bytes&&pin.remoteId!=null&&
                !pin.checksum.isNullOrBlank()&&(reviewed==null||r.decisionCurrent?.invoke()==true)){
                "Recognition no longer binds the selected original"
            }
            val cloud=FgTeraboxClient.forScope(c,selected.scope)
            val exact=NexusCloudOperations.exactFileDetails(cloud,selected.scope,selected.path)
            val remote=NexusCloudOperations.Remote(selected.scope,NexusOrganizationListing.objectId(exact),
                selected.path,exact.getString("size").toLong(),exact.optString("md5").lowercase(Locale.ROOT))
            check(exact.optString("path")==selected.path&&exact.optInt("isdir",-1)==0&&remote.bytes==r.bytes&&
                remote.fsId==pin.remoteId&&remote.md5.equals(pin.checksum,true)&&
                com.openlocal.office.core.FgCloudRevision.fromProviderSeconds(
                    com.openlocal.office.core.FgCloudRevision.number(exact,"server_mtime",0L))==com.openlocal.office.core.FgCloudRevision.canonicalMillis(pin.modified?:0L)){
                "TeraBox object differs from the verified analysis original"
            }
            // The Core staging stream already verified MD5 and source
            // revision and computed this exact SHA. A fresh same-revision
            // provider identity recheck is sufficient; don't download it again.
            val parent=selected.path.substringBeforeLast('/').ifEmpty{"/"}
            val category=r.categoryEvidence
            val root=when(category){
                "artwork"->NexusPublicationFolders.organizationRoot(c,cloud,selected.scope,"kuroha")
                "cosplay"->NexusPublicationFolders.organizationRoot(c,cloud,selected.scope,"kyora")
                else->null
            }
            if(category in setOf("artwork","cosplay")&&root==null)
                return blocked("The existing media category folder could not be verified")
            val target=physicalTarget(parent,root.takeIf{category=="artwork"}?.first,
                root.takeIf{category=="cosplay"}?.first,category)
            val targetId=if(root!=null&&target==root.first)root.second
                else cloud.directoryIdentity(selected.scope,target)
            // The visual Character decision and the actual acquisition
            // performer association are separate authorities. Never turn
            // a publisher account or a series title into a real person.
            val selection=com.openlocal.office.core.FgCloudRevision.Selection(selected.path,remote.fsId,remote.bytes,
                pin.modified?:return blocked("Exact artwork revision unavailable"),remote.md5)
            val cosplayer=if(category=="cosplay")NexusAcquiredOrganization.cosplayer(c,selected.scope,selection)
                ?:NexusCanonicalNaming.known(c,r.sha)?.takeIf{it.kind=="cosplay"}?.cosplayer
                ?:return blocked("Cosplayer identity is unresolved",requiresReview=true) else null
            val prefix=if(cosplayer!=null){
                val character=r.folders.lastOrNull()
                if(r.folders.size!=2||character==null||r.prefix!=character+" - "+r.folders.first())
                    return blocked("Cosplay Character identity is unresolved",requiresReview=true)
                character+" - "+cosplayer
            }else r.prefix
            fun current()=!stop()&&StandaloneRuntime.nexusRatingSource(r.imageId)==pin&&
                (cosplayer==null||cosplayer==(NexusAcquiredOrganization.cosplayer(c,selected.scope,selection)
                    ?:NexusCanonicalNaming.known(c,r.sha)?.takeIf{it.kind=="cosplay"}?.cosplayer))
            val name=selected.path.substringAfterLast('/')
            val oldCounter=canonicalCounter(name,prefix,r.extension)
            if(parent==target&&oldCounter!=null){
                check(current()&&!NexusCloudOperations.pendingConflicts(c,selected.scope,listOf(selected.path))){
                    "Artwork operation needs reconciliation"
                }
                check(cloud.directoryIdentity(selected.scope,parent)==targetId&&current()){"Artwork folder changed"}
                // A verified canonical name already present is genuine success,
                // not an invented move receipt. No journal or upload required.
                return mapOf("ok" to true,"status" to "already_organized","verified_noop" to true,
                    "uri" to r.sourceUri,"filename" to name,"sequence" to oldCounter,
                    "folder" to target,"source_cleanup_pending" to false)
            }
            val companions=NexusAutomaticOrganization.Companions(listOf(name))
            var sequence=NexusCanonicalNaming.Numbering(prefix,r.extension,true)
            val stem=name.substringBeforeLast('.').trimEnd()
            fun catalog(folder:String,terms:Array<String>,consume:(String,Long)->Unit):Boolean{
                val epoch=cloud.directoryObservationEpoch(selected.scope,folder)
                val result=FgTeraboxSearchIndex(c,cloud,selected.scope,null).use{index->
                    index.recentOrganizationNames(selected.scope,folder,terms){candidate,id->
                        if(stopFast())throw java.io.InterruptedIOException("Artwork organization paused")
                        consume(candidate,id)
                    }
                }
                check(cloud.directoryObservationEpoch(selected.scope,folder)==epoch){"Artwork folder changed"}
                return result
            }
            fun sourceName(candidate:String,id:Long){
                if(id!=remote.fsId)companions.observe(candidate)
                if(parent==target)sequence.accept(candidate)
            }
            val sourceFromCatalogue=stem.isNotEmpty()&&catalog(parent,
                if(parent==target)arrayOf(stem,prefix) else arrayOf(stem),::sourceName)
            if(!sourceFromCatalogue)NexusOrganizationListing.walk(c,cloud,selected.scope,parent,::stopFast){_,row->
                if(!row.folder)sourceName(row.name,row.id) else if(parent==target)sequence.accept(row.name)
            }
            check(current()){"Recognition or the original changed"}
            if(companions.protects(name))return blocked("This original has companion files. Review them together.",requiresReview=true)
            val targetFromCatalogue=if(parent==target)sourceFromCatalogue else catalog(target,arrayOf(prefix)){candidate,_->sequence.accept(candidate)}
            if(parent!=target&&!targetFromCatalogue)NexusOrganizationListing.walk(c,cloud,selected.scope,target,::stopFast,expectedParentId=targetId){_,row->
                sequence.accept(row.name)
            }
            var counter=sequence.next()
            // A stale local name cannot authorize an overwrite. If the
            // provider cannot prove this exact candidate free, obtain the
            // live destination list once instead of issuing a doomed move.
            if(targetFromCatalogue&&!runCatching{cloud.confirmedPathAbsent(selected.scope,
                    NexusCloudOperations.target(target,prefix+" "+counter+"."+r.extension))}.getOrDefault(false)){
                sequence=NexusCanonicalNaming.Numbering(prefix,r.extension,true)
                NexusOrganizationListing.walk(c,cloud,selected.scope,target,::stopFast,expectedParentId=targetId,refresh=true){_,row->
                    sequence.accept(row.name)
                }
                counter=sequence.next()
            }
            val filename=prefix+" "+counter+"."+r.extension
            check(filename.length<=255&&filename.toByteArray(Charsets.UTF_8).size<=255){"Canonical filename exceeds provider limit"}
            val targetPath=NexusCloudOperations.target(target,filename)
            check(current()&&cloud.directoryIdentity(selected.scope,target)==targetId&&current()){"Artwork destination changed"}
            val binding=NexusCloudOperations.ArtworkBinding(r.imageId,r.sourceUri,r.sha,r.sourceFolder,r.sourceRelative,targetPath)
            val receipt=NexusCloudOperations.move(c,remote,target,filename,true,binding,expectedDestinationId=targetId,canProceed={current()})
            if(receipt.state!="MOVED")blocked("Remote move requires reconciliation: "+receipt.state)
            else mapOf("ok" to true,"status" to "organized","move_id" to receipt.id,
                "uri" to FgTeraboxDocumentsProvider.uriForAccount(selected.scope,targetPath,r.bytes).toString(),
                "folder" to target,"filename" to filename,"sequence" to counter,"source_cleanup_pending" to false)
        }catch(e:Exception){blocked(e.message?.take(160)?:e.javaClass.simpleName)}
    }
}
