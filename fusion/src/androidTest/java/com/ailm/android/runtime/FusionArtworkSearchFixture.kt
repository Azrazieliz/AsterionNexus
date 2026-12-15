package com.ailm.android.runtime

import android.content.Context
import androidx.core.database.sqlite.transaction
import java.util.UUID

/** Entry-point fixture for Android SQLite's actual Nexus scalar functions.
 * The isolated catalogue contains no originals or external grants. */
object FusionArtworkSearchFixture {
    fun verify(context:Context) {
        val name="art-search-"+UUID.randomUUID()+".sqlite"
        try {
            LocalDatabase(context,name).use { fixture ->
                val db=fixture.writableDatabase
                val repository=LocalRepository(fixture)
                db.transaction {
                    execSQL("""INSERT INTO fusion_tags(tag_id,canonical_name,created_at_ms,updated_at_ms)
                        VALUES('ZZ99','Été',1,1)""")
                    execSQL("""INSERT INTO fusion_tag_aliases(alias_id,tag_id,alias_value,created_at_ms)
                        VALUES('zzalias','ZZ99','ＪＵＩＬＬＥＴ',1)""")
                    execSQL("""INSERT INTO fusion_characters(character_id,canonical_name,localized_name,
                        romaji_name,created_at_ms,updated_at_ms) VALUES('fixture.hero','Céleste','千夏','Chinatsu',1,1)""")
                    execSQL("INSERT INTO fusion_character_aliases VALUES('fixture.hero','Ｌｕｎｅ')")
                    execSQL("INSERT INTO library_folders(folder_uri,enabled,added_at_ms) VALUES('off',0,1)")
                    for(id in 1..5) {
                        val file=if(id==1)"ＦÊＴＥ.jpg" else "image $id.jpg"
                        val folder=if(id==1)"Été %_" else "album"
                        execSQL("""INSERT INTO images(image_id,uri,filename,folder_uri,folder_name,relative_path,
                           size_bytes,modified_at_ms,imported_order,scanned_at_ms) VALUES(?,?,?,?,?,?,99,10,?,10)""",
                            arrayOf(id,"content://fixture/$id",file,if(id==5)"off" else "art",folder,"$folder/$file",id))
                        execSQL("""INSERT INTO fusion_automation_state(image_id,state,source_modified_at_ms,
                            pipeline_complete,needs_review,updated_at_ms) VALUES(?,'complete',?,1,0,10)""",
                            arrayOf(id,if(id==3)9 else 10))
                        execSQL("""INSERT INTO fusion_image_canonical_tags(image_id,tag_id,tag_name,tag_scope,
                            confidence,source,added_at_ms) VALUES(?,'ZZ99','Obsolete',?,?,'ai',10)""",
                            arrayOf(id,if(id==2)"character_reference" else "character_observed",if(id==4)0.3 else 0.9))
                        if(id!=2 && id!=4) execSQL("""INSERT INTO fusion_image_subjects(image_id,subject_index,
                            observations_json,resolved_character_id,resolution_confidence,status,updated_at_ms)
                            VALUES(?,0,'{"ZZ99":0.9}','fixture.hero',0.95,'resolved',10)""",arrayOf(id))
                    }
                }
                fun match(options:LibraryQueryOptions,vararg ids:Int) {
                    check(repository.countImages(options)==ids.size)
                    check(repository.searchImages(options).map { it["image_id"] }==ids.toList())
                }
                for(term in listOf("juillet","fête","été","céleste","千夏","lunE","CHINATSU","zz99"))
                    match(LibraryQueryOptions(query=term),1)
                match(LibraryQueryOptions(query="obsolete"))
                match(LibraryQueryOptions(folderQuery="été %_"),1)
                match(LibraryQueryOptions(folderQuery="_%"))
                match(LibraryQueryOptions(folderQuery="fête"))
                match(LibraryQueryOptions(tags=listOf("été")),1)
                match(LibraryQueryOptions(anyTags=listOf("juillet"),sameSubject=true),1)
                match(LibraryQueryOptions(tags=listOf("ZZ99"),excludedTags=listOf("Juillet")))
                check(repository.observedArtworkLabels(listOf(1,2,3,4,5))==mapOf(1 to listOf("Été")))
                check(FusionSmartCollections(fixture).options("character","lune").single().id=="fixture.hero")
                val before=FusionCollectionRevision.stamp(db)
                db.execSQL("UPDATE fusion_tags SET canonical_name='Août' WHERE tag_id='ZZ99'")
                check(before!=FusionCollectionRevision.stamp(db))
                match(LibraryQueryOptions(tags=listOf("été")))
                match(LibraryQueryOptions(tags=listOf("AOÛT")),1)
                val renamed=FusionCollectionRevision.stamp(db)
                db.execSQL("DELETE FROM fusion_character_aliases WHERE character_id='fixture.hero'")
                check(renamed!=FusionCollectionRevision.stamp(db))
                match(LibraryQueryOptions(query="lune"))
            }
        } finally { context.deleteDatabase(name) }
    }
}
