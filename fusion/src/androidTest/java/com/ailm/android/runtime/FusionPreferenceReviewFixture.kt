package com.ailm.android.runtime

import android.content.Context
import androidx.core.database.sqlite.transaction
import java.util.UUID

/** Disposable, source-only Android fixture. No real originals or model run. */
object FusionPreferenceReviewFixture {
    fun verify(context:Context) {
        val name="rating-review-"+UUID.randomUUID()+".sqlite"
        val prefs=context.getSharedPreferences(name,Context.MODE_PRIVATE)
        try {
            check(prefs.edit().putInt("examples",30).putInt("count_ZZ99",4)
                .putFloat("sum_ZZ99",0f).commit())
            LocalDatabase(context,name).use { fixture ->
                fixture.writableDatabase.transaction {
                    // Same-version repair: an existing v20 without the new column.
                    execSQL("ALTER TABLE fusion_low_rating_kept RENAME TO unused_empty_kept")
                    execSQL("""CREATE TABLE fusion_low_rating_kept(
                        image_id INTEGER PRIMARY KEY REFERENCES images(image_id) ON DELETE CASCADE,
                        rating_source TEXT NOT NULL,score INTEGER NOT NULL CHECK(score BETWEEN 0 AND 100))""")
                    execSQL("INSERT INTO library_folders(folder_uri,enabled,added_at_ms) VALUES('disabled',0,1)")
                    for(id in 1..13) {
                        val root=if(id==3)"disabled" else "enabled"
                        val uri=if(id==9)"content://com.asterion.nexus.terabox.documents/x" else "content://fixture/$id"
                        execSQL("""INSERT INTO images(image_id,uri,filename,folder_uri,active,
                            size_bytes,modified_at_ms,imported_order,scanned_at_ms) VALUES(?,?,?,?,?,99,10,?,10)""",
                            arrayOf(id,uri,"image $id.jpg",root,if(id==2)0 else 1,id))
                        if(id==5 || id==8 || id>=10) {
                            val source=when(id) {
                                10 -> "verified_cached_technical_preview"
                                12 -> "unknown_previous_producer"
                                else -> "asterion_art_technical_v1"
                            }
                            if(id!=11) {
                                check(FusionResolutionStore(fixture).upsertImageFingerprint(id,
                                    (if(id==13)"x" else "a").repeat(64),"",10,10,99L,10L){true})
                                FusionResolutionStore(fixture).markAutomationState(id,"complete",true,true,false)
                            }
                            execSQL("""UPDATE fusion_image_profiles SET metadata_json=? WHERE image_id=?""",
                                arrayOf("""{"aesthetic_score":1.5,"aesthetic_model_source":"$source"}""",id))
                            execSQL("""INSERT INTO fusion_image_canonical_tags(image_id,tag_id,tag_scope,
                                confidence,source,added_at_ms) VALUES(?,'ZZ99',?,0.97,'ai',10)""",
                                arrayOf(id,if(id==5)"character_reference" else "character_observed"))
                        } else execSQL("""UPDATE fusion_image_profiles SET rating=?,
                            metadata_json='{"precision_overall_set":true}' WHERE image_id=?""",
                            arrayOf(if(id==1)0 else 20,id))
                    }
                    execSQL("INSERT INTO fusion_low_rating_kept VALUES(6,'manual',12),(7,'unknown',20)")
                    check(FusionResolutionStore(fixture).upsertImageFingerprint(4,"a".repeat(64),"",10,10,99L,9L){true})
                }
            }
            LocalDatabase(context,name).use { fixture ->
                val db=fixture.writableDatabase
                var edition:CoreOwnerArtworkAnalysis.Selection=CoreOwnerArtworkAnalysis.Selection.Unselected
                val review=FusionPreferenceReview(fixture,ArtworkPreferenceLearning(prefs)){edition}
                @Suppress("UNCHECKED_CAST")
                fun rows(kept:Boolean=false,after:Int=0,limit:Int=12)=
                    review.page(25,after,limit,kept,null)["suggestions"] as List<Map<String,Any>>
                check(rows().map{it["image_id"]}==listOf(1,6,8))
                val learned=rows().last()
                check(learned["rating_source"]=="automatic")
                edition=CoreOwnerArtworkAnalysis.Selection.Selected(CoreOwnerArtworkAnalysis.Ref("d".repeat(64),2L))
                check(rows().map{it["image_id"]}==listOf(1,6))
                check(runCatching{review.decide(learned)}.isFailure)
                edition=CoreOwnerArtworkAnalysis.Selection.Held
                check(rows().map{it["image_id"]}==listOf(1,6))
                check(runCatching{review.decide(learned)}.isFailure)
                edition=CoreOwnerArtworkAnalysis.Selection.Unselected
                check(rows().map{it["image_id"]}==listOf(1,6,8))
                db.execSQL("UPDATE fusion_automation_state SET needs_review=1 WHERE image_id=8")
                check(runCatching { review.decide(learned) }.isFailure)
                check(rows().map{it["image_id"]}==listOf(1,6))
                db.execSQL("UPDATE fusion_automation_state SET needs_review=0 WHERE image_id=8")
                check(rows(limit=1).single()["effective_score"]==0)
                check(rows(after=1,limit=1).single()["image_id"]==6)
                check(rows(true).isEmpty())
                // Current suggested scores take precedence over older residuals,
                // but cannot replace an owner's explicit rating. Boundary 25
                // and missing predictions never become low-rated candidates.
                var predictionRevision=1L
                var currentScore=18
                var newer:CoreOwnerArtworkAnalysis.Selection=CoreOwnerArtworkAnalysis.Selection.Selected(
                    CoreOwnerArtworkAnalysis.Ref("d".repeat(64),2L))
                var sharedOwner:CorePreferenceEvidence.OwnerJudgement?=null
                val currentReview=FusionPreferenceReview(fixture,ArtworkPreferenceLearning(prefs),
                    retainedSuggestion={_,id,_,_->when(id){
                        5->FusionPreferenceReview.Suggested(25,"Current suggestion: 25/100",50,30,1,0.0,"boundary")
                        8->FusionPreferenceReview.Suggested(currentScore,"Current suggestion: $currentScore/100",50,30,1,0.0,"current:$predictionRevision")
                        else->null
                    }},suggestionRevision={predictionRevision.toString()},selectedEdition={newer},
                    retainedOwnerJudgement={_,id,_->if(id==8)sharedOwner else null})
                @Suppress("UNCHECKED_CAST")
                fun currentRows()=currentReview.page(25,0,12,false,null)["suggestions"] as List<Map<String,Any>>
                check(currentRows().map{it["image_id"]}==listOf(1,6,8))
                val suggested=currentRows().last()
                check(suggested["effective_score"]==18 && suggested["rating_source"]=="automatic")
                check(currentReview.checkedDeletionImageId(suggested)==8)
                // A manual judgement from the exact Library source beats a
                // low predicted value before Core adopts it. The score zero
                // is no less explicit than 78.
                sharedOwner=CorePreferenceEvidence.OwnerJudgement(78,100L)
                check(currentRows().map{it["image_id"]}==listOf(1,6))
                sharedOwner=CorePreferenceEvidence.OwnerJudgement(0,200L)
                check(currentRows().last()["effective_score"]==0&&currentRows().last()["rating_source"]=="manual")
                // A newer explicit Core clear cannot resurrect the older
                // Registry opinion. The independent current prediction may
                // still be presented as a suggestion, never a manual vote.
                db.execSQL("""UPDATE fusion_image_profiles SET metadata_json='{"precision_overall_set":false,"precision_overall_updated_at_ms":300}' WHERE image_id=8""")
                check(currentRows().last()["effective_score"]==18&&currentRows().last()["rating_source"]=="automatic")
                sharedOwner=null
                currentScore=70;predictionRevision++
                newer=CoreOwnerArtworkAnalysis.Selection.Unselected
                check(currentRows().map{it["image_id"]}==listOf(1,6))
                check(runCatching{currentReview.checkedDeletionImageId(suggested)}.isFailure)
                currentScore=0;predictionRevision++
                check(currentRows().last()["effective_score"]==0)

                val first=rows().first()
                db.execSQL("UPDATE images SET active=0 WHERE image_id=1")
                check(runCatching { review.decide(first) }.isFailure)
                db.execSQL("UPDATE images SET active=1 WHERE image_id=1")
                check(review.decide(rows().first()))
                val oldUndo=rows(true).single()
                check(!review.decide(oldUndo))
                check(review.decide(rows().first()))
                check(runCatching { review.decide(oldUndo) }.isFailure)
                val current=rows(true).single()
                db.execSQL("UPDATE images SET modified_at_ms=11 WHERE image_id=1")
                check(runCatching { review.decide(current) }.isFailure)
                check(rows(true).isEmpty())
                val supersede=rows().single { it["image_id"]==6 }
                check(supersede["supersedes"]==true && review.decide(supersede))
                check(!review.decide(rows(true).single()))
                check(db.rawQuery("""SELECT 1 FROM fusion_low_rating_kept WHERE image_id=6 AND
                    source_key IS NULL AND rating_source='manual' AND score=12""",null).use { it.moveToFirst() })
                check(db.rawQuery("SELECT 1 FROM fusion_low_rating_kept WHERE image_id=7 AND rating_source='unknown'",
                    null).use { it.moveToFirst() })
                check(db.rawQuery("SELECT count(*) FROM images",null).use { it.moveToFirst() && it.getInt(0)==13 })
            }
        } finally {
            context.deleteDatabase(name)
            context.deleteSharedPreferences(name)
        }
    }
}
