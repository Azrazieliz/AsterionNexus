package com.ailm.android.runtime

import android.content.Context
import androidx.core.database.sqlite.transaction
import java.util.UUID

/** Disposable, private instrumentation data. Opens neither provider nor owner DB. */
object FusionVisualSourceFixture {
    fun verify(context:Context){
        val name="visual-source-"+UUID.randomUUID()+".sqlite"
        try {
            LocalDatabase(context,name).use{database->
                val db=database.writableDatabase
                val store=FusionResolutionStore(database)
                val index=FusionVisualSearchIndex(db)
                val feature=FloatArray(FusionVisualLinearMath.FEATURE_WIDTH).apply{this[1]=1f}
                db.transaction {
                    for(id in 1..265){
                        val file=if(id in setOf(2,3,4,5,264,265))"Ｔｉｎａ É%_ $id.jpg" else "image $id.jpg"
                        val uri=if(id==3)"content://com.asterion.nexus.terabox.documents/no-binding"
                            else "content://fixture/item/$id"
                        execSQL("""INSERT INTO images(image_id,uri,filename,folder_uri,size_bytes,
                            modified_at_ms,imported_order,scanned_at_ms) VALUES(?,?,?,'fixture',99,10,?,10)""",
                            arrayOf(id,uri,file,id))
                        val hash=id.toString(16).padStart(64,'0')
                        store.upsertImageFingerprint(id,hash,"",10,10,99L,10L)
                        index.store(id,hash,"encoder",feature)
                    }
                    // Same extent, older clock. Also reject an unbound cloud
                    // row (#3) and an explicitly excluded original (#4).
                    execSQL("UPDATE images SET modified_at_ms=9 WHERE image_id=2")
                    execSQL("INSERT INTO nexus_artwork_catalog_exclusions(image_id,account,path,reason) VALUES(4,'a','/4','changed')")
                }
                check(index.filenameIds("tina é%_",0,false,3)==listOf(5,264,265))
                check(index.filenameIds("TINA É%_",265,true,2)==listOf(264,5))
                check(index.filenameIds("Tina É%_",264,false,2)==listOf(265))
                val ranked=index.similar(1,1)
                check(ranked.compared==261 && ranked.matches.single().imageId==5)
                check(!index.similar(2,1).indexed)
                val old=5.toString(16).padStart(64,'0')
                db.execSQL("UPDATE fusion_image_fingerprints SET source_modified_ms=-1 WHERE image_id=5")
                check(!index.similar(5,1).indexed)
                check(store.findExactDuplicate(6,old)==null)
                store.upsertImageFingerprint(5,old,"",10,10,99L,10L)
                check(index.similar(5,1).indexed)
                val evidence=NexusCorpusFusion(db)
                db.execSQL("INSERT INTO library_folders(folder_uri,enabled,added_at_ms) VALUES('fixture',0,1)")
                val disabled=evidence.imageEvidence("",0,"","","content://fixture/item/5",old,99L)
                check(disabled.getString("knowledgeStatus")=="selected-binding-unavailable")
                db.execSQL("UPDATE library_folders SET enabled=1 WHERE folder_uri='fixture'")
                store.upsertImageFingerprint(5,"a".repeat(64),"",10,10,99L,10L)
                check(!db.rawQuery("SELECT 1 FROM fusion_visual_search_index WHERE image_id=5",null)
                    .use{it.moveToFirst()})
            }
        } finally { context.deleteDatabase(name) }
    }
}
