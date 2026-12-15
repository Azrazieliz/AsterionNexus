package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase

internal object NexusTranslationLocationFixture {
    fun checkAliases(context:Context){
        // Use the upgrade callback only on this private in-memory fixture,
        // never the application's actual translation database.
        SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE jobs(sha TEXT PRIMARY KEY,model TEXT,next INTEGER,run_token TEXT)")
            db.execSQL("INSERT INTO jobs VALUES('x','model',9,'worker')")
            NexusTranslationQueue.DB(context).use{helper->helper.onUpgrade(db,14,15)}
            db.rawQuery("SELECT source_location,next,run_token,model FROM jobs WHERE sha='x'",null).use{
                check(it.moveToFirst() && it.isNull(0) && it.getInt(1)==9 &&
                    it.getString(2)=="worker" && it.getString(3)=="model")
            }
            check(runCatching{db.execSQL("UPDATE jobs SET source_location=0")}.isFailure)
            db.beginTransactionNonExclusive()
            try{
                val issued=NexusTranslationQueue.Locations(2,7)
                NexusTranslationQueue.retainLocations(db,"x","rev","draft",issued)
                NexusTranslationQueue.retainLocations(db,"x","rev","draft",issued)
                check(runCatching{NexusTranslationQueue.retainLocations(db,"x","rev","draft",issued.copy(source=1))}.isFailure)
                check(NexusTranslationQueue.locations(db,"x","rev","draft")==issued)
                check(NexusTranslationQueue.locations(db,"x","older","draft")==null)
            }finally{db.endTransaction()}
            check(NexusTranslationQueue.locations(db,"x","rev","draft")==null)
            db.execSQL("CREATE TABLE locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT)")
            db.execSQL("INSERT INTO locations VALUES(1,'x','Earlier'),(2,'x','Chosen'),(3,'y','Legacy')")
            val rows=listOf("x" to 2L,"y" to 0L)
            fun find(query:String)=NexusTranslationBrowser.sourceTitles(db,rows,query)
            check(find("")==mapOf("x" to (2L to "Chosen"),"y" to (3L to "Legacy")))
            check(find("Earlier").isEmpty())
            check(find("chosen")["x"]==(2L to "Chosen"))
            db.execSQL("DELETE FROM locations WHERE id=2")
            check("x" !in find(""))
            db.execSQL("INSERT INTO locations VALUES(2,'z','Chosen')")
            check("x" !in find("Chosen"))
        }
    }
}
