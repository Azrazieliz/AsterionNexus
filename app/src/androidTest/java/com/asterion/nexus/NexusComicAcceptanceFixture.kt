package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase

/** In-memory review transitions. A signed subset or all-zero draft cannot
 * meet the edition criterion, even if it is a valid archive. */
internal object NexusComicAcceptanceFixture {
    fun checkCoverage(){
        SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE jobs(sha TEXT,language TEXT,output TEXT,model TEXT,state TEXT,next INTEGER,total INTEGER)")
            db.execSQL("""CREATE TABLE comic_review_events(id INTEGER PRIMARY KEY,region_key TEXT,decision TEXT,
                draft_sha TEXT,page INTEGER,source_sha TEXT,revision TEXT)""")
            NexusComicAcceptance.install(db)
            NexusComicPageIndex.install(db)
            val source="a".repeat(64);val draft="b".repeat(64)
            val revision="en:lore-v1:terms:comic-page-dialogue-v7:review:selection"
            val summary=NexusComicArchiveReport.Summary(source,revision,2,1,0)
            val page=NexusComicArchiveReport.Page(0,100,300,"0".repeat(64),"1".repeat(64))
            val second="2".repeat(64)
            val entry=NexusComicReviewPolicy.Entry("label","はい","Yes.","",
                NexusComicReviewPolicy.Bounds(20,40,40,80),true,true,14,97L,"dialogue")
            val chain=NexusComicAcceptance.Sequence().apply{add(0,page.receipt);add(1,second)}.finish()
            db.execSQL("INSERT INTO comic_page_sets VALUES(?,?,?,2,1,0,?)",arrayOf(draft,source,revision,chain))
            db.execSQL("INSERT INTO comic_page_members VALUES(?,0,100,300,?,?)",arrayOf(draft,page.image,page.receipt))
            val first=checkNotNull(NexusComicPageIndex.selected(db,draft,0))
            check(first.report==summary && first.row==page && first.chain==chain)
            check(NexusComicPageIndex.selected(db,draft,1)==null)
            check(NexusComicPageIndex.selected(db,source,0)==null)
            val scope=NexusComicAcceptance.Scope(draft,4L,8L,summary,page,"ja",chain,listOf(entry),true)
            fun status()=NexusComicAcceptance.status(db,scope,"terms")
            db.execSQL("INSERT INTO jobs VALUES(?,'ja',?,?,'draft_verified',2,2)",arrayOf(source,draft,revision))
            check(!status().canSign)
            db.execSQL("INSERT INTO comic_review_events VALUES(1,'label','reviewed',?,0,?,?)",arrayOf(draft,source,revision))
            check(status().canSign && !status().canAccept)
            fun sign(index:Int,receipt:String,letters:Int,kind:String="signed"){
                db.execSQL("""INSERT INTO comic_acceptance(source_sha,draft_sha,revision,page,kind,proof,letters,
                    source_location,draft_location,region_epoch,recorded) VALUES(?,?,?,?,?,?,?,4,8,1,9)""",
                    arrayOf(source,draft,revision,index,kind,receipt,letters))
            }
            sign(0,page.receipt,1)
            check(!status().canAccept && status().missing==1)
            sign(1,second,0)
            check(status().canAccept)
            check(!NexusComicAcceptance.status(db,scope,"new terms").canAccept)
            check(!NexusComicAcceptance.status(db,scope.copy(sequence="different"),"terms").canAccept)
            check(!NexusComicAcceptance.status(db,scope.copy(book=summary.copy(replaced=0)),"terms").canAccept)
            check(!NexusComicAcceptance.status(db,scope.copy(book=summary.copy(unresolved=1)),"terms").canAccept)
            check(!NexusComicAcceptance.status(db,scope.copy(originalLocation=10L),"terms").canAccept)
            sign(-1,chain,1,"accepted")
            check(status().accepted)
            db.beginTransaction()
            try{
                NexusComicAcceptance.invalidate(db,draft,0)
                check(!status().accepted && !status().canAccept)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            check(status().count==1 && status().missing==0)
        }
    }
}
