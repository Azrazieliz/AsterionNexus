package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.UUID

/** Actual Android SQLite migration and UI-page data, isolated from owner data. */
internal object SearchEvidenceSimulation {
    private class IsolatedContext(base:Context):ContextWrapper(base){
        private val root=File(base.cacheDir,"search-evidence-"+UUID.randomUUID()).apply{check(mkdirs())}
        override fun getApplicationContext():Context=this
        override fun getDatabasePath(name:String):File=File(root,name)
        override fun openOrCreateDatabase(name:String,mode:Int,factory:SQLiteDatabase.CursorFactory?):SQLiteDatabase=
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name),factory)
        override fun openOrCreateDatabase(name:String,mode:Int,factory:SQLiteDatabase.CursorFactory?,errorHandler:DatabaseErrorHandler?):SQLiteDatabase=
            SQLiteDatabase.openDatabase(getDatabasePath(name).absolutePath,factory,SQLiteDatabase.CREATE_IF_NECESSARY,errorHandler)
        fun dispose(){check(root.deleteRecursively())}
    }

    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        val context=IsolatedContext(instrumentation.targetContext)
        try{
            val media="https://example.org/items/one"
            val another="https://example.org/items/two"
            val profileA="https://example.org/creators/one"
            val profileB="https://example.org/creators/two"
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("asterion_search_results.sqlite"),null).use{db->
                db.execSQL("""CREATE TABLE results(query TEXT NOT NULL,url_key TEXT NOT NULL,url TEXT NOT NULL,title TEXT NOT NULL,
                    source TEXT NOT NULL,score INTEGER NOT NULL DEFAULT 0,queued INTEGER NOT NULL DEFAULT 0,
                    checked_at INTEGER NOT NULL,thumbnail TEXT,PRIMARY KEY(query,url_key))""")
                db.execSQL("CREATE INDEX search_recent ON results(checked_at DESC)")
                db.execSQL("INSERT INTO results VALUES(?,?,?,?,?,?,?,?,?)",arrayOf("Tina",media,media,"Original evidence",
                    "Verified profile: "+profileA,350,0,1L,"https://example.org/preview.png"))
                db.execSQL("INSERT INTO results VALUES(?,?,?,?,?,?,?,?,?)",arrayOf("tina",media,media,"Title candidate",
                    "Name match",100,1,2L,null))
                db.execSQL("INSERT INTO results VALUES(?,?,?,?,?,?,?,?,?)",arrayOf("tina",another,another,"Other item",
                    "Name match",100,0,3L,null))
                db.version=2
            }
            SearchResultsDb(context).use{db->
                check(db.countForQuery(" TINA ")==2)
                check(db.wasQueued("TINA",media))
                val first=db.listForQuery("tina",1).single()
                check(first.title=="Original evidence"&&first.queued)
                check(db.countVerifiedProfile("tina",profileA)==1)
                check(db.countVerifiedProfile("tina",profileB)==0)
                check(db.save("TINA",listOf(RankedHit("New title",media,"Name match",score=400)))==0)
                check(db.listVerifiedProfile("tina",profileA).single().title=="Original evidence")
                db.save("tina",listOf(RankedHit("Second profile evidence",media,"Verified profile: "+profileB,score=350)))
                check(db.countForQuery("Tina")==2)
                check(db.listVerifiedProfile("TINA",profileA).single().title=="Original evidence")
                check(db.listVerifiedProfile("TINA",profileB).single().title=="Second profile evidence")
                db.markQueued("TINA",another)
                check(db.wasQueued("tina",another))
                check(db.readableDatabase.rawQuery("SELECT COUNT(*) FROM results",null).use{it.moveToFirst();it.getInt(0)}==3)
            }
            NameWatchDb(context).use{db->
                check(db.add("Tina"))
                check(!db.add("tina"))
                check(db.add("Élodie"))
                check(!db.add("élodie"))
                check(db.list().size==2)
                val name="Jane Example"
                val source="https://www.pornhub.com/model/jane-example"
                check(db.add(name))
                val blank=db.list().first{it.name==name}
                val id=db.addVerified(name,source)
                val assigned=checkNotNull(db.row(id))
                check(id==blank.id && !db.current(blank,true) && !db.change(blank,null))
                check(!db.report(blank,"stale check") && db.current(assigned,true))
                check(assigned.live&&!assigned.history)
                check(db.page(0,1).liveSelected==1) // the whole directory, not just this UI page
                check(db.lanes(assigned,history=true))
                val history=checkNotNull(db.row(id))
                check(history.history&&!db.lanes(assigned,live=false))
                val continuation=source+"?after=group2"
                check(db.historyStep(history,continuation,"page-1",null))
                check(!db.historyStep(history,null,"stale",null))
                val pageTwo=checkNotNull(db.row(id))
                check(pageTwo.cursor==continuation&&pageTwo.pages==1L)
                check(db.report(pageTwo,null))
                check(checkNotNull(db.row(id)).cursor==continuation)
                check(!db.historyStep(pageTwo,null,"page-1",null))
                check(checkNotNull(db.row(id)).historyError!=null)
                check(db.change(pageTwo,false) && !db.current(assigned,true))
                check(!db.historyStep(pageTwo,null,"page-2",null))
                check(checkNotNull(db.row(id)).cursor==continuation)
                check(!db.report(assigned,"stale check") && !db.change(assigned,null))
                check(db.page(999,2).rows.size==1)
                // Rows predate normalized insertion checks. Present one exact
                // source identity without rewriting any of the physical rows.
                db.writableDatabase.execSQL("INSERT INTO name_watches(name) VALUES('tina'),('élodie')")
                check(db.add("Tina","https://www.pornhub.com/model/tina"))
                val directory=db.page(0,12)
                check(directory.total==4 && directory.active==3 && directory.variants.size==2)
                check(directory.liveSelected==0) // saved manual rows + one paused profile
                check(db.list().size==6 && db.activeIds().size==3)
                val tina=directory.rows.single{it.name=="Tina" && it.source.isEmpty()}
                val spellings=db.spellings(tina)
                check(spellings.map{it.name}==listOf("Tina","tina"))
                check(db.pageFor(spellings.last(),1)==db.pageFor(tina,1))
                check(db.change(tina,false) && db.current(spellings.last(),true))
                check(db.list().size==6 && db.page(0).total==4)
                SearchResultsDb(context).use{results->
                    val address="https://www.pornhub.com/view_video.php?viewkey=ph"
                    val ignored=(1..30).map{RankedHit("Jane with another Example",address+it,"Name match",score=500)}
                    val valid=(31..33).map{RankedHit("Jane Example recording "+it,address+it,"Name match",score=200-it)}
                    results.save(name,ignored+valid+listOf(
                        RankedHit("Separate original",address+34,"Verified profile: "+source,score=350),
                        RankedHit("Jane Example other source",address+35,
                            "Verified profile: https://watchporn.to/models/jane-example/",score=350)))
                    val one=results.creatorPage(assigned,false,0,2)
                    val two=results.creatorPage(assigned,false,1,2)
                    check(one.more && !two.more && (one.hits+two.hits).map{it.url}==valid.map{it.url})
                    check(results.creatorPage(assigned,true,0,2).hits.single().url==address+34)
                    check(results.creatorPage(blank,true,0,2).hits.isEmpty())
                }
            }
            AppDb(context).use{db->
                for(i in 1..45)db.addArtist((1000+i).toString(),"Fixture artist "+i.toString().padStart(3,'0'))
                val first=db.readArtistPage(0)
                val second=db.readArtistPage(1)
                val last=db.readArtistPage(999)
                check(first.total==45&&first.rows.size==20&&first.page==0)
                check(second.rows.size==20&&second.page==1)
                check(last.rows.size==5&&last.page==2)
                check((first.rows+second.rows+last.rows).map{it.userId}.distinct().size==45)
                check(first.selected==second.selected&&second.selected==last.selected)
            }
            status("SEARCH_EVIDENCE_AND_ARTIST_PAGING_OK")
        }finally{context.dispose()}
    }
}
