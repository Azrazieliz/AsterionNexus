package com.asterion.nexus

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.NduBoundUpload
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduCloudScheduler
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduTeraboxClient
import com.azrael.pixivdumpsync.NduUploadEngine
import com.openlocal.office.core.FgTeraboxClient
import java.io.FilterInputStream
import java.io.InterruptedIOException

/** One-time upload, not a download destination change, subscription, saved
 * document grant or background scan of a directory. Only a verified private
 * Library URI ever crosses from the foreground to the publication worker. */
internal object NexusPhoneUpload {
    const val CATEGORY="phone-upload"
    const val KIND="downloader/phone-upload"
    internal const val INTAKE_PAGE=32
    class Refused(val reason:String,val canReduce:Boolean=false):Exception(reason)
    data class Folder(val browser:String,val label:String,val upload:String,val path:String,val id:Long,val policy:Long,
                      val deferred:Boolean=false)
    data class Original(val uri:Uri,val name:String,val mime:String,val bytes:Long,val sha:String,
                        val libraryId:Long?=null,val edition:Boolean=false,val pickedName:String?=null,
                        val registered:NexusRegistry.Item?=null)
    data class Request(val folder:Folder,val originals:List<Original>)

    private fun active(stopped:()->Boolean){
        if(stopped()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Preparation stopped")
    }

    internal fun displayable(name:String)=name.isNotBlank()&&name.none{
        it.isISOControl()||it in '\u202a'..'\u202e'||it in '\u2066'..'\u2069'||
            it in "\u061c\u200e\u200f\u2028\u2029"
    }
    private val stageName=Regex("nexus-folder-[a-f0-9]{64}",RegexOption.IGNORE_CASE)
    internal fun legalName(name:String):Boolean=
        name!="."&&displayable(name)&&!stageName.matches(name)&&
            runCatching{NduTeraboxClient.safeFileName(name)}.getOrNull()==name

    internal fun firstNameToEdit(names:List<String>):Int{
        val used=hashSetOf<String>()
        return names.indexOfFirst{!legalName(it)||!used.add(NexusCloudTreeOrganization.fold(it))}
    }

    /** All fields here were shown or used in the reviewed byte commitment.
     * A provider rename, replacement or equal-length edit is not this request. */
    @JvmStatic fun source(browser:String,upload:String,path:String,id:Long,name:String,size:Long,sha:String):String{
        require(browser.matches(Regex("[0-9a-f-]{36}"))&&upload.matches(Regex("[0-9a-f-]{36}")))
        require(id>0&&path==NduSettings.validateDirectory(path)&&legalName(name))
        require(size>0&&sha.matches(Regex("[0-9a-f]{64}")))
        return listOf("phone-upload/v1",browser,upload,path,id,name,size,sha).joinToString("\n")
    }

    private fun account(c:Context,browser:String):NduSettings.UploadAccount {
        val account=NduSettings.uploadAccounts(c).singleOrNull{it.browserScope==browser}
        if(account==null||!NduSettings.stillAuthorized(c,account))
            throw Refused("Connect this account for uploads in Manage TeraBox. Browsing alone cannot send files.")
        if(!AppPower.enabled(c)||!NduSettings.cloudOnly(c))throw Refused("Nexus is powered off. Turn it back on before uploading.")
        return account
    }
    /** This closure is confined to the foreground task. No credential,
     * document grant or subset choice is persisted for automatic reuse. */
    internal fun batchGuard(c:Context,folder:Folder,stop:()->Boolean):()->Unit{
        val power=AppPower.ticket(c)
        val owner=account(c,folder.browser)
        return {
            active(stop)
            if(!AppPower.current(c,power)||!NduSettings.cloudOnly(c)||owner.scope!=folder.upload||NduSettings.policyEpoch(c)!=folder.policy||
                !NduSettings.stillAuthorized(c,owner))throw SecurityException("Upload authorization changed")
        }
    }
    internal fun offline(c:Context):Boolean=runCatching{
        checkNotNull(c.getSystemService(android.net.ConnectivityManager::class.java)).activeNetwork==null
    }.getOrDefault(false)
    /** Call only with an owner-selected upload destination or a persisted
     * approved assembly output. Reuse an existing one-account browser
     * session when the old writer vault was never initialized. The ordinary
     * recovery folder() remains read/check-only for unapproved operations. */
    fun approvedFolder(c:Context,browser:String,path:String,expected:Long?=null,
                       stopped:()->Boolean={false}):Folder{
        active(stopped)
        if(!NduSettings.hasAccount(c,browser)){
            val shown=NexusCloudAccess(c,true).read()
            if(shown.reusableSingleBrowser()&&shown.accounts.single().scope==browser){
                NexusCloudPublication.reuseSingleBrowserForUpload(c,shown,stopped)
            }
        }
        active(stopped)
        return folder(c,browser,path,expected)
    }

    fun folder(c:Context,browser:String,path:String,expected:Long?=null):Folder {
        if(path=="/")throw Refused("Open or create a folder first, then choose Upload from phone inside it.")
        require(NduSettings.validateDirectory(path)==path&&(expected==null||expected>0L))
        val policy=NduSettings.policyEpoch(c)
        val owner=account(c,browser)
        val label=FgTeraboxClient.accounts(c).single{it.scope==browser}.label
        val cloud=FgTeraboxClient.forScope(c,browser)
        cloud.requireScope(browser)
        check(cloud.sameAuthorizedSession(browser,owner.token))
        // Disconnected browsing can pin a previously observed folder, not
        // authorize a path lookup by name. No failed online identity check
        // (including an expired account) falls back to cached evidence.
        val deferred=offline(c)
        val id=if(deferred)expected?:throw Refused("No connection. Reopen this folder from a saved TeraBox listing, or reconnect.")
            else cloud.directoryIdentity(browser,path)
        if(expected!=null&&expected!=id)throw Refused("This folder was replaced. Refresh its parent and choose the folder again.")
        cloud.requireScope(browser)
        check(id>0&&NduSettings.stillAuthorized(c,owner))
        check(NduSettings.policyEpoch(c)==policy)
        return Folder(browser,label,owner.scope,path,id,policy,deferred)
    }

    /** EXTRA_LOCAL_ONLY alone is advisory. Accept local system document
     * providers, not Nexus, another cloud account, partner or tree grants. */
    private fun local(c:Context,uri:Uri):Boolean{
        val authority=uri.encodedAuthority?:return false
        if(uri.scheme!="content"||uri.fragment!=null||uri.query!=null||uri.pathSegments.size!=2||
            uri.pathSegments.first()!="document"||!DocumentsContract.isDocumentUri(c,uri))return false
        val pkg=when(authority){
            "com.android.externalstorage.documents"->"com.android.externalstorage"
            "com.android.providers.downloads.documents"->"com.android.providers.downloads"
            "com.android.providers.media.documents"->null
            else->return false
        }
        requireReadGrant(c,uri)
        val info=c.packageManager.resolveContentProvider(authority,0)?:return false
        val flags=info.applicationInfo?.flags?:return false
        return (pkg==null||info.packageName==pkg)&&
            flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0
    }

    private fun requireReadGrant(c:Context,uri:Uri){
        if(c.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw SecurityException("Selected document permission changed")
    }
    internal fun requirePickedGrants(c:Context,items:List<Original>){
        for(item in items)if(item.pickedName!=null)requireReadGrant(c,item.uri)
    }
    internal fun requireSelectionGrants(c:Context,uris:List<Uri>){
        // Include excluded selections: a revoked permission may be reported
        // as a missing file instead of throwing SecurityException.
        for(uri in uris)if(uri.scheme=="content")requireReadGrant(c,uri)
    }

    internal enum class Origin { VOLUME, MEDIA_ROW, DOWNLOAD_ROW }
    private val volume=Regex("(?i)[a-f0-9]{4}-[a-f0-9]{4}|[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
    private val mediaId=Regex("(image|video|audio|document):[1-9][0-9]*")
    /** A system picker result can still be a virtual or partial document.
     * Accept only concrete local document types, never a cloud picker or
     * another provider's opaque reference. Do not open raw paths ourselves. */
    internal fun origin(authority:String,id:String,flags:Int):Origin? {
        val unsafe=DocumentsContract.Document.FLAG_PARTIAL or DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT
        if(flags<0||(flags and unsafe)!=0||id.isEmpty()||id.any{it.isISOControl()||it=='\\'})return null
        fun relative(path:String)=path.split('/').all{it.isNotBlank()&&it!="."&&it!=".."}
        fun number(value:String)=value.isNotEmpty()&&value[0] in '1'..'9'&&value.all{it in '0'..'9'}&&value.toLongOrNull()!=null
        return when(authority){
            "com.android.externalstorage.documents"->{
                val root=id.substringBefore(':')
                Origin.VOLUME.takeIf{(root=="primary"||root=="home"||volume.matches(root))&&relative(id.substringAfter(':',""))}
            }
            "com.android.providers.media.documents"->Origin.MEDIA_ROW.takeIf{mediaId.matches(id)&&number(id.substringAfter(':'))}
            "com.android.providers.downloads.documents"->when{
                id.startsWith("msf:")&&number(id.substringAfter(':'))->Origin.MEDIA_ROW
                number(id)->Origin.DOWNLOAD_ROW
                id.startsWith("raw:/storage/")->{
                    val parts=id.removePrefix("raw:/storage/").split('/')
                    val mounted=volume.matches(parts.first())&&parts.size>1||
                        parts.first()=="emulated"&&parts.size>2&&parts[1].all{it in '0'..'9'}
                    Origin.VOLUME.takeIf{mounted&&relative(parts.joinToString("/"))}
                }
                else->null
            }
            else->null
        }
    }

    // Shared with an explicit private Library copy. A successful local
    // observation conveys neither a grant to upload nor a saved permission.
    internal data class Document(val name:String,val bytes:Long,val mime:String,val origin:Origin)
    internal fun document(c:Context,uri:Uri,signal:android.os.CancellationSignal?=null):Document{
        if(!local(c,uri))throw Refused("Select a local file from Internal storage, Downloads or an SD card.")
        val resolver=c.contentResolver
        val columns=arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE,
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_FLAGS)
        val (name,bytes,lineage)=resolver.query(uri,columns,null,null,null,signal)?.use{
            if(!it.moveToFirst())throw Refused("The selected document is no longer available on this phone.")
            val id=it.getString(it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID))
            val flags=it.getString(it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_FLAGS))
            val source=origin(checkNotNull(uri.authority),checkNotNull(id),flags?.toIntOrNull()?:-1)
            if(source==null||id!=DocumentsContract.getDocumentId(uri))
                throw Refused("Choose a completed local file. Virtual, cloud and unfinished documents cannot be sent here.")
            val display=it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
            val extent=it.getColumnIndex(OpenableColumns.SIZE)
            val reported=if(extent<0||it.isNull(extent)) -1L else checkNotNull(it.getString(extent)?.toLongOrNull())
            check(reported>=-1L&&!it.moveToNext())
            Triple(display,reported,source)
        }?:throw Refused("Cannot read the selected document. Reopen it from device storage.")
        if(name.isNullOrBlank()||!displayable(name))
            throw Refused("A selected name is empty or contains hidden direction or control characters. Rename it on the phone first.")
        if(bytes==0L)throw Refused("Empty files cannot be uploaded through this path.")
        val mime=resolver.getType(uri)?:"application/octet-stream"
        if(mime==DocumentsContract.Document.MIME_TYPE_DIR)throw Refused("Select files, not folders.")
        return Document(name,bytes,mime,lineage)
    }

    /** Only the whole SHA and observed length enter the owner review.
     * The multipart manifest is built later from verified private bytes.
     * Read at most one byte beyond the allowed extent to prove EOF. */
    internal fun inspectBytes(input:java.io.InputStream,expected:Long?,available:Long,stopped:()->Boolean,
                              progress:(Long,Long)->Unit={_,_->}):Pair<Long,String>{
        val limit=minOf(available,NduBoundUpload.MAX_SOURCE_BYTES)
        if(expected!=null&&expected !in 1..NduBoundUpload.MAX_SOURCE_BYTES)
            throw Refused("Choose a non-empty file within the TeraBox transfer limit.")
        return measureDocument(input,expected,limit,stopped,progress)
    }

    /** Cloud size policy belongs to inspectBytes. A private copy has only
     * its actual on-device storage allowance and the verified source extent. */
    internal fun measureDocument(input:java.io.InputStream,expected:Long?,limit:Long,stopped:()->Boolean,
                                progress:(Long,Long)->Unit):Pair<Long,String>{
        if(limit<=0L||expected!=null&&expected !in 1..limit)throw Refused("Not enough space above the phone reserve for this file.")
        val ceiling=expected?:limit
        val sha=java.security.MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(128*1024)
        var count=0L
        var next=0L
        while(true){
            active(stopped)
            val n=input.read(buffer,0,minOf(ceiling-count,buffer.size.toLong()-1L).toInt()+1)
            if(n<0)break
            if(n==0||n>ceiling-count)throw Refused("The selected file changed or exceeds the available transfer space.")
            sha.update(buffer,0,n);count+=n
            if(count>=next){
                progress(count,expected?:-1L)
                next=count+(4L shl 20)
            }
        }
        active(stopped)
        if(count==0L||expected!=null&&count!=expected)throw Refused("The selected file is empty or changed while being checked.")
        progress(count,count)
        return count to NduBoundUpload.hex(sha.digest())
    }

    internal data class Inspection<T>(val ready:List<T>,val unavailable:Map<Int,String>)
    /** Only an excluded individual document can be offered for omission.
     * A lost read grant, cancellation or shared authority failure invalidates
     * the whole review. Provider diagnostics may contain private paths. */
    internal fun <T> inspectPicked(count:Int,guard:()->Unit,read:(Int)->T):Inspection<T>{
        require(count>0)
        val ready=mutableListOf<T>()
        val unavailable=linkedMapOf<Int,String>()
        guard()
        repeat(count){index->
            try{ready.add(read(index))}
            catch(e:InterruptedIOException){throw e}
            catch(e:Refused){unavailable[index+1]=e.reason}
            catch(e:java.io.IOException){
                if(e.cause is SecurityException||e.cause is InterruptedIOException)throw e
                unavailable[index+1]="Couldn’t read this file completely. Reopen it from device storage."
            }
            guard()
        }
        return Inspection(ready,unavailable)
    }

    fun inspect(c:Context,uri:Uri,folder:Folder,stopped:()->Boolean,progress:(Long,Long)->Unit={_,_->}):Original{
        active(stopped)
        val doc=document(c,uri)
        val fd=c.contentResolver.openFileDescriptor(uri,"r")
            ?:throw Refused("Couldn’t open this local file. Choose it again.")
        val (bytes,sha)=android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
            val extent=fd.statSize
            if(extent<0&&doc.origin==Origin.DOWNLOAD_ROW)
                throw Refused("Open this download from Internal storage to confirm the local original.")
            if(extent>=0&&doc.bytes>=0&&extent!=doc.bytes)throw Refused("The selected file size changed. Choose it again.")
            val expected=extent.takeIf{it>=0}?:doc.bytes.takeIf{it>=0}
            // A length hit is only permission to finish a bounded read,
            // never evidence that this person selected the retained copy.
            val free=NexusPhoneBudget.spendable(c.filesDir)
            val limit=if(free>0L&&expected!=null&&expected>free&&expected<=NduBoundUpload.MAX_SOURCE_BYTES&&
                NexusRegistry(c).phoneStageSizeHint(folder.browser,folder.upload,expected))expected else free
            val measured=inspectBytes(input,expected,limit,stopped,progress)
            val allowance=NduBoundUpload.freeAfterTransfer(c,NduBoundUpload.transferRoom(measured.first))
            if(allowance<0L||measured.first>allowance&&
                !NexusRegistry(c).reusablePhoneStage(folder.browser,folder.upload,measured.second,measured.first))
                throw Refused("Not enough space above the phone reserve for this file and its upload checkpoint.")
            measured
        }
        return Original(uri,doc.name,doc.mime,bytes,sha,pickedName=doc.name).also{requireSelection(c,it)}
    }

    private fun requireSelection(c:Context,item:Original){
        val original=item.pickedName?:return
        val doc=document(c,item.uri)
        if(doc.name!=original||doc.bytes>0&&doc.bytes!=item.bytes||doc.mime!=item.mime)
            throw Refused("The selected document changed. Reopen it from device storage.")
    }

    /** A display hint only: a device-direct original still requires the
     * exact successful index receipt and every item needs a fresh grant. */
    internal fun libraryCandidate(item:NexusRegistry.Item)=item.locationId>0&&item.accountKey=="device"&&
        when(item.sourceKind){"document","torrent-local","device-direct"->true;else->false}

    fun library(c:Context,uri:Uri):Original{
        // A receipt cannot silently switch to a remote copy. Resolve the
        // exact local URI first, then use the existing registered-source
        // intake for an explicit upload. Never accept pins or loose hashes.
        val selected=try{NexusLibraryProvider.selectedOriginal(c,uri)}catch(_:IllegalArgumentException){
            throw Refused("The selected original no longer exists here. Refresh the Library.")
        }
        val registry=NexusRegistry(c)
        val canonical=NexusLibraryProvider.uriForItem(c,selected)
        if((uri!=canonical&&uri!=NexusLibraryProvider.uriForLocalReceipt(c,selected))||!registry.phoneUploadSource(selected))
            throw Refused("Reopen the original from this phone’s Library. Cloud-only and temporary copies are not eligible.")
        if(selected.length !in 1..NduBoundUpload.MAX_SOURCE_BYTES)
            throw Refused("Choose a non-empty original within the TeraBox transfer limit.")
        return Original(canonical,selected.displayName,selected.mime,selected.length,selected.sha256,
            selected.locationId,registered=selected).also{requireEditionRoute(registry,it)}
    }
    fun edition(c:Context,uri:Uri):Original{
        val selected=NexusMediaEditionUpload.resolve(c,uri)
        return Original(uri,selected.displayName,selected.mime,selected.length,selected.sha256,selected.locationId,true,
            registered=selected)
    }
    private fun requireEditionRoute(registry:NexusRegistry,item:Original){
        if(!item.edition&&registry.publicationEdition(item.sha)!=0L)
            throw Refused("Open this edition in Translation. Send an accepted English book or its clean comic release, not a draft.")
    }

    /** In-place sharing never registers another local location or changes
     * a prior edition's publication/retention status. Reopen this exact
     * edition and its restrictions on both sides of the full byte check. */
    private fun selectedLocal(c:Context,item:Original,folder:Folder):NexusRegistry.Item{
        val selected=if(item.edition){
            val saved=NexusMediaEditionUpload.resolve(c,item.uri)
            if(!NexusRegistry.sameDeviceChoice(checkNotNull(item.registered),saved))
                throw Refused("The selected edition changed. Reopen the finished result.")
            if(saved.sourceKind in setOf("nexus-assembly","nexus-video-edit")&&NexusRegistry(c).publicationEdition(item.sha)!=0L)
                throw Refused("This file is also a restricted edition. Review it in Translation first.")
            try{NexusMediaEditionUpload.requireDestination(c,saved,folder.browser)}
            catch(_:Exception){throw Refused("Choose the original TeraBox account for this edition.")}
            saved
        }else{
            val saved=NexusLibraryProvider.selectedOriginal(c,item.uri)
            if(!NexusRegistry.sameDeviceChoice(checkNotNull(item.registered),saved)||
                item.uri!=NexusLibraryProvider.uriForItem(c,saved)||!NexusRegistry(c).phoneUploadSource(saved))
                throw Refused("The selected Library file changed. Refresh it before trying again.")
            saved
        }
        check(selected.locationId==item.libraryId&&selected.length==item.bytes&&selected.sha256==item.sha&&selected.mime==item.mime)
        return selected
    }

    /** The lookup also pins account, original URI, name and folder object.
     * Equal bytes are not authority to borrow another edition's history. */
    internal fun requirePhoneSubject(row:NduCloudQueue.NexusPublication,path:String,edition:Long?):NduCloudQueue.NexusPublication{
        if(row.editionLocation!=edition)
            throw Refused("This TeraBox request belongs to a different original or edition. Choose a different remote filename.")
        if(row.destination!=path)
            throw Refused("This transfer belongs to an earlier folder path. Review it in Upload history or choose another filename.")
        return row
    }

    fun review(c:Context,folder:Folder,originals:List<Original>,stop:()->Boolean={false}):Request{
        require(originals.isNotEmpty()&&NduSettings.policyEpoch(c)==folder.policy)
        val guard=batchGuard(c,folder,stop)
        guard()
        requirePickedGrants(c,originals)
        if(firstNameToEdit(originals.map{it.name})!=-1)throw Refused("Choose a distinct valid TeraBox filename for each document.")
        val registry=NexusRegistry(c)
        val privateCopies=linkedMapOf<String,Long>()
        var room=0L
        var total=0L
        for(item in originals){
            guard()
            source(folder.browser,folder.upload,folder.path,folder.id,item.name,item.bytes,item.sha)
            requireEditionRoute(registry,item)
            if(item.libraryId!=null||item.edition)selectedLocal(c,item,folder)
            if(runCatching{
                NexusCloudOperations.target(folder.path,item.name)
                NexusCloudOperations.target(folder.path,NduBoundUpload.folderStageName(folder.id,item.sha,item.name))
            }.isFailure)throw Refused("The destination path is too long. Choose a shallower folder.")
            if(item.libraryId==null){
                val previous=privateCopies.putIfAbsent(item.sha,item.bytes)
                if(previous==null)total=Math.addExact(total,item.bytes) else check(previous==item.bytes)
                room=maxOf(room,NduBoundUpload.transferRoom(item.bytes))
            }
        }
        // Exactly one temporary part is written per sequential transfer.
        // Never charge an independent original or pin as reusable staging.
        val spendable=if(room==0L)0L else NduBoundUpload.freeAfterTransfer(c,room)
        if(total>spendable&&spendable>=0L)for((sha,length) in privateCopies){
            guard()
            if(registry.reusablePhoneStage(folder.browser,folder.upload,sha,length))total-=length
            if(total<=spendable)break
        }
        if(total>spendable)
            throw Refused("Not enough private space above the phone reserve. Choose fewer files or free space first.",
                canReduce=originals.size>1)
        guard()
        return Request(folder,originals.toList())
    }

    /** Restore the ordinary worker wake, not a transfer. For accounts with
     * an unmatched current approval, an overflow row means inspection
     * continues in the worker's durable sweep, even if the whole first
     * page (and the overflow row itself) is stale. */
    internal fun needsIntakeSweep(c:Context,queue:NduCloudQueue,scopes:Map<String,String>,epoch:Long):Boolean{
        if(!AppPower.enabled(c)||NduSettings.policyEpoch(c)!=epoch)return false
        val registry=NexusRegistry(c)
        for((upload,browser) in scopes){
            if(!queue.awaitingPhoneIntake(upload,epoch))continue
            val page=registry.pendingPhoneIntakes(upload,browser,0L,Long.MAX_VALUE,INTAKE_PAGE+1)
            if(page.size>INTAKE_PAGE)return true
            if(page.any{item->registry.localPresent(item)&&runCatching{
                val route=checkNotNull(registry.galleryRouteForLocation(item.locationId))
                val folder=approvedIntakeFolder(c,registry,queue,browser,upload,item,route,epoch)
                    ?:return@runCatching false
                val uri=NexusLibraryProvider.uriFor(c,item.sha256)
                queue.phonePublication(uri.toString(),upload,item.displayName,folder)==null
            }.getOrDefault(false)})return true
        }
        return false
    }

    /** A candidate must pass this exact consent check before any hashing
     * or acknowledgment, even when automatic saving is on. */
    internal fun approvedIntakeFolder(c:Context,registry:NexusRegistry,queue:NduCloudQueue,browser:String,upload:String,
                                      item:NexusRegistry.Item,route:NexusRegistry.GalleryRoute,epoch:Long):Long?{
        if(NduSettings.policyEpoch(c)!=epoch||(!NduSettings.allowsPass(c,0L)&&!NduSettings.allowsPass(c,epoch))||
            item.sourceKind!=KIND||item.accountKey!=upload||
            route.category!=CATEGORY||route.accountScope!=upload)return null
        val id=registry.phoneUploadFolder(route,browser)
        if(route.originKey!=NexusOriginalStore.sourceKey(source(browser,upload,route.destination,
                id,item.displayName,item.length,item.sha256)))return null
        val uri=NexusLibraryProvider.uriFor(c,item.sha256)
        return id.takeIf{queue.approvedIntake(upload,uri,item.displayName,route.destination,id,epoch)}
    }

    /** Older in-place approvals had no source location. A null location
     * authorizes a new send only if there really was a matching private
     * intake. Keep the original route through a verified folder rename:
     * the reviewed obligation is immutable and the folder object is pinned. */
    internal fun pickerSource(registry:NexusRegistry,job:NduCloudQueue.Job,browser:String,sha:String):Boolean=
        pickerOriginal(registry,job,browser,sha)!=null

    internal fun pickerOriginal(registry:NexusRegistry,job:NduCloudQueue.Job,browser:String,sha:String):NexusRegistry.Item?{
        val folder=job.destinationFolderId?:return null
        if(job.editionLocation!=null||job.category!=CATEGORY||folder<=0L)return null
        // Size is a content fact. This lookup supplies no authority to open
        // whichever Library location happens to be returned for the digest.
        val size=registry.find(sha)?.length?:return null
        val key=registry.firstGalleryOwner(sha,CATEGORY,job.accountScope,job.name){route->
            if(NduCloudQueue.publicationObligation(job.name,route.destination,folder)!=job.obligationKey)null
            else source(browser,job.accountScope,route.destination,folder,job.name,size,sha)
                .takeIf{NexusOriginalStore.sourceKey(it)==route.originKey}
        }?:return null
        val original=registry.findSourceIdentity(KIND,job.accountScope,key)?:return null
        val route=registry.galleryRouteForLocation(original.locationId)?:return null
        return original.takeIf{
            it.sha256==sha&&it.length==size&&it.displayName==job.name&&registry.localPresent(it)&&
                route.category==CATEGORY&&route.accountScope==job.accountScope&&
                route.originKey==NexusOriginalStore.sourceKey(key)&&
                NduCloudQueue.publicationObligation(job.name,route.destination,folder)==job.obligationKey&&
                registry.phoneUploadFolder(route,browser)==folder
        }
    }

    /** Reused by process-death recovery. Do not rely on the current default
     * account, a folder name or another upload sharing the same SHA. */
    fun handoff(c:Context,registry:NexusRegistry,queue:NduCloudQueue,account:NduSettings.UploadAccount,
                item:NexusRegistry.Item,route:NexusRegistry.GalleryRoute,epoch:Long):NduCloudQueue.NexusPublication{
        val id=checkNotNull(approvedIntakeFolder(c,registry,queue,account.browserScope,account.scope,item,route,epoch)){
            "Phone upload approval changed"
        }
        check(NduSettings.stillAuthorized(c,account))
        val uri=NexusLibraryProvider.uriFor(c,item.sha256)
        queue.phonePublication(uri.toString(),account.scope,item.displayName,id)?.let{requirePhoneSubject(it,route.destination,null)}
        queue.enqueueScoped(CATEGORY,item.displayName,uri,account.scope,route.destination,id)
        val exact=requirePhoneSubject(checkNotNull(queue.phonePublication(uri.toString(),account.scope,item.displayName,id)),
            route.destination,null)
        registry.markGalleryRouteQueued(route,item.locationId)
        return exact
    }

    fun prepare(c:Context,folder:Folder,item:Original,stopped:()->Boolean,progress:(Long,Boolean)->Unit):NduCloudQueue.NexusPublication{
        val power=AppPower.ticket(c)
        val owner=account(c,folder.browser)
        check(owner.scope==folder.upload)
        val source=source(folder.browser,folder.upload,folder.path,folder.id,item.name,item.bytes,item.sha)
        val registry=NexusRegistry(c)
        fun checkGrant(){
            active(stopped)
            check(AppPower.current(c,power)&&NduSettings.cloudOnly(c)&&NduSettings.policyEpoch(c)==folder.policy&&
                NduSettings.stillAuthorized(c,owner))
        }
        checkGrant()
        var admissionAttempted=false
        try{
            return NexusCloudPublication.withArtworkIntakeLock(c){
                checkGrant()
                requireEditionRoute(registry,item)
                // Reopen the selected local edition and live acceptance,
                // even when an existing terminal row may avoid a new copy.
                val selected=if(item.libraryId!=null||item.edition)selectedLocal(c,item,folder) else null
                // Keep every in-place selection distinct, including two
                // same-byte Library copies or a saved MP4 and a picker file.
                val editionLocation=selected?.locationId
                checkGrant()
                val uri=NexusLibraryProvider.uriFor(c,item.sha)
                // A fresh picker selection must never silently restart an
                // interrupted grant, restage an already saved copy or turn a
                // cancelled request into a new one under the same name.
                val old=NduCloudQueue(c).use{it.phonePublication(uri.toString(),owner.scope,item.name,folder.id)}
                if(old!=null){
                    requirePhoneSubject(old,folder.path,editionLocation)
                    if(old.state in setOf("CANCELLED","PAUSED")||old.state=="VERIFIED"&&old.receiptValid||
                        NduCloudQueue.reviewRequired(old.error))
                        return@withArtworkIntakeLock old
                    if(old.oneOffEpoch!=folder.policy)
                        throw Refused("This transfer needs a new approval. Choose Upload once in Upload history.")
                    if(selected!=null){
                        // This request already owns the exact retained source.
                        // Don't re-grant it, copy it or hash it a second time
                        // on the foreground path. The worker verifies bytes.
                        return@withArtworkIntakeLock old
                    }
                }
                if(selected!=null){
                    // Local bytes already exist. Never duplicate a large original
                    // or convert a separately retained item to temporary storage.
                    check(NexusOriginalStore.matches(registry.original(selected),item.bytes,item.sha){read->
                        active(stopped);progress(read,false)
                    })
                    checkGrant()
                    check(NexusRegistry.sameDeviceChoice(selected,selectedLocal(c,item,folder)))
                    requireEditionRoute(registry,item)
                    checkGrant()
                    return@withArtworkIntakeLock NduCloudQueue(c).use{queue->
                        admissionAttempted=true
                        queue.enqueueRegisteredPhone(owner,uri,item.name,folder.path,folder.id,folder.policy,
                            selected.locationId,power,stopped).also{
                            runCatching{NduCloudScheduler.requestAfter(c,30_000L)}
                        }
                    }
                }
                val room=NduBoundUpload.transferRoom(item.bytes)
                val reuse=registry.reusablePhoneStage(folder.browser,owner.scope,item.sha,item.bytes)
                fun checkSpace(remaining:Long){
                    val free=NduBoundUpload.freeAfterTransfer(c,room)
                    if(free<0L||!reuse&&remaining>free)
                        throw Refused("Free more space above the phone reserve for the upload and its checkpoint.")
                }
                checkSpace(item.bytes)
                requireSelection(c,item)
                // Never grant permission to a previously stranded location
                // merely because the owner selected equal bytes. A pending
                // authorized intake has its own existing recovery sweep.
                if(old==null&&registry.findSourceIdentity(KIND,owner.scope,source)!=null)
                    throw Refused("An earlier intake already uses this name. Check Upload history or choose another name.")
                registry.reservePhoneUpload(source,folder.browser,folder.upload,folder.path,folder.id)
                fun approveNew(){
                    checkGrant()
                    requireSelection(c,item)
                    requireEditionRoute(registry,item)
                    checkSpace(if(reuse)0L else item.bytes)
                    if(old!=null)return // never renew a previous grant here
                    NduCloudQueue(c).use{queue->
                        admissionAttempted=true
                        queue.approvePhoneUpload(owner.scope,uri,item.name,folder.path,folder.id,folder.policy){
                            // No settings monitor while writing the ledger.
                            active(stopped)
                            if(!AppPower.current(c,power)||!NduSettings.uploadBindingCurrent(c,owner))
                                throw SecurityException("Upload authorization changed")
                        }
                    }
                }
                // A fresh route has no recoverable source until verified
                // intake commits. Existing bytes require two independent
                // successful reads *before* approving their new route.
                if(!reuse)approveNew()
                checkGrant()
                val input=checkNotNull(c.contentResolver.openInputStream(item.uri))
                val copied=object:FilterInputStream(input){
                    var count=0L
                    var next=0L
                    override fun read(b:ByteArray,off:Int,len:Int):Int{
                        active(stopped)
                        val n=super.read(b,off,len)
                        if(n<0)requireSelection(c,item)
                        if(n==0&&len>0||n>item.bytes-count)
                            throw Refused("The selected file changed or stopped responding. Choose it again.")
                        if(n>0)count+=n
                        if(count>=next||n<0){
                            checkGrant()
                            // The caller has not yet written this buffer.
                            checkSpace(item.bytes-count+maxOf(0,n))
                            progress(count,false)
                            next=count+(4L shl 20)
                        }
                        return n
                    }
                }.use{stream->
                    if(!reuse)registry.ingestForPublication(stream,item.name,item.mime,KIND,owner.scope,source,item.bytes,item.sha)
                    else{
                        val observed=inspectBytes(stream,item.bytes,item.bytes,stopped)
                        if(observed.second!=item.sha)throw Refused("The selected file changed. Choose it again.")
                        checkGrant()
                        progress(0L,true)
                        registry.reusePhoneStage(folder.browser,owner.scope,folder.path,folder.id,item.name,
                            item.mime,item.bytes,item.sha,{approveNew()}){read->
                            checkGrant()
                            checkSpace(0L)
                            progress(read,true)
                        }
                    }
                }
                // The exact approved location and its durable hold now exist.
                // Finish admission even if the sheet closes between these writes.
                runCatching{NduCloudScheduler.requestAfter(c,30_000L)}
                val route=checkNotNull(registry.galleryRouteForLocation(copied.locationId))
                NduCloudQueue(c).use{queue->handoff(c,registry,queue,owner,copied,route,folder.policy)}
            }
        }finally{
            // The same persisted, network-constrained job also reconciles
            // interrupted intake. Never launch a second uploader from the UI.
            if(admissionAttempted){
                NduUploadEngine.reconsiderUnassigned()
                runCatching{NduCloudScheduler.requestImmediate(c)}
            }
        }
    }
}
