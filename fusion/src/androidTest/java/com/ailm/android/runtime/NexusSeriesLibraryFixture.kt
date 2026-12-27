package com.ailm.android.runtime

import android.content.Context
import java.util.UUID

/** Uses the ordinary Series query and isolated SQLite database. */
object NexusSeriesLibraryFixture {
    fun verify(context:Context){
        val name="series-library-"+UUID.randomUUID()+".sqlite"
        try{
            LocalDatabase(context,name).use{fixture->
                val db=fixture.writableDatabase
                for(id in listOf("alpha","beta","gamma")){
                    db.execSQL("INSERT INTO fusion_series(series_code,canonical_title,created_at_ms,updated_at_ms) VALUES(?,?,1,1)",
                        arrayOf(id,id))
                }
                db.execSQL("INSERT INTO fusion_characters(character_id,canonical_name,primary_series_code,created_at_ms,updated_at_ms) VALUES('a','A','alpha',1,1),('b','B','beta',1,1),('c','C','gamma',1,1)")
                db.execSQL("INSERT INTO fusion_character_series(character_id,series_code,relation_kind,added_at_ms) VALUES('a','beta','related',1)")
                for(id in 1..4){
                    db.execSQL("INSERT INTO images(image_id,uri,filename,folder_uri,size_bytes,modified_at_ms,imported_order,scanned_at_ms,active) VALUES(?,?,?,?,10,20,?,20,?)",
                        arrayOf(id,"content://fixture/$id","original$id.jpg","art",id,if(id==4)0 else 1))
                    db.execSQL("INSERT INTO fusion_automation_state(image_id,state,source_modified_at_ms,pipeline_complete,needs_review,updated_at_ms) VALUES(?,'complete',?,1,0,20)",
                        arrayOf(id,if(id==3)19 else 20))
                }
                for(row in listOf(arrayOf(1,0,"a","resolved"),arrayOf(1,1,"b","corrected"),arrayOf(1,2,"c","review"),
                    arrayOf(3,0,"c","resolved"),arrayOf(4,0,"c","resolved"))){
                    db.execSQL("INSERT INTO fusion_image_subjects(image_id,subject_index,resolved_character_id,status,updated_at_ms) VALUES(?,?,?,?,20)",row)
                }
                db.execSQL("INSERT INTO fusion_image_series(image_id,series_code,source,added_at_ms) VALUES(2,'beta','manual',20)")
                // Native acceptance may use new signed K07 IDs that do not
                // exist in the old imported Fusion dictionary.
                db.execSQL("""INSERT INTO fusion_native_series_membership
                    (image_id,source_revision,subject_index,character_id,character_name,series_code,series_name,proof,owner_confirmed,source_sha)
                    VALUES(2,?,0,'k07.new','New character','k07.new.series','New series',?,0,?)""",
                    arrayOf("a".repeat(64),"b".repeat(64),"c".repeat(64)))
                db.execSQL("INSERT INTO fusion_image_fingerprints(image_id,sha256,source_size_bytes,source_modified_ms,updated_at_ms) VALUES(2,?,10,20,20)",arrayOf("c".repeat(64)))
                val q=NexusSeriesLibraryQuery(fixture)
                val first=q.groups("",null,"",null,1).single()
                check(first.id=="alpha")
                check(q.groups("",null,"",first,10).map{it.id}==listOf("beta","k07.new.series"))
                check(q.groups("","beta","",null,10).map{it.id}==listOf("a","b"))
                val a=q.originals("","alpha","a",0,10).single()
                val same=q.originals("","beta","b",0,10).single()
                check(a==same&&a.uri=="content://fixture/1")
                val beta=q.originals("","beta",null,0,10)
                check(beta.map{it.imageId}==listOf(1,2))
                check(q.originals("","beta",null,1,1).single().imageId==2)
                check(q.originals("","gamma",null,0,10).isEmpty())
                check(q.groups("","k07.new.series","",null,10).single().id=="k07.new")
                check(q.originals("","k07.new.series","k07.new",0,10).single().uri=="content://fixture/2")
                db.execSQL("UPDATE fusion_image_fingerprints SET source_modified_ms=-1 WHERE image_id=2")
                check(q.originals("","k07.new.series","k07.new",0,10).isEmpty())
                db.execSQL("UPDATE images SET active=0 WHERE image_id=1")
                check(q.originals("","alpha","a",0,10).isEmpty())
                check(q.originals("","beta","b",0,10).isEmpty())
                check(q.originals("","beta",null,0,10).single().imageId==2)
            }
        }finally{context.deleteDatabase(name)}
    }
}
