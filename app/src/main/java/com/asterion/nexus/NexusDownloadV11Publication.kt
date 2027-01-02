package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.azrael.pixivdumpsync.NduBoundUpload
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
        val allowed=when(output.module){
            "Artworks"->setOf("images","kuroha","x","videos")
            "Cosplays"->setOf("kyora")
            "Porn","Hentai"->setOf("videos")
            "Books"->setOf("books","comics")
            "Games"->setOf("games")
            "Audio"->setOf("audio")
            "3D Assets"->setOf("assets","koikatsu")
            else->emptySet()
        }
        val declared=JSONObject(output.metadata).optString("destinationCategory").takeIf{it in allowed}
            ?:meta.optString("destinationCategory").takeIf{it in allowed}
        if(output.module==work.module&&declared!=null)return declared
        fun hosted(address:String,domain:String):Boolean=runCatching{
            val host=java.net.URI(address).host.orEmpty().lowercase()
            host==domain||host.endsWith("."+domain)
        }.getOrDefault(false)
        val locations=members.map{it.url}+meta.optString("workUrl")
        return when(output.module){
            "Artworks"->when{
                meta.optString("site").equals("X",true)||work.sourceId.startsWith("x:",true)||
                    locations.any{hosted(it,"x.com")||hosted(it,"twitter.com")||hosted(it,"twimg.com")}->"x"
                meta.optString("site").equals("Pixiv",true)||work.sourceId.startsWith("pixiv:",true)||
                    locations.any{hosted(it,"pixiv.net")||hosted(it,"pximg.net")}->"kuroha"
                output.mime.startsWith("video/")->"videos"
                else->"images"
            }
            "Cosplays"->"kyora"
            "Porn","Hentai"->"videos"
            "Books"->when{
                meta.optString("bookFormat")=="written"||output.mime in setOf("application/epub+zip","application/pdf")->"books"
                meta.optString("bookFormat")=="illustrated"||meta.optString("bookType")=="illustrated"||
                    output.mime in setOf("application/vnd.comicbook+zip","application/x-cbz")||output.name.endsWith(".zip",true)->"comics"
                else->"books"
            }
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
        val resolved=when{
            customBinding!=null->{
                val original=customBinding.path
                val expected=customBinding.remoteId
                val observed=if(cloud.existingDirectory(original))cloud.directoryIdentity(account.browserScope,original)else -1L
                if(observed==expected)original to expected else {
                    val moved=NexusPublicationFolders.relocatedV11Folder(c,cloud,account.browserScope,original,expected)
                        ?:throw DestinationMappingPending("Selected custom Library folder is not yet located")
                    check(NduSettings.stillAuthorized(c,account))
                    require(NexusDownloadV11Store(c).use{it.relocateDestination(output.module,"default",customBinding,moved)}){"Custom destination changed during recovery"}
                    NexusPublicationFolders.requireIdentity(cloud,account.browserScope,moved,expected)
                }
            }
            category!=null->NexusPublicationFolders.verifiedV11Root(c,account,category)
            explicit!=null->NexusPublicationFolders.requireIdentity(cloud,account.browserScope,explicit)
            else->throw DestinationMappingRequired("Choose an existing Library folder for "+output.module)
        }
        if(metadata.has("legacyRequest")||metadata.has("legacyDestination"))require(resolved.first==configured){"Retained destination relocation requires exact legacy reconciliation"}
        val path=output.relativePath
        require(!path.startsWith('/')&&path.split('/').all{it.isNotBlank()&&it!="."&&it!=".."&&it.none{ch->ch.code==92||ch.isISOControl()}}){"Invalid package member path"}
        val relativeDirectory=path.substringBeforeLast('/',"")
        // The category root must already exist and is never invented.
        val (root,rootId)=resolved
        if(customBinding!=null)require(rootId==customBinding.remoteId){"Selected custom Library folder was replaced"}
        return Destination(root,rootId,relativeDirectory)
    }
    private fun ensureFolder(c:Context,account:NduSettings.UploadAccount,cloud:FgTeraboxClient,destination:Destination,stop:()->Boolean):Pair<String,Long>{
        fun current()=!stop()&&!Thread.currentThread().isInterrupted&&NduSettings.stillAuthorized(c,account)&&runCatching{com.openlocal.office.core.FgDownloadNetwork.checkCurrentIfScoped()}.isSuccess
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
    private fun admit(c:Context,cloud:FgTeraboxClient,r:NexusDownloadV11Contract.Receipt,modified:Long,name:String,mime:String,readbackAt:Long){
        com.openlocal.office.core.FgDownloadNetwork.checkCurrentIfScoped()
        require(modified>0)
        cloud.requireScope(r.account)
        val registry=NexusRegistry(c)
        registry.registerVerifiedRemoteFromReadback(r.sha256,r.account,r.remoteId,r.path,r.bytes,r.checksum,mime,name,readbackAt)
        FgTeraboxSearchIndex(c,cloud,r.account,null).use{it.noteVerifiedFile(r.account,r.path,r.bytes,r.remoteId,r.checksum,modified,null)}
        save(c,proofKey(r),json(r,modified,name,mime))
        // Preserve the existing incremental preview/corpus observers.
        NexusPreviewPreparation.onCatalogueChanged(c)
        com.azrael.pixivdumpsync.DownloadStateSignals.changed(c)
    }

    /** One exact local manifest per immutable private original and delivery.
     * A resumed upload must not rescan gigabytes merely to reconstruct the
     * already determined MD5/SHA part roster. Every transmitted part is
     * still checked by NduBoundUpload and the remote SHA is independently
     * proved. Mutable/uncertain local source identities receive a new scan. */
    private fun preparePlan(c:Context,key:String,state:JSONObject,file:File,sha:String,stop:()->Boolean):NduBoundUpload.Plan{
        val privateRoots=listOf(c.filesDir,c.cacheDir,c.noBackupFilesDir).map{it.canonicalFile.path+"/"}
        require(file.canonicalFile==file&&privateRoots.any{file.path.startsWith(it)})
        val bytes=file.length()
        require(bytes in 1..NduBoundUpload.MAX_SOURCE_BYTES)
        val chunk=com.azrael.pixivdumpsync.NduTeraboxClient.chunkSizeFor(bytes)
        fun stampKey(stamp:NexusPrivateFileStamp)=listOf(stamp.device,stamp.inode,stamp.bytes,stamp.mode.toLong(),
            stamp.links,stamp.modified,stamp.modifiedNs,stamp.changed,stamp.changedNs).joinToString(":")
        return java.io.FileInputStream(file).use{input->
            val stamp=NexusPrivateFileStamp(android.system.Os.fstat(input.fd))
            require(android.system.OsConstants.S_ISREG(stamp.mode)&&stamp.bytes==bytes&&stamp.current(input,file))
            val saved=state.optJSONObject("uploadManifest")
            val retained=if(saved!=null&&stamp.reusable(System.currentTimeMillis()/1000L))runCatching{
                require(saved.getString("schema")=="nexus-v11-upload-manifest/1"&&saved.getString("stamp")==stampKey(stamp)&&
                    saved.getString("sha256")==sha&&saved.getLong("bytes")==bytes&&saved.getInt("chunk")==chunk)
                val rows=saved.getJSONArray("parts")
                require(rows.length().toLong()==1L+(bytes-1L)/chunk)
                val parts=(0 until rows.length()).map{i->
                    val row=rows.getJSONObject(i)
                    val extent=row.getInt("bytes");val md5=row.getString("md5");val partSha=row.getString("sha256")
                    require(extent==minOf(chunk.toLong(),bytes-i.toLong()*chunk).toInt()&&extent>0&&
                        md5.matches(Regex("[0-9a-f]{32}"))&&partSha.matches(Regex("[0-9a-f]{64}")))
                    NduBoundUpload.Part(extent,md5,partSha)
                }
                NduBoundUpload.Plan(bytes,saved.getString("md5"),sha,parts)
            }.getOrNull() else null
            if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Publication stopped")
            if(retained!=null&&stamp.current(input,file))return@use retained
            val plan=NduBoundUpload.scan(input.buffered(),bytes,chunk,stop,sha)
            require(stamp.current(input,file)){"Private original changed during exact manifest preparation"}
            val row=JSONObject().put("schema","nexus-v11-upload-manifest/1").put("stamp",stampKey(stamp))
                .put("bytes",bytes).put("sha256",sha).put("md5",plan.md5).put("chunk",chunk)
                .put("parts",org.json.JSONArray(plan.parts.map{JSONObject().put("bytes",it.bytes).put("md5",it.md5).put("sha256",it.sha256)}))
            require(row.toString().toByteArray().size<=NduBoundUpload.MAX_JOURNAL_BYTES)
            state.put("uploadManifest",row);save(c,key,state)
            plan
        }
    }

    /** The original display name remains preferred. An already occupied
     * unrelated path gets a deterministic content suffix, never overwrite.
     * Choose and persist the physical target before authorizing a file write. */
    private fun collisionName(context:Context,account:NduSettings.UploadAccount,folder:String,
                              output:NexusDownloadV11Contract.Output,sha:String,plan:NduBoundUpload.Plan,stop:()->Boolean):String{
        val original=com.azrael.pixivdumpsync.NduTeraboxClient.safeFileName(output.name)
        val client=com.azrael.pixivdumpsync.NduTeraboxClient.forAccount(context,account)
        val scope=account.browserScope
        fun canUse(name:String):Boolean{
            if(stop())throw java.io.InterruptedIOException("Publication stopped")
            val path=NexusCloudOperations.target(folder,name)
            val row=client.exactPublicationPath(path,stop)?:return true
            if(com.openlocal.office.core.FgCloudRevision.number(row,"isdir",-1L)==1L)return false
            if(com.openlocal.office.core.FgCloudRevision.number(row,"size",-1L)!=output.file.length())return false
            val id=com.openlocal.office.core.FgCloudRevision.number(row,"fs_id",-1L)
            val retained=NexusRegistry(context).remote(scope,id)
            val md5=com.openlocal.office.core.FgCloudRevision.checksum(row.optString("md5"))
                ?:return false
            if(retained!=null&&retained.length==output.file.length()&&retained.sha256==sha&&
                retained.md5.equals(md5,true))return true
            // Same-name candidate only; the publisher still verifies exact
            // complete SHA-256 rather than treating an MD5 as content truth.
            return plan.md5.equals(md5,true)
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
        com.openlocal.office.core.FgDownloadNetwork.begin(context).use{network->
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
            val prior=state.optJSONObject("receipt")
            if(prior!=null){
                // A committed original follows its own verified identity even
                // if the owner changes the future default destination.
                val r=receipt(prior)
                require(verify(c,r,stop)){"Retained remote object changed; no new upload"}
                return@withObjectLock receipt(read(c,proofKey(r))?:prior)
            }
            if(old!=null&&state.opt("fileWriteStarted")==false){
                val current=destination(c,owner,cloud,work,output)
                require(current.relative==state.getString("relative")){"Retained publication relative destination changed"}
                if(current.baseId!=state.getLong("baseId")){
                    // The explicit folder may be rebound only when the old
                    // exact journal positively says no file mutation began.
                    // Preserve old directories and the content manifest;
                    // a possibly started upload must be reconciled instead.
                    require(output.module !in NexusDownloadV11Contract.modules&&
                        !state.has("finalName")&&!state.has("finalPath")&&!state.has("chosenFinalName")&&!state.has("chosenFinalPath")&&
                        !state.has("verifiedStage")&&!state.has("stagePath")){
                        "Retained publication destination identity changed"
                    }
                    state.remove("folderId")
                    state.put("baseId",current.baseId).put("base",current.base).put("folder",current.folder)
                    save(c,key,state)
                }else if(current.base!=state.getString("base")){
                    // Exact same folder identity moved before the first
                    // possible file mutation. If a child was already pinned,
                    // preserve that child's identity as well.
                    if(state.has("folderId"))require(cloud.directoryIdentity(owner.browserScope,current.folder)==state.getLong("folderId"))
                    state.put("base",current.base).put("folder",current.folder);save(c,key,state)
                }
            }else if(old!=null&&output.module !in NexusDownloadV11Contract.modules){
                // Never follow a changed custom destination after a write
                // may have started; exact old journal recovery comes first.
                val current=destination(c,owner,cloud,work,output)
                require(current.base==state.getString("base")&&current.baseId==state.getLong("baseId")&&
                    current.relative==state.getString("relative")){"Retained custom publication destination changed"}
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
            val manifest=preparePlan(c,key,state,output.file,sha256,stop)
            val originalName=com.azrael.pixivdumpsync.NduTeraboxClient.safeFileName(output.name)
            NexusPublicationLock.withObjectLock(c.filesDir,"v11-name:"+owner.browserScope,
                NexusCloudOperations.target(folder,originalName),{stop()}){
                val recovering=state.optBoolean("fileWriteStarted",true)
                val requested=state.optString("finalName").takeIf{it.isNotBlank()}
                    ?:if(!recovering)collisionName(c,owner,folder,output,sha256,manifest,stop)
                    else originalName
                val finalPath=NexusCloudOperations.target(folder,requested)
                if(state.has("finalPath"))require(state.getString("finalPath")==finalPath)
                if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Publication stopped")
                if(output.module !in NexusDownloadV11Contract.modules){
                    val binding=NexusDownloadV11Store(c).use{it.destination(output.module,"default")}
                    require(binding!=null&&binding.account==owner.browserScope&&binding.remoteId==state.getLong("baseId")&&
                        binding.path==state.getString("base")){"Current custom Library folder changed before publication"}
                }
                // Persist the precise collision-safe path and write boundary
                // together. A retry never guesses a different final target.
                state.put("finalName",requested).put("finalPath",finalPath).put("fileWriteStarted",true)
                save(c,key,state)
                val remote=NexusCloudPublication.publishPrivateV11(c,owner,output.file,sha256,requested,folder,
                    state.getLong("folderId"),stop,recovering=recovering,preparedPlan=manifest){done->
                    network.checkCurrent()
                    require(done.fullReadbackVerified&&done.readbackSha256==sha256&&done.path==finalPath)
                    val r=NexusDownloadV11Contract.Receipt(owner.browserScope,done.path,done.fsId,done.size,sha256,checkNotNull(done.remoteMd5).lowercase(java.util.Locale.ROOT))
                    admit(c,cloud,r,done.remoteModifiedSeconds,requested,output.mime,done.readbackAt)
                    state.put("receipt",json(r,done.remoteModifiedSeconds,requested,output.mime));state.remove("uploadManifest");save(c,key,state)
                }
                val r=receipt(state.getJSONObject("receipt"))
                require(r.remoteId==remote.fsId&&r.path==remote.path)
                r
            }
        }
        }

    }

    /** Before downloading additional bytes, prove the receiving category
     * and current account have an existing usable destination. Only the
     * final publication pins the concrete child path and file identity. */
    internal fun preflightKey(work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output):String =
        output.module+":"+category(work,output).orEmpty()+":"+JSONObject(output.metadata).optString("destinationFolder")
    internal fun preflight(context:Context,work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output){
        com.openlocal.office.core.FgDownloadNetwork.begin(context).use{network->
        val c=context.applicationContext
        val owner=account(c)
        val cloud=FgTeraboxClient.forScope(c,owner.browserScope)
        require(destination(c,owner,cloud,work,output).baseId>0)
        }

    }

    internal fun canPlace(context:Context,work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output):Boolean{
        com.openlocal.office.core.FgDownloadNetwork.begin(context).use{network->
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

    }

    private fun sameReceipt(known:NexusRegistry.RemoteLocation,r:NexusDownloadV11Contract.Receipt)=
        known.account==r.account&&known.fsId==r.remoteId&&known.sha256==r.sha256&&known.length==r.bytes&&known.md5.equals(r.checksum,true)

    private data class ObservedReceipt(val location:NexusRegistry.RemoteLocation,val row:JSONObject,
                                       val pin:NexusViewerOriginalPin.Bound)
    private fun observedReceipt(c:Context,registry:NexusRegistry,cloud:FgTeraboxClient,owner:NduSettings.UploadAccount,
                                r:NexusDownloadV11Contract.Receipt,known:NexusRegistry.RemoteLocation,stop:()->Boolean):ObservedReceipt{
        fun guard(){
            if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Publication stopped")
            com.openlocal.office.core.FgDownloadNetwork.checkCurrentIfScoped()
            require(NduSettings.stillAuthorized(c,owner))
        }
        // The exact existing provider object may move while the acquisition
        // is interrupted. Never retry by a same-hash or same-name neighbor.
        return NexusPublicationReceiptRecovery.read(known,::guard,{location->
            require(sameReceipt(location,r))
            val row=cloud.selectedFileMetadata(location.path)
            val pin=NexusViewerOriginalPin().bind(r.account,location.path,r.bytes,null,row)
            pin.requireRetained(r.account,location.path,r.remoteId,r.bytes,r.checksum)
            ObservedReceipt(location,row,pin)
        },{
            NexusCloudRegisteredRelocation.recovered(c,registry,known).takeIf{sameReceipt(it,r)}
        },{before,after->before.path!=after.path})
    }

    override fun canReuse(context:Context,work:NexusDownloadV11Contract.Work,output:NexusDownloadV11Contract.Output,receipt:NexusDownloadV11Contract.Receipt):Boolean{
        com.openlocal.office.core.FgDownloadNetwork.begin(context).use{network->
        val c=context.applicationContext
        val owner=account(c);if(owner.browserScope!=receipt.account)return false
        val registry=NexusRegistry(c)
        val prior=registry.remote(receipt.account,receipt.remoteId)?:return false
        if(!sameReceipt(prior,receipt))return false
        val known=NexusCloudRegisteredRelocation.recovered(c,registry,prior)
        if(!sameReceipt(known,receipt))return false
        val cloud=FgTeraboxClient.forScope(c,receipt.account)
        val folder=destination(c,owner,cloud,work,output).folder
        val parent=known.path.substringBeforeLast('/').ifEmpty{"/"}
        // A series/character organization move below the mapped Library
        // root does not demand a second copy of the exact same original.
        return parent==folder||(!output.relativePath.contains('/')&&parent.startsWith(folder.trimEnd('/')+"/"))
        }

    }

    fun restore(context:Context,receipt:NexusDownloadV11Contract.Receipt,destination:File,stop:()->Boolean):File{
        com.openlocal.office.core.FgDownloadNetwork.begin(context).use{network->
        val c=context.applicationContext
        val owner=account(c);require(owner.browserScope==receipt.account)
        val registry=NexusRegistry(c)
        val known=registry.remote(receipt.account,receipt.remoteId)?:throw IOException("Retained exact cloud binding unavailable")
        require(sameReceipt(known,receipt))
        val cloud=FgTeraboxClient.forScope(c,receipt.account)
        val observed=observedReceipt(c,registry,cloud,owner,receipt,known,stop)
        val remote=NduRemoteReceipt(observed.location.path,receipt.bytes,receipt.remoteId,receipt.checksum,System.currentTimeMillis(),observed.row.getLong("server_mtime"))
        return NexusCloudPublication.restorePrivateV11(c,receipt.account,remote,receipt.sha256,destination,stop)
        }

    }

    override fun verify(context:Context,receipt:NexusDownloadV11Contract.Receipt,stop:()->Boolean):Boolean{
        com.openlocal.office.core.FgDownloadNetwork.begin(context).use{network->
        val c=context.applicationContext
        val owner=account(c);require(owner.browserScope==receipt.account){"Receipt belongs to another account"}
        val cloud=FgTeraboxClient.forScope(c,receipt.account)
        val registry=NexusRegistry(c);val known=registry.remote(receipt.account,receipt.remoteId)?:return false
        if(!sameReceipt(known,receipt))return false
        val selected=observedReceipt(c,registry,cloud,owner,receipt,known,stop)
        val actual=receipt.copy(path=selected.location.path)
        val proof=read(c,proofKey(receipt))
        val folder=actual.path.substringBeforeLast('/').ifEmpty{"/"}
        val bound=selected.pin
        val modified=com.openlocal.office.core.FgCloudRevision.number(selected.row,"server_mtime",-1L)
        require(modified>0)
        // The durable receipt and fresh provider revision must identify the
        // exact same original. A malformed/cross-object proof is never a
        // shortcut to verification, even if its timestamp matches.
        val exactProof=proof!=null&&proof.optString("account")==receipt.account&&
            proof.optLong("remoteId")==receipt.remoteId&&proof.optLong("bytes")==receipt.bytes&&
            proof.optString("sha256")==receipt.sha256&&proof.optString("checksum").equals(receipt.checksum,true)
        val sameRevision=exactProof&&proof?.optLong("modified")==modified&&
            registry.hasVerifiedCloudLocation(receipt.account,actual.remoteId,actual.path,actual.bytes,actual.checksum,actual.sha256)
        if(sameRevision&&proof?.optString("path")==actual.path){
            require(NduSettings.stillAuthorized(c,owner)&&!stop())
            NexusCloudPublication.forgetPrivateV11(c,actual.account,actual.remoteId,actual.sha256)
            return true
        }
        val proofAt=if(!sameRevision){
            val remote=NduRemoteReceipt(actual.path,actual.bytes,actual.remoteId,actual.checksum,System.currentTimeMillis(),modified)
            NexusCloudPublication.provePrivateV11(c,actual.account,remote,actual.sha256,stop)
        }else registry.verifiedCloudReadbackAt(actual.account,actual.remoteId,actual.path,actual.bytes,actual.checksum,actual.sha256)
        NexusPublicationLock.withFolderLock(c.filesDir,receipt.account,folder,{stop()}){
            val latest=cloud.selectedFileMetadata(actual.path)
            bound.qualifiedRevision().requireDetails(latest)
            check(!stop()&&NduSettings.stillAuthorized(c,owner))
            val current=registry.remote(actual.account,actual.remoteId)
            require(current!=null&&sameReceipt(current,actual)&&current.path==actual.path){"Registered original moved during publication verification"}
            admit(c,cloud,actual,modified,actual.path.substringAfterLast('/'),
                proof?.optString("mime")?.ifBlank{"application/octet-stream"}?:"application/octet-stream",proofAt)
            NexusCloudPublication.forgetPrivateV11(c,actual.account,actual.remoteId,actual.sha256)
        }
        return true
        }

    }
}
