package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Environment
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRequirement
import java.io.File
import java.util.UUID

/**
 * Bridge the only non-transactional step in a direct transfer: Android
 * allocates the ID outside our SQLite transaction. Seal the selection and
 * its unique destination before that call. A restart can adopt exactly that
 * Android row without matching display names, guessing a URL or fetching a
 * second copy. No session cookies or request headers go in the journal.
 */
internal object AndroidTransferAdmission {
    private data class Offer(val key:String,val token:String,val created:Long,val previous:Long?,
                             val request:DirectRetryVault.Request,val id:Long?)
    private class AwaitingConfirmation:java.io.IOException("Waiting for Android transfer confirmation")

    fun create(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE android_admission(
            key TEXT PRIMARY KEY, token TEXT NOT NULL UNIQUE, created INTEGER NOT NULL,
            previous INTEGER UNIQUE, sealed TEXT NOT NULL, manager_id INTEGER UNIQUE)""")
    }

    private inline fun <T> SQLiteDatabase.write(block:()->T):T {
        beginTransactionNonExclusive()
        try{return block().also{setTransactionSuccessful()}}finally{endTransaction()}
    }

    private fun target(app:Context,token:String):File{
        require(UUID.fromString(token).toString()==token)
        val root=checkNotNull(app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)){
            "Android download staging is unavailable"}
        // Only a fixed leaf is exposed to DownloadProvider. Unicode, reserved
        // characters and long original names live in the sealed request.
        return File(root,"nexus-staging/$token/original")
    }

    private fun select(db:SQLiteDatabase,key:String?=null):List<Offer>{
        val filter=if(key==null)"" else " WHERE key=?"
        return db.rawQuery("SELECT key,token,created,previous,sealed,manager_id FROM android_admission"+filter,
            key?.let{arrayOf(it)}).use{rows->
            buildList{
                while(rows.moveToNext()){
                    val request=DirectRetryVault.decode(0L,rows.getString(4))?:continue
                    add(Offer(rows.getString(0),rows.getString(1),rows.getLong(2),
                        if(rows.isNull(3))null else rows.getLong(3),request,
                        if(rows.isNull(5))null else rows.getLong(5)))
                }
            }
        }
    }

    private fun offered(db:SQLiteDatabase,key:String)=db.rawQuery(
        "SELECT 1 FROM android_admission WHERE key=?",arrayOf(key)).use{it.moveToFirst()}

    private fun reserve(dedup:CrossSourceDedup,offer:Offer):Boolean{
        val db=dedup.writableDatabase
        val request=offer.request
        if(offered(db,offer.key))throw AwaitingConfirmation()
        val encrypted=DirectRetryVault.seal(request)
        return db.write{
            if(offered(db,offer.key))throw AwaitingConfirmation()
            val prior=dedup.claim(request.url)
            if(offer.previous==null){
                if(!dedup.reserve(request.url))return@write false
            }else if(prior==null){
                // Old donor rows predating persistent claims can still be
                // retried. Never take another active transfer's claim.
                check(dedup.reserve(request.url))
                dedup.attach(request.url,offer.previous)
            }else check(prior.managerId==offer.previous&&prior.state=="active"&&prior.worker==null)
            db.insertOrThrow("android_admission",null,ContentValues().apply{
                put("key",offer.key);put("token",offer.token);put("created",offer.created)
                put("sealed",encrypted);offer.previous?.let{put("previous",it)}
            })
            true
        }
    }

    private fun bind(dedup:CrossSourceDedup,offer:Offer,id:Long){
        require(id>0&&dedup.safeKey(offer.request.url)==offer.key)
        val db=dedup.writableDatabase
        db.write{
            // An unreadable sealed row must not be reported as a successful
            // handoff merely because DownloadManager returned an ID.
            val row=select(db,offer.key).singleOrNull()?:throw AwaitingConfirmation()
            check(row.token==offer.token&&row.request==offer.request)
            if(row.id!=null){
                check(row.id==id)
                return@write
            }
            if(row.previous==null)dedup.attach(row.request.url,id)
            else check(dedup.replaceDownloadId(row.request.url,row.previous,id))
            check(db.update("android_admission",ContentValues().apply{put("manager_id",id)},
                "token=? AND manager_id IS NULL",arrayOf(row.token))==1)
        }
    }

    /** Finish the projections idempotently. Keep the sealed offer until the
     * tracker and the exact recovery record have both been committed. */
    private fun publish(app:Context,dedup:CrossSourceDedup,offer:Offer,id:Long){
        bind(dedup,offer,id)
        val db=dedup.writableDatabase
        val bound=select(db,offer.key).singleOrNull()?:throw AwaitingConfirmation()
        check(bound.id==id&&bound.token==offer.token)
        val request=bound.request.copy(id=id)
        val old=DirectRetryVault.find(app,id)
        check(old==null||old==request)
        if(old==null)DirectRetryVault.remember(app,request)
        if(DirectDownloadTracker.read(app).none{it.id==id})
            DirectDownloadTracker.record(app,id,request.name,request.folder,request.url,requiresPublication=true)
        if(bound.previous==null&&request.interAppBook)AsterionDownloadWorker.publishManagedBookAdmission(app,request)
        bound.previous?.let{prior->
            // The replacement owns the claim now. Retire only old metadata.
            // Android may still retain the failed response for inspection.
            InterAppDownloadDb(app).use{it.replaceTransfer(prior,id)}
            DirectRetryVault.removeCommitted(app,prior)
            DirectDownloadTracker.forget(app,prior)
            OriginalReceiptState.clear(app,prior)
        }
        db.delete("android_admission","token=? AND manager_id=?",arrayOf(bound.token,id.toString()))
        DownloadStateSignals.changed(app)
        DirectDownloadRetry.admitted(app)
    }

    private fun findAndroid(app:Context,offer:Offer):Long?{
        val target=target(app,offer.token).absolutePath
        val manager=app.getSystemService(DownloadManager::class.java)
        return checkNotNull(manager.query(DownloadManager.Query())).use{rows->
            val source=rows.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
            val destination=rows.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
            val id=rows.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            var found:Long?=null
            while(rows.moveToNext()){
                val uri=rows.getString(destination)?.let(Uri::parse)?:continue
                if(uri.scheme!="file"||uri.path!=target)continue
                check(rows.getString(source)==offer.request.url&&found==null)
                found=rows.getLong(id)
            }
            found
        }
    }

    private fun abandon(dedup:CrossSourceDedup,offer:Offer){
        val db=dedup.writableDatabase
        db.write{
            if(db.delete("android_admission","token=? AND manager_id IS NULL",arrayOf(offer.token))==1&&
                offer.previous==null)
                db.delete("claims","key=? AND state='active' AND manager_id IS NULL AND worker_id IS NULL",
                    arrayOf(offer.key))
        }
    }

    @Synchronized fun recover(app:Context):Boolean=CrossSourceDedup(app).use{dedup->
        for(offer in select(dedup.readableDatabase)){
            if(!AppPower.enabled(app)||Thread.currentThread().isInterrupted)return@use true
            try{
                val id=offer.id?:findAndroid(app,offer)
                if(id!=null)publish(app,dedup,offer,id)
                else if(System.currentTimeMillis()-offer.created>=60_000L&&!target(app,offer.token).exists()){
                    // No provider row and no bytes. Release this unaccepted
                    // intent only. Never replay a possibly credentialed URL.
                    abandon(dedup,offer)
                }
            }catch(_:Exception){
                // Failed observations keep the exact row for local recovery.
            }
        }
        // Unreadable sealed offers were not projected above. Count the
        // persisted ledger, not the set the Keystore could read this pass.
        dedup.readableDatabase.rawQuery("SELECT 1 FROM android_admission LIMIT 1",null)
            .use{it.moveToFirst()}
    }

    @Synchronized fun pending(app:Context,id:Long):Boolean=CrossSourceDedup(app).use{dedup->
        dedup.readableDatabase.rawQuery("SELECT 1 FROM android_admission WHERE previous=? OR manager_id=?",
            arrayOf(id.toString(),id.toString())).use{it.moveToFirst()}
    }

    @Synchronized fun submit(app:Context,request:DirectRetryVault.Request,
        previous:Long?=null,cookie:String?=null,userAgent:String=com.azrael.galleryflow.HttpClient.USER_AGENT,
        current:()->Unit):Long?=CrossSourceDedup(app).use{dedup->
        require(request.staged&&!request.uploadScope.isNullOrBlank()&&request.selection!=null)
        val offer=Offer(dedup.safeKey(request.url),UUID.randomUUID().toString(),
            System.currentTimeMillis(),previous,request.copy(id=0L),null)
        try{
            if(!reserve(dedup,offer))return@use null
        }catch(waiting:AwaitingConfirmation){
            DirectDownloadRetry.wakeRetained(app)
            throw NexusDownloadBlocked(NexusDownloadRequirement.ANDROID,waiting)
        }
        var attempted=false
        try{
            current()
            val destination=target(app,offer.token)
            val manager=app.getSystemService(DownloadManager::class.java)
            val parent=checkNotNull(destination.parentFile)
            check((parent.isDirectory||parent.mkdirs())&&!destination.exists())
            val transfer=NexusDownloadStaging.request(app,request.url,request.name,request.referer,
                cookie,userAgent,destination)
            current()
            attempted=true
            val id=manager.enqueue(transfer)
            check(id>0L)
            publish(app,dedup,offer,id)
            id
        }catch(failure:Exception){
            if(!attempted){
                abandon(dedup,offer)
                throw failure
            }
            // Binder can fail after DownloadProvider accepted the request.
            // Keep the offer until the exact path is observed or ruled out.
            DirectDownloadRetry.wakeRetained(app)
            throw NexusDownloadBlocked(NexusDownloadRequirement.ANDROID,failure)
        }
    }
}
