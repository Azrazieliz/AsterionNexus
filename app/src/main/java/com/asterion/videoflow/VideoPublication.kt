package com.asterion.videoflow

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusOriginalStore
import com.asterion.nexus.NexusPublicationFolders
import com.asterion.nexus.NexusRegistry
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduCloudScheduler
import com.azrael.pixivdumpsync.NduRemoteReceipt
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduTeraboxClient
import com.openlocal.office.core.FgTeraboxClient

/**
 * VideoFlow is still the only video queue. These columns carry its precise
 * publication obligation across the VideoFlow / Registry / NDU boundaries.
 * A source URI or equal bytes in a different library location is not an
 * upload instruction. NDU alone executes, verifies and releases staging.
 */
internal object VideoPublication {
    const val KIND="downloader/video-selection"
    private const val CATEGORY="videos"

    /** Prepare the provider-derived label before registering ownership.
     * Keep the real extension and visible source identifier, even when a
     * verbose title would otherwise fail the pinned TeraBox enqueue. */
    internal fun fileName(from:String):String{
        val end=from.lastIndexOf('.')
        require(end>=0 && from.substring(end+1).matches(Regex("[a-zA-Z0-9]{1,5}")))
        val extension=from.substring(end)
        val stem=from.substring(0,end).replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""),"_")
            .replace(Regex("""\.{2,}"""),".").trim{it=='.'||it.isWhitespace()}
            .ifBlank{"Video"}
        // Native and extractor stems use a bracketed stable ID. A very
        // long stem without one still needs distinct truncated names.
        val identifier=if(stem.length+extension.length<=180)"" else {
            Regex(""" \[[A-Za-z0-9_-]{1,48}\]$""").find(stem)?.value
                ?:(" ["+com.asterion.nexus.NexusOriginalStore.sourceKey(from).take(12)+"]")
        }
        val head=stem.removeSuffix(identifier).take(180-extension.length-identifier.length)
            .let{if(it.lastOrNull()?.isHighSurrogate()==true)it.dropLast(1) else it}
            .trimEnd{it=='.'||it.isWhitespace()}.ifBlank{"Video"}
        val result=head+identifier+extension
        check(NduTeraboxClient.safeFileName(result)==result)
        return result
    }
    internal data class Target(val request:String,val scope:String,val destination:String,val folderId:Long,
                               val browser:String?=null,val exact:Boolean=false)
    internal class NeedsDestination(message:String,val reconnect:Boolean=true):java.io.IOException(message)
    private const val ACCOUNT_REQUIRED="Reconnect this video’s original TeraBox upload account and retry."
    private const val SIGN_IN_PREFIX="Sign in · "
    private const val LOGIN_HOLD=SIGN_IN_PREFIX+ACCOUNT_REQUIRED

    internal fun holdMessage(problem:NeedsDestination):String =
        (if(problem.reconnect)SIGN_IN_PREFIX else "")+(problem.message?:"Check the saved TeraBox destination")

    internal fun hasReconnectError(reason:String?)=reason==LOGIN_HOLD

    private const val UNBOUND="id=? AND url=? AND lease=? AND state='error' AND error=?"+
        " AND request_origin='user' AND COALESCE(saved_uri,'')=? AND publication_scope IS NULL"+
        " AND publication_browser IS NULL AND publication_destination IS NULL"+
        " AND publication_folder_id=0 AND publication_location=0"
    private const val LEGACY_UNBOUND=UNBOUND+" AND publication_request IS NULL AND publication_exact=0"
    private fun unboundArgs(item:Video,reason:String,saved:String)=args(item)+arrayOf(reason,saved)

    private fun legacyLocal(app:Context,registry:NexusRegistry,item:Video):NexusRegistry.Item?{
        val saved=item.savedUri?:return null
        val old=registry.findSourceIdentity("downloader/videos","device",item.url)?:return null
        return old.takeIf{it.length>0L&&saved==NexusLibraryProvider.uriFor(app,it.sha256).toString()&&registry.localPresent(it)}
    }

    /** Do not adopt today's account for an incomplete historical binding.
     * A legacy saved original is eligible only with its own local Registry
     * identity and no existing upload obligation, even for equal bytes. */
    internal fun mayChooseDestination(app:Context,db:VideoDb,item:Video):Boolean{
        val reason=item.error ?: return false
        if(item.status!="error"||!VideoDownloadRemedy.missingDestination(reason))return false
        val legacy=VideoDownloadRemedy.retainedDestination(reason)
        val saved=if(legacy){item.savedUri?.takeIf{it.isNotBlank()}?:return false}else ""
        val condition=if(legacy)LEGACY_UNBOUND else UNBOUND
        if(!db.readableDatabase.rawQuery("SELECT 1 FROM videos WHERE "+condition,
                unboundArgs(item,reason,saved)).use{it.moveToFirst()})return false
        if(!legacy)return true
        // This is a local metadata check. Full byte verification is carried
        // out by the existing retained-original worker after explicit Retry.
        return legacyLocal(app,NexusRegistry(app),item)!=null&&
            NduCloudQueue(app).use{!it.hasAnyPublication(saved)}
    }

    /** Invoked inside the exact displayed-row transaction on explicit Retry.
     * No upload is scheduled until that same queue transition commits. */
    internal fun bindRetainedDestination(app:Context,db:VideoDb,item:Video):Boolean{
        if(!VideoDownloadRemedy.retainedDestination(item.error)||!mayChooseDestination(app,db,item))return false
        val selected=selectedDestination(app)?:return false
        val browser=NduSettings.browserForReceipt(app,selected.first)?:return false
        val values=ContentValues().apply{
            put("publication_request",fresh())
            put("publication_exact",1)
            put("publication_scope",selected.first)
            put("publication_browser",browser)
            put("publication_destination",selected.second)
        }
        return db.writableDatabase.update("videos",values,LEGACY_UNBOUND,
            unboundArgs(item,VideoDownloadRemedy.RETAINED_DESTINATION,checkNotNull(item.savedUri)))==1
    }

    /** Local admission only. The worker revalidates the original account
     * and actual folder; this never selects, grants or reconnects an account. */
    internal fun selectedDestination(context:Context):Pair<String,String?>?{
        val selection=NexusCloudPublication.videoDestination(context)?:return null
        val browser=NduSettings.browserForReceipt(context,selection.first)?:return null
        return selection.takeIf{NexusCloudPublication.publicationScope(context)==browser}
    }

    private inline fun <T> destinationRead(client:FgTeraboxClient,scope:String,read:()->T):T=try{read()}
        catch(failed:FgTeraboxClient.MetadataFailure){
            try{
                throw client.distinguishLocationFailure(scope,failed)
            }catch(root:FgTeraboxClient.MetadataFailure){
                if(root!==failed&&root.operation=="directory listing"&&root.sessionExpired)
                    throw NeedsDestination(ACCOUNT_REQUIRED)
                throw root
            }
        }

    internal fun installBrowserPin(db:SQLiteDatabase){
        // Historical rows deliberately retain a null browser witness. Do
        // not infer their original account from today's active uploader.
        db.execSQL("ALTER TABLE videos ADD COLUMN publication_browser TEXT CHECK(publication_browser IS NULL OR length(publication_browser)=36)")
    }

    internal fun installExactPublication(db:SQLiteDatabase){
        // Keep pre-upgrade rows and remote multipart names on their old lane.
        db.execSQL("ALTER TABLE videos ADD COLUMN publication_exact INTEGER NOT NULL DEFAULT 0 CHECK(publication_exact IN (0,1))")
    }

    fun install(db:SQLiteDatabase){
        for(field in listOf("publication_request","publication_scope","publication_destination","publication_name"))
            db.execSQL("ALTER TABLE videos ADD COLUMN $field TEXT")
        for(field in listOf("publication_folder_id","publication_location","publication_checked"))
            db.execSQL("ALTER TABLE videos ADD COLUMN $field INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX video_obligation ON videos(saved_uri,publication_scope,publication_name)")
        db.execSQL("CREATE INDEX video_reconcile ON videos(state,publication_checked,id)")
    }

    fun fresh()="video-selection:"+java.util.UUID.randomUUID().toString()

    /** No network or credentials on UI submission. An absent binding is
     * held for an explicit Retry, never adopted by a later browsing login. */
    fun begin(context:Context,row:ContentValues){
        row.put("publication_request",fresh())
        row.put("publication_exact",1)
        val (scope,path)=NexusCloudPublication.videoDestination(context)?:return
        val browser=NduSettings.browserForReceipt(context,scope)?:return
        row.put("publication_scope",scope)
        row.put("publication_browser",browser)
        if(path!=null)row.put("publication_destination",path)
    }

    fun changedOriginal(row:ContentValues){
        row.put("publication_request",fresh())
        row.put("publication_location",0L)
        row.putNull("publication_name")
        row.put("publication_checked",0L)
    }

    /** Only an explicit owner request can supply a missing account. Do not
     * change a valid account/folder, even after a reconnect or retry. */
    fun bindMissing(context:Context,db:SQLiteDatabase,id:Long){
        val selected=NexusCloudPublication.videoDestination(context)?:return
        val browser=NduSettings.browserForReceipt(context,selected.first)?:return
        db.execSQL("""UPDATE videos SET publication_request=COALESCE(publication_request,?),
             publication_scope=?,publication_destination=?,publication_browser=? WHERE id=? AND state='queued'
             AND request_origin='user' AND publication_scope IS NULL AND publication_browser IS NULL""",
             arrayOf(fresh(),selected.first,selected.second,browser,id))
    }

    private const val RUNNING="id=? AND url=? AND lease=? AND state='running'"
    private fun args(item:Video)=arrayOf(item.id.toString(),item.url,item.lease.toString())
    private fun target(db:VideoDb,condition:String,selection:Array<String>):Target?=db.readableDatabase.rawQuery(
        "SELECT publication_request,publication_scope,publication_destination,publication_folder_id,publication_browser,publication_exact FROM videos WHERE "+condition,
        selection).use{c->
        if(c.moveToFirst())Target(c.getString(0).orEmpty(),c.getString(1).orEmpty(),c.getString(2).orEmpty(),c.getLong(3),c.getString(4),c.getInt(5)==1)
        else null
    }
    private fun claimTarget(db:VideoDb,item:Video):Target?=target(db,RUNNING,args(item))

    /** Only our own typed destination hold projects a reconnect action.
     * A missing or historical unpaired browser must not choose an account. */
    internal fun reconnectHold(db:VideoDb,item:Video):Target?{
        if(item.status!="error"||item.error!=LOGIN_HOLD)return null
        return target(db,"""id=? AND url=? AND lease=? AND state='error' AND error=?
            AND COALESCE(saved_uri,'')=? AND publication_request IS NOT NULL AND publication_browser IS NOT NULL""",
            args(item)+arrayOf(LOGIN_HOLD,item.savedUri.orEmpty()))?.takeIf{it.request.isNotBlank()&&it.scope.isNotBlank()&&
                it.browser?.isNotBlank()==true}
    }

    private fun account(app:Context,target:Target):NduSettings.UploadAccount{
        val selected=NduSettings.uploadAccounts(app).singleOrNull{it.scope==target.scope}
        if(selected==null||target.browser?.let{it!=selected.browserScope}==true||
            NduSettings.browserForReceipt(app,target.scope)!=selected.browserScope||!NduSettings.stillAuthorized(app,selected))
            throw NeedsDestination(ACCOUNT_REQUIRED)
        return selected
    }

    internal enum class FolderState { JUST_VERIFIED, PINNED, DISCOVERY_PENDING }
    internal data class PreparedTarget internal constructor(val target:Target, val folder:FolderState)

    /** Only an already authorized, explicit original whose destination has
     * never been chosen may stage while automatic folder discovery waits.
     * A rejected permission, missing explicit folder, or replaced pin stays
     * blocked. This predicate grants no TeraBox publication. */
    private fun canStageWhileDiscovering(target:Target, origin:String?):Boolean =
        target.exact&&origin=="user"&&!target.browser.isNullOrBlank()&&target.scope.isNotBlank()&&
            target.request.isNotBlank()&&target.destination.isBlank()&&target.folderId==0L

    private fun mappingWait(error:Exception):Boolean =
        error is com.asterion.nexus.DestinationMappingPending||
        error is com.openlocal.office.core.FgProviderRateGate.RateLimitedException||
        com.openlocal.office.core.FgCloudTransportFault.interrupted(error)

    fun prepare(app:Context,db:VideoDb,item:Video):PreparedTarget{
        val target=checkNotNull(claimTarget(db,item)){"Video claim changed"}
        val (request,scope,path,folder,browser,exact)=target
        if(scope.isBlank()||request.isBlank()||exact&&browser==null)
            throw NeedsDestination(VideoDownloadRemedy.MISSING_DESTINATION,reconnect=false)
        if(folder>0L&&path.isNotBlank())return PreparedTarget(target,FolderState.PINNED)
        val account=account(app,target)
        val client=FgTeraboxClient.forScope(app,account.browserScope)
        val (selected,identity)=try{
            destinationRead(client,account.browserScope){
                val folderPath=if(path.isBlank())NexusPublicationFolders.resolveForAccount(app,account,CATEGORY)
                    else NduSettings.validateDirectory(path).also{check(it==path){"Invalid reserved video destination"}}
                // Prove both existence and the exact folder identity.
                folderPath to client.directoryIdentity(account.browserScope,folderPath)
            }
        }catch(problem:Exception){
            if(!mappingWait(problem)||!canStageWhileDiscovering(target,db.requestOrigin(item.id)))throw problem
            if(claimTarget(db,item)!=target||!NduSettings.stillAuthorized(app,account))
                throw java.util.concurrent.CancellationException("Video selection changed while mapping its destination")
            return PreparedTarget(target,FolderState.DISCOVERY_PENDING)
        }
        check(identity>0L&&NduSettings.stillAuthorized(app,account)&&db.touchClaim(item.id,item.lease)){
            "Video folder or transfer authorization changed"
        }
        val row=ContentValues().apply{
            put("publication_destination",selected);put("publication_folder_id",identity)
        }
        check(db.writableDatabase.update("videos",row,
            RUNNING+" AND publication_request=? AND publication_scope=? AND publication_folder_id=0 AND COALESCE(publication_browser,'')=? AND publication_exact=?",
            args(item)+arrayOf(request,scope,browser.orEmpty(),if(exact)"1" else "0"))==1){"Video destination was superseded"}
        return PreparedTarget(target.copy(destination=selected,folderId=identity),FolderState.JUST_VERIFIED)
    }

    /** Called only on a retained-byte miss. A saved local original can still
     * repair its exact handoff offline. A new publisher request cannot use
     * a vanished account, a replacement folder or a stale claim. An
     * explicitly authorized private intake can wait for an unchosen folder. */
    fun requireFetchTarget(app:Context,db:VideoDb,item:Video,prepared:PreparedTarget){
        val target=prepared.target
        fun current(){if(claimTarget(db,item)!=target)throw java.util.concurrent.CancellationException("Video claim changed")}
        current()
        val account=account(app,target)
        if(prepared.folder==FolderState.DISCOVERY_PENDING){
            check(canStageWhileDiscovering(target,db.requestOrigin(item.id))){"Only private original staging was authorized"}
        }else if(prepared.folder==FolderState.PINNED){
            // A persisted pin must be verified for this attempt. A newly
            // checked folder from prepare already has that same witness.
            val cloud=FgTeraboxClient.forScope(app,account.browserScope)
            val folder=destinationRead(cloud,account.browserScope){cloud.directoryIdentity(account.browserScope,target.destination)}
            if(folder!=target.folderId||folder<=0L)throw NeedsDestination(
                "The selected TeraBox folder was replaced or moved. No original was redirected.",reconnect=false)
        }
        if(!NduSettings.stillAuthorized(app,account)||NduSettings.browserForReceipt(app,target.scope)!=account.browserScope)
            throw NeedsDestination(ACCOUNT_REQUIRED)
        current()
    }

    /** Crash between verified intake and linking that location to the queue:
     * only the same logical request in the same account may skip re-fetch. */
    fun retained(app:Context,target:Target,video:Video):NexusRegistry.Item?{
        val registry=NexusRegistry(app)
        val item=registry.findSourceIdentity(KIND,target.scope,target.request)
        if(item!=null){
            val local=if(registry.localPresent(item))try{registry.verifyOriginal(item)}catch(problem:java.io.IOException){
                if(problem is java.io.InterruptedIOException||Thread.currentThread().isInterrupted)throw problem
                false
            }else false
            if(local)return item
            val exact=com.asterion.nexus.NexusSavedOriginal.registered(app,registry,item,item.sha256,item.length,
                com.asterion.nexus.NexusSavedOriginal.Reservation(target.scope,CATEGORY,target.destination,
                    target.folderId,sharedVideoLocation=item.locationId.takeIf{target.exact},
                    browserScope=target.browser),preferLocal=false)
            if(exact.state==com.asterion.nexus.NexusSavedOriginal.State.CLOUD_RECEIPT)return item
            // A source-identified Registry row proves intake was attempted.
            // Corrupt local bytes or an uncertain cloud receipt is a hold,
            // not permission to retrieve the publisher body again.
            throw NeedsDestination("The retained video could not be verified. Its original receipt was kept.",reconnect=false)
        }
        // A pre-migration .library URI denotes a retained original, not
        // permission to reacquire the publisher after a save-only retry.
        val saved=video.savedUri?:return null
        if(Uri.parse(saved).authority!=app.packageName+".library")return null
        val old=legacyLocal(app,registry,video)
            ?:throw NeedsDestination(VideoDownloadRemedy.RETAINED_UNAVAILABLE,reconnect=false)
        // The unbound legacy proof had no prior outbox row. A new one for
        // these bytes would make this late, save-only handoff ambiguous.
        if(NduCloudQueue(app).use{it.hasAnyPublication(saved)})
            throw NeedsDestination(VideoDownloadRemedy.RETAINED_UNAVAILABLE,reconnect=false)
        val verified=try{registry.verifyOriginal(old)}catch(problem:java.io.IOException){
            if(problem is java.io.InterruptedIOException||Thread.currentThread().isInterrupted)throw problem
            false
        }
        if(!verified)throw NeedsDestination(VideoDownloadRemedy.RETAINED_UNAVAILABLE,reconnect=false)
        return registry.original(old).inputStream().buffered().use{
            registry.ingestForPublication(it,old.displayName,old.mime,KIND,target.scope,target.request,
                old.length,old.sha256)
        }
    }

    fun commit(app:Context,db:VideoDb,video:Video,target:Target,original:NexusRegistry.Item):Boolean{
        require(original.sourceKind==KIND&&original.accountKey==target.scope&&original.locationId>0L)
        if(!db.ownsClaim(video.id,video.lease))return false
        if(target.folderId<=0L&&!canStageWhileDiscovering(target,db.requestOrigin(video.id)))return false
        val uri=NexusLibraryProvider.uriFor(app,original.sha256)
        val row=ContentValues().apply{
            put("state","publication_pending");put("progress",0);put("saved_uri",uri.toString())
            put("publication_location",original.locationId);put("publication_name",original.displayName)
            put("publication_checked",0L);put("retry_after",0L);putNull("error")
            put("updated",System.currentTimeMillis())
        }
        if(db.writableDatabase.update("videos",row,
            """id=? AND lease=? AND state='running' AND publication_request=? AND publication_scope=?
                AND COALESCE(publication_destination,'')=? AND publication_folder_id=? AND COALESCE(publication_browser,'')=?
                AND publication_exact=?""",
            arrayOf(video.id.toString(),video.lease.toString(),target.request,target.scope,
                target.destination,target.folderId.toString(),target.browser.orEmpty(),if(target.exact)"1" else "0"))!=1)return false
        // This CAS is a durable intent, not completion. If enqueue fails the
        // worker and NDU's next pass can both repair it without retransferring.
        runCatching{reconcile(app,db,video.id)}
        NduCloudScheduler.requestImmediate(app)
        return true
    }

    private data class Pending(val id:Long,val source:String,val uri:String,val scope:String,
        val location:Long,val name:String,val destination:String,val folderId:Long,val request:String,
        val origin:String,val browser:String?,val exact:Boolean,val lease:Long)

    private fun read(db:VideoDb,id:Long):Pending?=db.readableDatabase.rawQuery(
        """SELECT id,url,saved_uri,publication_scope,publication_location,publication_name,
            publication_destination,publication_folder_id,publication_request,request_origin,publication_browser,publication_exact,lease
            FROM videos WHERE id=? AND state='publication_pending'""",arrayOf(id.toString())).use{c->
        if(c.moveToFirst())Pending(c.getLong(0),c.getString(1),c.getString(2).orEmpty(),
            c.getString(3).orEmpty(),c.getLong(4),c.getString(5).orEmpty(),c.getString(6).orEmpty(),
            c.getLong(7),c.getString(8).orEmpty(),c.getString(9),c.getString(10),c.getInt(11)==1,c.getLong(12)) else null
    }

    internal fun accepts(proof:NduRemoteReceipt?,sha:String,bytes:Long):Boolean=
        proof!=null&&proof.verifiedAt>0L&&proof.fullReadbackVerified&&proof.readbackSha256==sha&&proof.size==bytes&&bytes>0L

    private fun bindPendingFolder(app:Context,db:VideoDb,row:Pending):Pending?{
        val target=Target(row.request,row.scope,row.destination,row.folderId,row.browser,row.exact)
        if(!canStageWhileDiscovering(target,row.origin)||!db.allowed(row.origin))return null
        val selected=account(app,target)
        val cloud=FgTeraboxClient.forScope(app,selected.browserScope)
        val (path,folder)=destinationRead(cloud,selected.browserScope){
            val mapped=NexusPublicationFolders.resolveForAccount(app,selected,CATEGORY)
            mapped to cloud.directoryIdentity(selected.browserScope,mapped)
        }
        if(folder<=0L||!NduSettings.stillAuthorized(app,selected))return null
        val pinned=ContentValues().apply{
            put("publication_destination",path);put("publication_folder_id",folder)
        }
        // Only the same retained original and the same unfinished request
        // may adopt this freshly verified destination; no saved or replaced
        // route can inherit it. All existing NDU readback gates follow.
        val changed=db.writableDatabase.update("videos",pinned,
            """id=? AND state='publication_pending' AND lease=? AND url=? AND saved_uri=?
                AND request_origin='user' AND publication_exact=1 AND publication_location=?
                AND publication_request=? AND publication_scope=? AND publication_browser=?
                AND COALESCE(publication_destination,'')='' AND publication_folder_id=0""",
            arrayOf(row.id.toString(),row.lease.toString(),row.source,row.uri,row.location.toString(),
                row.request,row.scope,selected.browserScope))
        return if(changed==1)row.copy(destination=path,folderId=folder)else null
    }

    private fun reconcile(app:Context,db:VideoDb,id:Long){
        val before=read(db,id)?:return
        val uri=Uri.parse(before.uri)
        val sha=uri.lastPathSegment?:return
        if(sha.length!=64||uri!=NexusLibraryProvider.uriFor(app,sha))return
        val registry=NexusRegistry(app)
        NduCloudQueue(app).use{queue->
            // An old receipt can still finish, but an unassigned legacy
            // request never picks up today's account through hash equality.
            val legacy=before.request.isBlank()
            val item=if(legacy)registry.findSourceIdentity("downloader/videos","device",before.source)
                else if(before.exact)registry.findSourceIdentity(KIND,before.scope,before.request)?.takeIf{it.locationId==before.location}
                else registry.findLocation(before.location,sha)
            if(item==null||item.sha256!=sha)return
            // Protect the captured account and the exact private bytes
            // while unrelated catalogue discovery is incomplete.
            val row=if(before.exact&&before.folderId==0L)bindPendingFolder(app,db,before)?:return else before
            val scope=if(legacy){
                val existing=queue.publicationScopes(row.uri,CATEGORY,item.displayName)
                if(existing.isEmpty()){
                    db.writableDatabase.execSQL("""UPDATE videos SET state='error',lease=lease+1,
                        error=?,updated=?
                        WHERE id=? AND saved_uri=? AND state='publication_pending' AND publication_request IS NULL""",
                        arrayOf(VideoDownloadRemedy.RETAINED_DESTINATION,System.currentTimeMillis(),row.id,row.uri))
                    return
                }
                existing.singleOrNull()?:return
            }else row.scope
            val path=if(legacy)null else row.destination
            val folder=if(legacy)null else row.folderId
            if(!legacy){
                if(scope.isBlank()||item.sourceKind!=KIND||item.accountKey!=scope||
                    row.name!=item.displayName||row.destination.isBlank()||row.folderId<=0L)return
                if(!db.allowed(row.origin)||row.browser?.let{NduSettings.browserForReceipt(app,scope)!=it}==true)return
                // Pin before enqueue. Death on either side leaves the same
                // pending VideoFlow selection and same idempotent NDU key.
                if(row.exact){
                    val browser=row.browser?:return
                    registry.pinVideoSelectionDestination(item,row.request,browser,row.destination,row.folderId)
                }
                // Legacy jobs keep their historical stage and receipt key.
                queue.enqueueScoped(CATEGORY,row.name,uri,scope,row.destination,row.folderId,item.locationId.takeIf{row.exact})
                registry.confirmVideoObligation(item,row.request)
            }
            val proof=queue.receiptForPublication(row.uri,scope,CATEGORY,item.displayName,path,folder,item.locationId.takeIf{row.exact})
            if(!accepts(proof,sha,item.length))return
            // The NDU receipt and Library object must attest the same
            // retained account, original extent and verified remote bytes.
            if(row.browser!=null){
                val checked=checkNotNull(proof)
                if(NduSettings.browserForReceipt(app,scope)!=row.browser||!registry.hasVerifiedCloudLocation(
                    row.browser,checked.fsId,checked.path,checked.size,
                    checkNotNull(checked.remoteMd5).lowercase(java.util.Locale.ROOT),sha))return
            }
            val done=ContentValues().apply{
                put("state","done");put("progress",100);putNull("error")
                put("publication_scope",scope);put("publication_location",item.locationId)
                put("publication_name",item.displayName);put("updated",System.currentTimeMillis())
            }
            db.writableDatabase.update("videos",done,
                """id=? AND saved_uri=? AND state='publication_pending' AND lease=? AND publication_location=?
                   AND COALESCE(publication_request,'')=? AND COALESCE(publication_scope,'')=?""",
                arrayOf(row.id.toString(),row.uri,row.lease.toString(),row.location.toString(),row.request,row.scope))
        }
    }

    fun repair(app:Context,db:VideoDb,uri:String?=null,scope:String?=null){
        val condition=if(uri==null)"" else " AND saved_uri=? AND (publication_scope=? OR publication_scope IS NULL)"
        val args=if(uri==null)null else arrayOf(uri,checkNotNull(scope))
        val ids=db.readableDatabase.rawQuery("SELECT id FROM videos WHERE state='publication_pending'"+
            condition+" ORDER BY publication_checked,id LIMIT 48",args).use{c->
            buildList{while(c.moveToNext())add(c.getLong(0))}
        }
        for(id in ids){
            if(Thread.currentThread().isInterrupted)return
            try{reconcile(app,db,id)}catch(_:Exception){
                if(Thread.currentThread().isInterrupted)return
            }
            db.writableDatabase.execSQL(
                "UPDATE videos SET publication_checked=? WHERE id=? AND state='publication_pending'",
                arrayOf(System.currentTimeMillis(),id))
        }
    }

    /** A missing exact row never defaults to a donor grant. A completed
     * row may substantiate the retained object again, not send another body. */
    internal fun allowedExact(db:VideoDb,job:NduCloudQueue.Job,browser:String,originKey:String,readback:Boolean):Boolean{
        val location=job.editionLocation?:return false
        val folder=job.destinationFolderId?:return false
        val path=job.destination?:return false
        return db.readableDatabase.rawQuery(
            """SELECT request_origin,state,publication_request FROM videos WHERE publication_exact=1
                AND saved_uri=? AND publication_scope=? AND publication_name=? AND publication_location=?
                AND publication_destination=? AND publication_folder_id=? AND publication_browser=?
                AND publication_request IS NOT NULL AND state IN ('publication_pending','done')""",
            arrayOf(job.uri,job.accountScope,job.name,location.toString(),path,folder.toString(),browser)).use{c->
            while(c.moveToNext()){
                if(NexusOriginalStore.sourceKey(c.getString(2))!=originKey)continue
                if(c.getString(1)=="done")return@use readback
                return@use db.allowed(c.getString(0))
            }
            false
        }
    }

    fun allowed(db:VideoDb,job:NduCloudQueue.Job,browser:String):Boolean{
        val id=job.destinationFolderId?:return true
        return db.readableDatabase.rawQuery(
            """SELECT request_origin,state,publication_browser FROM videos WHERE saved_uri=? AND publication_scope=?
                AND publication_name=? AND publication_folder_id=? AND publication_request IS NOT NULL AND publication_exact=0""",
            arrayOf(job.uri,job.accountScope,job.name,id.toString())).use{c->
            var found=false
            var bound=false
            var legacyAllowed=false
            var boundAllowed=false
            while(c.moveToNext()){
                found=true
                val allowed=c.getString(1)=="done"||c.getString(1)=="publication_pending"&&db.allowed(c.getString(0))
                if(c.isNull(2))legacyAllowed=legacyAllowed||allowed
                else{
                    bound=true
                    // Another indistinguishable legacy/same-folder outbox
                    // entry cannot make an explicit browser pin disappear.
                    if(c.getString(2)!=browser)return@use false
                    boundAllowed=boundAllowed||allowed
                }
            }
            if(bound)boundAllowed else !found||legacyAllowed // Other donor queues keep their own authority.
        }
    }
}
