package com.ailm.android.runtime

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import org.json.JSONArray
import org.json.JSONObject

/** Owner Analysis observations are not manual decisions, canonical identity
 * or permission to move a file. Keep their exact evidence and review receipt
 * separate from all previously saved scores, tags, and fallback outputs. */
internal object CoreOwnerArtworkEvidence {
    data class Saved(val score: Double?, val suggestions: List<String>, val receipt: String, val abstained: Boolean)

    fun ensureSchema(db: SQLiteDatabase) {
        CoreE08Junk.ensureSchema(db)
        CoreE08InferredImageObservations.schema(db)
        NexusCharacterNeeds.ensureOriginalCorrections(db)
        db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_e08_gallery_projection(
            image_id INTEGER PRIMARY KEY REFERENCES images(image_id) ON DELETE CASCADE,
            source_sha TEXT NOT NULL,proof TEXT NOT NULL,subjects TEXT NOT NULL)""")
        // Existing legacy observations remain historical data, never a
        // competing live taxonomy or prediction source.
        db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_retired_tag_evidence(
            image_id INTEGER NOT NULL,tag_id TEXT NOT NULL,tag_name TEXT NOT NULL,tag_scope TEXT NOT NULL,
            confidence REAL NOT NULL,source TEXT NOT NULL,added_at_ms INTEGER NOT NULL,
            PRIMARY KEY(image_id,tag_id,tag_scope,source,added_at_ms))""")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS fusion_owner_analysis_evidence (
                image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
                source_revision TEXT NOT NULL, edition TEXT NOT NULL, authority INTEGER NOT NULL,
                proof TEXT NOT NULL, score REAL, suggestions TEXT NOT NULL, abstained INTEGER NOT NULL,
                PRIMARY KEY(image_id, source_revision, edition, authority)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS fusion_native_recognition_evidence (
                image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
                source_revision TEXT NOT NULL, edition TEXT NOT NULL, authority INTEGER NOT NULL,
                proof TEXT NOT NULL, evidence TEXT NOT NULL,
                PRIMARY KEY(image_id,source_revision,edition,authority)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS fusion_e08_concept_review (
                edition TEXT NOT NULL, authority INTEGER NOT NULL,
                source_sha TEXT NOT NULL, scope TEXT NOT NULL, term TEXT NOT NULL,
                embedding TEXT NOT NULL, positive INTEGER NOT NULL,
                proof TEXT NOT NULL,taxonomy_pin_json TEXT NOT NULL DEFAULT 'null',label_proof TEXT NOT NULL DEFAULT '', PRIMARY KEY(edition,authority,source_sha,scope,term)
            )
        """.trimIndent())
        if(!db.rawQuery("PRAGMA table_info(fusion_e08_concept_review)",null).use{r->
            var found=false;while(r.moveToNext())if(r.getString(1)=="taxonomy_pin_json")found=true;found
        })db.execSQL("ALTER TABLE fusion_e08_concept_review ADD COLUMN taxonomy_pin_json TEXT NOT NULL DEFAULT 'null'")
        if(!db.rawQuery("PRAGMA table_info(fusion_e08_concept_review)",null).use{r->
            var found=false;while(r.moveToNext())if(r.getString(1)=="label_proof")found=true;found
        })db.execSQL("ALTER TABLE fusion_e08_concept_review ADD COLUMN label_proof TEXT NOT NULL DEFAULT ''")
        // Whole-image labels remain distinct from subject labels. Persist
        // only a proof-bound verified group set when the owner reviews the
        // image; several labels reuse a single retained representation.
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_image_review_bags (
            edition TEXT NOT NULL,authority INTEGER NOT NULL,source_sha TEXT NOT NULL,
            proof TEXT NOT NULL,region_embeddings TEXT NOT NULL,
            PRIMARY KEY(edition,authority,source_sha,proof)
        )""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_region_teaching (
            edition TEXT NOT NULL,authority INTEGER NOT NULL,source_sha TEXT NOT NULL,
            aperture TEXT NOT NULL,scope TEXT NOT NULL,term TEXT NOT NULL,embedding TEXT NOT NULL,
            positive INTEGER NOT NULL,proof TEXT NOT NULL,event TEXT NOT NULL,
            source_support_json TEXT NOT NULL DEFAULT 'null',taxonomy_pin_json TEXT NOT NULL DEFAULT 'null',label_proof TEXT NOT NULL DEFAULT '',
            PRIMARY KEY(edition,authority,source_sha,aperture,scope,term)
        )""")
        if(!db.rawQuery("PRAGMA table_info(fusion_e08_region_teaching)",null).use{r->
            var found=false;while(r.moveToNext())if(r.getString(1)=="source_support_json")found=true;found
        })db.execSQL("ALTER TABLE fusion_e08_region_teaching ADD COLUMN source_support_json TEXT NOT NULL DEFAULT 'null'")
        if(!db.rawQuery("PRAGMA table_info(fusion_e08_region_teaching)",null).use{r->
            var found=false;while(r.moveToNext())if(r.getString(1)=="taxonomy_pin_json")found=true;found
        })db.execSQL("ALTER TABLE fusion_e08_region_teaching ADD COLUMN taxonomy_pin_json TEXT NOT NULL DEFAULT 'null'")
        if(!db.rawQuery("PRAGMA table_info(fusion_e08_region_teaching)",null).use{r->
            var found=false;while(r.moveToNext())if(r.getString(1)=="label_proof")found=true;found
        })db.execSQL("ALTER TABLE fusion_e08_region_teaching ADD COLUMN label_proof TEXT NOT NULL DEFAULT ''")
        // An explicit original-character correction withdraws only old
        // positive identity supervision. Preserve the complete prior row
        // separately; unknown/original is not a new negative training label.
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_identity_withdrawn(
            kind TEXT NOT NULL,edition TEXT NOT NULL,authority INTEGER NOT NULL,source_sha TEXT NOT NULL,aperture TEXT NOT NULL,
            scope TEXT NOT NULL,term TEXT NOT NULL,embedding TEXT NOT NULL,positive INTEGER NOT NULL,proof TEXT NOT NULL,
            event TEXT NOT NULL,source_support_json TEXT NOT NULL,taxonomy_pin_json TEXT NOT NULL,label_proof TEXT NOT NULL,
            withdrawal_proof TEXT NOT NULL,PRIMARY KEY(kind,edition,authority,source_sha,aperture,scope,term,proof,label_proof,withdrawal_proof)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_review_source_links (
            edition TEXT NOT NULL,authority INTEGER NOT NULL,source_sha TEXT NOT NULL,location_key TEXT NOT NULL,
            PRIMARY KEY(edition,authority,source_sha,location_key)
        )""")
        db.execSQL("CREATE INDEX IF NOT EXISTS fusion_e08_review_source_sha ON fusion_e08_review_source_links(source_sha,location_key)")
        db.execSQL("CREATE INDEX IF NOT EXISTS fusion_e08_review_location ON fusion_e08_review_source_links(location_key,source_sha)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_feature_projection_state (
            image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
            source_revision TEXT NOT NULL,edition TEXT NOT NULL,authority INTEGER NOT NULL,
            prior_proof TEXT NOT NULL,source_sha TEXT NOT NULL,learning_allowed INTEGER NOT NULL,
            image_required INTEGER NOT NULL,subject_required INTEGER NOT NULL,
            PRIMARY KEY(image_id,source_revision,edition,authority)
        )""")
        db.execSQL("""CREATE INDEX IF NOT EXISTS fusion_e08_projection_original
            ON fusion_e08_feature_projection_state(edition,authority,source_sha)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_feature_recovery (
            image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
            source_revision TEXT NOT NULL,edition TEXT NOT NULL,authority INTEGER NOT NULL,
            prior_proof TEXT NOT NULL,source_sha TEXT NOT NULL,features TEXT NOT NULL,
            PRIMARY KEY(image_id,source_revision,edition,authority)
        )""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_deferred_learning (
            edition TEXT NOT NULL,authority INTEGER NOT NULL,image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
            source_key TEXT NOT NULL,priority INTEGER NOT NULL,attempts INTEGER NOT NULL,next_attempt_ms INTEGER NOT NULL,
            PRIMARY KEY(edition,authority,image_id)
        )""")
        db.execSQL("""CREATE INDEX IF NOT EXISTS fusion_e08_deferred_due
            ON fusion_e08_deferred_learning(edition,authority,next_attempt_ms,priority,image_id)""")
        // Latest exact source change per image, with monotonically increasing
        // sequence. This is a selection aid, not evidence of new learning.
        // No historical event-per-scan log or full catalog backfill.
        db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_e08_owner_field_decisions(
            image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
            source_sha TEXT NOT NULL,proof TEXT NOT NULL,group_id TEXT NOT NULL,term TEXT NOT NULL,scope TEXT NOT NULL,
            name TEXT NOT NULL,included INTEGER NOT NULL,taxonomy_pin TEXT NOT NULL,
            PRIMARY KEY(image_id,source_sha,group_id,scope,term))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_owner_field_teaching_pin ON nexus_e08_owner_field_decisions(source_sha,proof,scope,term,group_id)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_native_rating_decisions(
            image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
            source_sha TEXT NOT NULL,term TEXT NOT NULL,included INTEGER NOT NULL,
            PRIMARY KEY(image_id,source_sha,term))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_native_series_membership(
            image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
            source_revision TEXT NOT NULL,source_sha TEXT NOT NULL,subject_index INTEGER NOT NULL,
            character_id TEXT NOT NULL,character_name TEXT NOT NULL,series_code TEXT NOT NULL,series_name TEXT NOT NULL,
            proof TEXT NOT NULL,owner_confirmed INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(image_id,subject_index))""")
        db.execSQL("""CREATE INDEX IF NOT EXISTS fusion_native_series_by_series
            ON fusion_native_series_membership(series_code,character_id,image_id)""")
        db.execSQL("""CREATE INDEX IF NOT EXISTS fusion_native_series_by_character
            ON fusion_native_series_membership(character_id,image_id)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_native_series_backfill(
            slot INTEGER PRIMARY KEY CHECK(slot=1),after_image INTEGER NOT NULL,complete INTEGER NOT NULL)""")
        db.execSQL("INSERT OR IGNORE INTO fusion_native_series_backfill(slot,after_image,complete) VALUES(1,0,0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nexus_e08_gallery_projection_version(slot INTEGER PRIMARY KEY CHECK(slot=1),version INTEGER NOT NULL)")
        if(!db.rawQuery("SELECT 1 FROM nexus_e08_gallery_projection_version WHERE slot=1 AND version=1",null).use{it.moveToFirst()}){
            // Replay only historical native receipt metadata, not media or
            // E08 interpretation. The existing bounded cursor is resumable.
            db.execSQL("UPDATE fusion_native_series_backfill SET after_image=0,complete=0 WHERE slot=1")
            db.execSQL("INSERT OR REPLACE INTO nexus_e08_gallery_projection_version(slot,version) VALUES(1,1)")
        }
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_native_category_refile(
            image_id INTEGER PRIMARY KEY REFERENCES images(image_id) ON DELETE CASCADE,
            source_sha TEXT NOT NULL,account TEXT NOT NULL,bytes INTEGER NOT NULL,
            route_json TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_recognition_attempt_scope(
            image_id INTEGER PRIMARY KEY REFERENCES images(image_id) ON DELETE CASCADE,
            source_revision TEXT NOT NULL, scope TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_source_changes (
            sequence INTEGER PRIMARY KEY AUTOINCREMENT,
            image_id INTEGER NOT NULL UNIQUE REFERENCES images(image_id) ON DELETE CASCADE
        )""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS fusion_e08_local_source_change
            AFTER UPDATE OF uri,size_bytes,modified_at_ms,last_modified_ms,active ON images
            WHEN NEW.active=1 AND (OLD.active IS NOT NEW.active OR OLD.uri IS NOT NEW.uri OR
                OLD.size_bytes IS NOT NEW.size_bytes OR
                COALESCE(OLD.modified_at_ms,OLD.last_modified_ms) IS NOT COALESCE(NEW.modified_at_ms,NEW.last_modified_ms))
            BEGIN INSERT OR REPLACE INTO fusion_e08_source_changes(image_id) VALUES(NEW.image_id); END""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_population_originals (
            edition TEXT NOT NULL,authority INTEGER NOT NULL,source_sha TEXT NOT NULL,scope TEXT NOT NULL,
            PRIMARY KEY(edition,authority,source_sha,scope)
        )""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_population_raster_features (
            edition TEXT NOT NULL,authority INTEGER NOT NULL,scope TEXT NOT NULL,
            raster_key TEXT NOT NULL,feature_digest TEXT NOT NULL,source_sha TEXT NOT NULL,
            PRIMARY KEY(edition,authority,scope,raster_key,feature_digest)
        )""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_population_moments (
            edition TEXT NOT NULL,authority INTEGER NOT NULL,scope TEXT NOT NULL,count INTEGER NOT NULL,
            sums TEXT NOT NULL,squares TEXT NOT NULL,PRIMARY KEY(edition,authority,scope)
        )""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_e08_concept_epoch (
            slot INTEGER PRIMARY KEY CHECK(slot=1), revision INTEGER NOT NULL, review_revision INTEGER NOT NULL DEFAULT 0
        )""")
        if(!db.rawQuery("PRAGMA table_info(fusion_e08_concept_epoch)",null).use{r->
            var found=false;while(r.moveToNext())if(r.getString(1)=="review_revision")found=true;found
        })db.execSQL("ALTER TABLE fusion_e08_concept_epoch ADD COLUMN review_revision INTEGER NOT NULL DEFAULT 0")
        db.execSQL("INSERT OR IGNORE INTO fusion_e08_concept_epoch(slot,revision,review_revision) VALUES(1,0,0)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS fusion_owner_analysis_review_receipt (
                slot INTEGER PRIMARY KEY CHECK(slot=1),
                pass_owner INTEGER NOT NULL,
                image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
                source_revision TEXT NOT NULL, edition TEXT NOT NULL, authority INTEGER NOT NULL,
                before_main_order INTEGER NOT NULL, before_main_id INTEGER NOT NULL,
                before_independent_order INTEGER NOT NULL, before_independent_id INTEGER NOT NULL,
                after_main_order INTEGER NOT NULL, after_main_id INTEGER NOT NULL,
                after_independent_order INTEGER NOT NULL, after_independent_id INTEGER NOT NULL
            )
        """.trimIndent())
    }

    data class SourceChange(val sequence:Long,val imageId:Int,val order:Long)
    fun correctNativeRating(db:SQLiteDatabase,imageId:Int,sourceSha:String,term:String,name:String,include:Boolean){
        check(db.inTransaction())
        require(term.matches(Regex("RT[0-9]+"))&&sourceSha.matches(Regex("[a-f0-9]{64}")))
        if(include){
            db.delete("fusion_image_canonical_tags","image_id=? AND substr(tag_id,1,2)='RT' AND tag_scope IN ('content_rating','illustration')",arrayOf(imageId.toString()))
            db.execSQL("UPDATE fusion_native_rating_decisions SET included=0 WHERE image_id=? AND source_sha=?",arrayOf(imageId,sourceSha))
            db.insertOrThrow("fusion_image_canonical_tags",null,ContentValues().apply{
                put("image_id",imageId);put("tag_id",term);put("tag_name",name);put("tag_scope","content_rating")
                put("confidence",1.0);put("source","manual");put("added_at_ms",System.currentTimeMillis())
            })
        }else db.delete("fusion_image_canonical_tags","image_id=? AND tag_id=? AND tag_scope IN ('content_rating','illustration')",arrayOf(imageId.toString(),term))
        upsert(db,"fusion_native_rating_decisions",ContentValues().apply{
            put("image_id",imageId);put("source_sha",sourceSha);put("term",term);put("included",if(include)1 else 0)
        })
    }

    fun putSeriesMembership(db:SQLiteDatabase,imageId:Int,revision:String,sha:String,index:Int,
                            identity:CoreOwnerArtworkAnalysis.CanonicalIdentity,proof:String,owner:Boolean){
        check(db.inTransaction())
        require(index>=0&&listOf(revision,sha,proof).all{it.matches(Regex("[a-f0-9]{64}"))})
        upsert(db,"fusion_native_series_membership",ContentValues().apply{
            put("image_id",imageId);put("source_revision",revision);put("source_sha",sha);put("subject_index",index)
            put("character_id",identity.id);put("character_name",identity.name);put("series_code",identity.seriesCode)
            put("series_name",identity.seriesName);put("proof",proof);put("owner_confirmed",if(owner)1 else 0)
        })
    }

    /** The owner's actual exact retained native group, rather than a
     * whole-image or manufactured region embedding, supplies teaching. */
    fun teachExactNativeIdentity(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,imageId:Int,revision:String,
                                 evidence:CoreOwnerArtworkAnalysis.RetainedLearning,subjectIndex:Int,identity:String,
                                 positive:Boolean=true,taxonomyPin:JSONObject?=null){
        val body=JSONObject(evidence.evidence)
        val slots=body.optJSONArray("nativeSubjectSlots")?:return
        val slot=slots.optJSONObject(subjectIndex)?:return
        if(slot.optInt("subjectIndex",-1)!=subjectIndex)return
        val group=slot.optString("group").takeIf{it.isNotBlank()}?:return
        val source=body.optJSONObject("original")?.optString("sha256")?:return
        val features=(recoveredFeatures(db,ref,imageId,revision,evidence.proof)?:body.optJSONObject("learnedFeatures"))
            ?.takeIf{it.optBoolean("learningAllowed")&&it.optInt("groupCount")==slots.length()}?:return
        val subjects=features.optJSONArray("subjects")?:return
        val observed=(0 until subjects.length()).map(subjects::getJSONObject).singleOrNull{
            it.optInt("subjectIndex",-1)==subjectIndex&&it.optString("subject")==group
        }?:return
        val embedding=observed.optJSONArray("embedding")?.takeIf{it.length()>0}?:return
        teachNativeRegion(db,ref,JSONObject().put("schema","nexus.e08-region-review-teaching/1")
            .put("canonicalWrite",false).put("scope","subject").put("source",source).put("aperture",group)
            .put("term",identity).put("reviewReceipt",evidence.proof).put("event","owner-correction")
            .put("positive",positive).put("embedding",embedding).put("decodedRasterWitness",body.optJSONObject("decodedRasterWitness"))
            .put("taxonomyTermPin",taxonomyPin))
        retainReviewSource(db,ref,source,"core-image:$imageId")
    }
    /** Preserve earlier exact feature provenance when a new explicit owner
     * identity verdict arrives before a fresh feature read is possible. */
    fun correctPriorIdentityVerdict(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,source:String,group:String,term:String,include:Boolean,proof:String,singleSubject:Boolean){
        check(db.inTransaction());require(source.matches(Regex("[a-f0-9]{64}"))&&proof.matches(Regex("[a-f0-9]{64}"))&&group.isNotBlank()&&term.matches(Regex("CH[0-9]+")))
        val direct=db.rawQuery("""SELECT 1 FROM fusion_e08_region_teaching WHERE edition=? AND authority=? AND source_sha=? AND aperture=?
            AND scope='subject' AND term=? AND (positive<>? OR COALESCE(NULLIF(label_proof,''),proof)<>?)""",
            arrayOf(ref.edition,ref.authority.toString(),source,group,term,if(include)"1" else "0",proof)).use{it.moveToFirst()}
        var changed=direct
        if(direct)db.execSQL("""UPDATE fusion_e08_region_teaching SET positive=?,label_proof=? WHERE edition=? AND authority=? AND source_sha=?
            AND aperture=? AND scope='subject' AND term=?""",arrayOf(if(include)1 else 0,proof,ref.edition,ref.authority,source,group,term))
        if(include){
            val others=db.rawQuery("""SELECT 1 FROM fusion_e08_region_teaching WHERE edition=? AND authority=? AND source_sha=? AND aperture=?
                AND scope='subject' AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*' AND term<>? AND positive=1 LIMIT 1""",
                arrayOf(ref.edition,ref.authority.toString(),source,group,term)).use{it.moveToFirst()}
            if(others){
                db.execSQL("""UPDATE fusion_e08_region_teaching SET positive=0,label_proof=? WHERE edition=? AND authority=? AND source_sha=? AND aperture=?
                    AND scope='subject' AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*' AND term<>? AND positive=1""",
                    arrayOf(proof,ref.edition,ref.authority,source,group,term));changed=true
            }
        }
        if(singleSubject){
            // Legacy rows are eligible only when their original single
            // subject contract also matches this exact signed subject.
            val legacy=db.rawQuery("""SELECT 1 FROM fusion_e08_concept_review WHERE edition=? AND authority=? AND source_sha=? AND scope='subject'
                AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*' AND ((term=? AND (positive<>? OR COALESCE(NULLIF(label_proof,''),proof)<>?)) OR (?='1' AND term<>? AND positive=1)) LIMIT 1""",
                arrayOf(ref.edition,ref.authority.toString(),source,term,if(include)"1" else "0",proof,if(include)"1" else "0",term)).use{it.moveToFirst()}
            if(legacy){
                db.execSQL("""UPDATE fusion_e08_concept_review SET positive=?,label_proof=? WHERE edition=? AND authority=? AND source_sha=? AND scope='subject' AND term=?""",
                    arrayOf(if(include)1 else 0,proof,ref.edition,ref.authority,source,term))
                if(include)db.execSQL("""UPDATE fusion_e08_concept_review SET positive=0,label_proof=? WHERE edition=? AND authority=? AND source_sha=? AND scope='subject'
                    AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*' AND term<>? AND positive=1""",arrayOf(proof,ref.edition,ref.authority,source,term))
                changed=true
            }
        }
        if(changed){db.execSQL("UPDATE fusion_e08_concept_epoch SET revision=revision+1,review_revision=review_revision+1 WHERE slot=1");bank=null}
    }
    /** A single exactly signed subject was explicitly declared original by
     * the owner. Withdraw obsolete positive identity examples, not peer
     * subjects, actual negative examples, or arbitrary unknown candidates.
     * Complete historical teaching rows remain recoverable in the archive. */
    fun withdrawOriginalIdentityLearning(db:SQLiteDatabase,source:String,group:String,proof:String){
        check(db.inTransaction());require(source.matches(Regex("[a-f0-9]{64}"))&&proof.matches(Regex("[a-f0-9]{64}"))&&group.isNotBlank())
        db.execSQL("""INSERT OR IGNORE INTO fusion_e08_identity_withdrawn
            SELECT 'region',edition,authority,source_sha,aperture,scope,term,embedding,positive,proof,event,source_support_json,taxonomy_pin_json,label_proof,?
            FROM fusion_e08_region_teaching WHERE source_sha=? AND aperture=? AND scope='subject' AND positive=1
                AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*'""",arrayOf(proof,source,group))
        val regional=db.delete("fusion_e08_region_teaching","""source_sha=? AND aperture=? AND scope='subject' AND positive=1
            AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*' AND EXISTS(SELECT 1 FROM fusion_e08_identity_withdrawn h
                WHERE h.kind='region' AND h.edition=fusion_e08_region_teaching.edition AND h.authority=fusion_e08_region_teaching.authority
                AND h.source_sha=fusion_e08_region_teaching.source_sha AND h.aperture=fusion_e08_region_teaching.aperture
                AND h.scope=fusion_e08_region_teaching.scope AND h.term=fusion_e08_region_teaching.term AND h.proof=fusion_e08_region_teaching.proof
                AND h.label_proof=fusion_e08_region_teaching.label_proof AND h.embedding=fusion_e08_region_teaching.embedding
                AND h.positive=fusion_e08_region_teaching.positive AND h.event=fusion_e08_region_teaching.event
                AND h.source_support_json=fusion_e08_region_teaching.source_support_json AND h.taxonomy_pin_json=fusion_e08_region_teaching.taxonomy_pin_json
                AND h.withdrawal_proof=?)""",arrayOf(source,group,proof))
        check(!db.rawQuery("""SELECT 1 FROM fusion_e08_region_teaching WHERE source_sha=? AND aperture=? AND scope='subject' AND positive=1
            AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*' LIMIT 1""",arrayOf(source,group)).use{it.moveToFirst()}){"Identity withdrawal archive could not preserve every exact region row"}
        // Legacy subject teaching was admitted only for an unequivocal
        // single subject. The owner chose Original for precisely that case.
        db.execSQL("""INSERT OR IGNORE INTO fusion_e08_identity_withdrawn
            SELECT 'single',edition,authority,source_sha,'sole-observation',scope,term,embedding,positive,proof,'legacy-review','null',taxonomy_pin_json,label_proof,?
            FROM fusion_e08_concept_review WHERE source_sha=? AND scope='subject' AND positive=1
                AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*'""",arrayOf(proof,source))
        val legacy=db.delete("fusion_e08_concept_review","""source_sha=? AND scope='subject' AND positive=1
            AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*' AND EXISTS(SELECT 1 FROM fusion_e08_identity_withdrawn h
                WHERE h.kind='single' AND h.edition=fusion_e08_concept_review.edition AND h.authority=fusion_e08_concept_review.authority
                AND h.source_sha=fusion_e08_concept_review.source_sha AND h.scope=fusion_e08_concept_review.scope AND h.term=fusion_e08_concept_review.term
                AND h.proof=fusion_e08_concept_review.proof AND h.label_proof=fusion_e08_concept_review.label_proof
                AND h.embedding=fusion_e08_concept_review.embedding AND h.positive=fusion_e08_concept_review.positive
                AND h.taxonomy_pin_json=fusion_e08_concept_review.taxonomy_pin_json AND h.withdrawal_proof=?)""",arrayOf(source,proof))
        check(!db.rawQuery("""SELECT 1 FROM fusion_e08_concept_review WHERE source_sha=? AND scope='subject' AND positive=1
            AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*' LIMIT 1""",arrayOf(source)).use{it.moveToFirst()}){"Identity withdrawal archive could not preserve every exact legacy row"}
        if(regional+legacy>0){db.execSQL("UPDATE fusion_e08_concept_epoch SET revision=revision+1,review_revision=review_revision+1 WHERE slot=1");bank=null}
    }
    private fun validImageCorrectionPin(pin:JSONObject,term:String):Boolean{
        val family=pin.optString("family")
        return pin.optString("schema")=="nexus.signed-k07-image-term/1"&&pin.optString("term")==term&&
            pin.optString("scope")=="image"&&pin.opt("canonicalWrite")==false&&family.matches(Regex("[A-Z]{2}"))&&family !in setOf("CH","SE","RT")&&
            term.startsWith(family)&&pin.optString("namespace").isNotBlank()&&
            listOf("revision","sha256","entryDigest","semanticDigest").all{pin.optString(it).matches(Regex("[a-f0-9]{64}"))}
    }
    /** Exact owner edits are kept by original bytes and native group ID,
     * never inferred from a flat tag union or applied to another subject. */
    fun correctNativeField(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,imageId:Int,revision:String,
                           retained:CoreOwnerArtworkAnalysis.RetainedLearning,field:CoreOwnerArtworkAnalysis.ReviewedField,
                           include:Boolean,selected:Int?):Boolean{
        check(db.inTransaction())
        val body=JSONObject(retained.evidence)
        val sha=body.getJSONObject("original").getString("sha256")
        val slots=body.optJSONArray("nativeSubjectSlots")?:JSONArray()
        val index=if(field.scope=="subject")selected?:if(slots.length()==1)0 else return false
            else if(selected==null)-1 else return false
        val group=if(index>=0){
            val slot=slots.optJSONObject(index)?:return false
            if(slot.optInt("subjectIndex",-1)!=index)return false
            slot.optString("group").takeIf{it.isNotBlank()}?:return false
        }else ""
        val scope=if(index>=0)"character_observed"else "illustration"
        if(field.signedTermPin==null)return false
        if(index<0&&!validImageCorrectionPin(JSONObject(field.signedTermPin),field.term))return false
        if(index>=0&&!db.rawQuery("SELECT prominence FROM fusion_image_subjects WHERE image_id=? AND subject_index=?",
            arrayOf(imageId.toString(),index.toString())).use{it.moveToFirst()&&it.getDouble(0)==slots.getJSONObject(index).getDouble("prominence")})return false
        // Old installations may not yet have materialized this retained
        // exact receipt. Recover its metadata, never recalculate the source.
        if(retainedGalleryProjection(db,imageId,sha)?.proof!=retained.proof){
            val exact=galleryProjection(body,retained.proof)?:return false
            saveGalleryProjection(db,imageId,exact)
        }
        upsert(db,"nexus_e08_owner_field_decisions",ContentValues().apply{
            put("image_id",imageId);put("source_sha",sha);put("proof",retained.proof);put("group_id",group);put("term",field.term)
            put("scope",scope);put("name",field.name);put("included",if(include)1 else 0);put("taxonomy_pin",field.signedTermPin.orEmpty())
        })
        applyOwnerFields(db,imageId,body,retained.proof)
        if(index>=0)teachExactNativeIdentity(db,ref,imageId,revision,retained,index,field.term,include,
            field.signedTermPin?.let(::JSONObject))
        else {
            val pin=JSONObject(field.signedTermPin)
            teachConcept(db,imageId,revision,ref,field.term,include,"illustration",null,pin)
            // A temporary feature-read failure must not keep an older
            // contrary personal label in the exact same source/edition.
            // This changes supervision only on an already reviewed real
            // source embedding, never on a model-generated observation.
            // Its original feature proof (and exact retained region bag)
            // stays intact; the current personal verdict has its own proof.
            val old=db.rawQuery("""SELECT 1 FROM fusion_e08_concept_review WHERE edition=? AND authority=? AND source_sha=?
                AND scope='image' AND term=? AND (positive<>? OR COALESCE(NULLIF(label_proof,''),proof)<>? OR taxonomy_pin_json<>?)""",
                arrayOf(ref.edition,ref.authority.toString(),sha,field.term,if(include)"1" else "0",retained.proof,pin.toString())).use{it.moveToFirst()}
            if(old){
                db.execSQL("""UPDATE fusion_e08_concept_review SET positive=?,label_proof=?,taxonomy_pin_json=? WHERE edition=? AND authority=? AND source_sha=? AND scope='image' AND term=?""",
                    arrayOf(if(include)1 else 0,retained.proof,pin.toString(),ref.edition,ref.authority,sha,field.term))
                db.execSQL("UPDATE fusion_e08_concept_epoch SET revision=revision+1,review_revision=review_revision+1 WHERE slot=1");bank=null
            }
        }
        return true
    }

    /** Reapply only exact affected groups, retaining all other observations.
     * A changed subject partition cannot be silently reinterpreted using an
     * old ordinal. The signed group ID and original bytes must still agree. */
    private fun applyOwnerFields(db:SQLiteDatabase,image:Int,evidence:JSONObject,proof:String){
        val sha=evidence.getJSONObject("original").getString("sha256")
        val projection=retainedGalleryProjection(db,image,sha)?:return
        // New native receipts must first have supplied their own projection.
        if(projection.proof!=proof)return
        val slots=evidence.optJSONArray("nativeSubjectSlots")?:JSONArray()
        val groups=projection.subjects.mapValues{it.value.toMutableSet()}.toMutableMap()
        data class Field(val id:String,val name:String,val scope:String,val group:String,val include:Boolean)
        val decisions=db.rawQuery("""SELECT term,name,scope,group_id,included FROM nexus_e08_owner_field_decisions
            WHERE image_id=? AND source_sha=?""",arrayOf(image.toString(),sha)).use{r->buildList{
            while(r.moveToNext())add(Field(r.getString(0),r.getString(1),r.getString(2),r.getString(3),r.getInt(4)==1))
        }}
        if(decisions.isEmpty())return
        val subjectTerms=linkedMapOf<String,String>()
        for(field in decisions){
            if(field.scope=="illustration"&&field.group.isEmpty()){
                db.delete("fusion_image_canonical_tags","image_id=? AND tag_id=? AND tag_scope='illustration'",arrayOf(image.toString(),field.id))
                if(field.include)writeOwnerFieldTag(db,image,field.id,field.name,field.scope)
                continue
            }
            if(field.scope!="character_observed")continue
            val matches=(0 until slots.length()).filter{slots.getJSONObject(it).optString("group")==field.group&&slots.getJSONObject(it).optInt("subjectIndex",-1)==it}
            val index=matches.singleOrNull()?:continue
            val observed=db.rawQuery("SELECT observations_json FROM fusion_image_subjects WHERE image_id=? AND subject_index=?",
                arrayOf(image.toString(),index.toString())).use{r->if(r.moveToFirst())JSONObject(r.getString(0))else null}?:continue
            val tags=groups[index]?:continue
            if(field.include){observed.put(field.id,1.0);tags.add(field.id)}else{observed.remove(field.id);tags.remove(field.id)}
            db.execSQL("UPDATE fusion_image_subjects SET observations_json=?,updated_at_ms=? WHERE image_id=? AND subject_index=?",
                arrayOf(observed.toString(),System.currentTimeMillis(),image,index))
            subjectTerms[field.id]=field.name
        }
        // Keep a tag still supported by any other subject. Only an explicit
        // positive owner correction gets manual provenance; another subject's
        // unaffected machine observation retains its original confidence.
        for((term,name)in subjectTerms){
            if(groups.values.none{term in it})
                db.delete("fusion_image_canonical_tags","image_id=? AND tag_id=? AND tag_scope='character_observed'",arrayOf(image.toString(),term))
            else if(decisions.any{decision->decision.scope=="character_observed"&&decision.id==term&&decision.include&&
                    (0 until slots.length()).any{i->slots.getJSONObject(i).optString("group")==decision.group&&term in groups[i].orEmpty()}})
                writeOwnerFieldTag(db,image,term,name,"character_observed")
            else {
                // A former owner-positive label may now be rejected for
                // its own group but still valid on a peer. Do not retain
                // false owner provenance; restore the actual surviving
                // native comparison's confidence and label.
                val accepted=evidence.optJSONArray("acceptedTags")?:JSONArray()
                val native=(0 until accepted.length()).map(accepted::getJSONObject).filter{row->
                    row.optString("term")==term&&row.optString("scope")=="character_observed"&&
                        term in groups[row.optInt("subjectIndex",-1)].orEmpty()
                }.maxByOrNull{it.optDouble("confidence",0.0)}
                if(native!=null){
                    db.delete("fusion_image_canonical_tags","image_id=? AND tag_id=? AND tag_scope='character_observed' AND source='manual'",
                        arrayOf(image.toString(),term))
                    db.execSQL("""INSERT OR IGNORE INTO fusion_image_canonical_tags
                        (image_id,tag_id,tag_name,tag_scope,confidence,source,added_at_ms) VALUES(?,?,?,?,?,?,?)""",
                        arrayOf(image,term,native.optString("name",name),"character_observed",
                            native.getDouble("confidence"),"e08-native",System.currentTimeMillis()))
                }
            }
        }
        saveGalleryProjection(db,image,GalleryProjection(sha,proof,groups.mapValues{it.value.toSet()}))
    }

    private fun writeOwnerFieldTag(db:SQLiteDatabase,image:Int,id:String,name:String,scope:String){
        db.delete("fusion_image_canonical_tags","image_id=? AND tag_id=? AND tag_scope=?",arrayOf(image.toString(),id,scope))
        db.insertOrThrow("fusion_image_canonical_tags",null,ContentValues().apply{
            put("image_id",image);put("tag_id",id);put("tag_name",name);put("tag_scope",scope)
            put("confidence",1.0);put("source","manual");put("added_at_ms",System.currentTimeMillis())
        })
    }

    fun recognitionScope(ref:CoreOwnerArtworkAnalysis.Ref,roster:String,reviewDigest:String):String{
        require(roster.matches(Regex("[a-f0-9]{64}"))&&(reviewDigest.isEmpty()||reviewDigest.matches(Regex("[a-f0-9]{64}"))))
        return ref.encode()+":"+roster+":"+reviewDigest
    }
    /** A new open-set candidate can affect any unresolved identity, even
     * one absent from the previous shortlist. Never revisit completed
     * filing or a human-resolved subject merely because the roster grew. */
    fun requeueUnresolved(db:SQLiteDatabase,scope:String):Int{
        check(db.inTransaction())
        // An ordinary raw geometry observation before the first semantic
        // bank exists is not an owner Review obligation. A changed exact
        // producer/roster re-admits only that specifically deferred work.
        val waiting=db.update("fusion_automation_state",ContentValues().apply{
            put("state","pending");put("pipeline_complete",0);put("organization_complete",0);put("needs_review",0)
            put("last_error","");put("updated_at_ms",System.currentTimeMillis())
        },"""state='waiting_for_knowledge' AND last_error='e08-semantic-bank-not-yet-qualified'
            AND EXISTS (SELECT 1 FROM images i WHERE i.image_id=fusion_automation_state.image_id AND i.active=1)
            AND NOT EXISTS (SELECT 1 FROM fusion_e08_recognition_attempt_scope a WHERE a.image_id=fusion_automation_state.image_id AND a.scope=?)""",
            arrayOf(scope))
        return waiting+db.update("fusion_automation_state",ContentValues().apply{
            put("state","pending");put("pipeline_complete",0);put("organization_complete",0)
            put("needs_review",1);put("updated_at_ms",System.currentTimeMillis())
        },"""state='review_pending' AND organization_complete=0
            AND EXISTS (SELECT 1 FROM images i WHERE i.image_id=fusion_automation_state.image_id AND i.active=1)
            AND EXISTS (SELECT 1 FROM fusion_native_recognition_evidence e WHERE e.image_id=fusion_automation_state.image_id)
            AND EXISTS (SELECT 1 FROM review_items r WHERE r.image_id=fusion_automation_state.image_id AND r.status='pending'
                AND r.review_type='owner_analysis_review' AND (r.correction_json IS NULL OR r.correction_json='{}'))
            AND NOT EXISTS (SELECT 1 FROM review_items other WHERE other.image_id=fusion_automation_state.image_id
                AND other.status='pending' AND other.review_type<>'owner_analysis_review')
            AND NOT EXISTS (SELECT 1 FROM fusion_image_subjects s WHERE s.image_id=fusion_automation_state.image_id AND s.status IN ('corrected','original_character'))
            AND NOT EXISTS (SELECT 1 FROM fusion_image_canonical_tags t WHERE t.image_id=fusion_automation_state.image_id AND t.source='manual')
            AND NOT EXISTS (SELECT 1 FROM fusion_native_rating_decisions d WHERE d.image_id=fusion_automation_state.image_id)
            AND NOT EXISTS (SELECT 1 FROM fusion_e08_recognition_attempt_scope a WHERE a.image_id=fusion_automation_state.image_id AND a.scope=?)""",
            arrayOf(scope))
    }
    fun sourceChanged(db:SQLiteDatabase,imageId:Int){
        check(db.inTransaction())
        db.execSQL("INSERT OR REPLACE INTO fusion_e08_source_changes(image_id) VALUES(?)",arrayOf(imageId))
    }
    fun nextSourceChange(db:SQLiteDatabase,after:Long):SourceChange?=
        db.rawQuery("""SELECT c.sequence,c.image_id,i.imported_order FROM fusion_e08_source_changes c
            JOIN images i ON i.image_id=c.image_id WHERE c.sequence>? ORDER BY c.sequence LIMIT 1""",arrayOf(after.toString())).use{
            if(it.moveToFirst())SourceChange(it.getLong(0),it.getInt(1),it.getLong(2))else null
        }

    // One cached immutable snapshot per actual producer, rebuilt only after
    // an explicit correction or process restart; no scan of Library originals.
    private data class ConceptBank(val ref:CoreOwnerArtworkAnalysis.Ref,val epoch:Long,val snapshot:CoreOwnerArtworkAnalysis.ConceptSnapshot?)
    @Volatile private var bank:ConceptBank?=null
    private data class ReviewedRows(val ref:CoreOwnerArtworkAnalysis.Ref,val revision:Long,val rows:String,val digest:String)
    @Volatile private var reviewed:ReviewedRows?=null
    fun conceptExamples(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref):String?=conceptSnapshot(db,ref)?.wire()
    fun conceptSnapshot(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref):CoreOwnerArtworkAnalysis.ConceptSnapshot?{
        fun epoch()=db.rawQuery("SELECT revision FROM fusion_e08_concept_epoch WHERE slot=1",null).use{
            check(it.moveToFirst());it.getLong(0)
        }
        val version=epoch()
        bank?.takeIf{it.ref==ref&&it.epoch==version}?.let{return it.snapshot}
        val reviewVersion=db.rawQuery("SELECT review_revision FROM fusion_e08_concept_epoch WHERE slot=1",null).use{
            check(it.moveToFirst());it.getLong(0)
        }
        val learning=reviewed?.takeIf{it.ref==ref&&it.revision==reviewVersion}?:run{
            val rows=JSONArray()
            val sourceGroups=db.rawQuery("""SELECT source_sha,location_key FROM fusion_e08_review_source_links
                WHERE edition=? AND authority=? ORDER BY source_sha,location_key""",arrayOf(ref.edition,ref.authority.toString())).use{cursor->
                CoreE08SourceGroups.group(sequence{while(cursor.moveToNext())yield(cursor.getString(0) to cursor.getString(1))})
            }
            val historicalBags=hashMapOf<Pair<String,String>,JSONArray?>()
            db.rawQuery("""SELECT r.source_sha,r.scope,r.term,r.embedding,r.positive,'sole-observation' AS aperture,
            COALESCE(NULLIF(r.taxonomy_pin_json,'null'), (SELECT CASE WHEN COUNT(DISTINCT d.taxonomy_pin)=1 THEN MIN(d.taxonomy_pin)
                WHEN COUNT(DISTINCT d.taxonomy_pin)>1 THEN '{}' ELSE NULL END FROM nexus_e08_owner_field_decisions d
                WHERE r.scope='image' AND d.source_sha=r.source_sha AND d.proof=COALESCE(NULLIF(r.label_proof,''),r.proof) AND d.term=r.term
                    AND d.scope='illustration' AND d.group_id=''),'null') AS taxonomy_pin_json,
            COALESCE(b.region_embeddings,'null') AS image_regions,r.proof AS source_proof FROM fusion_e08_concept_review r
            LEFT JOIN fusion_e08_image_review_bags b ON r.edition=b.edition AND r.authority=b.authority
                 AND r.source_sha=b.source_sha AND r.proof=b.proof AND r.scope='image'
            WHERE r.edition=? AND r.authority=? UNION ALL
            SELECT source_sha,scope,term,embedding,positive,aperture,taxonomy_pin_json,'null' AS image_regions,proof AS source_proof FROM fusion_e08_region_teaching
            WHERE edition=? AND authority=? ORDER BY source_sha,scope,term,aperture""",
            arrayOf(ref.edition,ref.authority.toString(),ref.edition,ref.authority.toString())).use{cursor->
            while(cursor.moveToNext())rows.put(JSONObject().put("source",cursor.getString(0))
                .put("scope",cursor.getString(1)).put("term",cursor.getString(2))
                .put("embedding",JSONArray(cursor.getString(3))).put("positive",cursor.getInt(4)==1)
                .put("aperture",cursor.getString(5)).put("qualificationGroup",sourceGroups[cursor.getString(0)]?:cursor.getString(0)).apply{
                    val pin=cursor.getString(6);if(pin!="null")put("taxonomyTermPin",JSONObject(pin))
                    val bag=cursor.getString(7)
                    if(bag!="null")put("imageRegions",JSONArray(bag))
                    else if(cursor.getString(1)=="image"){
                        val key=cursor.getString(0) to cursor.getString(8)
                        if(!historicalBags.containsKey(key))historicalBags[key]=historicalImageBag(db,ref,key.first,key.second)
                        historicalBags[key]?.let{put("imageRegions",it)}
                    }
                })
            }
            val raw=rows.toString()
            ReviewedRows(ref,reviewVersion,raw,java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8)).joinToString(""){b->"%02x".format(b.toInt()and 255)}).also{reviewed=it}
        }
        val population=JSONObject()
        db.rawQuery("""SELECT scope,count,sums,squares FROM fusion_e08_population_moments
            WHERE edition=? AND authority=?""",arrayOf(ref.edition,ref.authority.toString())).use{cursor->
            while(cursor.moveToNext())population.put(cursor.getString(0),JSONObject().put("count",cursor.getLong(1))
                .put("sum",JSONArray(cursor.getString(2))).put("squares",JSONArray(cursor.getString(3))))
        }
        val value=if(learning.rows=="[]"&&population.length()==0)null else CoreOwnerArtworkAnalysis.ConceptSnapshot(learning.rows,learning.digest,population.toString())
        if(version==epoch())bank=ConceptBank(ref,version,value)
        return value
    }

    /** Old explicit review labels already retained exact source links. Join
     * only those reviewed originals and their exact proof; no whole-Library
     * scan, inference, re-review, or original-media transfer. Reviewed-row
     * snapshots reuse this projection until a real supervision change. */
    private fun historicalImageBag(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,source:String,proof:String):JSONArray?{
        val locations=db.rawQuery("""SELECT location_key FROM fusion_e08_review_source_links
            WHERE edition=? AND authority=? AND source_sha=?""",arrayOf(ref.edition,ref.authority.toString(),source)).use{cursor->
            buildList{while(cursor.moveToNext()){
                val key=cursor.getString(0)
                if(key.startsWith("core-image:"))key.removePrefix("core-image:").toIntOrNull()?.takeIf{it>0}?.let{imageId->add(imageId)}
            }}
        }
        for(image in locations.distinct()){
            val retained=db.rawQuery("""SELECT source_revision,evidence FROM fusion_native_recognition_evidence
                WHERE image_id=? AND edition=? AND authority=? AND proof=? LIMIT 1""",
                arrayOf(image.toString(),ref.edition,ref.authority.toString(),proof)).use{cursor->
                if(cursor.moveToFirst())cursor.getString(0) to JSONObject(cursor.getString(1))else null
            }?:continue
            val evidence=retained.second
            if(evidence.optJSONObject("original")?.optString("sha256")!=source||
                evidence.optString("interpretation")!="grounded-interpretation")continue
            val features=recoveredFeatures(db,ref,image,retained.first,proof)?:evidence.optJSONObject("learnedFeatures")?:continue
            CoreE08SceneBag.from(features)?.let{return it}
        }
        return null
    }

    /** One unlabeled contribution per exact original and scope. A
     * losslessly re-encoded raster with the identical actual projected
     * feature vector is also one numerical observation, not a new
     * independent example. This never applies perceptual duplicate guesses. */
    private fun observePopulation(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,evidence:JSONObject):Boolean{
        val learned=evidence.optJSONObject("learnedFeatures")?.takeIf{it.optBoolean("learningAllowed")}?:return false
        var changed=false
        val source=evidence.getJSONObject("original").getString("sha256")
        val raster=CoreE08RasterWitness.key(evidence.optJSONObject("decodedRasterWitness"),source)
        fun retain(scope:String,vectors:List<JSONArray>){
            val mean=CoreE08LearningRecovery.normalizedMean(vectors)?:return
            val d=mean.size
            val previous=db.rawQuery("""SELECT count,sums,squares FROM fusion_e08_population_moments
                WHERE edition=? AND authority=? AND scope=?""",arrayOf(ref.edition,ref.authority.toString(),scope)).use{
                if(it.moveToFirst())Triple(it.getLong(0),JSONArray(it.getString(1)),JSONArray(it.getString(2)))else null
            }
            if(previous!=null&&(previous.second.length()!=d||previous.third.length()!=d))return
            val inserted=db.insertWithOnConflict("fusion_e08_population_originals",null,ContentValues().apply{
                put("edition",ref.edition);put("authority",ref.authority);put("source_sha",source);put("scope",scope)
            },SQLiteDatabase.CONFLICT_IGNORE)
            if(inserted<0)return
            if(raster!=null){
                val digest=CoreE08LearningRecovery.exactFeatureDigest(mean)
                val independent=db.insertWithOnConflict("fusion_e08_population_raster_features",null,ContentValues().apply{
                    put("edition",ref.edition);put("authority",ref.authority);put("scope",scope)
                    put("raster_key",raster);put("feature_digest",digest);put("source_sha",source)
                },SQLiteDatabase.CONFLICT_IGNORE)>=0
                // Same decoder samples alone are not sufficient: a changed
                // actual perception context can produce a distinct vector.
                // Preserve that view if its exact numerical witness differs.
                // The source scope is terminal either way, so future runs
                // neither download it again nor claim a new increment.
                if(!independent)return
            }
            val sums=JSONArray();val squares=JSONArray()
            for(i in 0 until d){sums.put((previous?.second?.getDouble(i)?:0.0)+mean[i])
                squares.put((previous?.third?.getDouble(i)?:0.0)+mean[i]*mean[i])}
            upsert(db,"fusion_e08_population_moments",ContentValues().apply{
                put("edition",ref.edition);put("authority",ref.authority);put("scope",scope)
                put("count",(previous?.first?:0L)+1L);put("sums",sums.toString());put("squares",squares.toString())
            })
            db.execSQL("UPDATE fusion_e08_concept_epoch SET revision=revision+1 WHERE slot=1");bank=null;changed=true
        }
        learned.optJSONArray("image")?.let{retain("image",listOf(it))}
        val subjects=learned.getJSONArray("subjects")
        retain("subject",(0 until subjects.length()).mapNotNull{subjects.getJSONObject(it).optJSONArray("embedding")})
        return changed
    }

    private fun retainReviewSource(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,source:String,location:String):Boolean=
        db.insertWithOnConflict("fusion_e08_review_source_links",null,ContentValues().apply{
            put("edition",ref.edition);put("authority",ref.authority);put("source_sha",source);put("location_key",location)
        },SQLiteDatabase.CONFLICT_IGNORE)>=0

    /** The app invokes this only after exact retained native Review has
     * verified the actual chosen candidate and immutable source. Distinct
     * subjects from one original never overwrite each other's teaching. */
    fun teachNativeRegion(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,row:JSONObject){
        check(db.inTransaction())
        require(row.getString("schema")=="nexus.e08-region-review-teaching/1"&&row.get("canonicalWrite")==false)
        val source=row.getString("source");val aperture=row.getString("aperture");val term=row.getString("term")
        val proof=row.getString("reviewReceipt");val event=row.getString("event")
        require(source.matches(Regex("[a-f0-9]{64}"))&&proof.matches(Regex("[a-f0-9]{64}"))&&
            aperture.isNotBlank()&&term.matches(Regex("[A-Za-z][A-Za-z0-9._:-]*"))&&row.getString("scope")=="subject")
        CoreE08RasterWitness.key(row.optJSONObject("decodedRasterWitness"),source)?.let{retainReviewSource(db,ref,source,it)}
        row.optString("sourceLocation").takeIf{it.matches(Regex("[a-f0-9]{64}"))}?.let{
            retainReviewSource(db,ref,source,"retained-review:$it")
        }
        val taxonomy=row.optJSONObject("taxonomyTermPin")
        if(taxonomy!=null){
            require(taxonomy.getString("schema")=="nexus.signed-k07-subject-term/1"&&taxonomy.getString("term")==term&&
                taxonomy.getString("scope")=="subject"&&taxonomy.get("canonicalWrite")==false&&
                listOf("revision","sha256","entryDigest").all{taxonomy.getString(it).matches(Regex("[a-f0-9]{64}"))}&&
                taxonomy.getString("namespace").isNotBlank()&&term.startsWith(taxonomy.getString("family"))&&
                !term.matches(Regex("CH[0-9]+")))
        }
        val support=row.optJSONObject("sourceSupport")
        if(support!=null){
            require(support.getString("schema")=="nexus.reviewed-source-region/1"&&support.getString("encoding")=="zlib-delta-varint-half-open-runs/1"&&
                support.getString("sourceSha256")==source&&support.getString("aperture")==aperture&&support.getBoolean("actualOriginalSupport")&&
                !support.getBoolean("claimsCanonicalTruth")&&support.getString("runDigest").matches(Regex("[a-f0-9]{64}"))&&
                support.getLong("sourcePixelCount")>0&&support.getLong("runCount")>0&&support.getJSONArray("sourceExtent").length()==2)
        }
        val vector=row.getJSONArray("embedding")
        require(vector.length()>0&&(0 until vector.length()).all{vector.getDouble(it).isFinite()})
        if(row.getBoolean("positive")&&term.matches(Regex("CH[0-9]+")))db.execSQL("""UPDATE fusion_e08_region_teaching SET positive=0,label_proof=?
            WHERE edition=? AND authority=? AND source_sha=? AND aperture=? AND scope='subject' AND term GLOB 'CH[0-9]*' AND substr(term,3) NOT GLOB '*[^0-9]*' AND term<>? AND positive=1""",
            arrayOf(proof,ref.edition,ref.authority,source,aperture,term))
        upsert(db,"fusion_e08_region_teaching",ContentValues().apply{
            put("edition",ref.edition);put("authority",ref.authority);put("source_sha",source);put("aperture",aperture)
            put("scope","subject");put("term",term);put("embedding",vector.toString());put("positive",if(row.getBoolean("positive"))1 else 0);put("proof",proof);put("label_proof",proof);put("event",event)
            put("source_support_json",support?.toString()?:"null")
            put("taxonomy_pin_json",taxonomy?.toString()?:"null")
        })
        db.execSQL("UPDATE fusion_e08_concept_epoch SET revision=revision+1,review_revision=review_revision+1 WHERE slot=1")
        bank=null
    }

    /** Train only on an explicit owner correction of a currently verified
     * source. A legacy subject index is not interchangeable with native
     * masks; until that correction is explicitly region-bound, only a
     * single unequivocal subject can be joined safely. */
    fun teachConcept(db:SQLiteDatabase,imageId:Int,sourceRevision:String,
                           ref:CoreOwnerArtworkAnalysis.Ref,tag:String,include:Boolean,scope:String,subjectIndex:Int?,taxonomyPin:JSONObject?=null){
        check(db.inTransaction())
        if(!tag.matches(Regex("[A-Za-z][A-Za-z0-9._:-]*")))return
        val row=db.rawQuery("""SELECT proof,evidence FROM fusion_native_recognition_evidence
            WHERE image_id=? AND source_revision=? AND edition=? AND authority=?""",
            arrayOf(imageId.toString(),sourceRevision,ref.edition,ref.authority.toString())).use{
            if(it.moveToFirst())it.getString(0) to JSONObject(it.getString(1)) else null
        }?:return
        val evidence=row.second
        val features=(recoveredFeatures(db,ref,imageId,sourceRevision,row.first)?:evidence.optJSONObject("learnedFeatures"))
            ?.takeIf{it.optBoolean("learningAllowed")}?:return
        val source=evidence.optJSONObject("original")?.optString("sha256")?.takeIf{it.matches(Regex("[a-f0-9]{64}"))}?:return
        val (kind,embedding)=if(scope in setOf("illustration","content_rating")&&subjectIndex==null){
            "image" to features.optJSONArray("image")
        }else if(subjectIndex==0&&scope=="character_observed"){
            val subjects=features.optJSONArray("subjects")?:return
            if(features.optInt("groupCount")!=1||subjects.length()!=1||subjects.getJSONObject(0).optInt("subjectIndex",-1)!=subjectIndex)return
            "subject" to subjects.getJSONObject(0).optJSONArray("embedding")
        }else return
        if(embedding==null||embedding.length()==0)return
        // Only the owner's exact signed image-field correction supplies this
        // pin. Never derive it from a predicted observation, source tag, or
        // unreviewed acquisition. Existing older review rows stay readable.
        if(taxonomyPin!=null)require(kind=="image"&&scope=="illustration"&&validImageCorrectionPin(taxonomyPin,tag))
        val data=ContentValues().apply{
            put("edition",ref.edition);put("authority",ref.authority);put("source_sha",source)
            put("scope",kind);put("term",tag);put("embedding",embedding.toString())
            put("positive",if(include)1 else 0);put("proof",row.first);put("label_proof",row.first);put("taxonomy_pin_json",taxonomyPin?.toString()?:"null")
        }
        if(kind=="subject"&&include&&tag.matches(Regex("CH[0-9]+"))){
            // Exact single-subject identity replacements retract the former
            // positive teaching decision without touching unrelated tags.
            db.execSQL("""UPDATE fusion_e08_concept_review SET positive=0,proof=?
                WHERE edition=? AND authority=? AND source_sha=? AND scope='subject'
                AND term GLOB 'CH[0-9]*' AND term<>? AND positive=1""",
                arrayOf(row.first,ref.edition,ref.authority,source,tag))
        }
        upsert(db,"fusion_e08_concept_review",data)
        if(kind=="image"&&evidence.optString("interpretation")=="grounded-interpretation"){
            CoreE08SceneBag.from(features)?.let{bag->retainImageReviewBag(db,ref,source,row.first,bag)}
        }

        retainReviewSource(db,ref,source,"core-image:$imageId")
        CoreE08RasterWitness.key(evidence.optJSONObject("decodedRasterWitness"),source)?.let{retainReviewSource(db,ref,source,it)}
        // The next actual native E08 run fits from the updated retained
        // supervision. Repeated corrections replace the exact prior event.
        db.execSQL("UPDATE fusion_e08_concept_epoch SET revision=revision+1,review_revision=review_revision+1 WHERE slot=1")
        bank=null
    }

    private fun retainImageReviewBag(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,source:String,
                                     proof:String,bag:JSONArray):Boolean=
        db.insertWithOnConflict("fusion_e08_image_review_bags",null,ContentValues().apply{
            put("edition",ref.edition);put("authority",ref.authority);put("source_sha",source)
            put("proof",proof);put("region_embeddings",bag.toString())
        },SQLiteDatabase.CONFLICT_IGNORE)>=0

    /** Human review projection only. Never combine one subject's attributes
     * with another subject or turn a candidate into a canonical tag. */
    fun nativeSuggestions(raw:String):List<String>{
        val evidence=JSONObject(raw)
        val result=mutableListOf<String>()
        CoreE08ReviewPriority.publicationHint(evidence)?.let(result::add)
        CoreE08ReviewPriority.cosplayerHint(evidence)?.let(result::add)
        fun rows(label:String,value:JSONObject?){
            val list=value?.optJSONArray("rows")?:return
            for(i in 0 until list.length()){
                val row=list.getJSONObject(i)
                val observed=row.getJSONObject("observation")
                if(observed.optString("status")!="accepted")continue
                val terms=observed.optJSONArray("values")?:continue
                if(terms.length()==0)continue
                result.add(label+" · "+row.getString("family")+": "+(0 until terms.length()).joinToString(", "){terms.getString(it)})
            }
        }
        val subjects=evidence.getJSONArray("subjects")
        for(i in 0 until subjects.length()){
            val subject=subjects.getJSONObject(i)
            val label="Subject "+(i+1)
            CoreE08ReviewPriority.calibratedComparisonHint(evidence,i)?.let{result.add(label+" · "+it)}
            if(!subject.isNull("identity")&&subject.optString("status")=="identified-inferred")
                result.add(label+" · Identity candidate: "+subject.getString("identity"))
            val members=subject.optJSONArray("members")?:continue
            if(subject.isNull("identity")){
                val context=CoreE08ReviewPriority.contextHint(evidence,i)
                if(context!=null)result.add(label+" · Review first (held scene context, not identified): "+context)
                else CoreE08ReviewPriority.consensus(members)?.let{result.add(label+" · Review first ("+it.explanation()+"): "+it.identity)}
            }
            for(j in 0 until members.length())rows(label+" · Region "+(j+1),members.getJSONObject(j).optJSONObject("characterization"))
        }
        rows("Illustration",evidence.optJSONObject("scene"))
        val proposals=evidence.optJSONArray("learnedConceptProposals")
        for(i in 0 until (proposals?.length()?:0)){
            val row=proposals!!.getJSONObject(i)
            val contrast=row.optJSONObject("identityContrastEvidence")
            if(contrast!=null&&contrast.optBoolean("sourceDisjoint")&&contrast.opt("confidenceCalibrated")==false&&
                contrast.opt("exclusionAuthority")==false&&contrast.optDouble("margin",0.0)<0.0)continue
            val label=if(row.optString("scope")=="image")"Illustration" else "Subject "+(row.optInt("subjectIndex")+1)
            // Numerical retrieval proposals are explicitly distinct from the
            // calibrated taxonomy observations above.
            result.add(label+" · learned suggestion: "+row.getString("term"))
        }
        val local=evidence.optJSONObject("provisionalLocalAttributes")?.takeIf{
            it.optString("schema")=="nexus.core-provisional-local-attribute-evidence/1"&&it.optBoolean("provisionalOnly")&&
                it.opt("canonicalWrite")==false&&it.opt("subjectIdentityEstablished")==false
        }?.optJSONArray("regions")
        for(i in 0 until (local?.length()?:0)){
            val row=local!!.getJSONObject(i)
            val bounds=row.getJSONArray("sourceBounds")
            result.add("Review-only local contrast · "+row.getString("term")+" · original "+bounds.getLong(0)+", "+bounds.getLong(1)+
                " · "+bounds.getLong(2)+" × "+bounds.getLong(3))
        }
        val open=evidence.optJSONObject("groundedOpenConcepts")?.takeIf{
            it.optString("schema")=="nexus.core-grounded-open-concept-evidence/1"&&it.optBoolean("provisionalOnly")&&
                it.opt("canonicalWrite")==false&&it.opt("automaticFilingAuthority")==false
        }?.optJSONArray("regions")
        for(i in 0 until (open?.length()?:0)){
            val row=open!!.getJSONObject(i)
            val bounds=row.getJSONArray("sourceBounds")
            result.add("Independently named local concept · "+row.getString("name")+" · Review-only · original "+
                bounds.getLong(0)+", "+bounds.getLong(1)+" · "+bounds.getLong(2)+" × "+bounds.getLong(3))
        }
        val weakSemantic=evidence.optJSONObject("ordinarySemanticCandidates")?.takeIf{
            it.optString("schema")=="nexus.e08-ordinary-semantic-candidates/1"&&it.opt("canonicalWrite")==false&&
                it.opt("semanticLabelEstablished")==false
        }?.optJSONArray("observations")
        for(i in 0 until (weakSemantic?.length()?:0)){
            val row=weakSemantic!!.getJSONObject(i)
            val bounds=row.optJSONArray("sourceBounds")?:continue
            if(bounds.length()!=4||row.optString("scope") !in setOf("local-candidate","image-candidate")||row.opt("canonicalWrite")!=false)continue
            if(row.optString("scope")=="image-candidate"){
                if(row.optString("taxonomyScope")=="image")result.add("Held-qualified whole-image association · "+
                    row.optString("name",row.getString("concept"))+" · no regional or subject authority")
                continue
            }
            result.add("Held-qualified local proposal · "+row.optString("name",row.getString("concept"))+" · original "+
                bounds.getLong(0)+", "+bounds.getLong(1)+" · "+bounds.getLong(2)+" × "+bounds.getLong(3)+(if(row.optString("taxonomyScope")=="image")" · Inferred image observation; region uncertain"
                    else row.optJSONObject("subjectAssociation")?.let{" · Subject "+(it.getInt("subjectIndex")+1)+" (inferred association; attribute region uncertain)"}?:" · Unassigned region; Review only"))
        }
        // A frozen raw encoder can reveal several connected appearance
        // components without a previously signed subject continuation.
        // Present only their actual geometry, never fabricate a person or
        // a relationship/interaction that those apertures cannot establish.
        val geometry=evidence.optJSONObject("ordinarySemanticCandidates")?.takeIf{
            it.optString("schema")=="nexus.e08-ordinary-semantic-candidates/1"&&it.opt("canonicalWrite")==false&&
                it.opt("semanticLabelEstablished")==false&&it.opt("subjectEstablished")==false
        }
        val geometryFrame=if(geometry?.optBoolean("coordinateFrameVerified")==true)"original" else "oriented image"
        val geometryProposals=geometry?.optJSONArray("subjectProposals")
        for(i in 0 until (geometryProposals?.length()?:0)){
            val candidate=geometryProposals!!.optJSONObject(i)?:continue
            val bounds=candidate.optJSONArray("sourceBounds")?:continue
            if(bounds.length()!=4||candidate.opt("subjectEstablished")!=false||candidate.opt("localizedRegionGroundTruth")!=false||
                candidate.opt("canonicalWrite")!=false)continue
            result.add("Unidentified appearance component "+(i+1)+" · Review only · "+geometryFrame+" "+
                bounds.getLong(0)+", "+bounds.getLong(1)+" · "+bounds.getLong(2)+" × "+bounds.getLong(3))
        }
        if(geometry?.optBoolean("localGeometryComplete")==true){
            val instances=geometry.optJSONArray("localInstances")
            val candidates=hashMapOf<String,String>()
            val names=hashMapOf<String,String>()
            for(i in 0 until (weakSemantic?.length()?:0)){
                val row=weakSemantic!!.getJSONObject(i)
                names[row.getString("concept")]=row.optString("name",row.getString("concept"))
            }
            for(i in 0 until (instances?.length()?:0)){
                val row=instances!!.optJSONObject(i)?:continue
                val bounds=row.optJSONArray("sourceBounds")?:continue
                if(bounds.length()!=4||row.opt("semanticLabelEstablished")!=false||row.opt("localizedRegionGroundTruth")!=false||
                    row.opt("canonicalWrite")!=false)continue
                val concept=row.getString("concept");val label=names[concept]?:concept
                val id=row.getString("id")
                candidates[id]=label
                result.add("Connected local proposal · "+label+" · "+geometryFrame+" "+bounds.getLong(0)+", "+bounds.getLong(1)+
                    " · "+bounds.getLong(2)+" × "+bounds.getLong(3)+" · semantic/subject association unconfirmed")
            }
            val relations=geometry.optJSONArray("observedRelations")
            for(i in 0 until (relations?.length()?:0)){
                val row=relations!!.optJSONObject(i)?:continue
                val first=candidates[row.optString("a")]?:continue;val second=candidates[row.optString("b")]?:continue
                if(row.opt("semanticRelationEstablished")!=false||row.opt("canonicalWrite")!=false||
                    row.optString("kind") !in setOf("adjacent","overlap","ordered-neighbor"))continue
                result.add("Sampled geometry only · "+first+" / "+second+" · "+row.getString("kind"))
            }
        }
        val ordinaryAttributes=evidence.optJSONObject("ordinaryAttributeCandidates")?.takeIf{
            it.optString("schema")=="nexus.e08-ordinary-attribute-candidates/1"&&it.opt("sourceLevelOnly")==true&&
                it.opt("localAttributeEstablished")==false&&it.opt("confidenceCalibrated")==false&&
                it.opt("canonicalWrite")==false&&it.opt("automaticFilingAuthority")==false
        }?.optJSONArray("candidates")
        for(i in 0 until (ordinaryAttributes?.length()?:0)){
            val row=ordinaryAttributes!!.getJSONObject(i)
            if(row.opt("candidateOnly")!=true||row.opt("semanticLabelEstablished")!=false||row.opt("heldUsedByFit")!=false)continue
            val subject=row.optString("scope")=="subject"
            val subjectIndex=row.optInt("subjectIndex",-1)
            if(subject&&(row.opt("identityDisjointHeld")!=true||subjectIndex<0||
                    CoreE08ReviewPriority.subjectRegionMap(evidence)[row.optInt("matchedRegion",-1)]!=subjectIndex))continue
            result.add((if(subject)"Subject "+(subjectIndex+1) else "Illustration")+" · held "+(if(subject)"cross-Character" else "source")+" visual contrast · "+
                row.getString("name")+" ("+row.getString("term")+") · Review only")
        }
        val ordinaryCandidates=evidence.optJSONObject("ordinaryIdentityCandidates")?.takeIf{
            it.optString("schema")=="nexus.e08-ordinary-identity-candidates/1"&&it.opt("automaticFilingAuthority")==false&&
                it.opt("canonicalWrite")==false&&it.opt("subjectIdentityEstablished")==false&&it.opt("confidenceCalibrated")==false
        }?.optJSONArray("candidates")
        for(i in 0 until (ordinaryCandidates?.length()?:0)){
            val row=ordinaryCandidates!!.getJSONObject(i)
            if(row.opt("sourceLevelOnly")!=true||row.opt("heldUsedByFit")!=false||row.opt("subjectIdentityEstablished")!=false)continue
            val basis=if(row.optString("basis")=="owner-confirmed-single-identity-contrast")"held owner identity contrasts"
                else "held weak publication associations"
            result.add("Whole-original candidate · "+row.getString("name")+" ("+row.getString("identity")+") · "+basis+" · compare, not identified")
        }
        val recurring=evidence.optJSONObject("ordinaryVisualMotifs")?.takeIf{
            it.optString("schema")=="nexus.core-ordinary-motif-evidence/1"&&it.optBoolean("provisionalOnly")&&
                it.opt("semanticLabelEstablished")==false&&it.opt("canonicalWrite")==false&&it.opt("automaticFilingAuthority")==false
        }?.optJSONArray("observations")
        for(i in 0 until (recurring?.length()?:0)){
            val row=recurring!!.getJSONObject(i)
            if(row.opt("heldTransferObserved")!=true||row.opt("semanticLabelEstablished")!=false)continue
            val key=row.optString("id")
            if(key.length!=64)continue
            // A stable visual-vocabulary cue can prioritize comparing these
            // regions during ordinary Review, without asking the owner to
            // supply a label for each image or pretending it is a new tag.
            val topics=row.optJSONArray("associatedPublicationTopics")
            val associated=if(topics!=null)(0 until topics.length()).mapNotNull{j->
                topics.optJSONObject(j)?.takeIf{it.opt("sourceLevelOnly")==true&&it.opt("semanticLabelEstablished")==false}
                    ?.optString("topic")?.takeIf(String::isNotBlank)
            }else emptyList()
            result.add("Recurring visual pattern · region "+(row.optInt("region")+1)+" · "+key.take(12)+
                if(associated.isEmpty())" · unnamed" else " · source-topic associations (not local labels): "+associated.joinToString(", "))
        }
        return result
    }

    private fun upsert(db: SQLiteDatabase, table: String, values: ContentValues) {
        if (db.insertWithOnConflict(table,null,values,SQLiteDatabase.CONFLICT_REPLACE) == -1L)
            throw SQLiteException("Could not save an exact Core Analysis observation.")
    }

    fun retainedLearning(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,imageId:Int,revision:String?):CoreOwnerArtworkAnalysis.RetainedLearning?{
        if(revision==null)return null
        return db.rawQuery("""SELECT proof,evidence FROM fusion_native_recognition_evidence
            WHERE image_id=? AND source_revision=? AND edition=? AND authority=?""",
            arrayOf(imageId.toString(),revision,ref.edition,ref.authority.toString())).use{
            if(it.moveToFirst())CoreOwnerArtworkAnalysis.RetainedLearning(it.getString(0),it.getString(1))else null
        }
    }
    private fun recoveredFeatures(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,imageId:Int,revision:String,proof:String):JSONObject?=
        db.rawQuery("""SELECT features FROM fusion_e08_feature_recovery
            WHERE image_id=? AND source_revision=? AND edition=? AND authority=? AND prior_proof=?""",
            arrayOf(imageId.toString(),revision,ref.edition,ref.authority.toString(),proof)).use{
            if(it.moveToFirst())JSONObject(it.getString(0))else null
        }

    private fun markProjection(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,imageId:Int,revision:String,
                               proof:String,source:String,features:JSONObject){
        val required=CoreE08LearningRecovery.requirements(features)?:return
        upsert(db,"fusion_e08_feature_projection_state",ContentValues().apply{
            put("image_id",imageId);put("source_revision",revision);put("edition",ref.edition);put("authority",ref.authority)
            put("prior_proof",proof);put("source_sha",source);put("learning_allowed",if(required.allowed)1 else 0)
            put("image_required",if(required.image)1 else 0);put("subject_required",if(required.subject)1 else 0)
        })
    }

    fun alreadyObserved(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,imageId:Int,revision:String?,sha:String?):Boolean{
        fun acquired(source:String?,scope:String)=source!=null&&db.rawQuery("""SELECT 1 FROM fusion_e08_population_originals
            WHERE edition=? AND authority=? AND source_sha=? AND scope=? LIMIT 1""",
            arrayOf(ref.edition,ref.authority.toString(),source,scope)).use{it.moveToFirst()}
        val imageKnown=acquired(sha,"image")
        if(imageKnown&&acquired(sha,"subject"))return true
        // New work has an exact proof-bound compact state. Avoid parsing
        // the potentially large recognition receipt during every scan.
        val state=if(revision==null)null else db.rawQuery("""SELECT s.source_sha,s.learning_allowed,s.image_required,s.subject_required
            FROM fusion_e08_feature_projection_state s JOIN fusion_native_recognition_evidence n
              ON n.image_id=s.image_id AND n.source_revision=s.source_revision AND n.edition=s.edition AND n.authority=s.authority AND n.proof=s.prior_proof
            WHERE s.image_id=? AND s.source_revision=? AND s.edition=? AND s.authority=?""",
            arrayOf(imageId.toString(),revision,ref.edition,ref.authority.toString())).use{
            if(it.moveToFirst())it.getString(0) to CoreE08LearningRecovery.Requirements(it.getInt(1)==1,it.getInt(2)==1,it.getInt(3)==1)else null
        }
        if(state!=null){
            if(sha!=null&&sha!=state.first)return false
            return state.second.complete(acquired(state.first,"image"),acquired(state.first,"subject"))
        }
        // Historical receipts have no compact projection state yet. Reopen
        // only that exact retained record, not Library bytes.
        val retained=retainedLearning(db,ref,imageId,revision)
        if(retained==null){
            // Image-only acquisition is not proof that the subject scope
            // finished. A byte-identical Library alias can reuse a complete
            // proof-bound projection from another location, including a
            // verified scenery/zero-vector result, without decoding again.
            if(sha==null)return false
            val subjectKnown=acquired(sha,"subject")
            return db.rawQuery("""SELECT s.learning_allowed,s.image_required,s.subject_required
                FROM fusion_e08_feature_projection_state s JOIN fusion_native_recognition_evidence n
                  ON n.image_id=s.image_id AND n.source_revision=s.source_revision AND n.edition=s.edition AND n.authority=s.authority AND n.proof=s.prior_proof
                WHERE s.edition=? AND s.authority=? AND s.source_sha=?""",
                arrayOf(ref.edition,ref.authority.toString(),sha)).use{r->
                var done=false
                while(r.moveToNext()&&!done)done=CoreE08LearningRecovery.Requirements(r.getInt(0)==1,r.getInt(1)==1,r.getInt(2)==1).complete(imageKnown,subjectKnown)
                done
            }
        }
        val evidence=JSONObject(retained.evidence)
        val source=evidence.optJSONObject("original")?.optString("sha256")
        if(sha!=null&&source!=sha)return false
        val projected=if(revision!=null)recoveredFeatures(db,ref,imageId,revision,retained.proof)
            ?:evidence.optJSONObject("learnedFeatures") else null
        return CoreE08LearningRecovery.complete(projected,acquired(source,"image"),acquired(source,"subject"),true)
    }

    data class DeferredLearning(val imageId:Int,val sourceKey:String,val priority:Int,val attempts:Long)
    fun deferredDue(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,now:Long):DeferredLearning?=
        db.rawQuery("""SELECT image_id,source_key,priority,attempts FROM fusion_e08_deferred_learning
            WHERE edition=? AND authority=? AND next_attempt_ms<=?
            ORDER BY priority DESC,next_attempt_ms ASC,image_id ASC LIMIT 1""",
            arrayOf(ref.edition,ref.authority.toString(),now.toString())).use{
            if(it.moveToFirst())DeferredLearning(it.getInt(0),it.getString(1),it.getInt(2),it.getLong(3))else null
        }
    fun nextDeferredAt(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref):Long?=
        db.rawQuery("""SELECT MIN(next_attempt_ms) FROM fusion_e08_deferred_learning WHERE edition=? AND authority=?""",
            arrayOf(ref.edition,ref.authority.toString())).use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
    fun deferredCurrent(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,image:Int,sourceKey:String):Boolean=
        db.rawQuery("""SELECT 1 FROM fusion_e08_deferred_learning WHERE edition=? AND authority=? AND image_id=? AND source_key=?""",
            arrayOf(ref.edition,ref.authority.toString(),image.toString(),sourceKey)).use{it.moveToFirst()}
    fun clearDeferred(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,image:Int){
        check(db.inTransaction())
        db.delete("fusion_e08_deferred_learning","edition=? AND authority=? AND image_id=?",
            arrayOf(ref.edition,ref.authority.toString(),image.toString()))
    }
    fun deferLearning(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,image:Int,sourceKey:String,priority:Int,now:Long,providerRetry:Long?){
        check(db.inTransaction())
        require(priority in setOf(CoreE08DeferredLearning.ORIGINAL,CoreE08DeferredLearning.RETAINED)&&sourceKey.matches(Regex("[a-f0-9]{64}")))
        val previous=db.rawQuery("""SELECT attempts FROM fusion_e08_deferred_learning WHERE edition=? AND authority=? AND image_id=? AND source_key=?""",
            arrayOf(ref.edition,ref.authority.toString(),image.toString(),sourceKey)).use{if(it.moveToFirst())it.getLong(0)else 0L}
        val attempts=previous.coerceAtMost(Long.MAX_VALUE-1)+1
        upsert(db,"fusion_e08_deferred_learning",ContentValues().apply{
            put("edition",ref.edition);put("authority",ref.authority);put("image_id",image);put("source_key",sourceKey)
            put("priority",priority);put("attempts",attempts)
            put("next_attempt_ms",CoreE08DeferredLearning.nextAttempt(now,attempts,providerRetry,priority==CoreE08DeferredLearning.RETAINED))
        })
    }

    /** Persist a projection separately from the original signed recognition
     * receipt. No new filing, tag, or Review state; the earlier proof is
     * immutable and corrections can consume exact recovered features. */
    fun retainRecoveredLearning(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,imageId:Int,revision:String,
                                 retained:CoreOwnerArtworkAnalysis.RetainedLearning,raw:String):Boolean{
        check(db.inTransaction())
        require(retainedLearning(db,ref,imageId,revision)==retained){"Retained recognition changed before feature recovery"}
        val old=JSONObject(retained.evidence);val source=old.getJSONObject("original").getString("sha256")
        val features=CoreE08LearningRecovery.verify(old,retained.proof,JSONObject(raw))
        upsert(db,"fusion_e08_feature_recovery",ContentValues().apply{
            put("image_id",imageId);put("source_revision",revision);put("edition",ref.edition);put("authority",ref.authority)
            put("prior_proof",retained.proof);put("source_sha",source);put("features",features.toString())
        })
        markProjection(db,ref,imageId,revision,retained.proof,source,features)
        // A prior owner image label may now have a complete exact recovered
        // subject partition. Reuse that label immediately rather than wait
        // for another review or advance an unrelated population epoch.
        if(old.optString("interpretation")=="grounded-interpretation"&&db.rawQuery(
            """SELECT 1 FROM fusion_e08_concept_review WHERE edition=? AND authority=? AND source_sha=?
                AND scope='image' AND proof=? LIMIT 1""",arrayOf(ref.edition,ref.authority.toString(),source,retained.proof)
        ).use{it.moveToFirst()}){
            val bag=CoreE08SceneBag.from(features)
            if(bag!=null&&retainImageReviewBag(db,ref,source,retained.proof,bag)){
                db.execSQL("UPDATE fusion_e08_concept_epoch SET revision=revision+1,review_revision=review_revision+1 WHERE slot=1")
                bank=null
            }
        }

        return observePopulation(db,ref,JSONObject().put("original",old.getJSONObject("original")).put("learnedFeatures",features)
            .also{old.optJSONObject("decodedRasterWitness")?.let{witness->it.put("decodedRasterWitness",witness)}})
    }

    /** Materialize the native observations into the existing searchable
     * Core metadata without unioning subjects or trampling manual decisions.
     * E08's original structured/native evidence remains authoritative. */
    /** Compact derivative of accepted E08 per-subject terms. Exact bytes
     * rather than a URI hold valid metadata across a verified remote move. */
    data class GalleryProjection(val sha:String,val proof:String,val subjects:Map<Int,Set<String>>)
    private fun galleryProjection(evidence:JSONObject,proof:String):GalleryProjection?{
        val sha=evidence.optJSONObject("original")?.optString("sha256")?:return null
        if(evidence.optString("schema")!="nexus.core-native-recognition/1"||
            !sha.matches(Regex("[a-f0-9]{64}"))||!proof.matches(Regex("[a-f0-9]{64}")))return null
        val accepted=evidence.optJSONArray("acceptedTags")?:JSONArray()
        val slots=evidence.optJSONArray("nativeSubjectSlots")?:JSONArray()
        val groups=linkedMapOf<Int,MutableSet<String>>()
        for(i in 0 until slots.length()){
            if(slots.getJSONObject(i).optInt("subjectIndex",-1)!=i)return null
            groups[i]=linkedSetOf()
        }
        for(i in 0 until accepted.length()){
            val row=accepted.getJSONObject(i)
            val index=row.optInt("subjectIndex",-1)
            if(index<0||row.optString("scope")!="character_observed"||row.optDouble("confidence",0.0)<0.65)continue
            val term=row.optString("term").takeIf(String::isNotBlank)?:continue
            groups[index]?.add(term)
        }
        return GalleryProjection(sha,proof,groups.mapValues{it.value.toSet()})
    }
    private fun saveGalleryProjection(db:SQLiteDatabase,image:Int,value:GalleryProjection){
        val subjects=JSONObject()
        value.subjects.forEach{(index,tags)->subjects.put(index.toString(),JSONArray(tags.sorted()))}
        db.execSQL("INSERT OR REPLACE INTO nexus_e08_gallery_projection(image_id,source_sha,proof,subjects) VALUES(?,?,?,?)",
            arrayOf(image,value.sha,value.proof,subjects.toString()))
    }
    /** Older native receipts can be recovered without opening source media.
     * Always take the actually last projected result, never combine prior
     * model candidates or legacy classifier groups. */
    fun retainedGalleryProjection(db:SQLiteDatabase,image:Int,sourceSha:String,retain:Boolean=false):GalleryProjection?{
        val found=db.rawQuery("SELECT source_sha,proof,subjects FROM nexus_e08_gallery_projection WHERE image_id=?",
            arrayOf(image.toString())).use{r->if(!r.moveToFirst())null else{
            val rows=JSONObject(r.getString(2))
            GalleryProjection(r.getString(0),r.getString(1),rows.keys().asSequence().associate{key->
                val a=rows.getJSONArray(key);key.toInt() to (0 until a.length()).map(a::getString).toSet()
            })
        }}
        if(found!=null)return found.takeIf{it.sha==sourceSha}
        val latest=db.rawQuery("SELECT proof,evidence FROM fusion_native_recognition_evidence WHERE image_id=? ORDER BY rowid DESC LIMIT 1",
            arrayOf(image.toString())).use{r->if(r.moveToFirst())runCatching{galleryProjection(JSONObject(r.getString(1)),r.getString(0))}.getOrNull()else null}
            ?:return null
        if(retain)saveGalleryProjection(db,image,latest)
        return latest.takeIf{it.sha==sourceSha}
    }

    private fun projectNative(db:SQLiteDatabase,imageId:Int,evidence:JSONObject){
        val tags=evidence.optJSONArray("acceptedTags")?:return
        val slots=evidence.optJSONArray("nativeSubjectSlots")?:JSONArray()
        // New evidence replaces only the previous E08-derived tags. A
        // manual content classification always wins over a machine update.
        db.delete("fusion_image_canonical_tags","image_id=? AND source='e08-native'",arrayOf(imageId.toString()))
        val manual=db.rawQuery("""SELECT 1 FROM fusion_image_canonical_tags WHERE image_id=? AND source='manual' LIMIT 1""",
            arrayOf(imageId.toString())).use{it.moveToFirst()}
        val corrected=db.rawQuery("""SELECT 1 FROM fusion_image_subjects WHERE image_id=? AND status IN ('corrected','original_character') LIMIT 1""",
            arrayOf(imageId.toString())).use{it.moveToFirst()}
        val groups=Array(slots.length()){JSONObject()}
        val flat=linkedMapOf<Pair<String,String>,Pair<Double,String>>()
        for(i in 0 until tags.length()){
            val row=tags.getJSONObject(i);val id=row.getString("term");val scope=row.getString("scope")
            val confidence=row.getDouble("confidence")
            require(confidence.isFinite()&&confidence in 0.0..1.0)
            if(!row.isNull("subjectIndex")){
                val index=row.getInt("subjectIndex");require(index in groups.indices&&scope=="character_observed")
                val obj=groups[index];obj.put(id,maxOf(confidence,obj.optDouble(id,0.0)))
            }else require(scope in setOf("illustration","content_rating"))
            if(scope=="content_rating"&&db.rawQuery("SELECT 1 FROM fusion_native_rating_decisions WHERE image_id=? AND source_sha=? AND term=? AND included=0",
                arrayOf(imageId.toString(),evidence.getJSONObject("original").getString("sha256"),id)).use{it.moveToFirst()})continue
            val key=id to scope;if(confidence>=(flat[key]?.first?:0.0))flat[key]=confidence to row.optString("name",id)
        }
        // Human-resolved subjects or manual tag edits might refer to older
        // region partitions. Never silently remap them to a new subject.
        if(!manual&&!corrected&&evidence.has("nativeSubjectSlots")){
            db.delete("fusion_image_subjects","image_id=?",arrayOf(imageId.toString()))
            val accepted=evidence.optJSONArray("acceptedSeriesSubjects")
            val recognized=if(accepted!=null)(0 until accepted.length()).map(accepted::getJSONObject).associateBy{it.getInt("subjectIndex")}
                else evidence.optJSONArray("filingSubjects")?.let{a->(0 until a.length()).associateWith(a::getJSONObject)}.orEmpty()
            val native=evidence.getJSONArray("subjects")
            for(i in groups.indices){
                val slot=slots.getJSONObject(i);require(slot.getInt("subjectIndex")==i)
                val resolution=native.getJSONObject(i)
                val candidates=JSONArray();val members=resolution.getJSONArray("members")
                var best=0.0
                for(j in 0 until members.length()){
                    val lead=members.getJSONObject(j).optJSONObject("rankSummary")?.optJSONObject("best")?:continue
                    val probability=lead.optDouble("probability",0.0)
                    if(probability.isFinite()&&probability in 0.0..1.0)best=maxOf(best,probability)
                    candidates.put(lead)
                }
                val match=recognized[i]?.optString("identity")?.takeIf{it.isNotBlank()}
                db.insertOrThrow("fusion_image_subjects",null,ContentValues().apply{
                    put("image_id",imageId);put("subject_index",i);put("prominence",slot.getDouble("prominence"))
                    put("observations_json",groups[i].toString());put("candidates_json",candidates.toString())
                    if(match!=null&&resolution.optString("identity")==match)put("resolved_character_id",match)
                    put("resolution_confidence",best);put("status",if(match!=null)"resolved" else "unresolved")
                    put("updated_at_ms",System.currentTimeMillis())
                })
            }
        }
        for((key,observed)in flat){
            val (id,scope)=key;val(confidence,name)=observed
            db.execSQL("""INSERT OR IGNORE INTO nexus_retired_tag_evidence
                SELECT image_id,tag_id,tag_name,tag_scope,confidence,source,added_at_ms
                FROM fusion_image_canonical_tags WHERE image_id=? AND tag_id=? AND tag_scope=?
                AND source NOT IN ('manual','e08-native')""",arrayOf(imageId.toString(),id,scope))
            db.delete("fusion_image_canonical_tags","image_id=? AND tag_id=? AND tag_scope=? AND source NOT IN ('manual','e08-native')",
                arrayOf(imageId.toString(),id,scope))
            db.execSQL("""INSERT OR IGNORE INTO fusion_image_canonical_tags
                (image_id,tag_id,tag_name,tag_scope,confidence,source,added_at_ms)
                SELECT ?,?,?,?,?,?,? WHERE NOT EXISTS (SELECT 1 FROM fusion_image_canonical_tags
                WHERE image_id=? AND source='manual' AND ((tag_id=? AND tag_scope=?) OR
                (?='content_rating' AND substr(tag_id,1,2)='RT' AND tag_scope IN ('content_rating','illustration'))))""",
                arrayOf(imageId,id,name,scope,confidence,"e08-native",System.currentTimeMillis(),imageId,id,scope,scope))
        }
    }

    fun save(db: SQLiteDatabase, imageId: Int, sourceRevision: String, ref: CoreOwnerArtworkAnalysis.Ref,
             result: CoreOwnerArtworkAnalysis.Result, suggestions: List<String>,
             passOwner: Long?, step: AutomationSourcePolicy.CompletionStep?):Boolean {
        check(db.inTransaction())
        var populationAcquired=false
        require(result.edition == ref.edition && sourceRevision.matches(Regex("[a-f0-9]{64}")) &&
            result.receiptSha.matches(Regex("[a-f0-9]{64}")) && (result.aesthetic == null || result.aesthetic in 0.0..100.0) &&
            (!result.abstained || result.aesthetic == null))
        upsert(db, "fusion_owner_analysis_evidence", ContentValues().apply {
            put("image_id", imageId); put("source_revision", sourceRevision)
            put("edition", ref.edition); put("authority", ref.authority)
            put("proof", result.receiptSha); put("score", result.aesthetic)
            put("suggestions", JSONArray(suggestions).toString()); put("abstained", if (result.abstained) 1 else 0)
        })
        result.nativeRecognition?.let { raw ->
            val evidence=JSONObject(raw)
            require(evidence.getString("schema")=="nexus.core-native-recognition/1"&&
                evidence.getJSONObject("original").getString("sha256")==result.sourceSha)
            upsert(db,"fusion_native_recognition_evidence",ContentValues().apply {
                put("image_id",imageId);put("source_revision",sourceRevision);put("edition",ref.edition)
                put("authority",ref.authority);put("proof",result.receiptSha);put("evidence",raw)
            })
            val roster=evidence.optString("recognitionRosterDigest")
            if(roster.matches(Regex("[a-f0-9]{64}"))){
                val scope=recognitionScope(ref,roster,evidence.optString("recognitionReviewDigest"))
                upsert(db,"fusion_e08_recognition_attempt_scope",ContentValues().apply{
                    put("image_id",imageId);put("source_revision",sourceRevision);put("scope",scope)
                })
            }
            // Previously reviewed sources can acquire the exact new raster
            // witness on an ordinary reanalysis. Never add millions of
            // unreviewed Library originals to the reviewed fit grouping.
            CoreE08RasterWitness.key(evidence.optJSONObject("decodedRasterWitness"),result.sourceSha)?.let{key->
                val reviewed=db.rawQuery("""SELECT 1 FROM fusion_e08_region_teaching WHERE edition=? AND authority=? AND source_sha=?
                    UNION ALL SELECT 1 FROM fusion_e08_concept_review WHERE edition=? AND authority=? AND source_sha=? LIMIT 1""",
                    arrayOf(ref.edition,ref.authority.toString(),result.sourceSha,ref.edition,ref.authority.toString(),result.sourceSha)).use{it.moveToFirst()}
                if(reviewed&&retainReviewSource(db,ref,result.sourceSha,key)){
                    db.execSQL("UPDATE fusion_e08_concept_epoch SET revision=revision+1,review_revision=review_revision+1 WHERE slot=1");bank=null
                }
            }
            CoreE08InferredImageObservations.replace(db,imageId,result.sourceSha,result.receiptSha,evidence.optJSONObject("ordinarySemanticCandidates"))
            CoreE08InferredImageObservations.replaceSubjects(db,imageId,result.sourceSha,result.receiptSha,evidence)
            // Weak publisher-positive / unlabeled regional qualification does
            // not erase prior signed observations or verified identity.
            if(!evidence.optBoolean("ordinaryWeakSemanticOnly")){
            projectNative(db,imageId,evidence)
            galleryProjection(evidence,result.receiptSha)?.let{saveGalleryProjection(db,imageId,it)}
                ?:db.delete("nexus_e08_gallery_projection","image_id=?",arrayOf(imageId.toString()))
            applyOwnerFields(db,imageId,evidence,result.receiptSha)
            // Exact source bytes, not a row ID or legacy roster, hold the
            // membership across a verified move. A different original
            // cannot inherit the prior identity.
            db.delete("fusion_native_series_membership","image_id=? AND source_sha<>?",arrayOf(imageId.toString(),result.sourceSha))
            val manual=db.rawQuery("SELECT 1 FROM fusion_image_subjects WHERE image_id=? AND status IN ('corrected','original_character') LIMIT 1",arrayOf(imageId.toString())).use{it.moveToFirst()}
            if(!manual){
                db.delete("fusion_native_series_membership","image_id=?",arrayOf(imageId.toString()))
                val accepted=evidence.optJSONArray("acceptedSeriesSubjects")
                if(accepted!=null){
                    for(i in 0 until accepted.length()){
                        val subject=accepted.getJSONObject(i);val index=subject.getInt("subjectIndex")
                        val actual=evidence.getJSONArray("subjects").getJSONObject(index)
                        if(actual.optString("status")=="identified-inferred"&&actual.optString("identity")==subject.optString("identity")){
                            putSeriesMembership(db,imageId,sourceRevision,result.sourceSha,index,
                                CoreOwnerArtworkAnalysis.CanonicalIdentity(subject.getString("identity"),subject.getString("name"),
                                    subject.getString("seriesCode"),subject.getString("series")),result.receiptSha,false)
                        }
                    }
                }else result.nativeRoute?.subjects?.forEachIndexed{index,subject->
                    putSeriesMembership(db,imageId,sourceRevision,result.sourceSha,index,
                        CoreOwnerArtworkAnalysis.CanonicalIdentity(subject.identity,subject.name,subject.seriesCode,subject.seriesName),result.receiptSha,false)
                }
            }else db.execSQL("UPDATE fusion_native_series_membership SET source_revision=? WHERE image_id=? AND source_sha=?",
                arrayOf(sourceRevision,imageId,result.sourceSha))
            evidence.optJSONObject("learnedFeatures")?.let{markProjection(db,ref,imageId,sourceRevision,result.receiptSha,result.sourceSha,it)}
            if(CoreE08Junk.suppressMembership(db,imageId,result.sourceSha,sourceRevision))
                db.delete("fusion_native_series_membership","image_id=?",arrayOf(imageId.toString()))
            populationAcquired=observePopulation(db,ref,evidence)
            }
        }
        if (passOwner == null || step == null) return populationAcquired
        require(step.imageId == imageId)
        upsert(db, "fusion_owner_analysis_review_receipt", ContentValues().apply {
            put("slot", 1); put("pass_owner", passOwner)
            put("image_id", imageId); put("source_revision", sourceRevision)
            put("edition", ref.edition); put("authority", ref.authority)
            fun cursor(prefix: String, value: AutomationSourcePolicy.Cursor) {
                put(prefix + "_main_order", value.main.order); put(prefix + "_main_id", value.main.id)
                put(prefix + "_independent_order", value.independent.order); put(prefix + "_independent_id", value.independent.id)
            }
            cursor("before",step.before); cursor("after",step.after)
        })
        return populationAcquired
    }

    fun read(db: SQLiteDatabase, imageId: Int, revision: String, ref: CoreOwnerArtworkAnalysis.Ref): Saved? =
        db.rawQuery("""
            SELECT score,suggestions,proof,abstained FROM fusion_owner_analysis_evidence
            WHERE image_id=? AND source_revision=? AND edition=? AND authority=?
        """.trimIndent(), arrayOf(imageId.toString(),revision,ref.edition,ref.authority.toString())).use { row ->
            if (!row.moveToFirst()) return@use null
            val proof=row.getString(2)
            if(!proof.matches(Regex("[a-f0-9]{64}"))||row.getType(3)!=Cursor.FIELD_TYPE_INTEGER||
                row.getLong(3) !in 0L..1L)return@use null
            val abstained=row.getInt(3)==1
            val score=when(row.getType(0)){
                Cursor.FIELD_TYPE_NULL->null
                Cursor.FIELD_TYPE_FLOAT,Cursor.FIELD_TYPE_INTEGER->row.getDouble(0).takeIf{!abstained&&it.isFinite()&&it in 0.0..100.0}
                    ?:return@use null
                else->return@use null
            }
            val labels = JSONArray(row.getString(1))
            Saved(score,List(labels.length(),labels::getString),proof,abstained)
        }

    data class Receipt(val step: AutomationSourcePolicy.CompletionStep, val sourceRevision: String)

    fun pending(db: SQLiteDatabase, owner: Long, before: AutomationSourcePolicy.Cursor,
                ref: CoreOwnerArtworkAnalysis.Ref): Receipt? = db.rawQuery("""
        SELECT r.image_id,r.source_revision,r.after_main_order,r.after_main_id,
               r.after_independent_order,r.after_independent_id
          FROM fusion_owner_analysis_review_receipt r
          JOIN images i ON i.image_id=r.image_id
          JOIN fusion_owner_analysis_evidence e ON e.image_id=r.image_id AND e.source_revision=r.source_revision
               AND e.edition=r.edition AND e.authority=r.authority
         WHERE r.slot=1 AND r.pass_owner=? AND r.edition=? AND r.authority=?
           AND r.before_main_order=? AND r.before_main_id=?
           AND r.before_independent_order=? AND r.before_independent_id=?
           AND i.active=1 AND i.imported_order=CASE
             WHEN r.after_main_order<>r.before_main_order OR r.after_main_id<>r.before_main_id
             THEN r.after_main_order ELSE r.after_independent_order END
    """.trimIndent(), arrayOf(owner.toString(),ref.edition,ref.authority.toString(),
        before.main.order.toString(),before.main.id.toString(),
        before.independent.order.toString(),before.independent.id.toString())).use { row ->
        if (!row.moveToFirst()) return@use null
        val after = AutomationSourcePolicy.Cursor(
            AutomationSourcePolicy.Key(row.getLong(2),row.getInt(3)),
            AutomationSourcePolicy.Key(row.getLong(4),row.getInt(5)))
        val step = try { AutomationSourcePolicy.CompletionStep(before,after) }
        catch (_: IllegalArgumentException) { return@use null }
        if (step.imageId != row.getInt(0)) return@use null
        Receipt(step,row.getString(1))
    }
}
