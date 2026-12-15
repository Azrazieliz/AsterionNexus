package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import com.asterion.nexus.NexusOriginalStore
import com.asterion.nexus.NexusRegistry
import android.database.sqlite.SQLiteDatabase
import com.asterion.videoflow.VideoDb

/**
 * The video worker, upload worker and scheduler need the same revocation
 * decision even when they run in different processes. Never infer a user
 * selection from watch_id=0; that is how a creator scan used to outlive
 * Unfollow. An explicit file action remains a separate user selection.
 *
 * Keep grants in the video queue's existing database so that retiring
 * one can also fence its running video leases in the same transaction.
 * Unfollow is terminal: enrolling the same address again gives it new IDs.
 */
internal object CreatorTransferGrant {
    private const val PREFIX="archive:"
    internal const val LIVE="live"
    internal const val HISTORY="history"
    private const val MANUAL="manual"
    enum class State { ACTIVE, PAUSED, RETIRED }

    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE creator_transfer_grants(
            id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL,
            mode TEXT NOT NULL, ticket TEXT NOT NULL,
            enabled INTEGER NOT NULL DEFAULT 1, retired INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE UNIQUE INDEX creator_current_grant ON creator_transfer_grants(owner,mode,ticket)
            WHERE retired=0""")
        db.execSQL("CREATE INDEX creator_queue_owner ON videos(request_origin,state)")
    }

    fun installRoutes(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE creator_attachment_routes(
            origin_key TEXT PRIMARY KEY, grant_id INTEGER NOT NULL)""")
    }
    private fun grant(videos:VideoDb,key:String):Long?=videos.readableDatabase.rawQuery(
        "SELECT grant_id FROM creator_attachment_routes WHERE origin_key=?",arrayOf(key)).use{
            if(it.moveToFirst())it.getLong(0)else null
        }

    /** This claim precedes any Registry commit. A crash between verified
     * storage and outbox/queue recovery cannot turn it into a global grant. */
    fun bind(videos:VideoDb,value:String,creator:ArchiveCreator,source:String){
        val key=NexusOriginalStore.sourceKey(source)
        val holder=checkNotNull(id(value))
        val db=videos.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            check(state(videos,value,creator)==State.ACTIVE)
            db.insertWithOnConflict("creator_attachment_routes",null,ContentValues().apply{
                put("origin_key",key);put("grant_id",holder)
            },SQLiteDatabase.CONFLICT_IGNORE)
            check(grant(videos,key)==holder)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    /** Resolve once per NDU job, then recheck the live decision at every
     * transfer checkpoint. Identical bytes in a different category, name,
     * account or folder are not a matching publication obligation. */
    fun publicationOwner(app:Context,videos:VideoDb,job:NduCloudQueue.Job):String?{
        if(job.category !in setOf("images","kyora","books","comics","assets","audio","games"))return null
        val sha=job.uri.removePrefix("content://"+app.packageName+".library/original/")
        if(sha.length!=64||sha.any{it !in 'a'..'f'&&it !in '0'..'9'})return null
        var blocked:String?=null
        val active=NexusRegistry(app).firstGalleryOwner(sha,job.category,job.accountScope,job.name){route->
            if(route.destination!=job.destination&&
                NduCloudQueue.publicationObligation(job.name,route.destination,null)!=job.obligationKey)null
            else grant(videos,route.originKey)?.let{n->
                val value=origin(n)
                if(videos.allowed(value))value else{blocked=value;null}
            }
        }
        return active?:blocked
    }

    fun origin(id:Long):String{
        require(id>0L)
        return (PREFIX+id.toString(36)).also{check(it.length<=24)}
    }
    fun bound(value:String)=value.startsWith(PREFIX)||value=="archive"
    fun id(value:String):Long?{
        if(!value.startsWith(PREFIX)||value.length>24)return null
        val n=value.substring(PREFIX.length).toLongOrNull(36)?:return null
        return n.takeIf{it>0L&&origin(it)==value}
    }
    private fun key(creator:ArchiveCreator)=SiteControls.registrationKey(creator.url).also{
        require(it.isNotBlank()&&CreatorArchives.parseCreatorUrl(creator.url)?.url==creator.url)
    }
    private fun mode(history:Boolean)=if(history)HISTORY else LIVE

    /** Only the generation-checked scheduler can issue after membership and
     * lane consent. Rechecking an old page can never re-enable a pause. */
    fun issue(videos:VideoDb,creator:ArchiveCreator,history:Boolean,ticket:String?):String{
        val db=videos.writableDatabase
        val owner=key(creator)
        val lane=if(ticket==null)mode(history)else MANUAL
        if(ticket!=null)require(java.util.UUID.fromString(ticket).toString()==ticket)
        val selected=ticket.orEmpty()
        db.beginTransactionNonExclusive()
        try{
            val previous=db.rawQuery("""SELECT id,enabled FROM creator_transfer_grants
                WHERE owner=? AND mode=? AND ticket=? AND retired=0""",arrayOf(owner,lane,selected)).use{c->
                if(!c.moveToFirst())null else{
                    check(c.getInt(1)==1){"This creator source is paused"}
                    c.getLong(0)
                }
            }
            val n=previous?:db.insertOrThrow("creator_transfer_grants",null,ContentValues().apply{
                put("owner",owner);put("mode",lane);put("ticket",selected)
            })
            val result=origin(n)
            db.setTransactionSuccessful()
            return result
        }finally{db.endTransaction()}
    }

    fun state(videos:VideoDb,value:String,creator:ArchiveCreator?=null):State{
        val n=id(value)?:return State.RETIRED
        return videos.readableDatabase.rawQuery(
            "SELECT owner,enabled,retired FROM creator_transfer_grants WHERE id=?",arrayOf(n.toString())).use{c->
            when{
                !c.moveToFirst()||c.getInt(2)!=0->State.RETIRED
                creator!=null&&key(creator)!=c.getString(0)->State.RETIRED
                c.getInt(1)!=1->State.PAUSED
                else->State.ACTIVE
            }
        }
    }

    fun set(videos:VideoDb,creator:ArchiveCreator,history:Boolean,enabled:Boolean)=
        change(videos,creator,mode(history),"",enabled)
    fun stop(videos:VideoDb,creator:ArchiveCreator,ticket:String)=
        change(videos,creator,MANUAL,ticket,null)
    fun retire(videos:VideoDb,creator:ArchiveCreator)=change(videos,creator,null,null,null)

    private fun change(videos:VideoDb,creator:ArchiveCreator,mode:String?,ticket:String?,enabled:Boolean?):Boolean{
        val sql=videos.writableDatabase
        val args=if(mode==null)arrayOf(key(creator))else arrayOf(key(creator),mode,requireNotNull(ticket))
        val where="owner=? AND retired=0"+if(mode==null)"" else " AND mode=? AND ticket=?"
        var cursor=0L
        sql.beginTransactionNonExclusive()
        try{
            while(true){
                val group=sql.rawQuery("SELECT id FROM creator_transfer_grants WHERE "+where+
                    " AND id>? ORDER BY id LIMIT 64",args+cursor.toString()).use{c->
                    buildList{while(c.moveToNext())add(c.getLong(0))}
                }
                if(group.isEmpty())break
                val row=ContentValues().apply{
                    put("enabled",if(enabled==true)1 else 0)
                    if(enabled==null)put("retired",1)
                }
                for(n in group){
                    check(sql.update("creator_transfer_grants",row,"id=? AND retired=0",arrayOf(n.toString()))==1)
                    videos.reconcileOrigin(origin(n))
                }
                cursor=group.last()
            }
            sql.setTransactionSuccessful()
            return cursor!=0L
        }finally{sql.endTransaction()}
    }
}
