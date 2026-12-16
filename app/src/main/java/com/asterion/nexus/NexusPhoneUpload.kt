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
    class Refused(val reason:String):Exception(reason)
    data class Folder(val browser:String,val label:String,val upload:String,val path:String,val id:Long,val policy:Long,
                      val deferred:Boolean=false)
    data class Original(val uri:Uri,val name:String,val mime:String,val bytes:Long,val sha:String,
                        val libraryId:Long?=null,val edition:Boolean=false,val pickedName:String?=null)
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
    internal fun source(browser:String,upload:String,path:String,id:Long,name:String,size:Long,sha:String):String{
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
    internal fun offline(c:Context):Boolean=runCatching{
        checkNotNull(c.getSystemService(android.net.ConnectivityManager::class.java)).activeNetwork==null
    }.getOrDefault(false)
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
        val id=if(deferred)expected?:throw Refused("Offline. Reopen this folder from a saved TeraBox listing, or reconnect.")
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
        if(c.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return false
        val info=c.packageManager.resolveContentProvider(authority,0)?:return false
        val flags=info.applicationInfo?.flags?:return false
        return (pkg==null||info.packageName==pkg)&&
            flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0
    }

    private data class Document(val name:String,val bytes:Long,val mime:String)
    private fun document(c:Context,uri:Uri):Document{
        if(!local(c,uri))throw Refused("Select a local file from Internal storage, Downloads or an SD card.")
        val resolver=c.contentResolver
        val (name,bytes)=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE),null,null,null)?.use{
            check(it.moveToFirst())
            val display=it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
            val extent=it.getColumnIndex(OpenableColumns.SIZE)
            val reported=if(extent<0||it.isNull(extent)) -1L else checkNotNull(it.getString(extent).toLongOrNull())
            check(reported>=-1L&&!it.moveToNext())
            display to reported
        }?:throw Refused("Cannot read the selected document. Reopen it from device storage.")
        if(name.isNullOrBlank()||!displayable(name))
            throw Refused("A selected name is empty or contains hidden direction or control characters. Rename it on the phone first.")
        if(bytes==0L)throw Refused("Empty files cannot be uploaded through this path.")
        return Document(name,bytes,resolver.getType(uri)?:"application/octet-stream")
    }

    fun inspect(c:Context,uri:Uri,stopped:()->Boolean,progress:(Long,Long)->Unit={_,_->}):Original{
        active(stopped)
        val doc=document(c,uri)
        val plan=NduBoundUpload.scan(c,uri,stopped,expectedBytes=doc.bytes.takeIf{it>0},progress=progress)
        return Original(uri,doc.name,doc.mime,plan.bytes,plan.sha256,pickedName=doc.name)
    }

    private fun requireSelection(c:Context,item:Original){
        val original=item.pickedName?:return
        val doc=document(c,item.uri)
        if(doc.name!=original||doc.bytes>0&&doc.bytes!=item.bytes||doc.mime!=item.mime)
            throw Refused("The selected document changed. Reopen it from device storage.")
    }

    fun library(c:Context,uri:Uri):Original{
        val selected=NexusLibraryProvider.selectedOriginal(c,uri)
        if(uri!=NexusLibraryProvider.uriForItem(c,selected)||!NexusRegistry(c).phoneUploadSource(selected))
            throw Refused("Reopen the original from this phone’s Library. Cloud-only and temporary copies are not eligible.")
        return Original(uri,selected.displayName,selected.mime,selected.length,selected.sha256,selected.locationId)
    }
    fun edition(c:Context,uri:Uri):Original{
        val selected=NexusMediaEditionUpload.resolve(c,uri)
        return Original(uri,selected.displayName,selected.mime,selected.length,selected.sha256,selected.locationId,true)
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
            try{NexusMediaEditionUpload.requireDestination(c,saved,folder.browser)}
            catch(_:Exception){throw Refused("Choose the original TeraBox account for this edition.")}
            saved
        }else{
            val saved=NexusLibraryProvider.selectedOriginal(c,item.uri)
            check(item.uri==NexusLibraryProvider.uriForItem(c,saved)&&NexusRegistry(c).phoneUploadSource(saved))
            saved
        }
        check(selected.locationId==item.libraryId&&selected.length==item.bytes&&selected.sha256==item.sha&&selected.mime==item.mime)
        return selected
    }

    fun review(c:Context,folder:Folder,originals:List<Original>):Request{
        require(originals.isNotEmpty()&&NduSettings.policyEpoch(c)==folder.policy)
        if(firstNameToEdit(originals.map{it.name})!=-1)throw Refused("Choose a distinct valid TeraBox filename for each document.")
        val registry=NexusRegistry(c)
        var total=0L
        for(item in originals){
            source(folder.browser,folder.upload,folder.path,folder.id,item.name,item.bytes,item.sha)
            requireEditionRoute(registry,item)
            if(item.libraryId!=null||item.edition)selectedLocal(c,item,folder)
            if(runCatching{
                NexusCloudOperations.target(folder.path,item.name)
                NexusCloudOperations.target(folder.path,NduBoundUpload.folderStageName(folder.id,item.sha,item.name))
            }.isFailure)throw Refused("The destination path is too long. Choose a shallower folder.")
            if(item.libraryId==null)total=Math.addExact(total,item.bytes)
        }
        if(total>NexusPhoneBudget.spendable(c.filesDir))
            throw Refused("Not enough private space above the phone reserve for these files. Choose fewer files or free space first.")
        return Request(folder,originals.toList())
    }

    /** Detect a crash between verified private admission and the outbox
     * commit. Inspect one bounded page only; the worker, not app launch,
     * owns the persistent cursor and full source/receipt verification. */
    internal fun interruptedIntake(c:Context,queue:NduCloudQueue,scopes:Map<String,String>,epoch:Long):Boolean{
        if(!AppPower.enabled(c)||NduSettings.policyEpoch(c)!=epoch)return false
        val registry=NexusRegistry(c)
        for(item in registry.pendingGalleryPublications(0L,Long.MAX_VALUE,32,true)){
            val browser=scopes[item.accountKey]?:continue
            if(item.sourceKind!=KIND||!registry.localPresent(item))continue
            val valid=runCatching{
                val route=checkNotNull(registry.galleryRouteForLocation(item.locationId))
                val folder=registry.phoneUploadFolder(route,browser)
                val uri=NexusLibraryProvider.uriFor(c,item.sha256)
                route.category==CATEGORY&&route.accountScope==item.accountKey&&
                    route.originKey==NexusOriginalStore.sourceKey(source(browser,item.accountKey,route.destination,
                        folder,item.displayName,item.length,item.sha256))&&
                    queue.approvedIntake(item.accountKey,uri,item.displayName,route.destination,folder,epoch)&&
                    queue.phonePublication(uri.toString(),item.accountKey,item.displayName,folder)==null
            }.getOrDefault(false)
            if(valid)return true
        }
        return false
    }

    /** Reused by process-death recovery. Do not rely on the current default
     * account, a folder name or another upload sharing the same SHA. */
    fun handoff(c:Context,registry:NexusRegistry,queue:NduCloudQueue,account:NduSettings.UploadAccount,
                item:NexusRegistry.Item,route:NexusRegistry.GalleryRoute):NduCloudQueue.NexusPublication{
        check(item.sourceKind==KIND&&route.category==CATEGORY&&item.accountKey==account.scope&&route.accountScope==account.scope)
        val id=registry.phoneUploadFolder(route,account.browserScope)
        check(route.originKey==NexusOriginalStore.sourceKey(source(account.browserScope,account.scope,
            route.destination,id,item.displayName,item.length,item.sha256)))
        check(NduSettings.stillAuthorized(c,account))
        val uri=NexusLibraryProvider.uriFor(c,item.sha256)
        queue.enqueueScoped(CATEGORY,item.displayName,uri,account.scope,route.destination,id)
        val exact=checkNotNull(queue.phonePublication(uri.toString(),account.scope,item.displayName,id))
        registry.markGalleryRouteQueued(route,item.locationId)
        return exact
    }

    fun prepare(c:Context,folder:Folder,item:Original,stopped:()->Boolean,progress:(Long)->Unit):NduCloudQueue.NexusPublication{
        val owner=account(c,folder.browser)
        check(owner.scope==folder.upload)
        val source=source(folder.browser,folder.upload,folder.path,folder.id,item.name,item.bytes,item.sha)
        val registry=NexusRegistry(c)
        fun checkGrant(){
            active(stopped)
            check(AppPower.enabled(c)&&NduSettings.cloudOnly(c)&&NduSettings.policyEpoch(c)==folder.policy&&
                NduSettings.stillAuthorized(c,owner))
        }
        checkGrant()
        try{
            return NexusCloudPublication.withArtworkIntakeLock(c){
                checkGrant()
                requireEditionRoute(registry,item)
                // A fresh picker selection must never silently restart an
                // interrupted grant, restage an already saved copy or turn a
                // cancelled request into a new one under the same name.
                val old=NduCloudQueue(c).use{it.phonePublication(
                    NexusLibraryProvider.uriFor(c,item.sha).toString(),owner.scope,item.name,folder.id)}
                if(old!=null){
                    if(old.destination!=folder.path)
                        throw Refused("This transfer belongs to an earlier folder path. Review it in Upload history or choose another filename.")
                    if(old.state in setOf("CANCELLED","PAUSED")||old.state=="VERIFIED"&&old.receiptValid)
                        return@withArtworkIntakeLock old
                    if(old.oneOffEpoch!=folder.policy)
                        throw Refused("This transfer needs a new approval. Choose Upload once in Upload history.")
                }
                if(item.libraryId!=null||item.edition){
                    // Local bytes already exist. Never duplicate a large original
                    // or convert a separately retained item to temporary storage.
                    val selected=selectedLocal(c,item,folder)
                    check(NexusOriginalStore.matches(registry.original(selected),item.bytes,item.sha){read->
                        active(stopped);progress(read)
                    })
                    checkGrant()
                    selectedLocal(c,item,folder)
                    val editionLocation=selected.locationId.takeIf{item.edition&&
                        selected.sourceKind in setOf("nexus-translation","nexus-comic-release")}
                    val uri=NexusLibraryProvider.uriFor(c,item.sha)
                    return@withArtworkIntakeLock NduCloudQueue(c).use{queue->
                        queue.approvePhoneUpload(owner.scope,uri,item.name,folder.path,folder.id,folder.policy)
                        checkGrant()
                        runCatching{NduCloudScheduler.requestAfter(c,30_000L)}
                        try{queue.enqueueScoped(CATEGORY,item.name,uri,owner.scope,folder.path,folder.id,editionLocation)}
                        catch(e:IllegalStateException){
                            if(old!=null)throw Refused("An earlier edition uses this upload name. Choose a new remote name.")
                            throw e
                        }
                        checkNotNull(queue.phonePublication(uri.toString(),owner.scope,item.name,folder.id))
                    }
                }
                if(item.bytes>NexusPhoneBudget.spendable(c.filesDir))throw Refused("Free more space for the private upload copy.")
                requireSelection(c,item)
                // Record only the explicit SHA/name/destination authorization.
                // This cannot create a runnable job. A crash before verified
                // intake leaves no source to recover or upload.
                NduCloudQueue(c).use{queue->
                    queue.approvePhoneUpload(owner.scope,NexusLibraryProvider.uriFor(c,item.sha),
                        item.name,folder.path,folder.id,folder.policy)
                }
                checkGrant()
                registry.reservePhoneUpload(source,folder.browser,folder.upload,folder.path,folder.id)
                val input=checkNotNull(c.contentResolver.openInputStream(item.uri))
                val copied=object:FilterInputStream(input){
                    var count=0L
                    var next=0L
                    override fun read(b:ByteArray,off:Int,len:Int):Int{
                        active(stopped)
                        val n=super.read(b,off,len)
                        if(n<0)requireSelection(c,item)
                        if(n>0)count+=n
                        if(count>=next||n<0){
                            checkGrant()
                            if(item.bytes-count>NexusPhoneBudget.spendable(c.filesDir))
                                throw Refused("Phone storage reserve reached during preparation.")
                            progress(count)
                            next=count+(4L shl 20)
                        }
                        return n
                    }
                }.use{stream->
                    registry.ingestForPublication(stream,item.name,item.mime,KIND,owner.scope,source,item.bytes,item.sha)
                }
                // The exact approved location and its durable hold now exist.
                // Finish admission even if the sheet closes between these writes.
                runCatching{NduCloudScheduler.requestAfter(c,30_000L)}
                val route=checkNotNull(registry.galleryRouteForLocation(copied.locationId))
                NduCloudQueue(c).use{queue->handoff(c,registry,queue,owner,copied,route)}
            }
        }finally{
            // The same persisted, network-constrained job also reconciles
            // interrupted intake. Never launch a second uploader from the UI.
            NduUploadEngine.reconsiderUnassigned()
            runCatching{NduCloudScheduler.requestImmediate(c)}
        }
    }
}
