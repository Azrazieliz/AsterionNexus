package com.asterion.videoflow

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusLibraryProvider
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
    internal data class Target(val request:String,val scope:String,val destination:String,val folderId:Long)
    internal class NeedsDestination(message:String):java.io.IOException(message)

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
        val (scope,path)=NexusCloudPublication.videoDestination(context)?:return
        row.put("publication_scope",scope)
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
        db.execSQL("""UPDATE videos SET publication_request=COALESCE(publication_request,?),
             publication_scope=?,publication_destination=? WHERE id=? AND state='queued'
             AND request_origin='user' AND publication_scope IS NULL""",
             arrayOf(fresh(),selected.first,selected.second,id))
    }

    fun prepare(app:Context,db:VideoDb,item:Video):Target{
        val where="id=? AND lease=? AND state='running'"
        val args=arrayOf(item.id.toString(),item.lease.toString())
        val (request,scope,path,folder)=db.readableDatabase.rawQuery(
            "SELECT publication_request,publication_scope,publication_destination,publication_folder_id FROM videos WHERE "+where,
            args).use{c->
            check(c.moveToFirst()){"Video claim changed"}
            Target(c.getString(0).orEmpty(),c.getString(1).orEmpty(),c.getString(2).orEmpty(),c.getLong(3))
        }
        if(scope.isBlank()||request.isBlank())throw NeedsDestination(
            "Connect a TeraBox upload destination, then retry this video. Browsing alone does not choose a destination.")
        if(folder>0L&&path.isNotBlank())return Target(request,scope,path,folder)
        val account=NduSettings.uploadAccounts(app).singleOrNull{it.scope==scope}
            ?:throw NeedsDestination("Reconnect this video’s original TeraBox upload account and retry.")
        check(NduSettings.stillAuthorized(app,account)){"Reconnect the original TeraBox destination"}
        val client=FgTeraboxClient.forScope(app,account.browserScope)
        val selected=if(path.isBlank())NexusPublicationFolders.resolveForAccount(app,account,CATEGORY)
            else NexusPublicationFolders.requireExisting(client,account.browserScope,path)
        val identity=client.directoryIdentity(account.browserScope,selected)
        check(identity>0L&&NduSettings.stillAuthorized(app,account)&&db.touchClaim(item.id,item.lease)){
            "Video folder or transfer authorization changed"
        }
        val row=ContentValues().apply{
            put("publication_destination",selected);put("publication_folder_id",identity)
        }
        check(db.writableDatabase.update("videos",row,
            where+" AND publication_request=? AND publication_scope=? AND publication_folder_id=0",
            args+arrayOf(request,scope))==1){"Video destination was superseded"}
        return Target(request,scope,selected,identity)
    }

    /** Crash between verified intake and linking that location to the queue:
     * only the same logical request in the same account may skip re-fetch. */
    fun retained(app:Context,target:Target,video:Video):NexusRegistry.Item?{
        val registry=NexusRegistry(app)
        val item=registry.findSourceIdentity(KIND,target.scope,target.request)
        if(item!=null)return item.takeIf{registry.verifyOriginal(it)}
        // Owner retried a pre-migration, unassigned publication. Keep its
        // original if the exact old URL + URI + local digest still agree.
        val saved=video.savedUri?:return null
        val old=registry.findSourceIdentity("downloader/videos","device",video.url)?:return null
        if(saved!=NexusLibraryProvider.uriFor(app,old.sha256).toString()||!registry.verifyOriginal(old))return null
        return registry.original(old).inputStream().buffered().use{
            registry.ingestForPublication(it,old.displayName,old.mime,KIND,target.scope,target.request,
                old.length,old.sha256)
        }
    }

    fun commit(app:Context,db:VideoDb,video:Video,target:Target,original:NexusRegistry.Item):Boolean{
        require(original.sourceKind==KIND&&original.accountKey==target.scope&&original.locationId>0L)
        if(!db.ownsClaim(video.id,video.lease))return false
        val uri=NexusLibraryProvider.uriFor(app,original.sha256)
        val row=ContentValues().apply{
            put("state","publication_pending");put("progress",0);put("saved_uri",uri.toString())
            put("publication_location",original.locationId);put("publication_name",original.displayName)
            put("publication_checked",0L);put("retry_after",0L);putNull("error")
            put("updated",System.currentTimeMillis())
        }
        if(db.writableDatabase.update("videos",row,
            """id=? AND lease=? AND state='running' AND publication_request=? AND publication_scope=?
                AND publication_destination=? AND publication_folder_id=?""",
            arrayOf(video.id.toString(),video.lease.toString(),target.request,target.scope,
                target.destination,target.folderId.toString()))!=1)return false
        // This CAS is a durable intent, not completion. If enqueue fails the
        // worker and NDU's next pass can both repair it without retransferring.
        runCatching{reconcile(app,db,video.id)}
        NduCloudScheduler.requestImmediate(app)
        return true
    }

    private data class Pending(val id:Long,val source:String,val uri:String,val scope:String,
        val location:Long,val name:String,val destination:String,val folderId:Long,val request:String,
        val origin:String)

    private fun read(db:VideoDb,id:Long):Pending?=db.readableDatabase.rawQuery(
        """SELECT id,url,saved_uri,publication_scope,publication_location,publication_name,
            publication_destination,publication_folder_id,publication_request,request_origin
            FROM videos WHERE id=? AND state='publication_pending'""",arrayOf(id.toString())).use{c->
        if(c.moveToFirst())Pending(c.getLong(0),c.getString(1),c.getString(2).orEmpty(),
            c.getString(3).orEmpty(),c.getLong(4),c.getString(5).orEmpty(),c.getString(6).orEmpty(),
            c.getLong(7),c.getString(8).orEmpty(),c.getString(9)) else null
    }

    internal fun accepts(proof:NduRemoteReceipt?,sha:String,bytes:Long):Boolean=
        proof!=null&&proof.verifiedAt>0L&&proof.fullReadbackVerified&&proof.readbackSha256==sha&&proof.size==bytes&&bytes>0L

    private fun reconcile(app:Context,db:VideoDb,id:Long){
        val row=read(db,id)?:return
        val uri=Uri.parse(row.uri)
        val sha=uri.lastPathSegment?:return
        if(sha.length!=64||uri!=NexusLibraryProvider.uriFor(app,sha))return
        val registry=NexusRegistry(app)
        NduCloudQueue(app).use{queue->
            // An old receipt can still finish, but an unassigned legacy
            // request never picks up today's account through hash equality.
            val legacy=row.request.isBlank()
            val item=if(legacy)registry.findSourceIdentity("downloader/videos","device",row.source)
                else registry.findLocation(row.location,sha)
            if(item==null||item.sha256!=sha)return
            val scope=if(legacy){
                val existing=queue.publicationScopes(row.uri,CATEGORY,item.displayName)
                if(existing.isEmpty()){
                    db.writableDatabase.execSQL("""UPDATE videos SET state='error',lease=lease+1,
                        error='Retained original has no upload destination. Select TeraBox and retry.',updated=?
                        WHERE id=? AND saved_uri=? AND state='publication_pending' AND publication_request IS NULL""",
                        arrayOf(System.currentTimeMillis(),row.id,row.uri))
                    return
                }
                existing.singleOrNull()?:return
            }else row.scope
            val path=if(legacy)null else row.destination
            val folder=if(legacy)null else row.folderId
            if(!legacy){
                if(scope.isBlank()||item.sourceKind!=KIND||item.accountKey!=scope||
                    row.name!=item.displayName||row.destination.isBlank()||row.folderId<=0L)return
                if(!db.allowed(row.origin))return
                // Enqueue is idempotent and cannot unpause or revive a
                // cancelled obligation. A folder move retains its numeric ID.
                queue.enqueueScoped(CATEGORY,row.name,uri,scope,row.destination,row.folderId)
                registry.confirmVideoObligation(item,row.request)
            }
            val proof=queue.receiptForPublication(row.uri,scope,CATEGORY,item.displayName,path,folder)
            if(!accepts(proof,sha,item.length))return
            val done=ContentValues().apply{
                put("state","done");put("progress",100);putNull("error")
                put("publication_scope",scope);put("publication_location",item.locationId)
                put("publication_name",item.displayName);put("updated",System.currentTimeMillis())
            }
            db.writableDatabase.update("videos",done,
                """id=? AND saved_uri=? AND state='publication_pending'
                   AND COALESCE(publication_request,'')=? AND COALESCE(publication_scope,'')=?""",
                arrayOf(row.id.toString(),row.uri,row.request,row.scope))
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

    fun allowed(db:VideoDb,job:NduCloudQueue.Job):Boolean{
        val id=job.destinationFolderId?:return true
        return db.readableDatabase.rawQuery(
            """SELECT request_origin,state FROM videos WHERE saved_uri=? AND publication_scope=?
                AND publication_name=? AND publication_folder_id=? AND publication_request IS NOT NULL""",
            arrayOf(job.uri,job.accountScope,job.name,id.toString())).use{c->
            var found=false
            while(c.moveToNext()){
                found=true
                if(c.getString(1)=="done"||c.getString(1)=="publication_pending"&&db.allowed(c.getString(0)))
                    return@use true
            }
            !found // Not a VideoFlow obligation. Other donor queues retain their own authority.
        }
    }
}
