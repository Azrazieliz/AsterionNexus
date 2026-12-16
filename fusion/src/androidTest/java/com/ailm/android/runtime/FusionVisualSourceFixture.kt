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

                db.transaction {
                    // #6 is the only byte copy. Every other descriptor is also
                    // a perfect cosine match; no other location can be hidden.
                    val original=1.toString(16).padStart(64,'0')
                    store.upsertImageFingerprint(6,original,"",10,10,99L,10L)
                    index.store(6,original,"encoder",feature)
                    execSQL("""INSERT INTO fusion_tags(tag_id,canonical_name,created_at_ms,updated_at_ms)
                        VALUES('ZZ99','Portrait',1,1),('ZZ98','Ocean',1,1)""")
                    execSQL("""INSERT INTO fusion_tag_aliases(alias_id,tag_id,alias_value,created_at_ms)
                        VALUES('portrait.alias','ZZ99','ＴＩＮＡ',1)""")
                    for(id in listOf(6,7,8,264,265)){
                        execSQL("""INSERT INTO fusion_automation_state(image_id,state,source_modified_at_ms,
                            pipeline_complete,needs_review,updated_at_ms) VALUES(?,'complete',?,1,0,10)""",
                            arrayOf(id,if(id==7)9 else 10))
                        for(tag in listOf("ZZ99","ZZ98"))execSQL("""INSERT INTO fusion_image_canonical_tags(
                            image_id,tag_id,tag_name,tag_scope,confidence,source,added_at_ms)
                            VALUES(?,?,'Old name',?,0.9,'ai',10)""",
                            arrayOf(id,tag,if(id==8)"character_reference" else "character_observed"))
                        val subjects=if(id==265)listOf("""{"ZZ99":0.9}""","""{"ZZ98":0.9}""")
                            else listOf("""{"ZZ99":0.9,"ZZ98":0.9}""")
                        subjects.forEachIndexed{subject,observations->
                            execSQL("""INSERT INTO fusion_image_subjects(image_id,subject_index,observations_json,
                                resolution_confidence,status,updated_at_ms) VALUES(?,?,?,0.95,'resolved',10)""",
                                arrayOf(id,subject,observations))
                        }
                    }
                }
                check(index.similar(1,1).matches.single().imageId==6)
                val different=NexusVisualFilters(hideCopies=true)
                check(index.similar(1,1,filters=different).matches.single().imageId==7)
                // Apply the predicate before the top-one heap, not to the
                // first screen; #264 and #265 lie beyond that initial page.
                val tagged=different.copy(required="Tina",alternatives="Ocean, Rain")
                val first=index.similar(1,1,filters=tagged)
                check(first.compared==2 && first.matches.single().imageId==264)
                val cursor=NexusVisualCursor(FusionCollectionRevision.stamp(db),tagged.key(1),264,1.0,false,1)
                check(index.similar(1,1,cursor,tagged).matches.single().imageId==265)
                check(runCatching{index.similar(1,1,cursor,different)}.isFailure)
                val single=tagged.copy(oneSubject=true)
                check(index.similar(1,2,filters=single).matches.single().imageId==264)
                val veto=single.copy(alternatives="",excluded="Ocean")
                check(index.similar(1,2,filters=veto).matches.single().imageId==265)
                db.execSQL("DELETE FROM fusion_tag_aliases WHERE alias_id='portrait.alias'")
                check(runCatching{index.similar(1,1,cursor,tagged)}.isFailure)
                check(index.similar(1,2,filters=tagged).compared==0)
                val stopped=android.os.CancellationSignal().apply{cancel()}
                check(runCatching{index.similar(1,2,signal=stopped)}.exceptionOrNull() is android.os.OperationCanceledException)
            }
        } finally { context.deleteDatabase(name) }
    }
}
