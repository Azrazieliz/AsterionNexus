package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.azrael.pixivdumpsync.NduRemoteReceipt
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgPermanentStorage
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** One permanent account and one verified bytes publication route. Persist
 * the approved account/folder identity before any write, even if a process
 * is killed after a remote mutation but before the common engine receives
 * its final receipt. No provider upload is delegated to a serial donor queue. */
internal object NexusDownloadV11Publication:NexusDownloadV11Contract.Publication {
    private val categories=setOf("images","kuroha","kyora","x","comics","books","videos","games","assets","koikatsu","audio","originals")
    private fun digest(text:String)=MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun root(c:Context)=File(c.noBackupFilesDir,"nexus-download-v11-publication").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun atomic(c:Context,key:String)=AtomicFile(File(root(c),key+".json"))
    private fun read(c:Context,key:String):JSONObject?{
        val a=atomic(c,key);if(!a.baseFile.exists()&&!File(a.baseFile.path+".bak").exists())return null
        return JSONObject(a.openRead().bufferedReader().use{it.readText()})
    }
    private fun save(c:Context,key:String,value:JSONObject){
        val a=atomic(c,key);val out=a.startWrite()
        try{out.write(value.toString().toByteArray());a.finishWrite(out)}catch(t:Throwable){a.failWrite(out);throw t}
    }
    private fun account(c:Context):NduSettings.UploadAccount{
        val owner=FgPermanentStorage.current(c)?.takeUnless{it.paused||it.expired}?:throw IOException("Verified permanent Library unavailable")
        return (NduSettings.uploadAccount(c,owner.browser)?:throw IOException("Verified permanent Library unavailable")).also{
            require(it.scope==owner.upload&&it.browserScope==owner.browser&&it.cipherIdentity==owner.generation&&NduSettings.stillAuthorized(c,it))
        }
    }
    private fun category(work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output):String?{
        val meta=JSONObject(work.metadata);val members=work.members.filter{it.id in output.memberIds}
        val declared=JSONObject(output.metadata).optString("destinationCategory").takeIf{it in categories}
            ?:meta.optString("destinationCategory").takeIf{it in categories}
        if(output.module==work.module&&declared!=null)return declared
        return when(output.module){
            "Artworks"->if(members.any{it.url.contains("://x.com/")||it.url.contains("://twitter.com/")||it.url.contains("pbs.twimg.com/")}||
                work.sourceId.startsWith("x:",true))"x" else "kuroha"
            "Cosplays"->"kyora"
            "Porn","Hentai"->"videos"
            "Books"->if(meta.optString("bookType")=="illustrated"||output.mime in setOf("application/vnd.comicbook+zip","application/x-cbz")||output.name.endsWith(".zip",true))"comics" else "books"
            "Games"->"games"
            "Audio"->"audio"
            "3D Assets"->if(meta.optBoolean("koikatsu"))"koikatsu" else "assets"
            else->null
        }
    }
    private data class Destination(val base:String,val baseId:Long,val relative:String){
        val folder get()=if(relative.isBlank())base else base.trimEnd('/')+"/"+relative
    }
    private fun destination(c:Context,account:NduSettings.UploadAccount,cloud:FgTeraboxClient,
                            work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output):Destination{
        val metadata=JSONObject(work.metadata);val outputMetadata=JSONObject(output.metadata)
        val custom=output.module !in NexusDownloadV11Contract.modules
        val category=if(custom)null else category(work,output)
        val explicit=outputMetadata.optString("destinationFolder").takeIf{it.isNotBlank()}
            ?:metadata.optJSONObject("destinationFolders")?.optString(output.module)?.takeIf{it.isNotBlank()}
            ?:metadata.optString("destinationFolder").takeIf{it.isNotBlank()&&output.module==work.module}
        val configured=category?.let{NexusPublicationFolders.configuredForJob(c,account.scope,it)}
        if(metadata.has("uploadScope"))require(metadata.optString("uploadScope")==account.scope){"Retained acquisition belongs to another account"}
        if(metadata.has("legacyRequest")||metadata.has("legacyDestination")){
            require(metadata.optBoolean("legacyAccountVerified")&&metadata.optBoolean("legacyDestinationVerified")&&
                metadata.optString("uploadScope")==account.scope&&metadata.optString("legacyCategory")==category&&
                configured!=null&&metadata.optString("legacyDestination")==configured){"Retained acquisition requires exact original account and destination mapping"}
        }
        // A custom module's owner-selected, account-scoped binding is the
        // only authority. Source recipes cannot redirect its destination.
        val customBinding=if(custom)NexusDownloadV11Store(c).use{it.destination(output.module,"default")}
            ?:throw DestinationMappingRequired("Choose an existing Library folder for "+output.module) else null
        if(customBinding!=null){
            require(customBinding.account==account.browserScope){"Custom Library destination belongs to another account"}
            require(explicit==null||explicit==customBinding.path){"Source destination conflicts with the selected custom Library folder"}
        }
        val base=when{
            customBinding!=null->customBinding.path
            configured!=null->configured
            explicit!=null->NexusPublicationFolders.requireExisting(cloud,account.browserScope,explicit)
            category!=null->NexusPublicationFolders.existingForV11(c,account,category)
            else->throw DestinationMappingRequired("Choose an existing Library folder for "+output.module)
        }
        val path=output.relativePath
        require(!path.startsWith('/')&&path.split('/').all{it.isNotBlank()&&it!="."&&it!=".."&&it.none{ch->ch.code==92||ch.isISOControl()}}){"Invalid package member path"}
        val relativeDirectory=path.substringBeforeLast('/',"")
        // The category root must already exist and is never invented.
        val (root,rootId)=NexusPublicationFolders.requireIdentity(cloud,account.browserScope,base)
        if(customBinding!=null)require(root==customBinding.path&&rootId==customBinding.remoteId){"Selected custom Library folder was replaced or moved"}
        return Destination(root,rootId,relativeDirectory)
    }
    private fun ensureFolder(c:Context,account:NduSettings.UploadAccount,cloud:FgTeraboxClient,destination:Destination,stop:()->Boolean):Pair<String,Long>{
        fun current()=!stop()&&!Thread.currentThread().isInterrupted&&NduSettings.stillAuthorized(c,account)
        fun checkRoot(){require(current());cloud.requireScope(account.browserScope);require(cloud.directoryIdentity(account.browserScope,destination.base)==destination.baseId){"Verified Library category root changed"}}
        checkRoot()
        var parent=destination.base;var id=destination.baseId
        for(name in destination.relative.split('/').filter{it.isNotEmpty()}){
            val child=parent.trimEnd('/')+"/"+name
            val parentPath=parent;val parentId=id
            id=NexusPublicationLock.withFolderLock(c.filesDir,account.browserScope,parentPath,{!current()}){
                checkRoot();require(cloud.directoryIdentity(account.browserScope,parentPath)==parentId)
                if(cloud.existingDirectory(child))cloud.directoryIdentity(account.browserScope,child)
                else{
                    // Exact required child derived from the already pinned
                    // work/artist/package path. Reconcile an uncertain create
                    // before any further operation; rtype=0 never overwrites.
                    var failure:Exception?=null
                    var created:Long?=null
                    try{created=cloud.createDirectorySelected(account.browserScope,parentPath,parentId,name,{current()})}
                    catch(e:Exception){failure=e}
                    checkRoot()
                    if(!cloud.existingDirectory(child))throw failure?:IOException("Required child folder is not verified")
                    cloud.directoryIdentity(account.browserScope,child).also{actual->require(created==null||actual==created)}
                }
            }
            require(id>0);parent=child
        }
        return parent to id
    }
    private fun receipt(row:JSONObject)=NexusDownloadV11Contract.Receipt(row.getString("account"),row.getString("path"),row.getLong("remoteId"),row.getLong("bytes"),row.getString("sha256"),row.getString("checksum"))
    private fun json(r:NexusDownloadV11Contract.Receipt,modified:Long,name:String,mime:String)=JSONObject()
        .put("account",r.account).put("path",r.path).put("remoteId",r.remoteId).put("bytes",r.bytes).put("sha256",r.sha256)
        .put("checksum",r.checksum).put("modified",modified).put("name",name).put("mime",mime)
    private fun proofKey(r:NexusDownloadV11Contract.Receipt)=digest("remote\n"+r.account+"\n"+r.remoteId+"\n"+r.sha256)
    private fun admit(c:Context,cloud:FgTeraboxClient,r:NexusDownloadV11Contract.Receipt,modified:Long,name:String,mime:String){
        require(modified>0)
        cloud.requireScope(r.account)
        NexusRegistry(c).registerVerifiedRemote(r.sha256,r.account,r.remoteId,r.path,r.bytes,r.checksum,mime,name)
        FgTeraboxSearchIndex(c,cloud,r.account,null).use{it.noteVerifiedFile(r.account,r.path,r.bytes,r.remoteId,r.checksum,modified,null)}
        save(c,proofKey(r),json(r,modified,name,mime))
        // Preserve the existing incremental preview/corpus observers.
        NexusPreviewPreparation.onCatalogueChanged(c)
        com.azrael.pixivdumpsync.DownloadStateSignals.changed(c)
    }

    /** The original display name remains preferred. An already occupied
     * unrelated path gets a deterministic content suffix, never overwrite.
     * Choose and persist the physical target before authorizing a file write. */
    private fun collisionName(context:Context,cloud:FgTeraboxClient,scope:String,folder:String,
                              output:NexusDownloadV11Contract.Output,sha:String,stop:()->Boolean):String{
        val original=com.azrael.pixivdumpsync.NduTeraboxClient.safeFileName(output.name)
        var localMd5:String?=null
        fun canUse(name:String):Boolean{
            if(stop())throw java.io.InterruptedIOException("Publication stopped")
            val path=NexusCloudOperations.target(folder,name)
            if(cloud.confirmedPathAbsent(scope,path))return true
            if(cloud.existingDirectory(path))return false
            val row=cloud.selectedFileMetadata(path)
            require(row.getString("path")==path)
            if(row.getLong("size")!=output.file.length())return false
            val id=row.getLong("fs_id")
            val retained=NexusRegistry(context).remote(scope,id)
            if(retained!=null&&retained.length==output.file.length()&&retained.sha256==sha&&
                retained.md5.equals(row.getString("md5"),true))return true
            if(localMd5==null){
                val hash=MessageDigest.getInstance("MD5")
                output.file.inputStream().buffered().use{input->
                    val buf=ByteArray(128*1024)
                    while(true){if(stop())throw java.io.InterruptedIOException("Publication stopped");val n=input.read(buf);if(n<0)break;if(n>0)hash.update(buf,0,n)}
                }
                localMd5=hash.digest().joinToString(""){"%02x".format(it)}
            }
            // This is only a same-name candidate. The normal publisher
            // independently requires exact full SHA-256 readback.
            return localMd5.equals(row.getString("md5"),true)
        }
        if(canUse(original))return original
        val stem=original.substringBeforeLast('.',original)
        val extension=original.substringAfterLast('.', "").takeIf{it.isNotBlank()&&it!=original&&it.length<=20}?.let{".$it"}.orEmpty()
        var version=0L
        while(true){
            val suffix=" ["+sha+(if(version==0L)""else "-$version")+"]"
            val name=stem.take((180-suffix.length-extension.length).coerceAtLeast(1)).trimEnd()+suffix+extension
            val safe=com.azrael.pixivdumpsync.NduTeraboxClient.safeFileName(name)
            if(canUse(safe))return safe
            version=Math.addExact(version,1L)
        }
    }

    internal fun deliveryKey(work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output,sha256:String):String=
        digest("delivery\n"+work.id+"\n"+output.module+"\n"+output.relativePath+"\n"+output.memberIds.sorted().joinToString("\n")+"\n"+sha256)

    override fun publish(context:Context,work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output,
                         sha256:String,stop:()->Boolean):NexusDownloadV11Contract.Receipt{
        val c=context.applicationContext
        val owner=account(c);val cloud=FgTeraboxClient.forScope(c,owner.browserScope)
        require(sha256.matches(Regex("[0-9a-f]{64}"))&&output.file.canonicalFile==output.file&&output.file.isFile)
        val key=deliveryKey(work,output,sha256)
        return NexusPublicationLock.withObjectLock(c.filesDir,"v11-delivery",key,{stop()}){
            val old=read(c,key)
            val state=if(old==null){
                val destination=destination(c,owner,cloud,work,output)
                JSONObject().put("account",owner.browserScope).put("base",destination.base).put("baseId",destination.baseId)
                    .put("relative",destination.relative).put("folder",destination.folder).put("sha256",sha256)
                    .put("bytes",output.file.length()).put("name",output.name).put("mime",output.mime)
                    .put("fileWriteStarted",false).also{save(c,key,it)}
            }else old
            require(state.getString("account")==owner.browserScope&&state.getString("sha256")==sha256&&
                state.getLong("bytes")==output.file.length()&&state.getString("name")==output.name){"Retained publication obligation changed"}
            if(output.module !in NexusDownloadV11Contract.modules){
                // An unresolved retry may not silently follow a changed
                // custom binding or deliver to a folder on another account.
                val current=destination(c,owner,cloud,work,output)
                require(current.base==state.getString("base")&&current.baseId==state.getLong("baseId")&&
                    current.relative==state.getString("relative")){"Retained custom publication destination changed"}
            }
            val prior=state.optJSONObject("receipt")
            if(prior!=null){
                val r=receipt(prior)
                require(verify(c,r,stop)){"Retained remote object changed; no new upload"}
                return@withObjectLock receipt(read(c,proofKey(r))?:prior)
            }
            if(!state.has("folderId")){
                val destination=Destination(state.getString("base"),state.getLong("baseId"),state.getString("relative"))
                val (folder,id)=ensureFolder(c,owner,cloud,destination,stop)
                require(folder==state.getString("folder"))
                state.put("folderId",id);save(c,key,state)
            }
            // Serialize only competing display names in the same exact
            // folder. Other files (including in this folder) still publish
            // concurrently. This closes the absent-path check/upload race.
            val folder=state.getString("folder")
            val originalName=com.azrael.pixivdumpsync.NduTeraboxClient.safeFileName(output.name)
            NexusPublicationLock.withObjectLock(c.filesDir,"v11-name:"+owner.browserScope,
                NexusCloudOperations.target(folder,originalName),{stop()}){
                val requested=state.optString("finalName").takeIf{it.isNotBlank()}
                    ?:if(state.opt("fileWriteStarted")==false)collisionName(c,cloud,owner.browserScope,folder,output,sha256,stop)
                    else originalName
                val finalPath=NexusCloudOperations.target(folder,requested)
                if(state.has("finalPath"))require(state.getString("finalPath")==finalPath)
                // Persist the precise collision-safe path and write boundary
                // together. A retry never guesses a different final target.
                state.put("finalName",requested).put("finalPath",finalPath).put("fileWriteStarted",true)
                save(c,key,state)
                val remote=NexusCloudPublication.publishPrivateV11(c,owner,output.file,sha256,requested,folder,
                    state.getLong("folderId"),stop){done->
                    require(done.fullReadbackVerified&&done.readbackSha256==sha256&&done.path==finalPath)
                    val r=NexusDownloadV11Contract.Receipt(owner.browserScope,done.path,done.fsId,done.size,sha256,checkNotNull(done.remoteMd5).lowercase(java.util.Locale.ROOT))
                    admit(c,cloud,r,done.remoteModifiedSeconds,requested,output.mime)
                    state.put("receipt",json(r,done.remoteModifiedSeconds,requested,output.mime));save(c,key,state)
                }
                val r=receipt(state.getJSONObject("receipt"))
                require(r.remoteId==remote.fsId&&r.path==remote.path)
                r
            }
        }
    }

    internal fun canPlace(context:Context,work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output):Boolean{
        val c=context.applicationContext;val owner=account(c);val cloud=FgTeraboxClient.forScope(c,owner.browserScope)
        return try{
            val target=destination(c,owner,cloud,work,output)
            // Legitimate derived child can be created on publication. The
            // existing category root, not every future artist/game folder,
            // is the authority boundary.
            require(target.baseId>0)
            true
        }catch(_:DestinationMappingRequired){false}
    }

    override fun canReuse(context:Context,work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output,receipt:NexusDownloadV11Contract.Receipt):Boolean{
        val c=context.applicationContext
        val owner=account(c);if(owner.browserScope!=receipt.account)return false
        val known=NexusRegistry(c).remote(receipt.account,receipt.remoteId)?:return false
        if(known.sha256!=receipt.sha256||known.length!=receipt.bytes||!known.md5.equals(receipt.checksum,true))return false
        val cloud=FgTeraboxClient.forScope(c,receipt.account)
        val folder=destination(c,owner,cloud,work,output).folder
        val parent=known.path.substringBeforeLast('/').ifEmpty{"/"}
        // A series/character organization move below the mapped Library
        // root does not demand a second copy of the exact same original.
        return parent==folder||(!output.relativePath.contains('/')&&parent.startsWith(folder.trimEnd('/')+"/"))
    }

    fun restore(context:Context,receipt:NexusDownloadV11Contract.Receipt,destination:File,stop:()->Boolean):File{
        val c=context.applicationContext
        val owner=account(c);require(owner.browserScope==receipt.account)
        val known=NexusRegistry(c).remote(receipt.account,receipt.remoteId)?:throw IOException("Retained exact cloud binding unavailable")
        require(known.sha256==receipt.sha256&&known.length==receipt.bytes&&known.md5.equals(receipt.checksum,true))
        val cloud=FgTeraboxClient.forScope(c,receipt.account);val row=cloud.selectedFileMetadata(known.path)
        val pin=NexusViewerOriginalPin().bind(receipt.account,known.path,receipt.bytes,null,row)
        pin.requireRetained(receipt.account,known.path,receipt.remoteId,receipt.bytes,receipt.checksum)
        val remote=NduRemoteReceipt(known.path,receipt.bytes,receipt.remoteId,receipt.checksum,System.currentTimeMillis(),row.getLong("server_mtime"))
        return NexusCloudPublication.restorePrivateV11(c,receipt.account,remote,receipt.sha256,destination,stop)
    }

    override fun verify(context:Context,receipt:NexusDownloadV11Contract.Receipt,stop:()->Boolean):Boolean{
        val c=context.applicationContext
        val owner=account(c);require(owner.browserScope==receipt.account){"Receipt belongs to another account"}
        val cloud=FgTeraboxClient.forScope(c,receipt.account)
        val registry=NexusRegistry(c);val known=registry.remote(receipt.account,receipt.remoteId)?:return false
        if(known.sha256!=receipt.sha256||known.length!=receipt.bytes||!known.md5.equals(receipt.checksum,true))return false
        val actual=receipt.copy(path=known.path)
        val proof=read(c,proofKey(receipt))
        if(stop())throw java.io.InterruptedIOException("Publication stopped")
        val folder=actual.path.substringBeforeLast('/').ifEmpty{"/"}
        val observed=cloud.selectedFileMetadata(actual.path)
        val bound=NexusViewerOriginalPin().bind(receipt.account,actual.path,actual.bytes,null,observed)
        bound.requireRetained(receipt.account,actual.path,actual.remoteId,actual.bytes,actual.checksum)
        val modified=observed.getLong("server_mtime")
        val sameRevision=proof?.optLong("modified")==modified&&registry.hasVerifiedCloudLocation(receipt.account,actual.remoteId,actual.path,actual.bytes,actual.checksum,actual.sha256)
        if(sameRevision&&proof?.optString("path")==actual.path){
            require(NduSettings.stillAuthorized(c,owner)&&!stop())
            return true
        }
        if(!sameRevision){
            val remote=NduRemoteReceipt(actual.path,actual.bytes,actual.remoteId,actual.checksum,System.currentTimeMillis(),modified)
            NexusCloudPublication.provePrivateV11(c,actual.account,remote,actual.sha256,stop)
        }
        NexusPublicationLock.withFolderLock(c.filesDir,receipt.account,folder,{stop()}){
            val latest=cloud.selectedFileMetadata(actual.path)
            bound.revision.requireDetails(latest)
            check(!stop()&&NduSettings.stillAuthorized(c,owner))
            admit(c,cloud,actual,modified,proof?.optString("name")?.ifBlank{actual.path.substringAfterLast('/')}?:actual.path.substringAfterLast('/'),
                proof?.optString("mime")?.ifBlank{"application/octet-stream"}?:"application/octet-stream")
        }
        return true
    }
}
