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

    fun afterReconnect(context:Context,scope:String)=replay(context,scope,Long.MAX_VALUE)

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

    private fun replay(context:Context,scope:String,olderThan:Long){
        val app=context.applicationContext
        if(!FgTeraboxClient.scopeActive(app,scope))return
        val registry=NexusRegistry(app)
        // Each queue is independent. A failed ledger open must not prevent
        // the other from resuming or masquerade as a failed provider login.
        runCatching {
            val changed=NexusBookIndex.DB(app).use{requeue(it.writableDatabase,Queue.INDEX,registry,scope,olderThan)}
            if(changed)NexusBookWake.INDEX.request(app)
        }
        runCatching {
            val changed=NexusTranslationQueue.DB(app).use{requeue(it.writableDatabase,Queue.TRANSLATION,registry,scope,olderThan)}
            if(changed)NexusBookWake.TRANSLATION.request(app)
        }
    }
}
