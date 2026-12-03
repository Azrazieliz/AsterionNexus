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
