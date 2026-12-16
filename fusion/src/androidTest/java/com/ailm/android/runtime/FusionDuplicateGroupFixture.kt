package com.ailm.android.runtime

import android.content.Context
import android.os.CancellationSignal
import androidx.core.database.sqlite.transaction
import java.util.UUID

/** Source fixture for a separately authorised Android run. */
object FusionDuplicateGroupFixture {
    fun verify(context:Context){
        val name="pair-pages-"+UUID.randomUUID()+".sqlite"
        try {
            LocalDatabase(context,name).use{fixture->
                val db=fixture.writableDatabase
                val store=FusionResolutionStore(fixture)
                val groups=FusionDuplicateGroups(db)
                var id=0
                db.transaction {
                    for(group in 1..25)for(index in 1..(if(group==1)23 else 2)){
                        id++
                        val file=if(index==2)"Ｔｉｎａ %_ $group.jpg" else "image $id.jpg"
                        val folder=if(group==24 && index==2)"disabled" else "art"
                        execSQL("""INSERT INTO images(image_id,uri,filename,folder_uri,size_bytes,
                            modified_at_ms,imported_order,scanned_at_ms) VALUES(?,?,?,?,99,10,?,10)""",
                            arrayOf(id,"content://fixture/$id",file,folder,id))
                        val clock=if(group==25 && index==2)11L else 10L
                        store.upsertImageFingerprint(id,group.toString(16).padStart(64,'0'),"",10,10,99L,clock)
                    }
                    execSQL("INSERT INTO library_folders(folder_uri,enabled,added_at_ms) VALUES('disabled',0,1)")
                }
                val signal=CancellationSignal()
                val first=groups.groups("tina %_",null,false,signal)
                val last=groups.groups("tina %_",first.rows.last().sha,false,signal)
                check(first.rows.size==20 && first.next && !first.previous)
                check(last.rows.size==3 && !last.next && last.previous)
                check(groups.groups("tina %_",last.rows.first().sha,true,signal)==first)
                check(groups.groups("tina _%",null,false,signal).rows.isEmpty())
                val group=first.rows.first()
                check(group.count==23L)
                val a=groups.members(group,null,false,signal)
                val b=groups.members(group,a.rows.last().id,false,signal)
                check((a.rows+b.rows).map{it.id}==(1..23).toList())
                check(groups.members(group,b.rows.first().id,true,signal)==a)
                // Open a specific location that is not on the first page.
                val pin=b.rows.last()
                val chosen=groups.selection(pin.id,pin.source,signal)
                check(chosen.reference==pin&&chosen.group?.count==23L)
                val other=groups.members(group,null,false,signal,pin)
                val rest=groups.members(group,other.rows.last().id,false,signal,pin)
                check((other.rows+rest.rows).map{it.id}==(1..22).toList())
                check(runCatching{groups.selection(1,pin.source,signal)}.isFailure)
                check(runCatching{groups.selection(pin.id,pin.source.copy(modified=11L),signal)}.isFailure)
                db.execSQL("UPDATE images SET active=0 WHERE image_id=23")
                check(runCatching{groups.selection(pin.id,pin.source,signal)}.isFailure)
                db.execSQL("UPDATE images SET active=0 WHERE image_id BETWEEN 2 AND 22")
                val only=a.rows.first()
                check(groups.selection(only.id,only.source,signal).group==null)
                check(db.rawQuery("SELECT 1 FROM review_items LIMIT 1",null).use{!it.moveToFirst()})
            }
        } finally { context.deleteDatabase(name) }
    }
}
