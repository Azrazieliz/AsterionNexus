package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.openlocal.office.core.FgTeraboxClient

/** Reopen the original book queues after proof of access to the same TeraBox
 * scope. A read session is sufficient; an upload grant is not required. */
internal object NexusBookCloudReplay {
    private enum class Queue(val table:String,val fence:String=""){
        INDEX("books"), TRANSLATION("jobs"," AND run_token IS NULL")
    }

    private fun requeue(db:SQLiteDatabase,queue:Queue,registry:NexusRegistry,scope:String,olderThan:Long):Boolean {
        var changed=false
        var after=0L
        while(!Thread.currentThread().isInterrupted){
            val rows=db.rawQuery("SELECT rowid,sha,source_location,updated FROM "+queue.table+
                " WHERE state='waiting_remote' AND source_location>0 AND rowid>? AND updated<=?"+queue.fence+
                " ORDER BY rowid LIMIT 64",arrayOf(after.toString(),olderThan.toString())).use{cursor->
                buildList {
                    while(cursor.moveToNext())add(Waiter(cursor.getLong(0),cursor.getString(1),cursor.getLong(2),cursor.getLong(3)))
                }
            }
            if(rows.isEmpty())break
            for(row in rows){
                if(Thread.currentThread().isInterrupted)return changed
                val source=registry.findLocation(row.location,row.sha)?:continue
                if(NexusCloudRetention.archiveLocation(registry,source)?.account!=scope)continue
                val values=ContentValues().apply{put("state","queued");putNull("error")}
                val count=db.update(queue.table,values,"rowid=? AND sha=? AND source_location=? AND updated=? "+
                    "AND state='waiting_remote'"+queue.fence,
                    arrayOf(row.id.toString(),row.sha,row.location.toString(),row.updated.toString()))
                if(count>0)changed=true
            }
            after=rows.last().id
        }
        return changed
    }

    private data class Waiter(val id:Long,val sha:String,val location:Long,val updated:Long)

    fun afterReconnect(context:Context,scope:String)=replay(context,scope,Long.MAX_VALUE,strict=true)

    /** Use a live read already performed by the owner or Library maintenance.
     * Cached listings never reach here. Give recent source errors time to
     * settle; subsequent original reads still honor the provider rate gate. */
    private val browseReplayLock=java.util.concurrent.locks.ReentrantLock()
    private var lastBrowseScope=""
    private var lastBrowseReplay=0L
    fun afterVerifiedRead(context:Context,scope:String){
        if(!browseReplayLock.tryLock())return
        try{
            val now=android.os.SystemClock.elapsedRealtime()
            if(scope==lastBrowseScope&&now-lastBrowseReplay<120_000L)return
            replay(context,scope,System.currentTimeMillis()-120_000L)
            if(!Thread.currentThread().isInterrupted){
                lastBrowseScope=scope
                lastBrowseReplay=now
            }
        }finally{browseReplayLock.unlock()}
    }

    private fun replay(context:Context,scope:String,olderThan:Long,strict:Boolean=false){
        val app=context.applicationContext
        if(!FgTeraboxClient.scopeActive(app,scope)){
            if(strict)throw java.io.IOException("Exact Library account unavailable for reader recovery")
            return
        }
        val registry=NexusRegistry(app)
        val failures=mutableListOf<Exception>()
        fun recover(queue:Queue,db:SQLiteDatabase,wake:NexusBookWake){
            val changed=requeue(db,queue,registry,scope,olderThan)
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Reader recovery interrupted")
            // If a prior recovery committed queued rows but its Android
            // wake failed, a later pass still wakes them. A false JobScheduler
            // result never consumes the durable session recovery marker.
            val alreadyQueued=strict&&db.rawQuery("SELECT 1 FROM "+queue.table+
                " WHERE state='queued'"+queue.fence+" LIMIT 1",null).use{it.moveToFirst()}
            if((changed||alreadyQueued)&&!wake.request(app)&&strict)
                throw java.io.IOException("Reader work wake unavailable")
        }
        // Each queue is independent. A failed ledger open must not prevent
        // the other from resuming or masquerade as failed provider login.
        try{NexusBookIndex.DB(app).use{recover(Queue.INDEX,it.writableDatabase,NexusBookWake.INDEX)}}
        catch(error:Exception){failures+=error}
        try{NexusTranslationQueue.DB(app).use{recover(Queue.TRANSLATION,it.writableDatabase,NexusBookWake.TRANSLATION)}}
        catch(error:Exception){failures+=error}
        if(strict&&failures.isNotEmpty())throw java.io.IOException("Retained reader recovery will resume",failures.first())
    }
}
