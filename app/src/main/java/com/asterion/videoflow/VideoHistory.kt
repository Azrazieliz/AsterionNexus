package com.asterion.videoflow

import android.database.Cursor
import com.azrael.pixivdumpsync.ProviderRetirement
import java.io.InterruptedIOException

/** Same videos table and per-state semantics as VideoDb.listVideosForTab.
 * The status is an observation, not a lease. Order by the registration ID,
 * not the continuously changing progress clock. Recheck the whole subject
 * against the current row before acting, including after a row ID is reused. */
internal object VideoHistory {
    enum class Group(val label:String,internal val clause:String){
        ALL("All","state!='dismissed'"),
        QUEUED("Queued","state IN ('queued','publication_pending','cloud_pending')"),
        WORKER("Worker records","state='running'"),
        FAILED("Errors","state='error'"),
        HELD("Held","state IN ('full_only_hold','retry_wait')"),
        PAUSED("Paused","state='paused'"),
        SAVED("Saved receipts","state='done'")
    }
    data class Anchor(val ceiling:Long,val edge:Long,val newer:Boolean){
        init{require(edge>0&&edge<=ceiling)}
        fun encode(group:Group)="${group.name}:$ceiling:$edge:${if(newer)1 else 0}"
        companion object{
            fun decode(group:Group,value:String):Anchor?{
                val parts=value.split(':',limit=4)
                if(parts.size!=4||parts[0]!=group.name||parts[3] !in setOf("0","1"))return null
                val ceiling=parts[1].toLongOrNull()?:return null
                val edge=parts[2].toLongOrNull()?:return null
                return if(edge>0&&edge<=ceiling)Anchor(ceiling,edge,parts[3]=="1")else null
            }
        }
    }
    data class Page(val rows:List<Video>,val previous:Anchor?,val next:Anchor?)

    private const val SELECT="SELECT id,url,title,state,progress,saved_uri,error,watch_id,updated,lease FROM videos WHERE "
    private const val WINDOW=20
    private fun Cursor.video()=Video(getLong(0),getString(1),getString(2),getString(3),getInt(4),
        getString(5),getString(6),getLong(7),getLong(8),getLong(9))

    fun same(a:Video,b:Video)=a.id==b.id&&a.lease==b.lease&&a.url==b.url&&a.status==b.status&&
        a.watchId==b.watchId&&a.savedUri==b.savedUri&&a.title==b.title&&a.error==b.error

    fun reopen(db:VideoDb,shown:Video):Video{
        val current=db.readableDatabase.rawQuery(SELECT+"id=? AND state!='dismissed'",arrayOf(shown.id.toString()))
            .use{cursor->check(cursor.moveToFirst());cursor.video()}
        check(same(current,shown)&&!ProviderRetirement.isRetired(current.url))
        return current
    }

    /** A Gallery article can reference one separately completed VideoFlow
     * acquisition. Its address is used only as a database key, never fetched. */
    fun completedArticle(db:VideoDb,url:String):Video?{
        val normalized=WebDiscovery.normalize(url)?:return null
        if(ProviderRetirement.isRetired(normalized))return null
        return db.readableDatabase.rawQuery(SELECT+"url=? AND state='done' AND saved_uri IS NOT NULL LIMIT 2",
            arrayOf(normalized)).use{cursor->
            if(!cursor.moveToFirst())null else cursor.video().takeUnless{cursor.moveToNext()}
        }
    }

    fun page(db:VideoDb,group:Group,after:Anchor?,hidden:Set<String>):Page{
        val handle=db.readableDatabase
        val ceiling=after?.ceiling?:handle.compileStatement("SELECT coalesce(max(id),0) FROM videos")
            .use{it.simpleQueryForLong()}
        val newer=after?.newer==true
        val values=mutableListOf<Video>()
        var edge=after?.edge
        // Pull another keyset slice if retired providers or hidden receipts
        // consume a whole window. None is ever re-enrolled or made actionable.
        while(values.size<=WINDOW){
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
            val args=mutableListOf(ceiling.toString())
            val sql=buildString{
                append(SELECT);append(group.clause);append(" AND id<=?")
                edge?.let{append(if(newer)" AND id>?" else " AND id<?");args.add(it.toString())}
                append(if(newer)" ORDER BY id ASC" else " ORDER BY id DESC")
                append(" LIMIT ");append(WINDOW+1)
            }
            var read=0
            handle.rawQuery(sql,args.toTypedArray()).use{cursor->
                while(cursor.moveToNext()&&values.size<=WINDOW){
                    val id=cursor.getLong(0)
                    edge=id;read++
                    if(ProviderRetirement.isRetired(cursor.getString(1)))continue
                    if("video:$id" in hidden&&cursor.getString(3) !in setOf("running","queued","cloud_pending","publication_pending"))continue
                    values+=cursor.video()
                }
            }
            if(read<=WINDOW)break
        }
        val rows=values.take(WINDOW).let{if(newer)it.asReversed() else it}
        val previous=if(after==null||newer&&values.size<=WINDOW)null else
            rows.firstOrNull()?.let{Anchor(ceiling,it.id,true)}
        val next=if(!newer&&values.size<=WINDOW)null else
            rows.lastOrNull()?.let{Anchor(ceiling,it.id,false)}
        return Page(rows,previous,next)
    }
}
