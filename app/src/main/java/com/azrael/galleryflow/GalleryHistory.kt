package com.azrael.galleryflow

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.security.MessageDigest
import java.util.UUID

/**
 * A branch belongs to one registered gallery source (4KHD has two). All
 * branches share the source's acquisition identities, but not their cursors.
 * Stage the observed page, its items and its successor in one write. Old
 * enumeration offsets remain historical metadata, never evidence of coverage.
 */
internal class GalleryHistory(
    private val owner:GalleryDb,
    private val entity:EntityRecord,
    adapter:PagedGallerySource,
    private val current:()->Boolean
) {
    data class Branch(
        val root:String,val revision:String,val address:String?,val blocked:Boolean,
        val liveCursor:String?,val repair:Boolean,val head:String?,val serviced:Long
    )
    data class Work(val ordinal:Long,val gallery:GalleryRef)

    private val roots=adapter.listingRoots(GalleryRequestScope.saved(entity))
    private val scope=identity(listOf(entity.source.wireName,entity.entityId,
        entity.canonicalUrl,entity.kind)+roots)
    private val db get()=owner.writableDatabase

    init {
        require(roots.isNotEmpty()&&roots.distinct().size==roots.size&&
            roots.all{GalleryListing.retainable(it)}){"This gallery registration needs a stable publisher address"}
        write{
            for((ordinal,root) in roots.withIndex()){
                db.insertWithOnConflict("native_gallery_history",null,ContentValues().apply{
                    put("scope",scope);put("root",root);put("page",root)
                    put("revision",UUID.randomUUID().toString())
                    // The old single live cursor came from the first feed.
                    // A sibling feed must establish its own baseline.
                    if(ordinal==0)put("live",entity.liveCursor)
                },SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
    }

    /** No network requests, waiting or pause loops inside a transaction. */
    private inline fun <T> write(block:()->T):T{
        val handle=db
        handle.beginTransactionNonExclusive()
        try{
            check(current()){"The gallery command is no longer current"}
            val result=block()
            check(current()){"The gallery command changed during publication"}
            handle.setTransactionSuccessful()
            return result
        }finally{handle.endTransaction()}
    }

    fun branches():List<Branch> = db.rawQuery(
        "SELECT root,revision,page,blocked,live,repair,head,serviced FROM native_gallery_history WHERE scope=?",
        arrayOf(scope)).use{rows->
        val byRoot=hashMapOf<String,Branch>()
        while(rows.moveToNext()){
            val branch=Branch(rows.getString(0),rows.getString(1),rows.getString(2),
                rows.getInt(3)!=0,rows.getString(4),rows.getInt(5)!=0,rows.getString(6),rows.getLong(7))
            byRoot[branch.root]=branch
        }
        roots.map{checkNotNull(byRoot[it]){"Missing gallery history branch"}}
    }

    private fun replace(old:Branch,values:ContentValues){
        values.put("revision",UUID.randomUUID().toString())
        check(db.update("native_gallery_history",values,"scope=? AND root=? AND revision=?",
            arrayOf(scope,old.root,old.revision))==1){"Gallery history changed. Reopen its saved checkpoint."}
    }

    private fun visit(branch:Branch,address:String):String =
        identity(listOf(branch.root,GalleryListing.pageIdentity(address)))

    private fun seen(branch:Branch,address:String):Boolean = db.rawQuery(
        "SELECT 1 FROM native_gallery_visits WHERE scope=? AND root=? AND address=?",
        arrayOf(scope,branch.root,visit(branch,address))).use{it.moveToFirst()}

    /** Rows from a blocked page can be acquired. Only a verified,
     * nonrepeating successor (or a proved final page) consumes the cursor. */
    fun stage(branch:Branch,page:GalleryListingPage):Boolean=write{
        val address=checkNotNull(branch.address)
        require(page.rows.isNotEmpty()&&branch.root in roots)
        val digest=page.membership()
        val repeat=db.rawQuery("SELECT 1 FROM native_gallery_visits "+
            "WHERE scope=? AND root=? AND content=?",arrayOf(scope,branch.root,digest))
            .use{it.moveToFirst()}
        val blocked=page.blocked||(repeat&&!page.verifiedEnd)||seen(branch,address)||
            page.next?.let{seen(branch,it)||visit(branch,it)==visit(branch,address)}==true
        for((n,row) in page.rows.withIndex()){
            if(n%64==0)check(current()){"Gallery staging was cancelled"}
            require(row.source==entity.source&&row.entityStableId==entity.entityId)
            val inserted=db.insertWithOnConflict("native_gallery_work",null,ContentValues().apply{
                put("scope",scope);put("item",row.stableId);put("url",row.canonicalUrl)
                put("title",row.title);put("published",row.publishedAt)
            },SQLiteDatabase.CONFLICT_IGNORE)
            if(inserted<0)check(db.rawQuery("SELECT url FROM native_gallery_work WHERE scope=? AND item=?",
                arrayOf(scope,row.stableId)).use{it.moveToFirst()&&it.getString(0)==row.canonicalUrl}){
                "A saved gallery identity now points to a different publisher page"
            }
        }
        // A fresh cursor can return the exact prior page with an explicit
        // disabled Next. Close only this branch after the same URL checks
        // above; do not duplicate a visit or alter any retry obligation.
        if(!blocked&&!repeat){
            db.insertOrThrow("native_gallery_visits",null,ContentValues().apply{
                put("scope",scope);put("root",branch.root)
                put("address",visit(branch,address));put("content",digest)
            })
        }
        replace(branch,ContentValues().apply{
            put("blocked",if(blocked)1 else 0)
            if(!blocked)put("page",page.next)
            if(address==branch.root)put("head",page.rows.first().stableId)
            put("serviced",System.currentTimeMillis())
        })
        !blocked
    }

    fun pending(limit:Int):List<Work> {
        require(limit in 1..GalleryBackfillBudget.NEW_GALLERIES_PER_PASS)
        return db.rawQuery("SELECT ordinal,item,url,title,published FROM native_gallery_work "+
            "WHERE scope=? AND handled=0 ORDER BY ordinal LIMIT ?",arrayOf(scope,limit.toString())).use{rows->
            buildList{
                while(rows.moveToNext())add(Work(rows.getLong(0),GalleryRef(entity.source,
                    rows.getString(1),entity.entityId,rows.getString(2),rows.getString(3),rows.getString(4))))
            }
        }
    }

    fun due(work:Work):Boolean = db.rawQuery(
        "SELECT 1 FROM native_gallery_work WHERE scope=? AND ordinal=? AND item=? AND url=? AND handled=0",
        arrayOf(scope,work.ordinal.toString(),work.gallery.stableId,work.gallery.canonicalUrl)
    ).use{it.moveToFirst()}

    /** Transfer receipts and retry obligations stay in the original owner
     * tables. Never let a crash move a failed item past both queues. */
    fun acknowledge(work:Work,completed:Boolean,error:String?=null)=write{
        if(error!=null)owner.queueRetry(work.gallery,error)
        if(completed)owner.clearRetry(work.gallery)
        else check(owner.ownsRetry(work.gallery)){"Missing retry receipt for this gallery"}
        check(db.update("native_gallery_work",ContentValues().apply{
            put("handled",1);putNull("title");putNull("published")
        },"scope=? AND ordinal=? AND item=? AND url=? AND handled=0",
            arrayOf(scope,work.ordinal.toString(),work.gallery.stableId,work.gallery.canonicalUrl))==1){
            "The queued gallery changed before it was acknowledged"
        }
    }

    /** If a feed loses its old live boundary, the next authorized backfill
     * must check it from the head. A known album stays deduplicated. */
    fun lostBoundary(branch:Branch):Unit=write{
        if(!branch.repair){
            db.delete("native_gallery_visits","scope=? AND root=?",arrayOf(scope,branch.root))
            replace(branch,ContentValues().apply{
                put("repair",1);put("page",branch.root);put("blocked",0);putNull("head")
            })
        }
    }

    fun saveLive(branch:Branch,newest:String):Unit=write{
        require(newest.isNotBlank())
        replace(branch,ContentValues().apply{put("live",newest);put("repair",0)})
        if(branch.root==roots.first())owner.setLiveCursor(entity.source,entity.entityId,newest)
    }

    /** Commit only the head actually witnessed by a fully drained sweep.
     * A normal historical scan does not change an independent Live cursor. */
    fun finish()=write{
        val state=branches()
        check(state.all{it.address==null&&!it.blocked&&it.head!=null}&&pending(1).isEmpty()&&
            owner.retryCount(entity.source,entity.entityId)==0){"History still contains pending galleries"}
        for(branch in state.filter{it.repair})saveLive(branch,requireNotNull(branch.head))
    }

    companion object {
        internal fun identity(parts:List<String>):String{
            val hash=MessageDigest.getInstance("SHA-256")
            for(value in parts){
                val bytes=value.toByteArray(Charsets.UTF_8)
                hash.update((bytes.size.toString()+":").toByteArray(Charsets.US_ASCII))
                hash.update(bytes)
            }
            return hash.digest().joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
        }

        fun create(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE IF NOT EXISTS native_gallery_history(
                scope TEXT NOT NULL,root TEXT NOT NULL,revision TEXT NOT NULL,page TEXT,
                blocked INTEGER NOT NULL DEFAULT 0,head TEXT,live TEXT,
                repair INTEGER NOT NULL DEFAULT 0,serviced INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(scope,root))""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS native_gallery_visits(
                scope TEXT NOT NULL,root TEXT NOT NULL,address TEXT NOT NULL,content TEXT NOT NULL,
                PRIMARY KEY(scope,root,address),UNIQUE(scope,root,content))""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS native_gallery_work(
                ordinal INTEGER PRIMARY KEY,scope TEXT NOT NULL,item TEXT NOT NULL,
                url TEXT NOT NULL,title TEXT,published TEXT,handled INTEGER NOT NULL DEFAULT 0,
                UNIQUE(scope,item))""")
            db.execSQL("CREATE INDEX IF NOT EXISTS native_gallery_due ON native_gallery_work(scope,handled,ordinal)")
        }
    }
}
