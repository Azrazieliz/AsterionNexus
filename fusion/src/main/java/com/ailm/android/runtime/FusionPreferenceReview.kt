package com.ailm.android.runtime

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Private advisory decisions only. Nothing here opens an original, starts
 * inference, writes a rating or grants deletion authority. */
internal class FusionPreferenceReview(
    private val database: LocalDatabase,
    private val learning: ArtworkPreferenceLearning,
    private val retainedSuggestion:(SQLiteDatabase,Int,String,CoreOwnerArtworkAnalysis.Selection)->Suggested? = { _,_,_,_ -> null },
    private val suggestionRevision:()->String = { "" },
    private val useIndexedSuggestions:Boolean=false,
    private val retainedOwnerJudgement:(SQLiteDatabase,Int,String)->CorePreferenceEvidence.OwnerJudgement? = { _,_,_ -> null },
    private val selectedEdition:()->CoreOwnerArtworkAnalysis.Selection,
) {
    private val resolution=FusionResolutionStore(database)
    private val originalSha=Regex("[0-9a-f]{64}")

    /** Numeric counterpart of the current original-bound rating shown in Nexus.
     * Absence does not mean zero; a real high prediction also prevents fallback
     * to an older, conflicting low prediction. */
    data class Suggested(val score:Int,val label:String,val base:Int,val examples:Int,
                         val establishedTags:Int,val visualConfidence:Double,val evidence:String) {
        init { require(score in 0..100 && base in 0..100) }
    }

    private data class Prior(val source:String, val score:Int, val key:String?) {
        val valid get() = source in setOf("manual","automatic") && score in 0..100
    }
    private data class Choice(
        val id:Int, val uri:String, val binding:String, val threshold:Int, val prior:Prior?,
        val source:String, val score:Int, val undo:Boolean, val evidence:String
    )
    private data class Page(val rows:List<Map<String,Any>>,val cursor:Int,val more:Boolean,
                            val scanned:Int,val examples:Int)

    private fun digest(raw:String):String = android.util.Base64.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)),
        android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)

    /** The nonce distinguishes two Keeps separated by an Undo, even if
     * the same bytes and numerical score recur (stale button / rotation). */
    private fun receipt(binding:String,prior:Prior?):String {
        val original=prior?.let { if(it.key==null) it else legacy(JSONObject(it.key)) }
        return JSONObject().apply {
            put("version",1);put("source",binding);put("event",UUID.randomUUID().toString())
            // Never stamp an old preference with the new file's identity.
            // If explicitly superseded, preserve it for an exact Undo.
            if(original!=null) {
                put("legacy_source",original.source)
                put("legacy_score",original.score)
            }
        }.toString()
    }

    private fun legacy(marker:JSONObject):Prior? {
        if(!marker.has("legacy_source") && !marker.has("legacy_score"))return null
        return Prior(marker.get("legacy_source") as String,marker.get("legacy_score") as Int,null)
            .also { check(it.valid) }
    }

    private fun bound(key:String):String? = runCatching {
        val marker=JSONObject(key)
        check(marker.get("version")==1)
        check(UUID.fromString(marker.getString("event")).toString()==marker.getString("event"))
        legacy(marker)
        marker.getString("source").also { check(it.matches(Regex("[a-zA-Z0-9_-]{43}"))) }
    }.getOrNull()

    private fun binding(row:Cursor):String? {
        // Reusable URI and database ID alone are not a revision. The SQL
        // already excludes stale fingerprints and unbound remote handles.
        if (row.getLong(8)<=0L || (row.getLong(9)<=0L && row.getString(10).isNullOrBlank() &&
            row.getString(14).isNullOrBlank()))return null
        val fields=JSONArray().put("artwork-keep-v1").put(row.getInt(0)).put(row.getString(1))
        for(index in 8..14)fields.put(if(row.isNull(index))JSONObject.NULL else row.getString(index))
        return digest(fields.toString())
    }

    private fun scan(db:SQLiteDatabase,threshold:Int,after:Int,limit:Int,kept:Boolean,signal:CancellationSignal?,
                     exact:Int?=null):Page {
        require(threshold in 1..100 && after>=0 && limit in 1..25)
        val rows=mutableListOf<Map<String,Any>>()
        val edition=if(kept)null else selectedEdition()
        val legacyAutomatic=edition==CoreOwnerArtworkAnalysis.Selection.Unselected
        val revision=if(kept)"" else suggestionRevision()
        val samples=learning.examples()
        val predict by lazy { learning.visualPredictor() }
        var cursor=after
        var scanned=0
        var more=false
        val budget=if(exact==null)12000 else 1
        val selection=if(exact!=null)"i.image_id=?" else "i.image_id>?"
        val retained=if(kept)"AND k.source_key IS NOT NULL" else ""
        // The shared projection is incremental. Preserve the established
        // legacy residual path where it is still active; selected native
        // Analysis and ordinary shared-only reviews use the indexed union of
        // explicit low owner ratings, supported low estimates, and dirty
        // originals awaiting recomputation. Exact current eligibility and
        // source binding below remain authoritative.
        val projected=!kept&&exact==null&&useIndexedSuggestions&&(!legacyAutomatic||samples==0)&&
            db.rawQuery("SELECT last_id FROM core_preference_candidate_cursor WHERE singleton=1",null).use{it.moveToFirst()&&it.getLong(0)<0}
        val indexed=if(projected)"""AND i.image_id IN (
            SELECT image_id FROM fusion_image_profiles WHERE rating BETWEEN 0 AND ${threshold-1}
                AND replace(replace(replace(replace(metadata_json,' ',''),char(9),''),char(10),''),char(13),'') LIKE '%"precision_overall_set":true%'
            UNION SELECT image_id FROM core_preference_candidates WHERE score BETWEEN 0 AND ${threshold-1}
            UNION SELECT image_id FROM core_preference_candidates WHERE owner_score BETWEEN 0 AND ${threshold-1}
            UNION SELECT image_id FROM core_preference_recompute)""" else ""
        db.rawQuery("""SELECT i.image_id,i.uri,i.filename,p.metadata_json,p.rating,k.rating_source,k.score,k.source_key,
                i.size_bytes,COALESCE(i.modified_at_ms,i.last_modified_ms),f.sha256,b.account,b.path,b.remote_id,b.checksum,
                ${FusionArtworkOrder.reviewedOriginal}
            FROM images i JOIN fusion_image_profiles p ON p.image_id=i.image_id AND p.source_uri=i.uri
            LEFT JOIN fusion_low_rating_kept k ON k.image_id=i.image_id
            LEFT JOIN fusion_automation_state s ON s.image_id=i.image_id
            LEFT JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
            LEFT JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
            WHERE i.active=1 AND $selection $retained $indexed
                AND (f.image_id IS NULL OR (${FusionArtworkOrder.currentFingerprint}))
                AND ${NexusArtworkCatalogStore.VISUAL_BINDING}
                AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
            ORDER BY i.image_id LIMIT ?""".trimIndent(),
            arrayOf((exact?:after).toString(),(budget+1).toString()),signal).use { row ->
            while(row.moveToNext()) {
                signal?.throwIfCanceled()
                if(scanned==budget || rows.size==limit) { more=true;break }
                cursor=row.getInt(0)
                scanned++
                val prior=if(row.isNull(5))null else Prior(row.getString(5),row.getInt(6),row.getString(7))
                if(prior!=null && (!prior.valid || row.getType(6)!=Cursor.FIELD_TYPE_INTEGER ||
                        row.getLong(6) !in 0L..100L))continue
                val previous=prior?.key?.let(::bound)
                if(prior?.key!=null && previous==null)continue
                val item=mutableMapOf<String,Any>("image_id" to cursor,"filename" to row.getString(2).orEmpty(),
                    "deletion_performed" to false)
                val source:String
                val score:Int
                var suggestionEvidence=""
                if(kept) {
                    if(prior==null || previous==null)continue
                    source=prior.source
                    score=prior.score
                } else {
                    val metadata=runCatching { JSONObject(row.getString(3).orEmpty()) }.getOrNull() ?: continue
                    val hasLocal=metadata.optBoolean("precision_overall_set",false)
                    val reapproval=metadata.optBoolean(ArtworkAutomaticEvidence.REAPPROVAL,false)
                    val localScore=if(hasLocal&&row.getType(4)==Cursor.FIELD_TYPE_INTEGER&&row.getLong(4) in 0L..100L)
                        ArtworkAutomaticEvidence.currentOwnerScore(metadata,row.getInt(4)) else null
                    val localStamp=metadata.optLong("precision_overall_updated_at_ms",0)
                    val local=if(!reapproval&&(localScore!=null||(!hasLocal&&localStamp>0)))
                        CorePreferenceEvidence.OwnerJudgement(localScore,localStamp) else null
                    val shared=if(row.getString(10)?.matches(originalSha)==true)retainedOwnerJudgement(db,cursor,row.getString(1)) else null
                    // A separately entered exact Library rating is just as
                    // authoritative, even before adoption into this Core
                    // profile; a newer explicit clear means unknown.
                    val actual=if(shared!=null&&(local==null||shared.observedAt>local.observedAt))shared else local
                    val personalScore=actual?.score
                    if(personalScore!=null){
                        score=personalScore
                        source="manual"
                        if(!ArtworkDeletionSuggestionPolicy.eligible(score,threshold,samples,0,0,true))continue
                    } else {
                        // A stale/corrupt legacy manual approval never
                        // authorizes an automated suggestion by itself.
                        if(hasLocal&&local==null&&shared==null)continue
                        val suggestion=if(row.getString(10)?.matches(originalSha)==true)
                            retainedSuggestion(db,cursor,row.getString(1),checkNotNull(edition)) else null
                        if(suggestion!=null){
                            // Current personal or selected native suggestion has
                            // precedence over superseded legacy residuals. Every
                            // candidate still requires explicit Review approval.
                            score=suggestion.score
                            if(score>=threshold)continue
                            source="automatic"
                            suggestionEvidence=suggestion.evidence
                            item["automatic_score"]=score
                            item["automatic_base_score"]=suggestion.base
                            item["visual_model_confidence"]=suggestion.visualConfidence
                            item["visual_training_examples"]=suggestion.examples
                            item["established_features"]=suggestion.establishedTags
                            item["suggestion_label"]=suggestion.label
                        }else{
                            if(!legacyAutomatic||samples<ArtworkDeletionSuggestionPolicy.MIN_TRAINING_EXAMPLES)continue
                            val base=ArtworkDeletionSuggestionPolicy.automaticBase(metadata,row.getInt(15)==1) ?: continue
                            if(base>=threshold+50)continue
                            val tags=learning.evidence(resolution.preferenceTagIds(cursor))
                            val pixels=predict(StandaloneRuntime.artworkVisualFeatures(metadata))
                            score=ArtworkPrecisionRatingPolicy.personalizedScore(base,tags,pixels)
                            if(!ArtworkDeletionSuggestionPolicy.eligible(score,threshold,samples,tags.establishedTags,
                                tags.maximumTagVotes,false,pixels.confidence))continue
                            source="automatic"
                            item["automatic_score"]=score
                            item["automatic_base_score"]=base
                            item["preference_adjustment_points"]=tags.points
                            item["visual_preference_points"]=pixels.points
                            item["visual_model_confidence"]=pixels.confidence
                            item["visual_training_examples"]=pixels.examples
                            item["matching_features"]=tags.matchingTags
                            item["established_features"]=tags.establishedTags
                        }
                    }
                }
                val key=binding(row) ?: continue
                if(kept && previous!=key)continue
                // An older suppression is advisory only. Never upgrade it
                // to a scoped receipt or undo it by a bare image identifier.
                if(!kept && prior!=null && prior.source==source && prior.score==score &&
                    (previous==null || previous==key))continue
                val evidence=if(kept)"" else digest(row.getString(3).orEmpty()+"\u0000"+suggestionEvidence)
                item["choice"]=Choice(cursor,row.getString(1),key,threshold,prior,source,score,kept,evidence)
                item["can_delete"]=!kept && !row.getString(11).isNullOrBlank() &&
                    !row.getString(12).isNullOrBlank() && !row.isNull(13) &&
                    !row.getString(14).isNullOrBlank() && row.getLong(8)>0L && !row.isNull(9)
                item["rating_source"]=source
                item["effective_score"]=score
                item["supersedes"]=!kept && prior!=null
                rows+=item
            }
        }
        signal?.throwIfCanceled()
        check(kept||(selectedEdition()==edition&&suggestionRevision()==revision)){"The rating model or Analysis edition changed. Refresh the list."}
        return Page(rows,cursor,more,scanned,samples)
    }

    fun page(threshold:Int,after:Int,limit:Int,kept:Boolean,signal:CancellationSignal?):Map<String,Any> {
        val result=scan(database.readableDatabase,threshold,after,limit,kept,signal)
        return mapOf("ready" to true,"threshold" to threshold,"training_examples" to result.examples,
            "minimum_examples" to ArtworkDeletionSuggestionPolicy.MIN_TRAINING_EXAMPLES,
            "scanned" to result.scanned,"next_cursor" to result.cursor,"has_more" to result.more,
            "suggestions" to result.rows,
            "message" to if(kept)"Keeps linked to current originals. Undo only removes the dismissal."
                else "Reviewing explicit ratings and current suggested ratings. No original is deleted automatically.")
    }

    private fun verify(db:SQLiteDatabase,item:Map<String,Any>):Choice {
        val wanted=item["choice"] as? Choice ?: error("Refresh your rating review.")
        val actual=scan(db,wanted.threshold,0,1,wanted.undo,null,wanted.id).rows.singleOrNull()
        check(actual==item) { "Artwork, rating or access changed. Refresh your rating review." }
        return wanted
    }

    fun checkedDeletionImageId(item:Map<String,Any>):Int = verify(database.readableDatabase,item).let {
        check(!it.undo){"Kept artwork is not a deletion candidate."}
        it.id
    }

    fun checkedPreview(repository:LocalRepository,item:Map<String,Any>):String? {
        val choice=verify(database.readableDatabase,item)
        val file=repository.durableThumbnailUri(choice.uri)
        verify(database.readableDatabase,item)
        return file
    }

    fun checkedImage(repository:LocalRepository,item:Map<String,Any>):Map<String,Any> {
        val choice=verify(database.readableDatabase,item)
        val image=checkNotNull(repository.searchByImageId(choice.id))
        check(image["path"]==choice.uri)
        verify(database.readableDatabase,item)
        return image
    }

    fun decide(item:Map<String,Any>):Boolean = database.writableDatabase.transaction {
        val choice=verify(this,item)
        if(choice.undo) {
            val prior=requireNotNull(choice.prior)
            val marker=requireNotNull(prior.key)
            check(delete("fusion_low_rating_kept","image_id=? AND rating_source=? AND score=? AND source_key=?",
                arrayOf(choice.id.toString(),prior.source,prior.score.toString(),marker))==1)
            legacy(JSONObject(marker))?.let { earlier ->
                execSQL("INSERT INTO fusion_low_rating_kept(image_id,rating_source,score) VALUES(?,?,?)",
                    arrayOf(choice.id,earlier.source,earlier.score))
            }
        } else {
            execSQL("INSERT OR REPLACE INTO fusion_low_rating_kept(image_id,rating_source,score,source_key) VALUES(?,?,?,?)",
                arrayOf(choice.id,choice.source,choice.score,receipt(choice.binding,choice.prior)))
        }
        !choice.undo
    }
}
