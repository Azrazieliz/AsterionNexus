package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase

/** Exact, factual observations only. This port cannot manufacture an owner
 * score from an Analysis quality estimate, a favourite, or an automation result. */
object CorePreferenceEvidence {
    data class Facet(val role:String,val key:String,val value:String)
    /** Optional exact canonical presentation metadata. These are descriptive
     * source facts only; they never become model features or owner votes. */
    data class TierIdentity(val category:String,val id:String,val name:String,val aliases:List<String> = emptyList())
    data class Work(val sha:String,val facets:List<Facet>,val category:String?=null,val identitiesReviewed:Boolean=false,
                   val tierIdentities:List<TierIdentity> = emptyList(),val tierClassifications:Set<String> = emptySet())
    data class OwnerEvent(val work:Work,val score:Int?,val time:Long,val dimension:String?=null)
    interface Port {
        fun prediction(work:Work):Prediction?
        /** An actual display uses the same operational qualification as the
         * ordinary prediction. Provisional fits remain study-only. */
        fun predictionDisplay(work:Work):Prediction?=prediction(work)
        fun projection(work:Work):Projection
        fun projectionCurrent(projection:Projection):Boolean=true
        fun changed(domain:String,since:Long,after:String,limit:Int):List<String>
        fun changedThrough(domain:String,since:Long,through:Long,after:String,limit:Int):List<String> = changed(domain,since,after,limit)
        fun revision():Long
        /** Model implementation changes do not become owner evidence. */
        fun predictionGeneration():String=""
        fun calibrationRevision(domain:String):Long=0L
        fun ownerJudgement(sha:String):OwnerJudgement?
        fun nudge()
        fun record(event:OwnerEvent)
        fun correct(work:Work,revision:Long,observedAt:Long)
    }
    data class Prediction(val score:Int,val confidence:Double,val examples:Int,val revision:Long,
        val displayedConfidence:Double=confidence,val calibrationCohorts:Int?=null,val provisional:Boolean=false)
    data class Projection(val domain:String,val terms:Set<String>,val prediction:Prediction?,val dependencyRevision:Long=-1)
    data class OwnerJudgement(val score:Int?,val observedAt:Long)
    /** The new typed-axis dependency includes predecessor indexes that
     * only retained exact facet terms. Range is the canonical JSON prefix,
     * not LIKE (values may contain SQL wildcard characters). */
    fun dependencyRange(term:String):Pair<String,String>? {
        val raw=when{
            term.startsWith("transfer:family:")->term.removePrefix("transfer:family:")
            term.startsWith("contrast:family:")->term.removePrefix("contrast:family:")
            else->return null
        }
        return runCatching{
            val a=org.json.JSONArray(raw);require(a.length()==2)
            val prefix=org.json.JSONArray(listOf(a.getString(0),a.getString(1))).toString().dropLast(1)
            (prefix+",") to (prefix+"-")
        }.getOrNull()
    }
    @Volatile var port:Port?=null
    internal fun install(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_dirty(revision INTEGER PRIMARY KEY AUTOINCREMENT,image_id INTEGER UNIQUE NOT NULL,observed_at INTEGER NOT NULL,retry_after INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_cursor(singleton INTEGER PRIMARY KEY CHECK(singleton=1),last_id INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_events(id INTEGER PRIMARY KEY AUTOINCREMENT,sha TEXT NOT NULL,score INTEGER NOT NULL,observed_at INTEGER NOT NULL,dimension TEXT NOT NULL DEFAULT '',retry_after INTEGER NOT NULL DEFAULT 0,UNIQUE(sha,observed_at,dimension,score))")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_candidates(image_id INTEGER PRIMARY KEY,sha TEXT NOT NULL,domain TEXT NOT NULL,score INTEGER,confidence REAL NOT NULL,evidence_revision INTEGER NOT NULL,owner_score INTEGER)")
        val ownerColumn=db.rawQuery("PRAGMA table_info(core_preference_candidates)",null).use{r->var present=false;while(r.moveToNext())if(r.getString(1)=="owner_score")present=true;present}
        if(!ownerColumn)db.execSQL("ALTER TABLE core_preference_candidates ADD COLUMN owner_score INTEGER")
        db.execSQL("CREATE INDEX IF NOT EXISTS core_pref_owner_score ON core_preference_candidates(owner_score,image_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS core_pref_candidates_score ON core_preference_candidates(score,image_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS core_pref_candidate_domains ON core_preference_candidates(domain)")
        // Generic Library aliases of the same verified original may not
        // be Core catalogue members. Capture candidate changes durably,
        // without treating the derived suggestion as owner evidence.
        db.execSQL("CREATE INDEX IF NOT EXISTS core_pref_alias_hash ON core_preference_candidates(sha)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_rating_policy_alias_dirty(sequence INTEGER PRIMARY KEY AUTOINCREMENT,sha TEXT NOT NULL UNIQUE)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS core_auto_rating_pending(
            sequence INTEGER PRIMARY KEY AUTOINCREMENT,image_id INTEGER NOT NULL UNIQUE,retry_after INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS core_auto_rating_due ON core_auto_rating_pending(retry_after,sequence)")
        for(op in listOf("INSERT","UPDATE","DELETE")){
            val row=if(op=="DELETE")"OLD" else "NEW"
            val guard=if(op=="UPDATE")" WHEN OLD.sha IS NOT NEW.sha OR OLD.score IS NOT NEW.score OR OLD.owner_score IS NOT NEW.owner_score OR OLD.confidence IS NOT NEW.confidence OR OLD.evidence_revision IS NOT NEW.evidence_revision" else ""
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_rating_policy_alias_${op.lowercase()} AFTER $op ON core_preference_candidates$guard
                BEGIN INSERT OR REPLACE INTO core_rating_policy_alias_dirty(sha) VALUES($row.sha); END""")
        }

        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_candidate_terms(image_id INTEGER NOT NULL,domain TEXT NOT NULL,term TEXT NOT NULL,PRIMARY KEY(image_id,domain,term))")
        db.execSQL("CREATE INDEX IF NOT EXISTS core_pref_candidate_dependency ON core_preference_candidate_terms(domain,term,image_id)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_recompute(image_id INTEGER PRIMARY KEY,retry_after INTEGER NOT NULL DEFAULT 0)")
        val hasToken=db.rawQuery("PRAGMA table_info(core_preference_recompute)",null).use{r->var found=false;while(r.moveToNext())if(r.getString(1)=="token")found=true;found}
        if(!hasToken)db.execSQL("ALTER TABLE core_preference_recompute ADD COLUMN token INTEGER NOT NULL DEFAULT 0")
        // One durable per-image sequence, retained across completion/deletion
        // of a derived candidate. Upsert + trigger are one atomic mutation;
        // a stale compute cannot consume a newer request with an equal id.
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_requests(image_id INTEGER PRIMARY KEY,token INTEGER NOT NULL CHECK(token>0))")
        for(op in listOf("INSERT","UPDATE"))db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_pref_request_${op.lowercase()} AFTER $op ON core_preference_requests
            BEGIN INSERT INTO core_preference_recompute(image_id,token,retry_after) VALUES(NEW.image_id,NEW.token,0)
            ON CONFLICT(image_id) DO UPDATE SET token=excluded.token,retry_after=0; END""")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_recompute_cursor(singleton INTEGER PRIMARY KEY CHECK(singleton=1),last_id INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_candidate_cursor(singleton INTEGER PRIMARY KEY CHECK(singleton=1),last_id INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_model_refresh(singleton INTEGER PRIMARY KEY CHECK(singleton=1),generation TEXT NOT NULL,last_image INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_dependency_cursor(domain TEXT PRIMARY KEY,completed INTEGER NOT NULL,target INTEGER NOT NULL,after_term TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_fanout(domain TEXT NOT NULL,term TEXT NOT NULL,revision INTEGER NOT NULL,last_image INTEGER NOT NULL,PRIMARY KEY(domain,term))")
        val pendingFanout=db.rawQuery("PRAGMA table_info(core_preference_fanout)",null).use{r->var found=false;while(r.moveToNext())if(r.getString(1)=="pending_revision")found=true;found}
        if(!pendingFanout)db.execSQL("ALTER TABLE core_preference_fanout ADD COLUMN pending_revision INTEGER NOT NULL DEFAULT 0")
        // The entity's name can be corrected without changing any image
        // subject row. Queue the exact affected character/series and page its
        // dependants in the existing worker rather than enumerate them in
        // the owner correction transaction.
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_identity_fanout(revision INTEGER PRIMARY KEY AUTOINCREMENT,kind TEXT NOT NULL,entity TEXT NOT NULL,last_image INTEGER NOT NULL DEFAULT 0,UNIQUE(kind,entity))")
        val pendingIdentity=db.rawQuery("PRAGMA table_info(core_preference_identity_fanout)",null).use{r->var found=false;while(r.moveToNext())if(r.getString(1)=="pending")found=true;found}
        if(!pendingIdentity)db.execSQL("ALTER TABLE core_preference_identity_fanout ADD COLUMN pending INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX IF NOT EXISTS core_pref_subject_identity_image ON fusion_image_subjects(resolved_character_id,image_id)")
        for(op in listOf("INSERT","UPDATE","DELETE")){
            val row=if(op=="DELETE")"OLD" else "NEW"
            val charChange=if(op=="UPDATE")" AND (OLD.canonical_name IS NOT NEW.canonical_name OR OLD.primary_series_code IS NOT NEW.primary_series_code)" else ""
            val seriesChange=if(op=="UPDATE")" AND OLD.canonical_title IS NOT NEW.canonical_title" else ""
            // Recover a process interruption after the additive column was
            // created but before both old replacement triggers were retired.
            for(name in listOf("core_pref_character_identity_${op.lowercase()}","core_pref_series_identity_${op.lowercase()}")){
                val old=db.rawQuery("SELECT sql FROM sqlite_master WHERE type='trigger' AND name=?",arrayOf(name)).use{r->if(r.moveToFirst())r.getString(0)else null}
                if(old!=null&&(!old.contains("SET pending=1")||!old.contains("ON CONFLICT(kind,entity) DO NOTHING")))db.execSQL("DROP TRIGGER IF EXISTS $name")
            }
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_pref_character_identity_${op.lowercase()} AFTER $op ON fusion_characters
                WHEN EXISTS(SELECT 1 FROM fusion_image_subjects s WHERE s.resolved_character_id=$row.character_id)$charChange
                BEGIN INSERT INTO core_preference_identity_fanout(kind,entity) VALUES('character',$row.character_id)
                  ON CONFLICT(kind,entity) DO NOTHING;
                  UPDATE core_preference_identity_fanout SET pending=1 WHERE kind='character' AND entity=$row.character_id AND last_image>0; END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_pref_series_identity_${op.lowercase()} AFTER $op ON fusion_series
                WHEN EXISTS(SELECT 1 FROM fusion_characters c JOIN fusion_image_subjects s ON s.resolved_character_id=c.character_id WHERE c.primary_series_code=$row.series_code)$seriesChange
                BEGIN INSERT INTO core_preference_identity_fanout(kind,entity) VALUES('series',$row.series_code)
                  ON CONFLICT(kind,entity) DO NOTHING;
                  UPDATE core_preference_identity_fanout SET pending=1 WHERE kind='series' AND entity=$row.series_code AND last_image>0; END""")
        }
        for(table in listOf("core_preference_events","core_preference_dirty","core_preference_recompute")){
            val installed=db.rawQuery("PRAGMA table_info($table)",null).use{r->var present=false;while(r.moveToNext())if(r.getString(1)=="retry_after")present=true;present}
            if(!installed)db.execSQL("ALTER TABLE $table ADD COLUMN retry_after INTEGER NOT NULL DEFAULT 0")
        }
        // Track corrections without enumerating the Library. Profile changes
        // are handled by the actual owner/recognition entry; canonical tags,
        // subject identities and exact-original fingerprints can also change
        // independently in other transactional paths.
        for(table in listOf("fusion_image_canonical_tags","fusion_image_subjects","fusion_image_fingerprints")) {
            for(op in listOf("INSERT","UPDATE","DELETE")){
                val row=if(op=="DELETE")"OLD" else "NEW"
                val candidateName="core_pref_candidate_${table}_${op.lowercase()}"
                retireLegacyCandidateTrigger(db,candidateName)
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS $candidateName AFTER $op ON $table
                    BEGIN INSERT INTO core_preference_requests(image_id,token) VALUES($row.image_id,1)
                    ON CONFLICT(image_id) DO UPDATE SET token=token+1; END""")
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_pref_${table}_${op.lowercase()} AFTER $op ON $table
                    WHEN EXISTS(SELECT 1 FROM fusion_image_profiles p WHERE p.image_id=$row.image_id AND
                        (replace(replace(replace(replace(p.metadata_json,' ',''),char(9),''),char(10),''),char(13),'') LIKE '%"precision_overall_set":true%' OR p.metadata_json LIKE '%"precision_overall_updated_at_ms"%' OR p.metadata_json LIKE '%"rating_dimensions_updated_at_ms"%'))
                    BEGIN
                    INSERT OR REPLACE INTO core_preference_dirty(image_id,observed_at) VALUES($row.image_id,CAST((julianday('now')-2440587.5)*86400000 AS INTEGER));
                    END""")
            }
        }
        retireLegacyCandidateTrigger(db,"core_pref_candidate_automation_update")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_pref_candidate_automation_update AFTER UPDATE OF state,pipeline_complete,needs_review,source_modified_at_ms ON fusion_automation_state
            WHEN OLD.state IS NOT NEW.state OR OLD.pipeline_complete IS NOT NEW.pipeline_complete OR OLD.needs_review IS NOT NEW.needs_review OR OLD.source_modified_at_ms IS NOT NEW.source_modified_at_ms
            BEGIN INSERT INTO core_preference_requests(image_id,token) VALUES(NEW.image_id,1)
            ON CONFLICT(image_id) DO UPDATE SET token=token+1; END""")
        retireLegacyCandidateTrigger(db,"core_pref_candidate_automation_insert")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_pref_candidate_automation_insert AFTER INSERT ON fusion_automation_state
            BEGIN INSERT INTO core_preference_requests(image_id,token) VALUES(NEW.image_id,1)
            ON CONFLICT(image_id) DO UPDATE SET token=token+1; END""")
        retireLegacyCandidateTrigger(db,"core_pref_candidate_image_update")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_pref_candidate_image_update AFTER UPDATE OF active,uri,size_bytes,modified_at_ms ON images
            WHEN OLD.active IS NOT NEW.active OR OLD.uri IS NOT NEW.uri OR OLD.size_bytes IS NOT NEW.size_bytes OR OLD.modified_at_ms IS NOT NEW.modified_at_ms
            BEGIN INSERT INTO core_preference_requests(image_id,token) VALUES(NEW.image_id,1)
            ON CONFLICT(image_id) DO UPDATE SET token=token+1; END""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_pref_candidate_image_delete AFTER DELETE ON images
            BEGIN DELETE FROM core_preference_candidates WHERE image_id=OLD.image_id;
                DELETE FROM core_preference_candidate_terms WHERE image_id=OLD.image_id;
                DELETE FROM core_preference_recompute WHERE image_id=OLD.image_id;
            END""")
    }
    private fun retireLegacyCandidateTrigger(db:SQLiteDatabase,name:String){
        val previous=db.rawQuery("SELECT sql FROM sqlite_master WHERE type='trigger' AND name=?",arrayOf(name)).use{r->if(r.moveToFirst())r.getString(0)else null}
        if(previous!=null&&!previous.contains("core_preference_requests"))db.execSQL("DROP TRIGGER IF EXISTS $name")
    }
    internal fun queueCandidate(db:SQLiteDatabase,image:Int){
        db.execSQL("INSERT INTO core_preference_requests(image_id,token) VALUES(?,1) ON CONFLICT(image_id) DO UPDATE SET token=token+1",arrayOf(image))
    }
    internal fun dirty(db:SQLiteDatabase,image:Int){
        db.execSQL("INSERT OR REPLACE INTO core_preference_dirty(image_id,observed_at) VALUES(?,?)",arrayOf(image,System.currentTimeMillis()))
        queueCandidate(db,image)
    }
    internal fun capture(db:SQLiteDatabase,image:Int,sha:String?,score:Int,time:Long,dimension:String?=null){
        dirty(db,image)
        if(sha!=null&&sha.matches(Regex("[0-9a-f]{64}"))&&time>0)
            db.execSQL("INSERT OR IGNORE INTO core_preference_events(sha,score,observed_at,dimension) VALUES(?,?,?,?)",
                arrayOf(sha,score,time,dimension.orEmpty()))
    }
}
