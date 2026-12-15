package com.asterion.videoflow

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.azrael.pixivdumpsync.SequenceOrder
import java.net.URI

/** Persist ordering evidence only for automatic watched-series originals.
 * Manually selected files do not invent a series, hold one another, or
 * pay for a scan over the queued catalogue on every worker claim. */
internal object VideoEpisodeIndex {
    const val PRIORITY="CASE WHEN watch_id=0 AND request_origin='user' THEN 0 WHEN watch_id=0 THEN 1 ELSE 2 END"
    fun install(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE videos ADD COLUMN episode_group TEXT")
        db.execSQL("ALTER TABLE videos ADD COLUMN episode_major INTEGER")
        db.execSQL("ALTER TABLE videos ADD COLUMN episode_minor INTEGER")
        db.execSQL("""CREATE INDEX video_admission ON videos($PRIORITY,updated,id)
            WHERE state IN ('queued','retry_wait','running')""")
        db.execSQL("""CREATE INDEX video_order ON videos(watch_id,episode_group,episode_major,episode_minor,state)
            WHERE watch_id>0""")
        db.execSQL("CREATE INDEX video_waiting ON videos(retry_after,id) WHERE state='retry_wait'")
    }

    data class Episode(val group:String,val number:SequenceOrder.Index)
    fun episode(url:String,title:String):Episode?{
        val series=SequenceOrder.episodeSeries(title)?:return null
        val number=SequenceOrder.index(SequenceOrder.Kind.EPISODE,title)?:return null
        val host=runCatching{URI(url).host?.lowercase()}.getOrNull()?:return null
        return Episode(host+"|"+series,number)
    }

    fun write(row:ContentValues,url:String,title:String,watch:Long){
        if(!VideoQueueClaimPolicy.enforceEpisodeOrder(watch))return
        val episode=episode(url,title)
        // NULL denotes a legacy, not-yet-examined row. Empty means an
        // actual scan found no defensible order for this title.
        row.put("episode_group",episode?.group.orEmpty())
        if(episode!=null){
            row.put("episode_major",episode.number.major)
            row.put("episode_minor",episode.number.minor)
        }
    }

    /** On upgrade do not eagerly reinterpret completed or paused records,
     * or parse every series on the UI thread. Resolve legacy rows of just
     * this watch as needed, keeping the working set bounded. */
    private fun prepare(db:SQLiteDatabase,watch:Long){
        data class Row(val id:Long,val url:String,val title:String)
        while(true){
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Video selection interrupted")
            val page=db.rawQuery("""SELECT id,url,title FROM videos
                WHERE watch_id>0 AND watch_id=? AND episode_group IS NULL
                AND state IN ('queued','retry_wait','running') LIMIT 64""",
                arrayOf(watch.toString())).use{rows->
                buildList{while(rows.moveToNext())add(Row(rows.getLong(0),rows.getString(1),rows.getString(2)))}
            }
            if(page.isEmpty())return
            for(row in page){
                val values=ContentValues()
                write(values,row.url,row.title,watch)
                db.update("videos",values,"id=? AND watch_id=? AND url=? AND title=? AND episode_group IS NULL",
                    arrayOf(row.id.toString(),watch.toString(),row.url,row.title))
            }
        }
    }

    fun earlier(db:SQLiteDatabase,watch:Long,url:String,title:String,now:Long,
                eligible:(String,String)->Boolean):Boolean{
        if(!VideoQueueClaimPolicy.enforceEpisodeOrder(watch))return false
        val requested=episode(url,title)?:return false
        prepare(db,watch)
        val major=requested.number.major.toString()
        val minor=requested.number.minor.toString()
        return db.rawQuery("""SELECT url,request_origin FROM videos
            WHERE watch_id>0 AND watch_id=? AND episode_group=? AND episode_major<=?
            AND (episode_major<? OR episode_minor<?)
            AND (state IN ('queued','running') OR (state='retry_wait' AND retry_after<=?))""",
            arrayOf(watch.toString(),requested.group,major,major,minor,now.toString())).use{c->
            while(c.moveToNext()){
                if(eligible(c.getString(0),c.getString(1)))return@use true
            }
            false
        }
    }
}
