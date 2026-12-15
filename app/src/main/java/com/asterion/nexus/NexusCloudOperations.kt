package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/** A move is a durable, explicitly selected action on a concrete cloud object.
 * The existing Rounder client owns the actual server operation. Unknown
 * transport outcomes are reconciled by remote identity, not replayed. */
object NexusCloudOperations {
    data class Remote(val account:String,val fsId:Long,val path:String,val bytes:Long,val md5:String){
        init{require(account.matches(Regex("[0-9a-f-]{36}"))&&fsId>0&&bytes>0)}
        fun same(other:Remote)=account==other.account&&fsId==other.fsId&&bytes==other.bytes&&
            (md5.isEmpty()||other.md5.isEmpty()||md5==other.md5)
    }
    data class ArtworkBinding(val imageId:Int,val sourceUri:String,val sha:String,val sourceFolder:String,val sourceRelative:String,val destinationRelative:String)
    data class Move(val id:String,val original:Remote,val target:String,val state:String,val updated:Long,val error:String,val artwork:ArtworkBinding?=null,val kind:String="MOVE",val deleteAccepted:Boolean=false)
    private fun path(input:String):String{
        require(input.length in 2..4096&&input.startsWith("/")&&!input.endsWith("/")&&!input.contains('\\'))
        require(input.drop(1).split('/').all{it.isNotBlank()&&it!="."&&it!=".."&&it.none{c->c.isISOControl()}})
        return input
    }
    fun target(directory:String,name:String):String{
        require(name.isNotBlank()&&name.length<=255&&!name.contains('/')&&!name.contains('\\')&&name!="."&&name!=".."&&name.none{it.isISOControl()})
        require(directory.startsWith("/")&&!directory.startsWith("//")){"Absolute cloud directory required"}
        val folder=directory.trimEnd('/')
        return path(folder+"/"+name)
    }
    private fun inspect(client:FgTeraboxClient,account:String,location:String,
        revision:com.openlocal.office.core.FgCloudRevision.Selection?=null):Remote{
        client.requireScope(account)
        val data=client.fileDetails(path(location))
        revision?.requireDetails(data)
        require(data.optString("path")==location&&data.optInt("isdir",0)==0){"Not the selected remote file"}
        val md5=data.optString("md5").lowercase(Locale.ROOT).takeIf{it.matches(Regex("[0-9a-f]{32}"))}.orEmpty()
        val remote=Remote(account,data.optLong("fs_id",-1),location,data.optLong("size",-1),md5)
        client.requireScope(account)
        return remote
    }
    fun inspect(context:Context,account:String,location:String):Remote =
        inspect(FgTeraboxClient.forScope(context,account),account,location)
    internal fun inspectSelected(context:Context,uri:Uri):Remote{
        val file=com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(uri)
        val revision=com.openlocal.office.core.FgTeraboxDocumentsProvider.revisionForUri(uri)
        return inspect(FgTeraboxClient.forScope(context,file.scope),file.scope,file.path,revision)
    }
    private fun root(context:Context):File=File(context.filesDir,"nexus-cloud-moves").apply{
        check(isDirectory||mkdirs()||isDirectory){"Cloud journal unavailable"}
    }
    private fun journal(context:Context,id:String):AtomicFile{
        require(id.matches(Regex("[0-9a-f-]{36}")))
        return AtomicFile(File(root(context),id+".json"))
    }
    private fun persist(context:Context,move:Move):Move{
        val value=JSONObject().put("version",1).put("id",move.id).put("account",move.original.account)
            .put("fs_id",move.original.fsId).put("source",move.original.path).put("bytes",move.original.bytes)
            .put("md5",move.original.md5).put("target",move.target).put("state",move.state)
            .put("updated",move.updated).put("error",move.error.take(100)).put("kind",move.kind).put("deleteAccepted",move.deleteAccepted)
        move.artwork?.let{a->value.put("artwork",JSONObject().put("image_id",a.imageId).put("uri",a.sourceUri).put("sha",a.sha)
            .put("source_folder",a.sourceFolder).put("source_relative",a.sourceRelative).put("destination_relative",a.destinationRelative))}
        val file=journal(context,move.id);val out=file.startWrite()
        try{out.write(value.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
        return move
    }
    private fun load(context:Context,id:String):Move{
        val f=journal(context,id)
        val bytes=f.readFully();require(bytes.size<=32768){"Invalid move journal"}
        val j=JSONObject(String(bytes,Charsets.UTF_8))
        check(j.getInt("version")==1&&j.getString("id")==id)
        return Move(id,Remote(j.getString("account"),j.getLong("fs_id"),path(j.getString("source")),
            j.getLong("bytes"),j.getString("md5")),path(j.getString("target")),j.getString("state"),
            j.getLong("updated"),j.optString("error"),j.optJSONObject("artwork")?.let{a->
                ArtworkBinding(a.getInt("image_id"),a.getString("uri"),a.getString("sha"),a.getString("source_folder"),
                    a.getString("source_relative"),a.getString("destination_relative"))},j.optString("kind","MOVE"),j.optBoolean("deleteAccepted"))
    }
    fun history(context:Context,limit:Int=60):List<Move>{
        require(limit in 1..200)
        return root(context).listFiles().orEmpty().filter{it.name.matches(Regex("[0-9a-f-]{36}\\.json"))}
            .sortedByDescending{it.lastModified()}.take(limit)
            .mapNotNull{runCatching{load(context,it.nameWithoutExtension)}.getOrNull()}
    }
    /** Full retained journal coverage for operation admission, independent
     * of the visible history limit. No synchronized monitor acquisition
     * here: callers already hold their ordered account/folder leases. */
    internal fun pendingConflicts(context:Context,account:String,paths:List<String>,except:String?=null):Boolean{
        val files=root(context).listFiles()?:error("Cloud move history unavailable")
        return files.map{it.name.removeSuffix(".bak")}.filter{it.matches(Regex("[0-9a-f-]{36}\\.json"))}
            .distinct().any{name->
                val id=name.removeSuffix(".json")
                if(id==except)return@any false
                val move=load(context,id)
                move.original.account==account&&move.state in setOf("PREPARED","REQUESTED","UNKNOWN","UNDO_REQUESTED","UNDO_UNKNOWN")&&
                    listOf(move.original.path,move.target).any{p->paths.any{q->NexusCloudTreeOrganization.overlaps(p,q)}}
            }
    }
    private fun state(context:Context,move:Move,value:String,error:String=""):Move =
        persist(context,move.copy(state=value,updated=System.currentTimeMillis(),error=error))
    private fun note(context:Context,client:FgTeraboxClient,move:Move,from:String,to:String){
        val remote=move.original
        NexusRegistry(context).noteRemoteMove(remote.account,remote.fsId,from,to,remote.bytes,remote.md5)
        NduSettings.uploadAccount(context,remote.account)?.let{account->
            NduCloudQueue(context).use{it.relocateVerified(account.scope,remote.fsId,from,to,remote.bytes)}
        }
        FgTeraboxSearchIndex(context,client,remote.account,null).use{it.noteMoved(remote.account,from,to)}
        move.artwork?.let{a->
            val source=a.sourceUri
            val destination=com.openlocal.office.core.FgTeraboxDocumentsProvider.uriForAccount(remote.account,move.target,remote.bytes).toString()
            val undo=to==remote.path
            val folder=if(undo)a.sourceFolder else com.openlocal.office.core.FgTeraboxDocumentsProvider.folderUriForAccount(remote.account,to.substringBeforeLast('/').ifEmpty{"/"}).toString()
            com.ailm.android.runtime.StandaloneRuntime.initialize(context.applicationContext)
            check(com.ailm.android.runtime.StandaloneRuntime.nexusCommitCloudArtworkPath(a.imageId,
                if(undo)destination else source,if(undo)source else destination,folder,to.substringBeforeLast('/').substringAfterLast('/'),
                to.substringAfterLast('/'),if(undo)a.sourceRelative else a.destinationRelative,a.sha,remote.bytes)){"Core catalog reconciliation required"}
        }
    }
    /** A prior MOVED journal, not a matching filename alone, can finish
     * a Review interrupted after reconciliation but before feedback. */
    @Synchronized internal fun artworkReceipt(context:Context,remote:Remote,imageId:Int,sha:String,sourceRoot:String):String? {
        if(remote.md5.isEmpty())return null
        val files=root(context).listFiles()?:throw IOException("Move history unavailable")
        val verified=files.asSequence().map{it.name.removeSuffix(".bak")}.distinct()
            .filter{it.matches(Regex("[0-9a-f-]{36}\\.json"))}.map{load(context,it.removeSuffix(".json"))}
            .firstOrNull{entry->
                entry.kind=="MOVE"&&entry.state=="MOVED"&&entry.target==remote.path&&
                    entry.original.same(remote)&&entry.original.md5==remote.md5&&
                    entry.artwork?.imageId==imageId&&entry.artwork.sha==sha&&
                    NexusArtworkOrganization.inside(entry.original.path,sourceRoot)
            }?:return null
        if(pendingConflicts(context,remote.account,listOf(remote.path)))return null
        return verified.id.takeIf{inspect(context,remote.account,remote.path)==remote}
    }
    /** An automatic cycle never repeats a prior operation, including an
     * unresolved request or owner rollback. Read every journal, not just the UI page. */
    @Synchronized fun priorMoves(context:Context,account:String):Set<Long>{
        val ids=HashSet<Long>()
        for(file in root(context).listFiles()?:throw IOException("Move history unavailable")){
            if(!file.name.matches(Regex("[0-9a-f-]{36}\\.json")))continue
            val entry=load(context,file.nameWithoutExtension)
            // CANCELLED is written only before a remote request is admitted.
            // Preserve its journal, but allow a later authorised Resume.
            if(entry.original.account==account&&entry.state!="CANCELLED")ids.add(entry.original.fsId)
        }
        return ids
    }
    private fun parent(path:String)=path.substringBeforeLast('/').ifEmpty{"/"}
    /** The source identity shown in the confirmation is re-read before mutation. */
    @Synchronized fun move(context:Context,expected:Remote,directory:String,name:String,automatic:Boolean=false,artwork:ArtworkBinding?=null,canProceed:()->Boolean={true}):Move{
        val destination=target(directory,name)
        return NexusPublicationLock.withFolderLocks(context.filesDir,expected.account,listOf(parent(expected.path),parent(destination)),{!canProceed()}){
            moveLocked(context,expected,destination,automatic,artwork,canProceed)
        }
    }
    private fun moveLocked(context:Context,expected:Remote,destination:String,automatic:Boolean,artwork:ArtworkBinding?,canProceed:()->Boolean):Move{
        require(destination!=expected.path){"Source and destination are identical"}
        check(!NexusCloudTreeOrganization.conflicts(context,expected.account,listOf(expected.path,destination))){
            "Reconcile the affected cloud operation first"
        }
        // Root is a valid same-account destination; the server must fail on conflicts.
        val client=FgTeraboxClient.forScope(context,expected.account)
        val current=inspect(client,expected.account,expected.path)
        check(expected.same(current)){"Selected source changed"}
        if(automatic){
            check(expected.md5.isNotEmpty()&&current.md5==expected.md5){"Automatic routing requires matching remote checksum"}
            check(current.fsId !in priorMoves(context,current.account)){"Prior move requires explicit owner review"}
        }
        artwork?.let{
            require(it.imageId>0&&it.sha.matches(Regex("[a-f0-9]{64}")))
            val selected=com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(Uri.parse(it.sourceUri))
            check(selected.scope==current.account&&selected.path==current.path&&selected.size==current.bytes)
        }
        check(canProceed()){"Artwork organization paused or superseded before move admission"}
        var entry=persist(context,Move(UUID.randomUUID().toString(),current,destination,"PREPARED",System.currentTimeMillis(),"",artwork))
        val job="nexus-cloud-move:"+entry.id
        val registry=NexusRegistry(context)
        registry.job(job,"QUEUED",0,null)
        try{
            if(!canProceed()){
                registry.job(job,"CANCELLED",0,"Automation interrupted before the remote request")
                return state(context,entry,"CANCELLED","Automation interrupted before the remote request")
            }
            entry=state(context,entry,"REQUESTED")
            registry.job(job,"RECEIVING",0,null)
            client.moveFileChecked(current.path,destination.substringBeforeLast('/').ifEmpty{"/"},destination.substringAfterLast('/'),current.bytes,current.fsId,current.md5)
            return reconcileInternal(context,entry,false)
        }catch(e:Exception){
            registry.job(job,"FAILED",0,e.javaClass.simpleName)
            return state(context,entry,"UNKNOWN",e.javaClass.simpleName)
        }
    }
    private fun reconcileInternal(context:Context,move:Move,undo:Boolean):Move{
        val client=FgTeraboxClient.forScope(context,move.original.account)
        val wanted=if(undo)move.original.path else move.target
        val former=if(undo)move.target else move.original.path
        val actual=runCatching{inspect(client,move.original.account,wanted)}.getOrNull()
        if(actual==null||!move.original.same(actual)||(move.original.md5.isNotEmpty()&&move.original.md5!=actual.md5))
            return state(context,move,if(undo)"UNDO_UNKNOWN" else "UNKNOWN","Destination identity not confirmed")
        val duplicate=runCatching{inspect(client,move.original.account,former)}.getOrNull()
        if(duplicate!=null&&move.original.same(duplicate))
            return state(context,move,if(undo)"UNDO_UNKNOWN" else "UNKNOWN","Identity reported at both paths")
        // Prove the old path is absent, or occupied by a different identity.
        // An exception from fileDetails alone may be an outage, not absence.
        if(duplicate==null){
            try{
                val parent=former.substringBeforeLast('/').ifEmpty{"/"}
                var complete=false
                for(page in 1..100){
                    val rows=client.listPage(parent,page)
                    for(i in 0 until rows.length()){
                        val row=rows.optJSONObject(i)?:continue
                        if(row.optString("path")==former&&row.optLong("fs_id",-1)==move.original.fsId)
                            return state(context,move,if(undo)"UNDO_UNKNOWN" else "UNKNOWN","Old path still lists moved identity")
                    }
                    if(rows.length()<FgTeraboxClient.pageSize()){complete=true;break}
                }
                if(!complete)return state(context,move,if(undo)"UNDO_UNKNOWN" else "UNKNOWN","Old folder listing incomplete")
            }catch(e:Exception){return state(context,move,if(undo)"UNDO_UNKNOWN" else "UNKNOWN","Old folder unavailable")}
        }
        try{note(context,client,move,former,wanted)}
        catch(e:Exception){return state(context,move,if(undo)"UNDO_UNKNOWN" else "UNKNOWN","Verified remote move; catalog reconciliation required")}
        NexusRegistry(context).job("nexus-cloud-move:"+move.id,"INDEXED",move.original.bytes,null)
        // Clear only the exact old-file review after verified relocation.
        // Rollback restores the source; a subsequent scan can raise a new decision.
        if(!undo)NexusRegistry(context).resolveOrganizationReview(move.original.account,move.original.path,move.original.fsId)
        return state(context,move,if(undo)"ROLLED_BACK" else "MOVED")
    }
    /** Exact cloud delete is independent of moves and never uses an
     * automatic cleanup, duplicate deletion, or different provider account. */
    @Synchronized fun deleteSelected(context:Context,uri:Uri,expected:Remote):Move{
        val selection=com.openlocal.office.core.FgTeraboxDocumentsProvider.revisionForUri(uri)
            ?:error("Reopen the versioned cloud folder before deleting")
        val file=com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(uri)
        check(file.scope==expected.account&&file.path==expected.path&&file.size==expected.bytes&&
            selection.objectId==expected.fsId&&expected.md5.isNotEmpty()){"Exact selected cloud revision required"}
        return NexusPublicationLock.withFolderLocks(context.filesDir,expected.account,listOf(parent(expected.path)),{Thread.currentThread().isInterrupted}){
            check(!NexusCloudTreeOrganization.conflicts(context,expected.account,listOf(expected.path))){"Reconcile the affected cloud operation first"}
            val client=FgTeraboxClient.forScope(context,expected.account)
            val actual=inspect(client,expected.account,expected.path,selection)
            check(expected==actual){"Selected source changed"}
            var entry=persist(context,Move(UUID.randomUUID().toString(),expected,expected.path,"REQUESTED",System.currentTimeMillis(),"",kind="DELETE"))
            try{
                client.deleteSelectedCloud(expected.account,selection,expected.md5)
                entry=persist(context,entry.copy(deleteAccepted=true,updated=System.currentTimeMillis()))
                reconcileDeletion(context,entry)
            }catch(e:Exception){state(context,entry,"UNKNOWN",e.javaClass.simpleName)}
        }
    }
    private fun reconcileDeletion(context:Context,entry:Move):Move{
        val selected=entry.original
        val client=FgTeraboxClient.forScope(context,selected.account)
        try{
            client.requireScope(selected.account)
            var complete=false
            var pathReused=false
            for(page in 1..100){
                val rows=client.listPage(parent(selected.path),page)
                for(i in 0 until rows.length()){
                    val row=rows.optJSONObject(i)?:continue
                    if(row.optString("path")==selected.path){
                        if(row.optLong("fs_id",-1)==selected.fsId)
                            return state(context,entry,"UNKNOWN","Selected original is still listed")
                        pathReused=true
                    }
                }
                if(rows.length()<FgTeraboxClient.pageSize()){complete=true;break}
            }
            client.requireScope(selected.account)
            if(!complete)return state(context,entry,"UNKNOWN","Cloud folder listing incomplete")
            if(!entry.deleteAccepted)return state(context,entry,"ABSENT_UNCONFIRMED","Original absent; provider deletion was not acknowledged")
            // Index invalidation is limited to the exact account and a
            // confirmed empty path. Preserve independent originals and ratings.
            if(!pathReused)FgTeraboxSearchIndex(context,client,selected.account,null).use{it.noteDeleted(selected.account,selected.path)}
            return state(context,entry,"DELETED")
        }catch(e:Exception){return state(context,entry,"UNKNOWN","Fresh cloud deletion readback unavailable")}
    }
    @Synchronized fun reconcile(context:Context,id:String):Move{
        val entry=load(context,id)
        return NexusPublicationLock.withFolderLocks(context.filesDir,entry.original.account,
            listOf(parent(entry.original.path),parent(entry.target)),{Thread.currentThread().isInterrupted}){
            when(entry.state){
                "REQUESTED","UNKNOWN"->if(entry.kind=="DELETE")reconcileDeletion(context,entry) else reconcileInternal(context,entry,false)
                "UNDO_REQUESTED","UNDO_UNKNOWN"->reconcileInternal(context,entry,true)
                else->entry
            }
        }
    }
    @Synchronized fun undo(context:Context,id:String):Move{
        val initial=load(context,id)
        return NexusPublicationLock.withFolderLocks(context.filesDir,initial.original.account,
            listOf(parent(initial.original.path),parent(initial.target)),{Thread.currentThread().isInterrupted}){
            undoLocked(context,id)
        }
    }
    private fun undoLocked(context:Context,id:String):Move{
        var entry=load(context,id)
        check(entry.state=="MOVED"){"Only a verified move can be undone"}
        check(!NexusCloudTreeOrganization.conflicts(context,entry.original.account,listOf(entry.original.path,entry.target),id)){
            "Reconcile the affected cloud operation first"
        }
        val client=FgTeraboxClient.forScope(context,entry.original.account)
        val current=inspect(client,entry.original.account,entry.target)
        check(entry.original.same(current)){"Moved object has changed"}
        val previous=entry.original.path

        entry=state(context,entry,"UNDO_REQUESTED")
        try{
            client.moveFileChecked(current.path,previous.substringBeforeLast('/').ifEmpty{"/"},previous.substringAfterLast('/'),current.bytes,current.fsId,current.md5)
            return reconcileInternal(context,entry,true)
        }catch(e:Exception){return state(context,entry,"UNDO_UNKNOWN",e.javaClass.simpleName)}
    }
    /** Only the explicitly selected object is downloaded. Bytes are checked
     * against remote MD5 when supplied, then independently SHA-256 registered. */
    @Synchronized fun pin(context:Context,uri:Uri,title:String,mime:String):NexusRegistry.Item {
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        return pinChecked(context,file.scope,file.path,title,mime,file.size,null,
            FgTeraboxDocumentsProvider.revisionForUri(uri)){true}
    }

    @Synchronized internal fun restoreDuplicate(context:Context,item:NexusRegistry.Item,selected:NexusRegistry.RemoteLocation,
            current:()->Boolean):NexusRegistry.Item =
        NexusPublicationLock.withFolderLock(context.filesDir,selected.account,parent(selected.path),{!current()}){
            check(item.sha256==selected.sha256 && item.length==selected.length &&
                !NexusCloudTreeOrganization.conflicts(context,selected.account,listOf(selected.path)))
            pinChecked(context,selected.account,selected.path,item.displayName,item.mime,item.length,selected,current=current)
        }

    private fun pinChecked(context:Context,account:String,location:String,title:String,mime:String,expectedSize:Long,
            selected:NexusRegistry.RemoteLocation?,requested:FgCloudRevision.Selection?=null,
            current:()->Boolean):NexusRegistry.Item{
        val client=FgTeraboxClient.forScope(context,account)
        val pin=NexusViewerOriginalPin()
        fun confirm():NexusViewerOriginalPin.Bound {
            if(Thread.currentThread().isInterrupted||!current())throw InterruptedIOException("Pin cancelled")
            client.requireScope(account)
            val row=client.fileDetails(path(location))
            client.requireScope(account)
            val bound=pin.bind(account,location,expectedSize,requested,row)
            if(selected!=null)bound.requireRetained(selected.account,selected.path,selected.fsId,selected.length,selected.md5)
            return bound
        }
        val selection=confirm()
        val revision=selection.revision
        val remote=Remote(account,revision.objectId,location,revision.size,selection.md5)
        val registry=NexusRegistry(context)
        val existing=registry.remote(account,remote.fsId)
        if(selected!=null)check(existing?.sha256==selected.sha256 && !registry.localPresent(checkNotNull(registry.find(selected.sha256))))
        if(existing!=null){
            check(existing.length==remote.bytes&&(existing.md5.isEmpty()||remote.md5.isEmpty()||existing.md5==remote.md5)){"Stored remote identity changed"}
            val local=registry.find(existing.sha256)
            if(selected==null&&local!=null&&registry.verifyOriginal(local)&&remote.md5.isNotEmpty()&&
                existing.path==location&&existing.md5==remote.md5&&registry.hasVerifiedCloudLocation(existing)){
                val digest=MessageDigest.getInstance("MD5")
                registry.original(local).inputStream().use{input->
                    val buf=ByteArray(131072)
                    while(true){val n=input.read(buf);if(n<0)break;if(n>0)digest.update(buf,0,n)}
                }
                if(digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==remote.md5){
                    confirm()
                    registry.bindRemote(local,account,remote.fsId,location,remote.bytes,remote.md5,true)
                    return local
                }
            }
        }
        check(remote.bytes<=128L*1024*1024*1024){"File exceeds offline pin limit"}
        val usable=context.cacheDir.usableSpace
        check(remote.bytes<=maxOf(0L,(usable-64L*1024*1024)/2)){"Insufficient space for verified offline staging"}
        val staged=File.createTempFile("nexus-pin-",".part",context.cacheDir)
        val job="nexus-pin-v1:"+account+":"+remote.fsId
        registry.job(job,"QUEUED",0,null)
        try{
            registry.job(job,"RECEIVING",0,null)
            val md5=MessageDigest.getInstance("MD5")
            val sha=MessageDigest.getInstance("SHA-256")
            var count=0L
            val stream=try{client.openVerificationStream(location,remote.bytes,revision)}
                catch(prefix:FgCloudRevision.IncompleteInitialRange){
                    confirm()
                    client.openCompleteVerificationStream(location,revision)
                }
            stream.use{input->FileOutputStream(staged).use{out->
                val buffer=ByteArray(131072)
                while(true){
                    if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Pin cancelled")
                    client.requireScope(account)
                    val n=input.read(buffer);if(n<0)break;if(n==0)throw IOException("Cloud pin stalled")
                    check(n<=remote.bytes-count){"Remote byte count exceeded"}
                    out.write(buffer,0,n);md5.update(buffer,0,n);sha.update(buffer,0,n);count+=n
                }
                out.flush();out.fd.sync()
            }}
            check(count==remote.bytes){"Remote stream incomplete"}
            registry.job(job,"BYTES_COMPLETE",count,null)
            val downloadedMd5=md5.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
            check(remote.md5.isEmpty()||downloadedMd5==remote.md5){"Remote checksum mismatch"}
            confirm()
            val digest=sha.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
            check(existing==null||existing.sha256==digest){"Previously verified content identity changed"}
            if(selected!=null)check(selected.sha256==digest && current())
            registry.job(job,"VERIFIED",count,null)
            val item=staged.inputStream().use{registry.ingest(it,title,mime,"terabox",account,
                "terabox:"+account+":"+remote.fsId,count,digest)}
            client.requireScope(account)
            registry.bindRemote(item,account,remote.fsId,location,count,remote.md5,true)
            registry.job(job,"INDEXED",count,null)
            return item
        }catch(e:Exception){registry.job(job,"FAILED",0,e.javaClass.simpleName);throw e}
        finally{staged.delete()}
    }
}
