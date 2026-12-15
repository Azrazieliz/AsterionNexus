package com.ailm.android.runtime

import android.content.Context
import java.util.UUID

/** Disposable fixture for a separately authorized Android run. No actual
 * owner catalogue, registered originals or online source is opened. */
object FusionCollectionPickerFixture {
    fun verify(context:Context){
        val name="picker-fixture-"+UUID.randomUUID()+".sqlite"
        try{
            LocalDatabase(context,name).use{database->
                val store=FusionSmartCollections(database)
                val db=database.writableDatabase
                db.beginTransactionNonExclusive()
                try{
                    repeat(205){store.create("Earlier $it",FusionSmartCollections.Rule("manual_rating","",70))}
                    repeat(83){store.create(if(it%2==0)"Ｔｅｓｔ" else "test",null)}
                    repeat(65){i->
                        db.execSQL("INSERT INTO fusion_artists(artist_id,display_name,aliases_json,created_at_ms,updated_at_ms) VALUES(?,?,?,1,1)",
                            arrayOf("id$i","Matching","[\"Alias %_ Ａ\"]"))
                    }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                val first=store.definitionPage("test",manualOnly=true)
                val second=store.definitionPage("test",first.rows.last(),manualOnly=true)
                val tail=store.definitionPage("test",second.rows.last(),manualOnly=true)
                check(!first.previous&&first.next&&second.previous&&second.next&&!tail.next)
                check((first.rows+second.rows+tail.rows).map{it.id}.distinct().size==83)
                check(store.definitionPage("test",second.rows.first(),true,manualOnly=true).rows==first.rows)
                check(store.manualPage().rows.size==40)
                val a=store.optionPage("artist","%_ a")
                val b=store.optionPage("artist","%_ a",a.rows.last())
                val c=store.optionPage("artist","%_ a",b.rows.last())
                check((a.rows+b.rows+c.rows).map{it.id}.distinct().size==65)
                val chosen=c.rows.last()
                db.execSQL("UPDATE fusion_artists SET display_name='Changed' WHERE artist_id=?",arrayOf(chosen.id))
                check(runCatching{store.create("Stale",FusionSmartCollections.Rule("artist",chosen.id),chosen)}.isFailure)
                check(store.definitionPage("Stale").rows.isEmpty())
            }
        }finally{context.deleteDatabase(name)}
    }
}
