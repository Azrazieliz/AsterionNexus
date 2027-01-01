package com.asterion.nexus

import com.ailm.android.runtime.NexusAutomationPolicy
import com.ailm.android.runtime.NexusAutomationPolicy.Feature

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
        init{require(account.matches(Regex("[0-9a-f-]{36}"))&&fsId>0&&bytes>=0)}
        fun same(other:Remote)=account==other.account&&fsId==other.fsId&&bytes==other.bytes&&
            (md5.isEmpty()||md5==other.md5)
    }
    data class ArtworkBinding(val imageId:Int,val sourceUri:String,val sha:String,val sourceFolder:String,val sourceRelative:String,val destinationRelative:String)
    data class Cleanup(val reason:String,val donorSha:String,val survivor:Remote?=null,val survivorModified:Long?=null,val survivorSha:String?=null,val visualEvidence:String?=null){
        init{
            require(reason in setOf("duplicate","visual-duplicate","media-duplicate","junk")&&donorSha.matches(Regex("[0-9a-f]{64}")))
            require(if(reason=="junk")survivor==null&&survivorModified==null&&survivorSha==null
                else survivor!=null&&survivorModified!=null&&survivorModified>0&&survivorSha?.matches(Regex("[0-9a-f]{64}"))==true)
            if(reason=="duplicate")require(donorSha==survivorSha)
            require(if(reason in setOf("visual-duplicate","media-duplicate"))visualEvidence!=null&&donorSha!=survivorSha else visualEvidence==null)
        }
        fun json()=JSONObject().put("reason",reason).put("donorSha",donorSha).apply{
            visualEvidence?.let{put("visualEvidence",it)}
            survivor?.let{put("survivor",JSONObject().put("account",it.account).put("id",it.fsId).put("path",it.path)
                .put("bytes",it.bytes).put("md5",it.md5).put("modified",survivorModified).put("sha",survivorSha))}
        }
    }
    data class Move(val id:String,val original:Remote,val target:String,val state:String,val updated:Long,val error:String,val artwork:ArtworkBinding?=null,val kind:String="MOVE",val deleteAccepted:Boolean=false,val automatic:Boolean=false,val ratingProof:String?=null,val selectedModified:Long?=null,val ratingAuthorizedAt:Long?=null,val confirmedDepartureAt:Long?=null,val cleanup:Cleanup?=null)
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
    internal fun exactFileDetails(client:FgTeraboxClient,account:String,location:String):JSONObject{
        client.requireScope(account)
        val data=client.selectedFileMetadata(path(location))
        client.requireScope(account)
        return data
    }
    private fun inspect(client:FgTeraboxClient,account:String,location:String,
        revision:com.openlocal.office.core.FgCloudRevision.Selection?=null):Remote{
        val data=exactFileDetails(client,account,location)
        val remote=observed(account,location,data)
        if(remote.bytes==0L){
            // Exact zero extent is a real original, not missing metadata.
            // Provider may omit MD5 for an empty object, so verify its
            // actual EOF under the same object/path/clock pin and use only
            // the mathematical digest of the observed empty byte stream.
            val modified=FgCloudRevision.fromProviderSeconds(data.optLong("server_mtime",-1))
            val empty="d41d8cd98f00b204e9800998ecf8427e"
            val pin=FgCloudRevision.Selection(location,remote.fsId,0L,modified)
            if(revision!=null)check(revision.path==pin.path&&revision.objectId==pin.objectId&&
                revision.size==0L&&revision.modified==pin.modified&&(revision.md5==null||revision.md5==empty)){"Selected empty original changed"}
            pin.requireDetails(data)
            check(remote.md5.isEmpty()||remote.md5==empty){"Empty original checksum differs"}
            client.verifyEmptyOriginal(account,location,remote.fsId)
            val after=exactFileDetails(client,account,location)
            pin.requireDetails(after)
            val latest=observed(account,location,after)
            check(latest.bytes==0L&&(latest.md5.isEmpty()||latest.md5==empty))
            client.requireScope(account)
            return remote.copy(md5=empty)
        }
        revision?.requireDetails(data)
        client.requireScope(account)
        return remote
    }
    private fun observed(account:String,location:String,data:JSONObject):Remote{
        require(data.optString("path")==location&&data.optInt("isdir",-1)==0){"Not the selected remote file"}
        val md5=data.optString("md5").lowercase(Locale.ROOT).takeIf{it.matches(Regex("[0-9a-f]{32}"))}.orEmpty()
        return Remote(account,NexusOrganizationListing.objectId(data),location,data.optString("size").toLong(),md5)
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
    private val receiptIO=Any()
    private val receiptId=Regex("[0-9a-f-]{36}")
    private val pending=setOf("PREPARED","REQUESTED","UNKNOWN","UNDO_REQUESTED","UNDO_UNKNOWN")
    private const val RECEIPT_LIMIT=32768
    private fun journal(context:Context,id:String):AtomicFile{
        require(receiptId.matches(id))
        return AtomicFile(File(root(context),id+".json"))
    }
    private fun read(file:AtomicFile):ByteArray=file.openRead().use{input->
        val length=input.channel.size()
        require(length in 1L..RECEIPT_LIMIT.toLong()){"Invalid move journal"}
        ByteArray(length.toInt()).also{
            DataInputStream(input).readFully(it)
            check(input.read()==-1){"Move journal changed"}
        }
    }
    private fun persist(context:Context,move:Move):Move{
        val value=JSONObject().put("version",1).put("id",move.id).put("account",move.original.account)
            .put("fs_id",move.original.fsId).put("source",move.original.path).put("bytes",move.original.bytes)
            .put("md5",move.original.md5).put("target",move.target).put("state",move.state)
            .put("updated",move.updated).put("error",move.error.take(100)).put("kind",move.kind).put("deleteAccepted",move.deleteAccepted)
        if(move.automatic)value.put("automatic",true)
        move.ratingProof?.let{value.put("ratingProof",it)}
        move.cleanup?.let{value.put("cleanup",it.json())}
        move.selectedModified?.let{value.put("selectedModified",it)}
        move.ratingAuthorizedAt?.let{value.put("ratingAuthorizedAt",it)}
        move.confirmedDepartureAt?.let{value.put("confirmedDepartureAt",it)}
        move.artwork?.let{a->value.put("artwork",JSONObject().put("image_id",a.imageId).put("uri",a.sourceUri).put("sha",a.sha)
            .put("source_folder",a.sourceFolder).put("source_relative",a.sourceRelative).put("destination_relative",a.destinationRelative))}
        val bytes=value.toString().toByteArray(Charsets.UTF_8)
        // Keep the existing v1 reader envelope. Reserve transition/error space
        // before any remote request; an unreadable journal cannot authorize it.
        val headroom=if(move.state in setOf("PREPARED","REQUESTED"))768 else 0
        check(bytes.size<=RECEIPT_LIMIT-headroom){"Path too long to save a recoverable cloud operation"}
        NexusCloudMoveReceiptIndex.write(root(context),move,{accept->allReceipts(context,accept)}){
            synchronized(receiptIO){
                val file=journal(context,move.id);val out=file.startWrite()
                try{out.write(bytes);file.finishWrite(out)}
                catch(e:Exception){file.failWrite(out);throw e}
                check(bytes.contentEquals(read(file))){"Cloud operation receipt not confirmed"}
            }
        }
        return move
    }
    internal fun decodeReceipt(bytes:ByteArray,id:String):Move{
        require(bytes.size in 1..RECEIPT_LIMIT&&receiptId.matches(id))
        val j=JSONObject(String(bytes,Charsets.UTF_8))
        check(j.getInt("version")==1&&j.getString("id")==id)
        val entry=Move(id,Remote(j.getString("account"),NexusOrganizationListing.objectId(j),path(j.getString("source")),
            j.getLong("bytes"),j.getString("md5")),path(j.getString("target")),j.getString("state"),
            j.getLong("updated"),j.optString("error"),j.optJSONObject("artwork")?.let{a->
                ArtworkBinding(a.getInt("image_id"),a.getString("uri"),a.getString("sha"),a.getString("source_folder"),
                    a.getString("source_relative"),a.getString("destination_relative"))},j.optString("kind","MOVE"),j.optBoolean("deleteAccepted"),j.opt("automatic")==true,j.optString("ratingProof").takeIf{it.matches(Regex("[0-9a-f]{64}"))},
            if(j.has("selectedModified"))j.getLong("selectedModified")else null,
            if(j.has("ratingAuthorizedAt"))j.getLong("ratingAuthorizedAt")else null,
            if(j.has("confirmedDepartureAt"))j.getLong("confirmedDepartureAt")else null,
            j.optJSONObject("cleanup")?.let{x->
                val k=x.optJSONObject("survivor")
                Cleanup(x.getString("reason"),x.getString("donorSha"),k?.let{Remote(it.getString("account"),it.getLong("id"),
                    path(it.getString("path")),it.getLong("bytes"),it.getString("md5"))},k?.getLong("modified"),k?.getString("sha"),x.optString("visualEvidence").takeIf{it.isNotBlank()})
            })
        check(entry.cleanup==null||entry.automatic&&entry.kind=="DELETE"&&entry.selectedModified!=null&&
            entry.cleanup.survivor?.let{it.account==entry.original.account&&it.fsId!=entry.original.fsId}!=false)
        check(entry.updated>=0&&entry.original.md5.let{it.isEmpty()||it.matches(Regex("[0-9a-f]{32}"))})
        check(entry.selectedModified==null||entry.kind=="DELETE"&&entry.selectedModified>0)
        check(entry.confirmedDepartureAt==null||entry.kind=="DELETE"&&entry.deleteAccepted&&entry.confirmedDepartureAt>0)
        check(entry.state!="RESTORED"||entry.kind=="DELETE"&&entry.automatic&&entry.deleteAccepted)
        check(entry.ratingAuthorizedAt==null||entry.kind=="DELETE"&&entry.automatic&&entry.ratingAuthorizedAt>0)
        check(when(entry.kind){
            "DELETE"->entry.target==entry.original.path&&entry.artwork==null&&
                (if(entry.automatic)entry.ratingProof!=null&&entry.state in setOf("PREPARED","REQUESTED","UNKNOWN","DELETED","ABSENT_UNCONFIRMED","CANCELLED","RESTORED")
                 else entry.ratingProof==null&&entry.state in setOf("REQUESTED","UNKNOWN","DELETED","ABSENT_UNCONFIRMED"))
            "MOVE"->entry.ratingProof==null&&entry.target!=entry.original.path&&!entry.deleteAccepted&&
                (entry.state in pending||entry.state in setOf("MOVED","ROLLED_BACK","CANCELLED"))
            else->false
        }){"Invalid cloud operation state"}
        return entry
    }
    private fun load(context:Context,id:String):Move=
        decodeReceipt(synchronized(receiptIO){read(journal(context,id))},id)

    /** Never acquire the operation monitor while another path holds ordered
     * folder leases. Only the individual AtomicFile read needs the I/O guard.
     * Admission fails closed on any damaged receipt; history reports it. */
    private fun find(context:Context,stop:()->Boolean={false},damaged:(()->Unit)?=null,accept:(Move)->Boolean):Move?{
        java.nio.file.Files.newDirectoryStream(root(context).toPath()).use{stream->
            for(path in stream){
                if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("History check stopped")
                val name=path.fileName.toString()
                val id=when{
                    name.endsWith(".json")->name.removeSuffix(".json")
                    name.endsWith(".json.bak")&&!File(path.toString().removeSuffix(".bak")).exists()->
                        name.removeSuffix(".json.bak")
                    else->continue
                }
                if(!receiptId.matches(id))continue
                val move=try{load(context,id)}catch(e:Exception){
                    if(damaged==null)throw e
                    damaged();continue
                }
                if(accept(move))return move
            }
        }
        return null
    }
    internal data class HistoryPage(val rows:List<Move>,val previous:Boolean,val next:Boolean,
                                    val unavailable:Int,val labels:Map<String,String>)
    private fun marker(move:Move)=JSONObject().put("id",move.id).put("created",move.updated)
    internal fun checked(context:Context,move:Move):Move{
        FgTeraboxClient.forScope(context,move.original.account).requireScope(move.original.account)
        check(load(context,move.id)==move){"Operation changed. Refresh cloud history."}
        return move
    }
    internal fun history(context:Context,scope:String?,text:String,needsReview:Boolean,anchor:Move?,
                         newer:Boolean,stop:()->Boolean):HistoryPage{
        require(!newer||anchor!=null)
        val labels=FgTeraboxClient.accounts(context).filter{scope==null||it.scope==scope}.associate{it.scope to it.label}
        check(labels.isNotEmpty()){"Reconnect TeraBox to read its operation history"}
        val query=com.openlocal.office.core.FgFilenameSearch.needle(text)
        val window=NexusCloudTreeOrganization.HistoryWindow(anchor?.let(::marker),newer)
        var damaged=0
        find(context,stop,{damaged++}){move->
            if(move.original.account in labels&&(!needsReview||move.state in pending||move.state=="ABSENT_UNCONFIRMED")&&
                (query.isEmpty()||com.openlocal.office.core.FgFilenameSearch.fold(move.original.path).contains(query)||
                    com.openlocal.office.core.FgFilenameSearch.fold(move.target).contains(query))){
                window.offer(marker(move))
            }
            false
        }
        val page=window.page()
        val rows=page.rows.map{key->
            val row=load(context,key.getString("id"))
            check(row.updated==key.getLong("created")&&row.original.account in labels){"History changed. Try again."}
            row
        }
        for(account in rows.map{it.original.account}.distinct())FgTeraboxClient.forScope(context,account).requireScope(account)
        return HistoryPage(rows,page.previous,page.next,damaged,labels)
    }
    private fun allReceipts(context:Context,accept:(Move)->Unit){
        find(context){move->accept(move);false}
    }

    internal fun pendingConflicts(context:Context,account:String,paths:List<String>,except:String?=null):Boolean=
        NexusCloudMoveReceiptIndex.pending(root(context),account,pending){accept->allReceipts(context,accept)}
            .any{row->row.id!=except&&listOf(row.source,row.destination).any{p->
                paths.any{q->NexusCloudTreeOrganization.overlaps(p,q)}
            }&&load(context,row.id).let{move->move.original.account==account&&move.state in pending&&
                listOf(move.original.path,move.target).any{p->paths.any{q->NexusCloudTreeOrganization.overlaps(p,q)}}
            }}
    private fun state(context:Context,move:Move,value:String,error:String=""):Move =
        persist(context,move.copy(state=value,updated=System.currentTimeMillis(),error=error))
    private fun note(context:Context,client:FgTeraboxClient,move:Move,from:String,to:String){
        val remote=move.original
        // A large source folder may have taken many pages to check. Reopen
        // the destination before rewriting any local receipt or projection.
        client.requireScope(remote.account)
        val fresh=client.selectedFileMetadata(to)
        val current=observed(remote.account,to,fresh)
        check(remote.same(current)){"Destination changed during reconciliation"}
        client.requireScope(remote.account)
        val modifiedSeconds = FgCloudRevision.number(fresh, "server_mtime", 0L)
        // Commit the exact Core binding before publishing the old-path
        // departure in Rounder. A torn later projection can safely replay.
        val coreCommitted = move.artwork?.let { a ->
            val core = com.ailm.android.runtime.StandaloneRuntime
            val source = a.sourceUri
            val destination = FgTeraboxDocumentsProvider.uriForAccount(remote.account, move.target, remote.bytes).toString()
            val undo = to == remote.path
            val parentPath = to.substringBeforeLast('/').ifEmpty { "/" }
            val parentUri = FgTeraboxDocumentsProvider.folderUriForAccount(remote.account, parentPath).toString()
            val folder = if (undo) a.sourceFolder else parentUri
            val proof = com.ailm.android.runtime.StandaloneRuntime.NexusCloudArtworkMoveProof(
                remote.account, from, to, remote.fsId, remote.bytes, current.md5, a.sha,
                FgCloudRevision.fromProviderSeconds(modifiedSeconds),
            )
            core.initialize(context.applicationContext)
            core.nexusCommitCloudArtworkPath(a.imageId, if (undo) destination else source,
                if (undo) source else destination, folder, parentUri, parentPath.substringAfterLast('/'),
                to.substringAfterLast('/'), if (undo) a.sourceRelative else a.destinationRelative, proof)
        } ?: true
        NexusRegistry(context).noteRemoteMove(remote.account,remote.fsId,from,to,remote.bytes,remote.md5)
        NexusRegistry(context).remote(remote.account,remote.fsId)?.takeIf{it.length==remote.bytes&&it.md5.equals(remote.md5,true)}?.sha256?.let{sha->
            NexusDownloadV11Store(context).use{it.moved(remote.account,remote.fsId,sha,remote.bytes,to)}
        }
        NduSettings.uploadAccount(context,remote.account)?.let{account->
            NduCloudQueue(context).use{it.relocateVerified(account.scope,remote.fsId,from,to,remote.bytes)}
        }
        FgTeraboxSearchIndex(context,client,remote.account,null).use{index->
            index.noteFileDeparture(remote.account,from,remote.fsId,remote.bytes,remote.md5)
            index.noteVerifiedFile(remote.account,to,current.bytes,current.fsId,current.md5,modifiedSeconds,null)
        }
        check(coreCommitted) {"Core catalog reconciliation required"}
    }
    /** A prior MOVED journal, not a matching filename alone, can finish
     * a Review interrupted after reconciliation but before feedback. */
    @Synchronized internal fun artworkReceipt(context:Context,remote:Remote,imageId:Int,sha:String,sourceRoot:String):String? {
        if(remote.md5.isEmpty())return null
        val verified=find(context){entry->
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
    internal fun priorMoves(context:Context,account:String,candidates:Set<Long>,stop:()->Boolean={false}):Set<Long>{
        if(candidates.isEmpty())return emptySet()
        return NexusCloudMoveReceiptIndex.objects(root(context),account,candidates){accept->allReceipts(context,accept)}
            .asSequence().filter{it.state!="CANCELLED"}.mapNotNull{row->
                if(stop())throw InterruptedIOException("History check stopped")
                load(context,row.id).takeIf{it.original.account==account&&it.state!="CANCELLED"&&it.original.fsId in candidates}
                    ?.original?.fsId
            }.toSet()
    }
    /** A previously verified move (for example acquisition organization)
     * does not forbid a later independently verified Character rename.
     * Unresolved operations and explicit rollback remain owner-review cases. */
    private fun artworkPriorConflict(context:Context,remote:Remote):Boolean=
        NexusCloudMoveReceiptIndex.objects(root(context),remote.account,setOf(remote.fsId)){accept->allReceipts(context,accept)}
            .any{row->row.state!="CANCELLED"&&row.state!="MOVED"&&load(context,row.id).let{entry->
                entry.original.account==remote.account&&entry.original.fsId==remote.fsId&&
                    entry.state!="CANCELLED"&&entry.state!="MOVED"
            }}
    private fun parent(path:String)=path.substringBeforeLast('/').ifEmpty{"/"}
    /** The source identity shown in the confirmation is re-read before mutation. */
    @Synchronized fun move(context:Context,expected:Remote,directory:String,name:String,automatic:Boolean=false,artwork:ArtworkBinding?=null,
                           recoverAutomatically:Boolean=false,expectedDestinationId:Long?=null,allowVerifiedPriorMove:Boolean=false,subtitleGroupKey:String?=null,canProceed:()->Boolean={true}):Move{
        require(!recoverAutomatically||automatic&&artwork==null)
        val destination=target(directory,name)
        return NexusPublicationLock.withFolderLocks(context.filesDir,expected.account,listOf(parent(expected.path),parent(destination)),{!canProceed()}){
            moveLocked(context,expected,destination,automatic,artwork,recoverAutomatically,canProceed,expectedDestinationId=expectedDestinationId,
                allowVerifiedPriorMove=allowVerifiedPriorMove,subtitleGroupKey=subtitleGroupKey)
        }
    }
    /** Reuse the normal verified move, with a durable receipt handed back
     * before dispatch for a multi-step, explicitly approved replacement. */
    @Synchronized internal fun moveTracked(context:Context,expected:Remote,directory:String,name:String,
                                           onPrepared:(Move)->Unit,canProceed:()->Boolean):Move{
        val destination=target(directory,name)
        return NexusPublicationLock.withFolderLocks(context.filesDir,expected.account,
            listOf(parent(expected.path),parent(destination)),{!canProceed()}){
            moveLocked(context,expected,destination,false,null,false,canProceed,onPrepared)
        }
    }
    private fun moveLocked(context:Context,expected:Remote,destination:String,automatic:Boolean,artwork:ArtworkBinding?,recoverAutomatically:Boolean,canProceed:()->Boolean,
                           onPrepared:((Move)->Unit)?=null,expectedDestinationId:Long?=null,allowVerifiedPriorMove:Boolean=false,subtitleGroupKey:String?=null):Move{
        require(destination!=expected.path){"Source and destination are identical"}
        fun groupFree()=!NexusSubtitleGroupOrganization.conflicts(context,expected.account,expected.path,expected.fsId,subtitleGroupKey)&&
            !NexusSubtitleGroupOrganization.conflicts(context,expected.account,destination,exceptKey=subtitleGroupKey)
        check(groupFree()){"Matching video and subtitle group is being reconciled"}
        check(!NexusCloudTreeOrganization.conflicts(context,expected.account,listOf(expected.path,destination))){
            "Reconcile the affected cloud operation first"
        }
        // Root is a valid same-account destination; the server must fail on conflicts.
        val client=FgTeraboxClient.forScope(context,expected.account)
        val current=inspect(client,expected.account,expected.path)
        check(expected.same(current)){"Selected source changed"}
        if(automatic){
            check(expected.md5.isNotEmpty()&&current.md5==expected.md5){"Automatic routing requires matching remote checksum"}
            check(if(artwork==null&&!allowVerifiedPriorMove)current.fsId !in priorMoves(context,current.account,setOf(current.fsId)) else !artworkPriorConflict(context,current)){"Prior move requires explicit owner review"}
        }
        artwork?.let{
            require(it.imageId>0&&it.sha.matches(Regex("[a-f0-9]{64}")))
            val selected=com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(Uri.parse(it.sourceUri))
            check(selected.scope==current.account&&selected.path==current.path&&selected.size==current.bytes)
        }
        fun artworkStillBound(): Boolean = artwork?.let {
            val core = com.ailm.android.runtime.StandaloneRuntime
            core.initialize(context.applicationContext)
            core.nexusRatingSource(it.imageId)?.let { pin ->
                pin.uri == it.sourceUri && pin.sha256 == it.sha && pin.account == current.account &&
                    pin.path == current.path && pin.remoteId == current.fsId && pin.bytes == current.bytes &&
                    current.md5.isNotEmpty() && pin.checksum.equals(current.md5, ignoreCase = true)
            } == true
        } ?: true
        check(canProceed() && artworkStillBound()&&groupFree()) {"Artwork source is no longer eligible for organization"}
        var entry=persist(context,Move(UUID.randomUUID().toString(),current,destination,"PREPARED",System.currentTimeMillis(),"",artwork,automatic=recoverAutomatically))
        onPrepared?.invoke(entry)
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
            client.moveFileChecked(current.path,destination.substringBeforeLast('/').ifEmpty{"/"},destination.substringAfterLast('/'),current.bytes,current.fsId,current.md5){
                !Thread.currentThread().isInterrupted && canProceed() && artworkStillBound() && groupFree() &&
                    (expectedDestinationId==null||client.directoryIdentity(current.account,parent(destination))==expectedDestinationId)
            }
            return reconcileInternal(context,entry,false)
        }catch(e:FgTeraboxClient.MoveNotStarted){
            val cancelled=state(context,entry,"CANCELLED","Automation interrupted before the remote request")
            registry.job(job,"CANCELLED",0,cancelled.error)
            return cancelled
        }catch(e:Exception){
            registry.job(job,"FAILED",0,e.javaClass.simpleName)
            return state(context,entry,"UNKNOWN",e.javaClass.simpleName)
        }
    }
    private fun reconcileInternal(context:Context,move:Move,undo:Boolean,current:()->Boolean={true}):Move{
        if(!current())return move
        val client=FgTeraboxClient.forScope(context,move.original.account)
        val wanted=if(undo)move.original.path else move.target
        val former=if(undo)move.target else move.original.path
        val actual=runCatching{inspect(client,move.original.account,wanted)}.getOrNull()
        if(!current())return move
        if(actual==null||!move.original.same(actual)||(move.original.md5.isNotEmpty()&&move.original.md5!=actual.md5))
            return state(context,move,if(undo)"UNDO_UNKNOWN" else "UNKNOWN","Destination identity not confirmed")
        val duplicate=runCatching{inspect(client,move.original.account,former)}.getOrNull()
        if(!current())return move
        if(duplicate!=null&&move.original.fsId==duplicate.fsId)
            return state(context,move,if(undo)"UNDO_UNKNOWN" else "UNKNOWN","Identity reported at both paths")
        // Prove the old path is absent, or occupied by a different identity.
        // An exception from fileDetails alone may be an outage, not absence.
        if(duplicate==null&&!runCatching{client.confirmedPathAbsent(move.original.account,former)}.getOrDefault(false)){
            try{
                NexusOrganizationListing.walk(context,client,move.original.account,parent(former),{!current()}){_,row->
                    check(row.id!=move.original.fsId||(!row.folder&&row.path==wanted)){
                        "Moved identity still present elsewhere in the source folder"
                    }
                }
            }catch(e:Exception){
                if(!current())return move
                return state(context,move,if(undo)"UNDO_UNKNOWN" else "UNKNOWN","Old folder unavailable")
            }
        }
        if(!current())return move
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
    @Synchronized fun deleteSelected(context:Context,uri:Uri,expected:Remote,issuedReceipt:String?=null):Move{
        val selection=com.openlocal.office.core.FgTeraboxDocumentsProvider.revisionForUri(uri)
            ?:error("Reopen the versioned cloud folder before deleting")
        val file=com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(uri)
        check(file.scope==expected.account&&file.path==expected.path&&file.size==expected.bytes&&
            selection.objectId==expected.fsId&&expected.md5.isNotEmpty()){"Exact selected cloud revision required"}
        issuedReceipt?.let{id->
            val file=journal(context,id)
            if(file.baseFile.exists()||File(file.baseFile.path+".bak").exists()){
                val existing=load(context,id)
                check(existing.kind=="DELETE"&&existing.original==expected&&existing.target==expected.path&&
                    existing.selectedModified==selection.modified){"Bulk deletion receipt does not match the selected original"}
                return if(existing.state in setOf("REQUESTED","UNKNOWN"))reconcile(context,id) else existing
            }
        }
        return NexusPublicationLock.withFolderLocks(context.filesDir,expected.account,listOf(parent(expected.path)),{Thread.currentThread().isInterrupted}){
            val exclusive=com.openlocal.office.core.FgActiveOriginalUse.tryDelete(context,expected.account,expected.path,expected.fsId)
                ?:error("Close the opened original before deleting")
            exclusive.use{
            check(!NexusSubtitleGroupOrganization.conflicts(context,expected.account,expected.path,expected.fsId)){"Matching video and subtitle group is being reconciled"}
            check(!NexusCloudTreeOrganization.conflicts(context,expected.account,listOf(expected.path))){"Reconcile the affected cloud operation first"}
            val client=FgTeraboxClient.forScope(context,expected.account)
            val actual=inspect(client,expected.account,expected.path,selection)
            check(expected==actual){"Selected source changed"}
            var entry=persist(context,Move(issuedReceipt?:UUID.randomUUID().toString(),expected,expected.path,"REQUESTED",System.currentTimeMillis(),"",kind="DELETE",
                selectedModified=selection.modified))
            try{
                client.deleteSelectedCloud(expected.account,selection,expected.md5)
                entry=persist(context,entry.copy(deleteAccepted=true,updated=System.currentTimeMillis()))
                reconcileDeletion(context,entry)
            }catch(e:Exception){state(context,entry,"UNKNOWN",e.javaClass.simpleName)}
            }
        }
    }
    /** A signed personal-rating policy is separate from Junk, duplicate
     * cleanup and an individual manual delete. Caller supplies a current
     * exact decision proof and rechecks it inside the folder commit lock,
     * immediately before any provider mutation. Unknown dispatch is only
     * reconciled, never automatically sent again. */
    internal fun deleteAutomaticallyRated(context:Context,uri:Uri,expected:Remote,ratingProof:String,
                                           stop:()->Boolean,current:()->Boolean):Move=
        deleteAutomatic(context,uri,expected,ratingProof,stop,null,current)

    /** Same exact journal, but typed verified cleanup is not an owner rating
     * and cannot manufacture a dislike/reacquisition tombstone. */
    internal fun deleteAutomaticallyVerified(context:Context,uri:Uri,expected:Remote,proof:String,
        cleanup:Cleanup,stop:()->Boolean,current:()->Boolean):Move {
        val survivor=cleanup.survivor
        require(survivor==null||survivor.account==expected.account&&survivor.fsId!=expected.fsId)
        if(cleanup.reason=="duplicate")require(survivor!=null&&survivor.bytes==expected.bytes&&survivor.md5==expected.md5)
        return if(survivor==null)deleteAutomatic(context,uri,expected,proof,stop,cleanup,current)
        else com.openlocal.office.core.FgActiveOriginalUse.read(context,survivor.account,survivor.path,survivor.fsId).use{
            deleteAutomatic(context,uri,expected,proof,stop,cleanup,current)
        }
    }
    private fun deleteAutomatic(context:Context,uri:Uri,expected:Remote,ratingProof:String,
        stop:()->Boolean,cleanup:Cleanup?,current:()->Boolean):Move{
        val operation=when(cleanup?.reason){
            "junk"->"Junk"
            "duplicate","visual-duplicate","media-duplicate"->"Duplicates"
            else->"Low rating"
        }
        val selection=runCatching{FgTeraboxDocumentsProvider.revisionForUri(uri)}.getOrNull()
        val handle=com.ailm.android.runtime.NexusAutomationActivityJournal.begin(context,
            com.ailm.android.runtime.NexusAutomationActivityJournal.Source(uri.toString(),expected.path,
                com.openlocal.office.core.FgRounderSources.classify(expected.path.substringAfterLast('/')),
                expected.account,expected.fsId,expected.bytes,selection?.modified?:0L,expected.md5),operation,
            "Verifying removal and retained original",
            com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=cleanup?.survivor?.let{"Retain "+it.path}))
        try{
            val result=deleteAutomaticWork(context,uri,expected,ratingProof,stop,cleanup,current)
            val state=when(result.state){
                "DELETED"->"removed"
                "RESTORED"->"complete"
                "UNKNOWN","ABSENT_UNCONFIRMED"->"unresolved"
                "CANCELLED"->"interrupted"
                else->"unresolved"
            }
            handle?.finish(when(state){
                "removed"->if(cleanup?.reason=="junk")"Junk removed and verified"
                    else if(cleanup!=null){if(result.error.isBlank())"Duplicate removed; survivor preserved" else "Duplicate departure verified; see custody status"} else "Low rating removal verified"
                "complete"->"Original retained or restored"
                "interrupted"->"Removal cancelled"
                else->"Removal verification pending"
            },state,com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=
                listOfNotNull(cleanup?.survivor?.let{"Retain "+it.path},result.error.takeIf(String::isNotBlank)).joinToString(" · ")))
            return result
        }catch(failure:Exception){
            val interrupted=stop()||Thread.currentThread().isInterrupted
            handle?.finish(if(interrupted)"Removal interrupted" else "Removal failed; original retained for retry",
                if(interrupted)"interrupted" else "failed",
                com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=failure.javaClass.simpleName))
            throw failure
        }finally{handle?.close()}
    }
    private fun deleteAutomaticWork(context:Context,uri:Uri,expected:Remote,ratingProof:String,
        stop:()->Boolean,cleanup:Cleanup?,current:()->Boolean):Move{
        require(ratingProof.matches(Regex("[0-9a-f]{64}")))
        val selection=FgTeraboxDocumentsProvider.revisionForUri(uri)?:error("Exact selected cloud revision required")
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        require(file.scope==expected.account&&file.path==expected.path&&file.size==expected.bytes&&
            selection.objectId==expected.fsId&&selection.md5==expected.md5&&expected.md5.matches(Regex("[0-9a-f]{32}")))
        val feature=when(cleanup?.reason){
            null->Feature.LOW_RATING
            "junk"->Feature.JUNK
            else->Feature.DUPLICATES
        }
        fun allowed()=!stop()&&!Thread.currentThread().isInterrupted&&
            NexusAutomationPolicy.enabled(context,feature)&&
            com.azrael.pixivdumpsync.AppPower.enabled(context)&&current()&&
            !NexusSubtitleGroupOrganization.conflicts(context,expected.account,expected.path,expected.fsId)&&
            (cleanup?.survivor?.let{!NexusSubtitleGroupOrganization.conflicts(context,it.account,it.path,it.fsId)}?:true)
        check(allowed()){"Current signed rating policy is no longer applicable"}
        // An uncertain earlier request can refer to an old path for this
        // same provider object. Acquire all known pending source folders in
        // the existing global order; never nest a second folder lease.
        val folders=(listOf(parent(expected.path))+listOfNotNull(cleanup?.survivor?.path?.let(::parent))+NexusCloudMoveReceiptIndex.objects(root(context),expected.account,setOf(expected.fsId)){accept->allReceipts(context,accept)}
            .filter{it.state in setOf("PREPARED","REQUESTED","UNKNOWN")}.map{parent(it.source)}).distinct()
        return NexusPublicationLock.withFolderLocks(context.filesDir,expected.account,folders,{stop()||Thread.currentThread().isInterrupted}){
            // The exact receipt index prevents a second remote dispatch from
            // a concurrent Core or file agent, even with different model
            // evidence. Only an operation proven not dispatched may retry.
            val existing=NexusCloudMoveReceiptIndex.objects(root(context),expected.account,setOf(expected.fsId)){accept->allReceipts(context,accept)}
                .asSequence().map{load(context,it.id)}.filter{it.kind=="DELETE"&&it.original.same(expected)&&it.original.md5==expected.md5&&
                    it.state in setOf("PREPARED","REQUESTED","UNKNOWN","DELETED","ABSENT_UNCONFIRMED","RESTORED")&&
                    (it.state!="RESTORED"||it.ratingProof==ratingProof)&&
                    (it.state in setOf("PREPARED","REQUESTED","UNKNOWN")||
                     it.selectedModified==selection.modified||
                     it.selectedModified==null&&(it.automatic||it.state=="ABSENT_UNCONFIRMED"))}
                .minWithOrNull(compareBy<Move>{if(it.state in setOf("PREPARED","REQUESTED","UNKNOWN"))0 else 1}.thenBy{it.updated})
            if(existing!=null){
                if(existing.state in setOf("PREPARED","REQUESTED","UNKNOWN"))
                    check(parent(existing.original.path) in folders){"Another exact operation appeared; reconcile on the next retry"}
                val result=when(existing.state){
                    "PREPARED"->state(context,existing,"CANCELLED","Interrupted before automatic rating dispatch")
                    "REQUESTED","UNKNOWN"->reconcileDeletion(context,existing)
                    else->existing
                }
                if(result.state!="DELETED")return@withFolderLocks result
                // A provider recycle-bin restoration can preserve fs_id,
                // mtime and bytes, even at another path. Old DELETED is
                // history, not completion for a currently live selection.
                // Uncertain pending dispatches above are never replayed.
                val provider=FgTeraboxClient.forScope(context,expected.account)
                val restored=try{
                    check(inspect(provider,expected.account,expected.path,selection)==expected){"Current original changed"}
                    true
                }catch(e:Exception){
                    if(Thread.currentThread().isInterrupted||stop())throw e
                    if(provider.confirmedPathAbsent(expected.account,expected.path))false else throw e
                }
                if(!restored)return@withFolderLocks result
                if(!result.automatic)return@withFolderLocks result.copy(state="RESTORED",error="Exact original now exists; prior manual operation is historical")
                val historical=state(context,result.copy(confirmedDepartureAt=result.confirmedDepartureAt?:result.updated),
                    "RESTORED","Exact original positively observed after confirmed removal")
                if(result.ratingProof==ratingProof)return@withFolderLocks historical
                // Another genuine current policy witness is not a replay of
                // this receipt. Continue only through all fresh admission,
                // operation, owner-restore, read-use and provider fences.
            }
            val exclusive=com.openlocal.office.core.FgActiveOriginalUse.tryDelete(context,expected.account,expected.path,expected.fsId)
                ?:error("Original is actively open or in production; automatic removal deferred")
            exclusive.use{
            check(!NexusCloudTreeOrganization.conflicts(context,expected.account,listOf(expected.path))){ "Reconcile the affected cloud operation first" }
            check(allowed()){"Current rating or automation changed"}
            val client=FgTeraboxClient.forScope(context,expected.account)
            check(inspect(client,expected.account,expected.path,selection)==expected){"Exact original changed"}
            cleanup?.let{check(NexusVerifiedCleanup.prepare(context,expected,selection,it,ratingProof)){"Verified cleanup prerequisites changed"}}
            var entry=persist(context,Move(UUID.randomUUID().toString(),expected,expected.path,"PREPARED",System.currentTimeMillis(),"",
                kind="DELETE",automatic=true,ratingProof=ratingProof,selectedModified=selection.modified,cleanup=cleanup))
            if(!allowed())return@withFolderLocks state(context,entry,"CANCELLED","Current rating policy changed before dispatch")
            entry=state(context,entry.copy(ratingAuthorizedAt=System.currentTimeMillis()),"REQUESTED")
            // REQUESTED is durably retained before provider dispatch. A
            // changed or paused owner decision must still prevent the call.
            if(!allowed()||cleanup!=null&&!NexusVerifiedCleanup.prepare(context,expected,selection,cleanup,ratingProof))
                return@withFolderLocks state(context,entry,"CANCELLED","Current cleanup or rating policy no longer applicable before dispatch")
            if(!allowed())return@withFolderLocks state(context,entry,"CANCELLED","Automation control changed before dispatch")
            try{
                client.deleteSelectedCloud(expected.account,selection,expected.md5)
                entry=persist(context,entry.copy(deleteAccepted=true,updated=System.currentTimeMillis()))
                reconcileDeletion(context,entry)
            }catch(e:Exception){state(context,entry,"UNKNOWN",e.javaClass.simpleName)}
            }
        }
    }
    /** A pending direct-rating retry may stop only on this exact acknowledged
     * completed policy revision. Unconfirmed/external absence is never this. */
    internal fun confirmedRatingDeparture(context:Context,account:String,objectId:Long,bytes:Long,md5:String,modified:Long):Boolean{
        require(objectId>0&&bytes>0&&modified>0&&md5.matches(Regex("[0-9a-f]{32}")))
        val history=NexusCloudMoveReceiptIndex.objects(root(context),account,setOf(objectId)){accept->allReceipts(context,accept)}
            .asSequence().map{load(context,it.id)}.filter{it.kind=="DELETE"&&it.automatic&&it.deleteAccepted&&
                it.cleanup==null&&it.ratingProof!=null&&it.state in setOf("DELETED","RESTORED")&&it.selectedModified==modified&&
                it.original.account==account&&it.original.fsId==objectId&&it.original.bytes==bytes&&it.original.md5==md5}
            .maxByOrNull{it.updated}?:return false
        if(history.state!="DELETED")return false
        // A separately verified original after receipt completion, or a
        // current exact catalogue possibility, needs live revalidation;
        // neither an old absence nor a stale receipt proves it is gone now.
        val registry=NexusRegistry(context)
        val current=registry.remote(account,objectId)
        if(current!=null&&current.length==bytes&&current.md5==md5&&registry.hasVerifiedCloudLocation(current)&&
            registry.verifiedCloudReadbackAt(account,objectId,current.path,bytes,md5,current.sha256)>(history.confirmedDepartureAt?:history.updated))return false
        if(FgTeraboxSearchIndex.currentExactObjectLocation(context,account,objectId,bytes,md5)?.modified==modified)return false
        return true
    }
    /** Receipt recovery for an exact previously authorized cleanup.
     * External absence alone is never this positive completion. */
    internal fun confirmedVerifiedCleanupDeparture(context:Context,account:String,objectId:Long,proof:String,reason:String):Boolean{
        return NexusCloudMoveReceiptIndex.objects(root(context),account,setOf(objectId)){accept->allReceipts(context,accept)}
            .asSequence().map{load(context,it.id)}.filter{it.cleanup?.reason==reason&&it.ratingProof==proof&&it.deleteAccepted}
            .maxByOrNull{it.updated}?.state=="DELETED"
    }
    internal fun recoverRatingDeletes(context:Context,account:String,stop:()->Boolean):Boolean{
        val rows=NexusCloudMoveReceiptIndex.pending(root(context),account,setOf("PREPARED","REQUESTED","UNKNOWN")){accept->allReceipts(context,accept)}
        val due=rows.asSequence().map{load(context,it.id)}.filter{it.kind=="DELETE"&&it.automatic&&it.ratingProof!=null&&
            it.updated<=System.currentTimeMillis()-120_000L}.sortedBy{it.updated}.take(4).toList()
        var changed=false
        for(row in due){
            if(stop())break
            val result=reconcile(context,row.id)
            if(result.state!=row.state||result.deleteAccepted!=row.deleteAccepted)changed=true
        }
        return changed
    }
    private fun reconcileDeletion(context:Context,entry:Move):Move{
        val selected=entry.original
        val client=FgTeraboxClient.forScope(context,selected.account)
        try{
            client.requireScope(selected.account)
            NexusOrganizationListing.walk(context,client,selected.account,parent(selected.path),{false}){_,row->
                check(row.id!=selected.fsId){"Original is still listed under this folder"}
            }
            client.requireScope(selected.account)
            if(!entry.deleteAccepted)return state(context,entry,"ABSENT_UNCONFIRMED","Original absent; provider deletion was not acknowledged")
            // Deliberate, provider-acknowledged removal is acquisition memory,
            // not a missing file to refill from another matching source.
            val absentAt=System.currentTimeMillis()
            val registry=NexusRegistry(context)
            val original=registry.remote(selected.account,selected.fsId)?.takeIf{
                it.path==selected.path&&it.length==selected.bytes&&it.md5.equals(selected.md5,true)&&it.sha256.matches(Regex("[0-9a-f]{64}"))
            }
            var custodyNote=""
            if(entry.cleanup!=null&&entry.selectedModified!=null){
                val completion=NexusVerifiedCleanup.finish(context,entry,absentAt)
                if(!completion.complete)return state(context,entry,"UNKNOWN","Verified cleanup local reconciliation pending")
                custodyNote=completion.note
            }else if(entry.automatic&&entry.selectedModified!=null){
                // The old request really succeeded; a newer restored/moved
                // object, pin or receipt is not that deleted selection. Every
                // local retirement is fenced independently and idempotent.
                val exact=FgTeraboxSearchIndex(context,client,selected.account,null).use{
                    it.noteFileDepartureRevision(selected.account,selected.path,selected.fsId,selected.bytes,selected.md5,entry.selectedModified)
                }
                if(exact&&registry.retireRatingPolicyRemoteProof(selected.account,selected.fsId,selected.path,
                        selected.bytes,selected.md5,original?.sha256,absentAt)){
                    com.ailm.android.runtime.StandaloneRuntime.retireRatingPolicyArtwork(context,selected.account,selected.fsId,
                        selected.path,selected.bytes,selected.md5,entry.selectedModified,absentAt)
                    NexusDownloadV11Store(context).use{store->
                        val hash=store.markRatingPolicyRemovedRemote(selected.account,selected.fsId,original?.sha256,
                            selected.bytes,selected.md5,checkNotNull(entry.ratingProof),entry.ratingAuthorizedAt)
                        // The owner may have corrected a score after the
                        // irreversible request but before its absence receipt.
                        // Reuse only current genuine signed decisions; policy
                        // deletion itself never creates evidence.
                        if(hash!=null&&entry.ratingAuthorizedAt!=null){
                            val judgements=registry.selectedRatingDecisions(hash,selected.account,selected.fsId,
                                selected.bytes,entry.selectedModified,selected.md5).map{it.score.takeIf(com.ailm.android.runtime.PersonalRating::isScore) to it.observedAt}.toMutableList()
                            NexusPersonalUnderstanding.activeRatingEvent(context,NexusPersonalUnderstanding.Work("Library","sha:$hash"))?.let{
                                judgements+=it.score to it.observedAt
                            }
                            val latest=judgements.maxOfOrNull{it.second}
                            if(latest!=null&&latest>entry.ratingAuthorizedAt){
                                val values=judgements.filter{it.second==latest}.map{it.first}.distinct()
                                val current=values.singleOrNull()
                                if(current!=null&&current>=com.ailm.android.runtime.PersonalRating.AUTOMATIC_DELETE_BELOW)
                                    store.releaseRatingPolicyForOriginal(hash,latest)
                            }
                        }
                    }
                }
            }else if(entry.automatic){
                // Pre-revision journals retain their positive acknowledged
                // provider result but cannot identify a current restored
                // local revision for destructive cleanup. Ordinary index
                // reconciliation will observe any genuine later absence.
            }else{
                NexusDownloadV11Store(context).use{it.markRemovedRemote(selected.account,selected.fsId,original?.sha256,selected.bytes)}
                FgTeraboxSearchIndex(context,client,selected.account,null).use{
                    it.noteFileDeparture(selected.account,selected.path,selected.fsId,selected.bytes,selected.md5)
                }
            }
            return state(context,entry.copy(confirmedDepartureAt=absentAt),"DELETED",custodyNote)
        }catch(e:Exception){return state(context,entry,"UNKNOWN","Fresh cloud deletion readback unavailable")}
    }
    /** Recover old acknowledgments, not remote moves. This list is taken
     * from the journal, so a moved file need not remain in the source listing. */
    internal fun recoverAutomatic(context:Context,account:String,stop:()->Boolean,allowed:(Move)->Boolean):Int{
        val eligible=setOf("PREPARED","REQUESTED","UNKNOWN")
        val cutoff=System.currentTimeMillis()-120_000L
        val order=compareBy<Move>({it.updated},{it.id})
        val oldest=java.util.TreeSet(order)
        find(context,stop,damaged={}){row->
            if(row.automatic&&row.kind=="MOVE"&&row.original.account==account&&row.original.md5.isNotEmpty()&&
                row.state in eligible&&row.updated<=cutoff&&allowed(row)){
                oldest.add(row)
                if(oldest.size>4)oldest.pollLast()
            }
            false
        }
        var completed=0
        for(observed in oldest){
            if(stop())break
            val result=synchronized(this){
                NexusPublicationLock.withFolderLocks(context.filesDir,account,
                    listOf(parent(observed.original.path),parent(observed.target)),{stop()}){
                    val current=load(context,observed.id)
                    if(current!=observed||stop()||!allowed(current))current
                    else if(current.state=="PREPARED"){
                        // There cannot have been a remote request yet.
                        val cancelled=state(context,current,"CANCELLED","Interrupted before the remote request")
                        NexusRegistry(context).job("nexus-cloud-move:"+current.id,"CANCELLED",0,cancelled.error)
                        cancelled
                    }else reconcileInternal(context,current,false){!stop()&&allowed(current)}
                }
            }
            if(result.state=="MOVED")completed++
        }
        return completed
    }

    @Synchronized fun reconcile(context:Context,id:String):Move{
        val initial=load(context,id)
        return NexusPublicationLock.withFolderLocks(context.filesDir,initial.original.account,
            listOf(parent(initial.original.path),parent(initial.target))+listOfNotNull(initial.cleanup?.survivor?.path?.let(::parent)),{Thread.currentThread().isInterrupted}){
            val entry=load(context,id)
            check(initial.original==entry.original&&initial.target==entry.target&&initial.kind==entry.kind){"Cloud selection changed"}
            when(entry.state){
                // REQUESTED is durably written before dispatch. Interrupted
                // PREPARED journals therefore need no provider request at all.
                "PREPARED"->{
                    val cancelled=state(context,entry,"CANCELLED","Interrupted before the remote request")
                    NexusRegistry(context).job("nexus-cloud-move:"+id,"CANCELLED",0,cancelled.error)
                    cancelled
                }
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
    /** One selected folder and one fixed private download slot, acquired together
     * in the same global order as cloud publication. A terminated process cannot
     * strand a growing collection of full-size downloads. */
    private fun withPinSlot(context:Context,account:String,location:String,active:()->Boolean,
            action:()->NexusRegistry.Item):NexusRegistry.Item {
        val folders=mapOf(account to listOf(parent(path(location))),"nexus-private-offline" to listOf("/download"))
        return NexusPublicationLock.withScopedFolderLocks(context.filesDir,folders,{!active()}){
            if(!active())throw InterruptedIOException("Offline pin stopped")
            check(!NexusCloudTreeOrganization.conflicts(context,account,listOf(location))){
                "Finish the pending folder operation before pinning this file"
            }
            action()
        }
    }

    fun pin(context:Context,uri:Uri,title:String,mime:String,active:()->Boolean={true},
            progress:(Long,Long)->Unit={_,_->}):NexusRegistry.Item {
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        val requested=FgTeraboxDocumentsProvider.revisionForUri(uri)
        return withPinSlot(context,file.scope,file.path,active){
            pinChecked(context,file.scope,file.path,title,mime,file.size,null,null,requested,active,active,progress)
        }
    }

    internal fun restoreDuplicate(context:Context,item:NexusRegistry.Item,selected:NexusRegistry.RemoteLocation,
            active:()->Boolean,current:()->Boolean):NexusRegistry.Item =
        withPinSlot(context,selected.account,selected.path,active){
            check(item.sha256==selected.sha256 && item.length==selected.length && current())
            pinChecked(context,selected.account,selected.path,selected.path.substringAfterLast('/'),item.mime,
                item.length,selected,item,null,active,current){_,_->}
        }

    private fun pinChecked(context:Context,account:String,location:String,title:String,mime:String,expectedSize:Long,
            selected:NexusRegistry.RemoteLocation?,restoring:NexusRegistry.Item?,requested:FgCloudRevision.Selection?,
            active:()->Boolean,current:()->Boolean,progress:(Long,Long)->Unit):NexusRegistry.Item{
        fun stopped()=Thread.currentThread().isInterrupted||!active()
        if(stopped())throw InterruptedIOException("Offline pin stopped")
        val client=FgTeraboxClient.forScope(context,account)
        val pin=NexusViewerOriginalPin()
        fun requireActive(){
            if(stopped())throw InterruptedIOException("Offline pin stopped")
            client.requireScope(account)
        }
        fun confirm():NexusViewerOriginalPin.Bound {
            requireActive()
            if(!current())throw InterruptedIOException("Offline selection changed")
            val row=client.selectedFileMetadata(path(location))
            requireActive()
            val bound=pin.bind(account,location,expectedSize,requested,row)
            if(selected!=null)bound.requireRetained(selected.account,selected.path,selected.fsId,selected.length,selected.md5)
            return bound
        }
        val selection=confirm()
        val revision=selection.revision
        val remote=Remote(account,revision.objectId,location,revision.size,selection.md5)
        val registry=NexusRegistry(context)
        val existing=registry.remote(account,remote.fsId)
        if(selected!=null)check(NexusOfflinePins.same(selected,existing) &&
            !registry.localPresent(checkNotNull(registry.find(selected.sha256)))){"The selected offline state changed"}
        if(existing!=null)check(existing.length==remote.bytes&&
            (existing.md5.isEmpty()||remote.md5.isEmpty()||existing.md5==remote.md5)){"Stored remote identity changed"}
        val staged=registry.offlineCandidate()
        if(staged.exists()&&!staged.delete())throw IOException("Could not clear the interrupted offline transfer")
        // The pre-install predicate can require that the local file is
        // missing. Never call it after installation or inside a DB write.
        // The transaction checks the original location and selection itself.
        val approval=NexusOfflinePins.Approval(account,remote.fsId,location,remote.md5,existing,restoring){
            requireActive()
            false
        }
        fun retain(sha:String):NexusRegistry.Item {
            confirm()
            val item=registry.adoptOfflinePin(title,mime,remote.bytes,sha,approval){current()}
            runCatching{NexusTranslationQueue(context).sourceAvailableLocally(sha)}.onFailure{
                android.util.Log.w("NexusTranslation","Local original retained; translation wake deferred",it)
            }
            return item
        }
        // An existing independently verified remote proof can save the network
        // trip, but the result must still create this object's exact local
        // location and verify the full local SHA, never return an unrelated alias.
        if(selected==null&&existing!=null&&remote.md5.isNotEmpty()&&existing.path==location&&
            existing.md5==remote.md5&&registry.hasVerifiedCloudLocation(existing)){
            val local=registry.find(existing.sha256)
            if(local!=null&&registry.localPresent(local)){
                val digest=MessageDigest.getInstance("MD5")
                registry.original(local).inputStream().use{input->
                    val buf=ByteArray(131072)
                    while(true){
                        requireActive()
                        val n=input.read(buf);if(n<0)break;if(n==0)throw IOException("Offline copy unavailable")
                        digest.update(buf,0,n)
                    }
                }
                check(digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==remote.md5){
                    "Existing original failed verification"
                }
                progress(remote.bytes,remote.bytes)
                return retain(existing.sha256)
            }
        }
        fun space(remaining:Long){
            check(remaining<=NexusPhoneBudget.spendable(checkNotNull(staged.parentFile))){
                "Not enough private storage to retain this file and the phone reserve"
            }
        }
        space(remote.bytes)
        val job="nexus-pin-v1:"+account+":"+remote.fsId
        registry.job(job,"QUEUED",0,null)
        var count=0L
        try{
            registry.job(job,"RECEIVING",0,null)
            progress(0,remote.bytes)
            requireActive()
            if(!staged.createNewFile())throw IOException("Offline transfer area changed")
            val digest=FileOutputStream(staged).use{out->
                fun transfer(complete:Boolean,parts:Boolean):String{
                    requireActive()
                    count=0L
                    progress(0,remote.bytes)
                    val stream=when{
                        parts->NexusImageRead.ranges(remote.bytes,::requireActive){offset,length->
                            client.readOriginalVerificationRange(selection.qualifiedRevision(),offset,length)
                        }
                        complete->client.openCompleteVerificationStream(location,selection.qualifiedRevision())
                        else->client.openVerificationStream(location,remote.bytes,selection.qualifiedRevision())
                    }
                    var update=android.os.SystemClock.elapsedRealtime()
                    var checked=0L
                    return stream.use{input->NexusCloudReadback.readSelected(input,remote.bytes,remote.md5,out,::stopped,
                        allowMissingChecksum=remote.md5.isEmpty()){received->
                        count=received
                        if(count-checked>=4L*1024*1024){
                            space(remote.bytes-count);checked=count
                            if(!current())throw InterruptedIOException("Offline selection changed")
                            requireActive()
                        }
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(now-update>=750L){
                            registry.job(job,"RECEIVING",count,null)
                            progress(count,remote.bytes);update=now
                        }
                    }}
                }
                val result=if(remote.md5.isNotEmpty())
                    NexusCloudReadback.recoverStagedOriginal(out,::stopped,{confirm()},::transfer)
                else NexusCloudReadback.retryFresh(true,::stopped,{confirm()}){complete->
                    if(complete){out.channel.truncate(0L);out.channel.position(0L)}
                    transfer(complete,false)
                }
                out.flush();out.fd.sync()
                result
            }
            progress(count,remote.bytes)
            registry.job(job,"BYTES_COMPLETE",count,null)
            check(existing==null||existing.sha256==digest){"Previously verified content identity changed"}
            if(selected!=null)check(selected.sha256==digest && current())
            registry.job(job,"VERIFIED",count,null)
            val item=retain(digest)
            registry.job(job,"INDEXED",count,null)
            return item
        }catch(e:Exception){
            val cancelled=(e is InterruptedIOException&&e !is java.net.SocketTimeoutException)||e is java.util.concurrent.CancellationException||stopped()
            registry.job(job,if(cancelled)"CANCELLED" else "FAILED",count,e.javaClass.simpleName)
            throw e
        }finally{staged.delete()}
    }
}
