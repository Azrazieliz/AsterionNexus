package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.security.MessageDigest

/** Owner acceptance of the visible English lettering of an exact immutable
 * edition. This is not an OCR benchmark, an inference qualification or a
 * change to the technical draft_verified receipt. */
internal object NexusComicAcceptance {
    fun install(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE comic_acceptance(
            id INTEGER PRIMARY KEY AUTOINCREMENT,source_sha TEXT NOT NULL,draft_sha TEXT NOT NULL,
            revision TEXT NOT NULL,page INTEGER NOT NULL,kind TEXT NOT NULL,proof TEXT NOT NULL,
            letters INTEGER NOT NULL,source_location INTEGER NOT NULL,draft_location INTEGER NOT NULL,
            region_epoch INTEGER NOT NULL,recorded INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX comic_acceptance_page ON comic_acceptance(draft_sha,page,id)")
        db.execSQL("CREATE INDEX comic_acceptance_epoch ON comic_acceptance(draft_sha,id)")
    }
    class Sequence {
        private val digest=MessageDigest.getInstance("SHA-256")
        fun add(number:Int,proof:String){
            digest.update("$number:$proof\n".toByteArray(Charsets.UTF_8))
        }
        fun finish()=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    data class Scope(val draft:String,val originalLocation:Long,val draftLocation:Long,
        val book:NexusComicArchiveReport.Summary,val page:NexusComicArchiveReport.Page,
        val language:String,val sequence:String,val entries:List<NexusComicReviewPolicy.Entry>,
        val visual:Boolean) {
        val source get()=book.source
        val revision get()=book.revision
    }
    data class Status(val decisionEpoch:Long,val regionEpoch:Long,val current:Boolean,
        val pageSigned:Boolean,val accepted:Boolean,val count:Int,val missing:Int?,
        val pageBlock:String?,val volumeBlock:String?) {
        val canSign get()=current && !pageSigned && pageBlock==null
        val canAccept get()=current && !accepted && volumeBlock==null
    }
    enum class Action { SIGN_PAGE,OPEN_PAGE,ACCEPT,REOPEN }

    private fun latest(db:SQLiteDatabase,draft:String,page:Int)=db.rawQuery(
        "SELECT kind FROM comic_acceptance WHERE draft_sha=? AND page=? ORDER BY id DESC LIMIT 1",
        arrayOf(draft,page.toString())).use{if(it.moveToFirst())it.getString(0) else null}
    fun accepted(db:SQLiteDatabase,draft:String)=latest(db,draft,-1)=="accepted"

    /** Preserve the earlier signature, but make its withdrawal durable in
     * the same transaction as a flag, abstention, wording or order change. */
    fun invalidate(db:SQLiteDatabase,draft:String,page:Int){
        check(db.inTransaction())
        for(at in listOf(page,-1).distinct()){
            if(latest(db,draft,at) !in setOf("accepted","signed"))continue
            db.execSQL("""INSERT INTO comic_acceptance(source_sha,draft_sha,revision,page,kind,proof,
                letters,source_location,draft_location,region_epoch,recorded)
                SELECT source_sha,draft_sha,revision,page,'reopened',proof,letters,
                       source_location,draft_location,region_epoch,?
                FROM comic_acceptance WHERE draft_sha=? AND page=? ORDER BY id DESC LIMIT 1""",
                arrayOf(System.currentTimeMillis(),draft,at))
        }
    }
    internal fun pageBlock(scope:Scope,reviewed:Set<String>):String? {
        val entries=scope.entries
        if(!scope.visual)return "Current lettering, page order and native pixel evidence are required."
        if(entries.any{!it.replaced || !it.editable || it.dialogueKey==null ||
            (it.fontPx?:0)<=0 || (it.changedPixels?:0)<=0L ||
            !NexusComicReviewPolicy.validWording(it.english)})return "Unresolved or unverified lettering remains."
        if(entries.distinctBy{it.key}.size!=entries.size)return "Ambiguous lettering regions remain."
        if(entries.any{it.key !in reviewed})return "Review the wording of each replaced region first."
        return null
    }
    internal fun status(db:SQLiteDatabase,s:Scope,policy:String):Status {
        val active=s.revision.contains(":lore-v1:$policy:comic-page-dialogue-v7:review:") &&
            db.rawQuery("""SELECT 1 FROM jobs WHERE sha=? AND output=? AND model=? AND language=?
                AND total=? AND next=total AND state='draft_verified'""",
                arrayOf(s.source,s.draft,s.revision,s.language,s.book.count.toString())).use{it.moveToFirst()}
        val epoch=db.rawQuery("SELECT coalesce(max(id),0) FROM comic_acceptance WHERE draft_sha=?",
            arrayOf(s.draft)).use{it.moveToFirst();it.getLong(0)}
        val reviewed=hashSetOf<String>()
        var lastRegion=0L
        db.rawQuery("""SELECT id,region_key,decision FROM comic_review_events WHERE draft_sha=?
            AND page=? AND source_sha=? AND revision=? ORDER BY id""",
            arrayOf(s.draft,s.page.number.toString(),s.source,s.revision)).use{rows->
            while(rows.moveToNext()){
                lastRegion=rows.getLong(0)
                if(rows.getString(2)=="reviewed")reviewed.add(rows.getString(1))
                else reviewed.remove(rows.getString(1))
            }
        }
        val block=pageBlock(s,reviewed)
        var count=0;var letters=0L;var next=0;var signed=false
        val chain=Sequence()
        db.rawQuery("""SELECT page,proof,letters,region_epoch FROM comic_acceptance
            WHERE id IN (SELECT max(id) FROM comic_acceptance
                         WHERE draft_sha=? AND page>=0 GROUP BY page)
              AND kind='signed' AND source_sha=? AND revision=?
              AND source_location=? AND draft_location=? ORDER BY page""",
            arrayOf(s.draft,s.source,s.revision,s.originalLocation.toString(),s.draftLocation.toString())).use{rows->
            while(rows.moveToNext()){
                val index=rows.getInt(0)
                require(index in 0 until s.book.count)
                if(index==s.page.number){
                    if(rows.getString(1)!=s.page.receipt || rows.getLong(3)!=lastRegion || block!=null)continue
                    signed=true
                }
                if(index==next)next++
                count++;letters+=rows.getLong(2)
                chain.add(index,rows.getString(1))
            }
        }
        val volumeBlock=when{
            s.book.replaced==0->"No verified replacement. Keep this edition as a review draft."
            s.book.unresolved>0->"Unresolved lettering remains in this volume."
            count!=s.book.count->"Check every page against the original."
            letters!=s.book.replaced.toLong() || chain.finish()!=s.sequence->"Page evidence differs from the volume."
            else->null
        }
        return Status(epoch,lastRegion,active,signed,accepted(db,s.draft),count,
            next.takeIf{it<s.book.count},block,volumeBlock)
    }
    private fun <T> access(app:Context,s:Scope,body:(SQLiteDatabase,Status)->T):T =
        NexusTranslationQueue.DB(app).use{helper->
            val policy=NexusLoreStore(app).snapshot(s.source).policy
            val db=helper.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                val result=body(db,status(db,s,policy))
                db.setTransactionSuccessful()
                result
            }finally{db.endTransaction()}
        }
    fun inspect(app:Context,s:Scope):Status=access(app,s){_,state->state}

    fun decide(app:Context,s:Scope,expected:Status,action:Action,stop:()->Boolean):Status {
        val registry=NexusRegistry(app)
        fun exact(location:Long,sha:String)=checkNotNull(registry.findLocation(location,sha)){"Restore the selected Library copy."}
        fun active(){if(stop() || Thread.currentThread().isInterrupted)throw InterruptedException()}
        active()
        if(action==Action.ACCEPT){
            check(expected.canAccept)
            NexusEditionReadback.verify(app,exact(s.originalLocation,s.source),stop)
            NexusEditionReadback.verify(app,exact(s.draftLocation,s.draft),stop)
        }
        active()
        return access(app,s){db,current->
            check(expected==current){"Review changed. Reopen this edition."}
            exact(s.originalLocation,s.source);exact(s.draftLocation,s.draft)
            check(registry.translationSourceMatches(s.draft,s.source,s.revision)){"The source link changed."}
            active()
            val page=s.page.number
            when(action){
                Action.OPEN_PAGE->{check(current.pageSigned);invalidate(db,s.draft,page)}
                Action.REOPEN->{check(current.accepted);invalidate(db,s.draft,-1)}
                else->{
                    val volume=action==Action.ACCEPT
                    check(if(volume)current.canAccept else current.canSign)
                    db.insertOrThrow("comic_acceptance",null,ContentValues().apply{
                        put("source_sha",s.source);put("draft_sha",s.draft);put("revision",s.revision)
                        put("page",if(volume)-1 else page);put("kind",if(volume)"accepted" else "signed")
                        put("proof",if(volume)s.sequence else s.page.receipt)
                        put("letters",if(volume)s.book.replaced else s.entries.size)
                        put("source_location",s.originalLocation);put("draft_location",s.draftLocation)
                        put("region_epoch",current.regionEpoch);put("recorded",System.currentTimeMillis())
                    })
                }
            }
            active()
            // Hold the same transaction until the result is read back.
            val updated=status(db,s,NexusLoreStore(app).snapshot(s.source).policy)
            check(when(action){
                Action.ACCEPT->updated.current && updated.accepted && updated.volumeBlock==null
                Action.REOPEN->!updated.accepted
                Action.SIGN_PAGE->updated.current && updated.pageSigned
                Action.OPEN_PAGE->!updated.pageSigned && !updated.accepted
            }){"The lettering check changed. Reopen the page."}
            updated
        }
    }
}
