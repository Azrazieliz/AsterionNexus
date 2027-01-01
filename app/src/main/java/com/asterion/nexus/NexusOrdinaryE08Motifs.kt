package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.CoreE08RasterWitness
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.exactReviewSourceRevision
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ordinary Library local feature learning. The actual acquired E08 region
 * tensor supplies compact angular directions, even when the subject/term
 * interpretation is incomplete. Learn reusable local prototypes from
 * distinct verified originals; independent source-held retrieval is
 * required before using a motif for ordinary Review. No external annotation
 * or owner tag is required. The visual vocabulary is explicitly unnamed;
 * it cannot certify new K07 names, CH identity, a mask, filing or preference.
 */
internal object NexusOrdinaryE08Motifs {
    private val p=NexusCorpusProtocol
    private const val PROJECTION="asterion.e08-ordinary-region-projection/1"
    private const val MODEL="asterion.e08-ordinary-motif/1"
    private const val TABLE="nx_ordinary_motif_source"
    private fun scope(ref:CoreOwnerArtworkAnalysis.Ref)="${ref.edition}:${ref.authority}"
    private fun request(native:NativePackage,revision:String,mode:String,payload:JSONObject)=JSONObject(native.request(
        payload.put("method","nativeRecognitionConcepts").put("expected",revision).put("mode",mode).toString()))
    private fun rows(a:JSONArray)=List(a.length(),a::getJSONObject)
    fun project(native:NativePackage,revision:String,features:JSONObject):JSONObject=
        request(native,revision,"ordinaryRegionProject",JSONObject().put("features",features)).also{
            require(validProjection(it))
        }

    internal fun validProjection(v:JSONObject):Boolean{
        val d=v.optInt("dimension",0);val n=v.optInt("sourceRegionRows",0)
        if(v.optString("schema")!=PROJECTION||v.optString("encoding")!="relative-symmetric-int8/1"||d<2||d>Int.MAX_VALUE/2||n<=0||
            v.opt("semanticLabelEstablished")!=false||v.opt("canonicalWrite")!=false)return false
        val seen=hashSetOf<Int>()
        return rows(v.optJSONArray("regions")?:return false).all{
            val i=it.optInt("region",-1);val wire=it.optString("direction")
            i in 0 until n&&seen.add(i)&&wire.length==2*d&&wire.all{c->c in '0'..'9'||c in 'a'..'f'}
        }
    }

    private fun exists(db:SQLiteDatabase)=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",arrayOf(TABLE)).use{it.moveToFirst()}
    private fun installTopics(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_ordinary_motif_support'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive();try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_source_topic(scope TEXT NOT NULL,image INTEGER NOT NULL,topic TEXT NOT NULL,
                PRIMARY KEY(scope,image,topic)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_support(scope TEXT NOT NULL,id TEXT NOT NULL,image INTEGER NOT NULL,
                partition TEXT NOT NULL,matched INTEGER NOT NULL,group_key TEXT NOT NULL,raster TEXT NOT NULL,location TEXT NOT NULL,
                feature_digest TEXT NOT NULL,PRIMARY KEY(scope,id,image)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_support_image ON nx_ordinary_motif_support(scope,image)")
            for(column in listOf("group_key","raster","location","feature_digest"))
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS nx_ordinary_motif_support_$column ON nx_ordinary_motif_support(scope,id,$column)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_topics(scope TEXT NOT NULL,id TEXT NOT NULL,epoch INTEGER NOT NULL DEFAULT 0,
                accepted INTEGER NOT NULL DEFAULT -1,due INTEGER NOT NULL DEFAULT 0,result TEXT,PRIMARY KEY(scope,id)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_topics_due ON nx_ordinary_motif_topics(scope,due,id)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_topic_index(scope TEXT NOT NULL, topic TEXT NOT NULL,id TEXT NOT NULL,
                PRIMARY KEY(scope,topic,id)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_topic_index_id ON nx_ordinary_motif_topic_index(scope,id)")
            // Changes to a source also invalidate its dependent contextual
            // model (before the replacement observation is admitted).
            for(op in listOf("INSERT","UPDATE","DELETE")){
                val side=if(op=="DELETE")"OLD" else "NEW"
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_evidence_topics_$op AFTER $op ON fusion_native_recognition_evidence BEGIN
                    UPDATE nx_ordinary_motif_topics SET epoch=epoch+1,due=0 WHERE scope=$side.edition||':'||$side.authority AND id IN (
                        SELECT id FROM nx_ordinary_motif_support s WHERE s.scope=$side.edition||':'||$side.authority AND s.image=$side.image_id);
                    END""")
            }
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_source_topics_update AFTER UPDATE OF active,uri,size_bytes,modified_at_ms,last_modified_ms ON images
                WHEN OLD.active IS NOT NEW.active OR OLD.uri IS NOT NEW.uri OR OLD.size_bytes IS NOT NEW.size_bytes OR
                     OLD.modified_at_ms IS NOT NEW.modified_at_ms OR OLD.last_modified_ms IS NOT NEW.last_modified_ms BEGIN
                UPDATE nx_ordinary_motif_topics SET epoch=epoch+1,due=0 WHERE EXISTS (
                    SELECT 1 FROM nx_ordinary_motif_support s WHERE s.scope=nx_ordinary_motif_topics.scope AND s.id=nx_ordinary_motif_topics.id AND s.image=NEW.image_id);
                INSERT OR REPLACE INTO nx_ordinary_motif_pending(scope,image,due,ticket) SELECT scope,image,0,proof FROM $TABLE WHERE image=NEW.image_id;
                END""")
            // Only a changed ordinary comparison/topic dirties its own
            // contextual model. Foreground recognition reads the retained
            // exact association rather than rescanning the growing corpus.
            for(op in listOf("INSERT","DELETE")){
                val side=if(op=="DELETE")"OLD" else "NEW"
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_support_topics_$op AFTER $op ON nx_ordinary_motif_support
                    WHEN EXISTS(SELECT 1 FROM nx_ordinary_motif_source_topic t WHERE t.scope=$side.scope AND t.image=$side.image) BEGIN
                    INSERT OR IGNORE INTO nx_ordinary_motif_topics(scope,id) VALUES($side.scope,$side.id);
                    UPDATE nx_ordinary_motif_topics SET epoch=epoch+1,due=0 WHERE scope=$side.scope AND id=$side.id;
                    END""")
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_topic_changed_$op AFTER $op ON nx_ordinary_motif_source_topic BEGIN
                    INSERT OR IGNORE INTO nx_ordinary_motif_topics(scope,id) SELECT scope,id FROM nx_ordinary_motif_support
                        WHERE scope=$side.scope AND image=$side.image;
                    UPDATE nx_ordinary_motif_topics SET epoch=epoch+1,due=0 WHERE scope=$side.scope AND id IN (
                        SELECT id FROM nx_ordinary_motif_support WHERE scope=$side.scope AND image=$side.image);
                    END""")
            }
            // On an existing installation, ordinary source rows may predate
            // this independent topic study. Reuse exact retained projections.
            db.execSQL("UPDATE $TABLE SET done=0")
            db.execSQL("""INSERT OR IGNORE INTO nx_ordinary_motif_pending(scope,image,ticket)
                SELECT scope,image,proof FROM $TABLE""")
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun install(db:SQLiteDatabase){
        if(exists(db)){installTopics(db);installSweeps(db);return}
        db.beginTransactionNonExclusive();try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_frontier(scope TEXT PRIMARY KEY,after_row INTEGER NOT NULL)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_pending(scope TEXT NOT NULL,image INTEGER NOT NULL,due INTEGER NOT NULL DEFAULT 0,
                ticket TEXT NOT NULL, PRIMARY KEY(scope,image)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_due ON nx_ordinary_motif_pending(scope,due,image)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS $TABLE(scope TEXT NOT NULL,image INTEGER NOT NULL,proof TEXT NOT NULL,revision TEXT NOT NULL,
                sha TEXT NOT NULL,partition TEXT NOT NULL,pin TEXT NOT NULL,projection TEXT NOT NULL,done INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,image)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_sha ON $TABLE(scope,sha)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_source_band(scope TEXT NOT NULL,partition TEXT NOT NULL,band INTEGER NOT NULL,bucket INTEGER NOT NULL,image INTEGER NOT NULL,
                PRIMARY KEY(scope,partition,band,bucket,image)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_source_band_image ON nx_ordinary_motif_source_band(scope,image)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif(scope TEXT NOT NULL,id TEXT NOT NULL,model TEXT NOT NULL,
                a INTEGER NOT NULL,z INTEGER NOT NULL,held INTEGER,held_pin TEXT,held_match TEXT,PRIMARY KEY(scope,id)) WITHOUT ROWID""")
            for(column in listOf("a","z","held"))db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_by_$column ON nx_ordinary_motif(scope,$column)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_band(scope TEXT NOT NULL,band INTEGER NOT NULL,bucket INTEGER NOT NULL,id TEXT NOT NULL,
                PRIMARY KEY(scope,band,bucket,id)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_band_id ON nx_ordinary_motif_band(scope,id)")
            // Rotate the teaching search across busy buckets. A per-slice
            // comparison page is not a permanent source/model ceiling.
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_band_cursor(scope TEXT NOT NULL,partition TEXT NOT NULL,band INTEGER NOT NULL,bucket INTEGER NOT NULL,
                after_image INTEGER NOT NULL,PRIMARY KEY(scope,partition,band,bucket)) WITHOUT ROWID""")
            // Existing rows are seeded by a durable rowid frontier. Subsequent
            // exact observations queue the affected image, not all originals.
            for(op in listOf("INSERT","UPDATE","DELETE")){
                val side=if(op=="DELETE")"OLD" else "NEW"
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_evidence_$op AFTER $op ON fusion_native_recognition_evidence BEGIN
                    INSERT OR REPLACE INTO nx_ordinary_motif_pending(scope,image,due,ticket) VALUES($side.edition||':'||$side.authority,$side.image_id,0,$side.proof);
                    END""")
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        installTopics(db);installSweeps(db)
    }
    private fun identityInstalled(db:SQLiteDatabase)=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_ordinary_identity_model'",null).use{it.moveToFirst()}
    private fun legacyScanInvalidation(db:SQLiteDatabase){
        // Fingerprints without a source clock are current only while their
        // retained observation is at least as recent as the scan. Normal
        // rescans with a bound clock should not dirty any statistics.
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_legacy_scan AFTER UPDATE OF scanned_at_ms ON images
            WHEN OLD.scanned_at_ms IS NOT NEW.scanned_at_ms AND EXISTS(SELECT 1 FROM fusion_image_fingerprints f
                WHERE f.image_id=NEW.image_id AND f.source_modified_ms IS NULL AND
                    (f.updated_at_ms>=OLD.scanned_at_ms) IS NOT (f.updated_at_ms>=NEW.scanned_at_ms)) BEGIN
            UPDATE nx_ordinary_identity_model SET epoch=epoch+1,due=0 WHERE (scope,id) IN(
                SELECT s.scope,s.id FROM nx_ordinary_motif_support s WHERE s.image=NEW.image_id);
            INSERT OR REPLACE INTO nx_ordinary_motif_pending(scope,image,due,ticket)
                SELECT scope,image,0,proof FROM $TABLE WHERE image=NEW.image_id; END""")
    }
    private fun installOpenContexts(db:SQLiteDatabase){
        if(!db.rawQuery("PRAGMA table_info(nx_ordinary_identity_model)",null).use{r->var found=false;while(r.moveToNext())if(r.getString(1)=="open_context_version")found=true;found})
            db.execSQL("ALTER TABLE nx_ordinary_identity_model ADD COLUMN open_context_version INTEGER NOT NULL DEFAULT 0")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_open_observation_source(scope TEXT NOT NULL,image INTEGER NOT NULL,
            proof TEXT NOT NULL,contexts TEXT NOT NULL,PRIMARY KEY(scope,image)) WITHOUT ROWID""")
        for(event in listOf("INSERT","UPDATE","DELETE")){
            val side=if(event=="DELETE")"OLD" else "NEW"
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_attribute_review_$event AFTER $event ON fusion_e08_concept_review BEGIN
                UPDATE nx_ordinary_identity_model SET epoch=epoch+1,due=0 WHERE (scope,id) IN(
                    SELECT s.scope,s.id FROM $TABLE r JOIN nx_ordinary_motif_support s ON r.scope=s.scope AND r.image=s.image
                    WHERE r.sha=$side.source_sha AND r.scope=$side.edition||':'||$side.authority);
                END""")
        }
    }
    private fun identityInstall(db:SQLiteDatabase){
        if(identityInstalled(db)){
            // A short-lived earlier local schema may have retained the
            // statistics and live candidates in one JSON column. Read
            // candidate projections immediately; rebuild affected rows
            // lazily only if their dependencies actually change.
            if(!db.rawQuery("PRAGMA table_info(nx_ordinary_identity_model)",null).use{r->var found=false;while(r.moveToNext())if(r.getString(1)=="statistics")found=true;found})
                db.execSQL("ALTER TABLE nx_ordinary_identity_model ADD COLUMN statistics TEXT")
            legacyScanInvalidation(db);installOpenContexts(db)
            return
        }
        db.beginTransactionNonExclusive();try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_identity_model(scope TEXT NOT NULL,id TEXT NOT NULL,epoch INTEGER NOT NULL DEFAULT 0,
                accepted INTEGER NOT NULL DEFAULT -1,due INTEGER NOT NULL DEFAULT 0,result TEXT,statistics TEXT,PRIMARY KEY(scope,id)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_identity_due ON nx_ordinary_identity_model(scope,due,id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_identity_support_image ON nx_ordinary_motif_support(image,scope,id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_identity_source_sha ON $TABLE(sha,scope,image)")
            db.execSQL("CREATE TABLE IF NOT EXISTS nx_ordinary_identity_frontier(scope TEXT PRIMARY KEY,after_id TEXT NOT NULL,complete INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS nx_ordinary_identity_protected(sha TEXT PRIMARY KEY) WITHOUT ROWID")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_identity_alias(scope TEXT NOT NULL,id TEXT NOT NULL,band INTEGER NOT NULL,
                bucket TEXT NOT NULL,hash TEXT NOT NULL,PRIMARY KEY(scope,id,band,bucket,hash)) WITHOUT ROWID""")
            // Every changed support, label, revision, or source disposition
            // invalidates only actual dependent models, before reuse.
            fun dirty(image:String)="""UPDATE nx_ordinary_identity_model SET epoch=epoch+1,due=0 WHERE (scope,id) IN(
                SELECT s.scope,s.id FROM nx_ordinary_motif_support s WHERE s.image=$image);"""
            for(op in listOf("INSERT","UPDATE","DELETE")){
                val side=if(op=="DELETE")"OLD" else "NEW"
                fun installImage(table:String,column:String="image_id"){
                    val refresh=if(table=="fusion_image_fingerprints"||table=="nexus_artwork_catalog_bindings"||table=="nexus_artwork_catalog_exclusions")
                        "INSERT OR REPLACE INTO nx_ordinary_motif_pending(scope,image,due,ticket) SELECT scope,image,0,proof FROM $TABLE WHERE image=$side.$column;" else ""
                    val changed=when(table){
                        "nexus_artwork_catalog_bindings"->listOf("image_id","account","path","remote_id","checksum","authorized","conflicted")
                        "fusion_image_subjects"->listOf("image_id","subject_index","resolved_character_id","status")
                        "fusion_native_series_membership"->listOf("image_id","source_revision","source_sha","subject_index","character_id","series_code","proof","owner_confirmed")
                        "fusion_image_fingerprints"->listOf("image_id","sha256","perceptual_hash","source_size_bytes","source_modified_ms","updated_at_ms")
                        else->emptyList()
                    }
                    val condition=if(op=="UPDATE"&&changed.isNotEmpty())" WHEN "+changed.joinToString(" OR "){"OLD.$it IS NOT NEW.$it"}else ""
                    db.execSQL("CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_${table}_$op AFTER $op ON $table$condition BEGIN ${dirty("$side.$column")} $refresh END")
                }
                for(table in listOf("fusion_native_recognition_evidence","fusion_native_series_membership","fusion_image_subjects",
                    "fusion_image_fingerprints","nexus_artwork_catalog_bindings","nexus_artwork_catalog_exclusions"))installImage(table)
                installImage("nx_ordinary_motif_source_topic","image")
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_support_$op AFTER $op ON nx_ordinary_motif_support BEGIN
                    INSERT OR IGNORE INTO nx_ordinary_identity_model(scope,id) VALUES($side.scope,$side.id);
                    UPDATE nx_ordinary_identity_model SET epoch=epoch+1,due=0 WHERE scope=$side.scope AND id=$side.id;END""")
                // A revised source-family edge can change the whole linked
                // component, not only the edited original. Capture the old
                // component before removing an edge and the new afterwards.
                fun link(whenOp:String,side:String,suffix:String){
                    db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_links_${op}_$suffix $whenOp $op ON fusion_e08_review_source_links BEGIN
                        UPDATE nx_ordinary_identity_model SET epoch=epoch+1,due=0 WHERE (scope,id) IN(
                            SELECT s.scope,s.id FROM $TABLE r JOIN nx_ordinary_motif_support s ON r.scope=s.scope AND r.image=s.image
                            WHERE r.sha IN (
                                WITH RECURSIVE linked(sha) AS (SELECT $side.source_sha UNION SELECT second.source_sha FROM linked
                                    JOIN fusion_e08_review_source_links first ON first.source_sha=linked.sha
                                    JOIN fusion_e08_review_source_links second ON second.location_key=first.location_key)
                                SELECT sha FROM linked));
                        INSERT OR REPLACE INTO nx_ordinary_motif_pending(scope,image,due,ticket)
                        SELECT scope,image,0,proof FROM $TABLE WHERE sha IN (
                            WITH RECURSIVE linked(sha) AS (SELECT $side.source_sha UNION SELECT second.source_sha FROM linked
                                JOIN fusion_e08_review_source_links first ON first.source_sha=linked.sha
                                JOIN fusion_e08_review_source_links second ON second.location_key=first.location_key)
                            SELECT sha FROM linked);END""")
                }
                if(op!="INSERT")link("BEFORE","OLD","old")
                if(op!="DELETE")link("AFTER","NEW","new")
            }
            // The live original authority also includes enabled Library
            // folders and the single authorized account. Their revisions
            // need not touch an individual image row. Invalidate dependent
            // models by those actual eligibility relationships.
            fun dirtySet(sourceQuery:String)="""UPDATE nx_ordinary_identity_model SET epoch=epoch+1,due=0 WHERE (scope,id) IN(
                    SELECT s.scope,s.id FROM nx_ordinary_motif_support s WHERE s.image IN ($sourceQuery));
                    INSERT OR REPLACE INTO nx_ordinary_motif_pending(scope,image,due,ticket)
                    SELECT scope,image,0,proof FROM $TABLE WHERE image IN ($sourceQuery);"""
            for(op in listOf("INSERT","UPDATE","DELETE")){
                val side=if(op=="DELETE")"OLD" else "NEW"
                val accountWhen=if(op=="UPDATE")" WHEN OLD.authorized IS NOT NEW.authorized OR OLD.account IS NOT NEW.account" else ""
                fun account(q:String)="SELECT image_id FROM nexus_artwork_catalog_bindings WHERE account=$q.account"
                db.execSQL("CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_account_$op AFTER $op ON nexus_artwork_catalog_accounts$accountWhen BEGIN ${dirtySet(account(side))} ${if(op=="UPDATE")dirtySet(account("OLD"))else ""} END")
                fun roots(q:String)="""SELECT b.image_id FROM nexus_artwork_catalog_bindings b WHERE b.account=$q.account
                    AND ($q.path='/' OR b.path=$q.path OR substr(b.path,1,length($q.path)+1)=$q.path||'/')"""
                db.execSQL("CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_root_$op AFTER $op ON nexus_artwork_catalog_roots BEGIN ${dirtySet(roots(side))} ${if(op=="UPDATE")dirtySet(roots("OLD")) else ""} END")
                val folderWhen=if(op=="UPDATE")" WHEN OLD.enabled IS NOT NEW.enabled OR OLD.folder_uri IS NOT NEW.folder_uri" else ""
                fun folders(q:String)="""SELECT image_id FROM images WHERE folder_uri=$q.folder_uri UNION
                    SELECT b.image_id FROM nexus_artwork_catalog_bindings b JOIN nexus_artwork_catalog_roots root ON root.account=b.account
                    WHERE root.folder_uri=$q.folder_uri AND (root.path='/' OR b.path=root.path OR substr(b.path,1,length(root.path)+1)=root.path||'/')"""
                db.execSQL("CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_folder_$op AFTER $op ON library_folders$folderWhen BEGIN ${dirtySet(folders(side))} ${if(op=="UPDATE")dirtySet(folders("OLD"))else ""} END")
            }
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_images AFTER UPDATE OF active,uri,size_bytes,modified_at_ms,last_modified_ms,folder_uri ON images
                WHEN OLD.active IS NOT NEW.active OR OLD.uri IS NOT NEW.uri OR OLD.size_bytes IS NOT NEW.size_bytes OR
                OLD.modified_at_ms IS NOT NEW.modified_at_ms OR OLD.last_modified_ms IS NOT NEW.last_modified_ms OR OLD.folder_uri IS NOT NEW.folder_uri
                BEGIN ${dirty("NEW.image_id")} INSERT OR REPLACE INTO nx_ordinary_motif_pending(scope,image,due,ticket)
                    SELECT scope,image,0,proof FROM $TABLE WHERE image=NEW.image_id; END""")
            for(op in listOf("INSERT","DELETE")){
                val side=if(op=="DELETE")"OLD" else "NEW"
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_protected_$op AFTER $op ON nx_ordinary_identity_protected BEGIN
                    UPDATE nx_ordinary_identity_model SET epoch=epoch+1,due=0 WHERE (scope,id) IN(
                    SELECT s.scope,s.id FROM $TABLE r JOIN nx_ordinary_motif_support s ON r.scope=s.scope AND r.image=s.image
                    WHERE r.sha=$side.sha);END""")
            }
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_source_pin AFTER UPDATE OF pin,proof,revision ON $TABLE
                WHEN OLD.pin IS NOT NEW.pin OR OLD.proof IS NOT NEW.proof OR OLD.revision IS NOT NEW.revision BEGIN ${dirty("NEW.image")} END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_held AFTER UPDATE OF held,held_pin,held_match ON nx_ordinary_motif
                WHEN OLD.held IS NOT NEW.held OR OLD.held_pin IS NOT NEW.held_pin OR OLD.held_match IS NOT NEW.held_match BEGIN
                UPDATE nx_ordinary_identity_model SET epoch=epoch+1,due=0 WHERE scope=NEW.scope AND id=NEW.id;END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_identity_removed AFTER DELETE ON nx_ordinary_motif BEGIN
                DELETE FROM nx_ordinary_identity_model WHERE scope=OLD.scope AND id=OLD.id;
                DELETE FROM nx_ordinary_identity_alias WHERE scope=OLD.scope AND id=OLD.id;END""")
            legacyScanInvalidation(db);installOpenContexts(db)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun identitySeed(db:SQLiteDatabase,scope:String):Boolean{
        val cursor=db.rawQuery("SELECT after_id,complete FROM nx_ordinary_identity_frontier WHERE scope=?",arrayOf(scope)).use{r->
            if(r.moveToFirst())r.getString(0) to (r.getInt(1)!=0)else "" to false}
        if(cursor.second)return false
        val page=db.rawQuery("SELECT id FROM nx_ordinary_motif WHERE scope=? AND id>? ORDER BY id LIMIT 64",arrayOf(scope,cursor.first)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        db.beginTransactionNonExclusive();try{
            for(id in page)db.execSQL("INSERT OR IGNORE INTO nx_ordinary_identity_model(scope,id) VALUES(?,?)",arrayOf(scope,id))
            db.execSQL("INSERT OR REPLACE INTO nx_ordinary_identity_frontier VALUES(?,?,?)",arrayOf(scope,page.lastOrNull()?:cursor.first,if(page.size<64)1 else 0))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return page.isNotEmpty()
    }
    private fun rights(c:Context,signal:CancellationSignal)=NexusLessonCustody.enroll(c,signal){
        NexusVisualLessonVault.ordinaryStudyExclusions(c,signal)+NexusCreatorPersonalVault.ordinaryStudyExclusions(c,signal)
    }
    private fun syncRights(db:SQLiteDatabase,protected:Set<String>){
        fun read()=db.rawQuery("SELECT sha FROM nx_ordinary_identity_protected",null).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
        if(read()==protected)return
        db.beginTransactionNonExclusive();try{
            val old=read()
            for(sha in protected-old)db.execSQL("INSERT OR IGNORE INTO nx_ordinary_identity_protected VALUES(?)",arrayOf(sha))
            for(sha in old-protected){
                db.execSQL("DELETE FROM nx_ordinary_identity_protected WHERE sha=?",arrayOf(sha))
                if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_ordinary_motif_model_sweep'",null).use{it.moveToFirst()}){
                    db.execSQL("""INSERT OR REPLACE INTO nx_ordinary_motif_source_sweep(scope,image,generation,high_id)
                        SELECT s.scope,s.image,lower(hex(randomblob(16))),
                            COALESCE((SELECT MAX(m.id) FROM nx_ordinary_motif m WHERE m.scope=s.scope),'')
                        FROM $TABLE s WHERE s.sha=?""",arrayOf(sha))
                    for(column in listOf("a","z","held"))db.execSQL("""INSERT OR REPLACE INTO nx_ordinary_motif_model_sweep(scope,id,generation,high_image)
                        SELECT m.scope,m.id,lower(hex(randomblob(16))),
                            COALESCE((SELECT MAX(s.image) FROM $TABLE s WHERE s.scope=m.scope),0)
                        FROM $TABLE r JOIN nx_ordinary_motif m ON m.scope=r.scope AND m.$column=r.image
                        WHERE r.sha=?""",arrayOf(sha))
                }
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    private fun seed(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref):Boolean{
        val scope=scope(ref)
        val after=db.rawQuery("SELECT after_row FROM nx_ordinary_motif_frontier WHERE scope=?",arrayOf(scope)).use{if(it.moveToFirst())it.getLong(0)else 0L}
        if(after<0)return false
        val page=db.rawQuery("SELECT rowid,image_id,proof FROM fusion_native_recognition_evidence WHERE edition=? AND authority=? AND rowid>? ORDER BY rowid LIMIT 128",
            arrayOf(ref.edition,ref.authority.toString(),after.toString())).use{r->buildList{while(r.moveToNext())add(Triple(r.getLong(0),r.getInt(1),r.getString(2)))}}
        db.beginTransactionNonExclusive();try{
            page.forEach{(_,image,proof)->db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif_pending(scope,image,ticket) VALUES(?,?,?)",arrayOf(scope,image,proof))}
            db.execSQL("INSERT OR REPLACE INTO nx_ordinary_motif_frontier VALUES(?,?)",arrayOf(scope,page.lastOrNull()?.first?:-1L))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return page.isNotEmpty()
    }
    private fun held(group:String)=p.digest("e08-ordinary-local-holdout/1:$group").substring(0,8).toLong(16)%4==0L
    private fun location(row:StandaloneRuntime.NexusRatingSource)=p.digest(
        if(row.remoteId!=null&&row.account!=null)"remote:${row.account}:${row.remoteId}" else "locator:${row.uri}")
    private fun raster(v:JSONObject?,sha:String)=CoreE08RasterWitness.key(v,sha)?.let(p::digest)
    private fun perceptual(db:SQLiteDatabase,image:Int,sha:String)=db.rawQuery(
        "SELECT perceptual_hash FROM fusion_image_fingerprints WHERE image_id=? AND sha256=?",arrayOf(image.toString(),sha)).use{r->
        if(r.moveToFirst())r.getString(0)?.lowercase()?.takeIf{it.isNotBlank()&&it.all{b->b in '0'..'9'||b in 'a'..'f'}}else null
    }
    private fun sourcePin(sha:String,group:String,raster:String,location:String,projection:JSONObject,partition:String,phash:String?)=JSONObject()
        .put("source",sha).put("group",group).put("raster",raster).put("location",location)
        .put("projectionDigest",p.digest(projection)).put("partition",partition)
        .apply{phash?.let{put("perceptualHash",it)}}
    private data class Source(val image:Int,val revision:String,val proof:String,val pin:JSONObject,val projection:JSONObject?,val done:Boolean=false){
        val sha get()=pin.getString("source")
        val group get()=pin.getString("group")
        val partition get()=pin.getString("partition")
        fun wire()=p.copy(pin).put("projection",checkNotNull(projection))
    }
    private fun load(db:SQLiteDatabase,scope:String,id:Int,withProjection:Boolean=false):Source?=db.rawQuery(
        "SELECT revision,proof,pin,"+(if(withProjection)"projection" else "''")+",done FROM $TABLE WHERE scope=? AND image=?",arrayOf(scope,id.toString())).use{r->
        if(!r.moveToFirst())null else {
            val revision=r.getString(0);val proof=r.getString(1);val pin=JSONObject(r.getString(2));val saved=r.getString(3)
            val actual=if(!withProjection)null else if(saved.isNotEmpty())JSONObject(saved) else db.rawQuery(
                "SELECT evidence FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND proof=?",
                arrayOf(id.toString(),revision,proof)).use{e->
                if(e.moveToFirst())JSONObject(e.getString(0)).optJSONObject("learnedFeatures")?.optJSONObject("ordinaryRegions")else null
            }
            if(withProjection&&(actual==null||p.digest(actual)!=pin.getString("projectionDigest")||!validProjection(actual)))null
            else Source(id,revision,proof,pin,actual,r.getInt(4)!=0)
        }
    }
    private fun current(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,s:Source):Boolean{
        val live=StandaloneRuntime.nexusRatingSource(s.image)?:return false
        val bytes=live.bytes?:return false
        return s.sha==live.sha256&&bytes>0&&exactReviewSourceRevision(s.image,live)==s.revision&&
            StandaloneRuntime.e08SemanticOriginalCurrent(StandaloneRuntime.E08SemanticOriginal(s.image,s.sha,bytes))&&
            StandaloneRuntime.e08ReviewSourceFamily(s.sha)==s.group&&location(live)==s.pin.getString("location")&&
            perceptual(db,s.image,s.sha)==s.pin.optString("perceptualHash").takeIf(String::isNotEmpty)&&s.partition==(if(held(s.group))"held" else "study")&&
            db.rawQuery("""SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND edition=? AND authority=? AND proof=?""",
                arrayOf(s.image.toString(),s.revision,ref.edition,ref.authority.toString(),s.proof)).use{it.moveToFirst()}
    }
    private fun permitted(c:Context,sha:String,signal:CancellationSignal)=permitted(c,setOf(sha),signal)
    private fun permitted(c:Context,roots:Set<String>,signal:CancellationSignal):Boolean=try{
        NexusVisualLessonVault.enforceBoundaries(c,roots,emptySet(),signal)
        NexusCreatorPersonalVault.enforceBoundaries(c,roots,emptySet(),signal)
        true
    }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
    /** One batched live scope check in the common case. A reserved source
     * only withdraws its related modes, not the independent whole vocabulary. */
    private fun permittedMotifs(c:Context,models:List<Motif>,signal:CancellationSignal):List<Motif>{
        if(models.isEmpty())return emptyList()
        val roots=models.flatMap{m->rows(m.model.getJSONArray("fit")).map{it.getString("source")}+
            listOfNotNull(m.heldPin?.getString("source"))}.toSet()
        if(permitted(c,roots,signal))return models
        if(models.size==1)return emptyList()
        val middle=models.size/2
        return permittedMotifs(c,models.subList(0,middle),signal)+permittedMotifs(c,models.subList(middle,models.size),signal)
    }
    internal fun disjoint(a:JSONObject,b:JSONObject):Boolean{
        if(listOf("source","group","raster","location","projectionDigest").any{a.getString(it)==b.getString(it)})return false
        val x=a.optString("perceptualHash");val y=b.optString("perceptualHash")
        if(x.isNotEmpty()&&x.length==y.length){
            val distance=x.indices.sumOf{i->Integer.bitCount(x[i].digitToInt(16) xor y[i].digitToInt(16))}
            if(distance<=4)return false // ordinary near-variant exclusion, never a deletion
        }
        return true
    }

    private fun byte(v:String,i:Int)=v.substring(2*i,2*i+2).toInt(16).toByte().toInt()
    /** Deterministic angular hash is only a locality index. Actual complete
     * quantized directions, not hash collisions, are compared by native. */
    internal fun bands(direction:String):Set<Pair<Int,Int>>{
        val d=direction.length/2;require(d>=2)
        return (0 until 6).map{band->
            var bucket=0
            for(bit in 0 until 12){
                val i=((band*29L+bit*31L)%d).toInt()
                val j=((band*43L+bit*17L+1)%d).toInt().let{if(it==i)(it+1)%d else it}
                if(byte(direction,i)>byte(direction,j))bucket=bucket or (1 shl bit)
            }
            band to bucket
        }.toSet()
    }
    internal fun bands(projection:JSONObject)=rows(projection.getJSONArray("regions")).flatMap{bands(it.getString("direction"))}.toSet()
    private fun remove(db:SQLiteDatabase,scope:String,image:Int){
        db.execSQL("""DELETE FROM nx_ordinary_motif_support WHERE scope=? AND (image=? OR id IN (
            SELECT id FROM nx_ordinary_motif WHERE scope=? AND (a=? OR z=?)))""",arrayOf(scope,image,scope,image,image))
        db.execSQL("DELETE FROM nx_ordinary_motif_source_topic WHERE scope=? AND image=?",arrayOf(scope,image))
        db.execSQL("""DELETE FROM nx_ordinary_motif_topic_index WHERE scope=? AND id IN (
            SELECT id FROM nx_ordinary_motif WHERE scope=? AND (a=? OR z=?))""",arrayOf(scope,scope,image,image))
        db.execSQL("""DELETE FROM nx_ordinary_motif_topics WHERE scope=? AND id IN (
            SELECT id FROM nx_ordinary_motif WHERE scope=? AND (a=? OR z=?))""",arrayOf(scope,scope,image,image))
        // No stale motif may survive a changed supporting/held source.
        db.execSQL("""DELETE FROM nx_ordinary_motif_band WHERE scope=? AND id IN (
            SELECT id FROM nx_ordinary_motif WHERE scope=? AND (a=? OR z=?))""",arrayOf(scope,scope,image,image))
        db.execSQL("DELETE FROM nx_ordinary_motif WHERE scope=? AND (a=? OR z=?)",arrayOf(scope,image,image))
        // Losing a held view does not erase the still-current fit.
        db.execSQL("UPDATE nx_ordinary_motif SET held=NULL,held_pin=NULL,held_match=NULL WHERE scope=? AND held=?",arrayOf(scope,image))
        db.execSQL("DELETE FROM nx_ordinary_motif_source_band WHERE scope=? AND image=?",arrayOf(scope,image))
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_ordinary_open_observation_source'",null).use{it.moveToFirst()})
            db.execSQL("DELETE FROM nx_ordinary_open_observation_source WHERE scope=? AND image=?",arrayOf(scope,image))
        db.execSQL("DELETE FROM $TABLE WHERE scope=? AND image=?",arrayOf(scope,image))
    }
    private fun retain(db:SQLiteDatabase,scope:String,source:Source,alreadyRetained:Boolean){
        val projection=checkNotNull(source.projection)
        db.execSQL("INSERT INTO $TABLE(scope,image,proof,revision,sha,partition,pin,projection) VALUES(?,?,?,?,?,?,?,?)",arrayOf(scope,source.image,source.proof,source.revision,
            source.sha,source.partition,source.pin.toString(),if(alreadyRetained)"" else projection.toString()))
        for((band,bucket) in bands(projection))db.execSQL("INSERT INTO nx_ordinary_motif_source_band VALUES(?,?,?,?,?)",
            arrayOf(scope,source.partition,band,bucket,source.image))
    }
    private data class Motif(val id:String,val model:JSONObject,val a:Int,val z:Int,val held:Int?,val heldPin:JSONObject?,val heldMatch:JSONObject?){
        fun wire()=JSONObject().put("id",id).put("model",model)
    }
    private fun motif(db:SQLiteDatabase,scope:String,id:String):Motif?=db.rawQuery("SELECT model,a,z,held,held_pin,held_match FROM nx_ordinary_motif WHERE scope=? AND id=?",
        arrayOf(scope,id)).use{r->if(!r.moveToFirst())null else Motif(id,JSONObject(r.getString(0)),r.getInt(1),r.getInt(2),
            if(r.isNull(3))null else r.getInt(3),if(r.isNull(4))null else JSONObject(r.getString(4)),if(r.isNull(5))null else JSONObject(r.getString(5)))}
    internal fun validModel(model:JSONObject)=model.optString("schema")==MODEL&&model.opt("heldConsumedByFit")==false&&
        model.opt("semanticLabelEstablished")==false&&model.opt("canonicalWrite")==false&&model.optDouble("cutoff",Double.NaN).let{it in 0.0..1.0}&&
        model.optDouble("fitMinimum",Double.NaN)>model.optDouble("cutoff",Double.NaN)&&model.optDouble("fitCompetition",Double.NaN)<model.optDouble("cutoff",Double.NaN)
    private fun current(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,m:Motif,requireHeld:Boolean):Boolean{
        if(!validModel(m.model)||p.digest(m.model)!=m.id)return false
        val scope=scope(ref)
        val a=load(db,scope,m.a)?:return false;val z=load(db,scope,m.z)?:return false
        val fit=rows(m.model.getJSONArray("fit"))
        if(fit.size!=2||!p.same(fit[0],a.pin)||!p.same(fit[1],z.pin)||!disjoint(a.pin,z.pin)||
            !current(db,ref,a)||!current(db,ref,z))return false
        if(m.held==null)return !requireHeld
        val h=load(db,scope,m.held)?:return false
        return h.partition=="held"&&m.heldPin?.let{p.same(it,h.pin)}==true&&disjoint(a.pin,h.pin)&&disjoint(z.pin,h.pin)&&
            current(db,ref,h)&&validMatch(m.heldMatch,m.id)
    }
    internal fun validMatch(hit:JSONObject?,id:String):Boolean{
        if(hit==null||hit.optString("id")!=id||hit.optInt("region",-1)<0)return false
        val a=hit.optDouble("similarity",Double.NaN);val z=hit.optDouble("cutoff",Double.NaN)
        val w=hit.optDouble("wholeControl",Double.NaN);val local=hit.optDouble("localControl",Double.NaN)
        return listOf(a,z,w,local,hit.optDouble("margin",Double.NaN)).all(Double::isFinite)&&a>0&&a>z&&a>w&&a>local&&hit.getDouble("margin")>0
    }
    /** Each locality bucket advances through its own indexed population.
     * Each call admits one bounded working page. A much larger Library can
     * continue to add new independent sources, prototypes and held views. */
    private fun sourceCandidates(db:SQLiteDatabase,scope:String,partition:String,buckets:Set<Pair<Int,Int>>,rotation:Boolean):List<Int>{
        val ranks=hashMapOf<Int,Int>()
        for((band,bucket) in buckets.sortedWith(compareBy({it.first},{it.second}))){
            val after=if(rotation)db.rawQuery("SELECT after_image FROM nx_ordinary_motif_band_cursor WHERE scope=? AND partition=? AND band=? AND bucket=?",
                arrayOf(scope,partition,band.toString(),bucket.toString())).use{if(it.moveToFirst())it.getInt(0)else 0}else 0
            fun page(start:Int)=db.rawQuery("""SELECT image FROM nx_ordinary_motif_source_band
                WHERE scope=? AND partition=? AND band=? AND bucket=? AND image>? ORDER BY image LIMIT 8""",
                arrayOf(scope,partition,band.toString(),bucket.toString(),start.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
            val hits=page(after).ifEmpty{if(after==0)emptyList()else page(0)}
            if(rotation&&hits.isNotEmpty())db.execSQL("INSERT OR REPLACE INTO nx_ordinary_motif_band_cursor VALUES(?,?,?,?,?)",
                arrayOf(scope,partition,band,bucket,hits.last()))
            hits.forEach{image->ranks[image]=(ranks[image]?:0)+1}
        }
        // Ranking of the current sparse retrieval page only, not a claim
        // that every possible source or motif was compared.
        return ranks.entries.sortedWith(compareByDescending<Map.Entry<Int,Int>>{it.value}.thenBy{it.key}).map{it.key}
    }
    private fun motifCandidates(db:SQLiteDatabase,scope:String,buckets:Set<Pair<Int,Int>>,qualified:Boolean,pivot:String):List<String>{
        val ranks=hashMapOf<String,Int>()
        for((band,bucket) in buckets){
            val where=if(qualified)" AND m.held IS NOT NULL" else ""
            db.rawQuery("""SELECT b.id FROM nx_ordinary_motif_band b JOIN nx_ordinary_motif m ON m.scope=b.scope AND m.id=b.id
                WHERE b.scope=? AND b.band=? AND b.bucket=? AND b.id>=? $where ORDER BY b.id LIMIT 16""",
                arrayOf(scope,band.toString(),bucket.toString(),pivot)).use{r->
                var count=0
                while(r.moveToNext()){count++;val id=r.getString(0);ranks[id]=(ranks[id]?:0)+1}
                if(count<16)db.rawQuery("""SELECT b.id FROM nx_ordinary_motif_band b JOIN nx_ordinary_motif m ON m.scope=b.scope AND m.id=b.id
                    WHERE b.scope=? AND b.band=? AND b.bucket=? AND b.id<? $where ORDER BY b.id LIMIT ?""",
                    arrayOf(scope,band.toString(),bucket.toString(),pivot,(16-count).toString())).use{earlier->
                    while(earlier.moveToNext()){val id=earlier.getString(0);ranks[id]=(ranks[id]?:0)+1}
                }
            }
        }
        return ranks.entries.sortedWith(compareByDescending<Map.Entry<String,Int>>{it.value}.thenBy{it.key}).map{it.key}
    }
    /** Merge indexed held-model locality pages by exact ID. Unlike the
     * teaching sampler, a query has no fixed population quota or random
     * pivot. The buckets remain an approximate retrieval index: their
     * absence never excludes an identity from the signed K07 path. */
    private class QueryWorkspaceHold:IllegalStateException("Actual ordinary motif query retention headroom")
    private fun queriedMotifPages(db:SQLiteDatabase,scope:String,keys:Set<Pair<Int,Int>>,
                                  signal:CancellationSignal):Sequence<List<String>> = sequence{
        if(keys.isEmpty())return@sequence
        val high=db.rawQuery("SELECT MAX(id) FROM nx_ordinary_motif WHERE scope=?",arrayOf(scope),signal)
            .use{if(it.moveToFirst())it.getString(0)else null}?:return@sequence
        fun read(key:Pair<Int,Int>,after:String,window:Int):List<String>{
            signal.throwIfCanceled()
            return db.rawQuery("""SELECT b.id FROM nx_ordinary_motif_band b
                JOIN nx_ordinary_motif m ON m.scope=b.scope AND m.id=b.id
                WHERE b.scope=? AND b.band=? AND b.bucket=? AND b.id>? AND b.id<=? AND m.held IS NOT NULL
                ORDER BY b.id LIMIT ?""",arrayOf(scope,key.first.toString(),key.second.toString(),after,high,window.toString()),signal)
                .use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        }
        yieldAll(mergeIndexedLocalityPages(keys,signal,::read))
    }
    /** Shared merge of separate exact indexed feature bins; the callback
     * supplies an ordered, deduplicated-by-ID keyset page in its own signed
     * feature space. No arbitrary candidate-count cutoff. */
    internal fun mergeIndexedLocalityPages(keys:Set<Pair<Int,Int>>,signal:CancellationSignal,
                                 read:(Pair<Int,Int>,String,Int)->List<String>):Sequence<List<String>> = sequence{
        if(keys.isEmpty())return@sequence
        val ordered=keys.sortedWith(compareBy({it.first},{it.second}))
        // One bounded buffer per indexed locality bin. Derive the optional
        // merge workspace from real process headroom; fall back to a serial
        // keyset merge if even one item per bin cannot safely fit. No models
        // disappear because there are many bins or a constrained device.
        val runtime=Runtime.getRuntime()
        val free=(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())).coerceAtLeast(0L)
        val bufferGrant=free/16L
        val perBin=bufferGrant/ordered.size.toLong()
        val batch=16
        if(perBin<1024L){
            var after=""
            while(true){
                val next=java.util.TreeSet<String>()
                for(key in ordered)for(id in read(key,after,batch)){
                    next.add(id);if(next.size>batch)next.pollLast()
                }
                if(next.isEmpty())break
                val page=next.toList();yield(page);after=page.last()
            }
            return@sequence
        }
        val window=((perBin-768L)/256L).coerceIn(1L,batch.toLong()).toInt()
        data class Cursor(val key:Pair<Int,Int>,var page:List<String>,var offset:Int=0){
            val head get()=page[offset]
        }
        val heap=java.util.PriorityQueue<Cursor>(compareBy<Cursor>{it.head}.thenBy{it.key.first}.thenBy{it.key.second})
        for(key in ordered){
            val page=read(key,"",window)
            if(page.isNotEmpty())heap.add(Cursor(key,page))
        }
        val pending=ArrayList<String>(batch)
        while(heap.isNotEmpty()){
            signal.throwIfCanceled()
            val id=heap.peek().head
            // Advance every cursor with this head before emitting it. The
            // same model hit across different regional hashes is one actual
            // query comparison, not independent corroborating evidence.
            while(heap.isNotEmpty()&&heap.peek().head==id){
                val cursor=heap.remove()
                cursor.offset++
                if(cursor.offset==cursor.page.size){
                    cursor.page=if(cursor.page.size<window)emptyList()else read(cursor.key,id,window)
                    cursor.offset=0
                }
                if(cursor.page.isNotEmpty())heap.add(cursor)
            }
            pending.add(id)
            if(pending.size==batch){yield(pending.toList());pending.clear()}
        }
        if(pending.isNotEmpty())yield(pending.toList())
    }

    /** Optional weak metadata from ordinary verified source publications, not
     * independent regional annotations; no ownership, likes, previous
     * suggestions or auto-generated classification is treated as a tag.
     * Intersect multiple retained publisher contexts rather than choosing an
     * arbitrary conflicting one. Whole-work tags remain whole-work topics. */
    internal fun publicationTopics(c:Context,sha:String):Set<String>{
        val contexts=NexusDownloadV11Store(c).use{it.workContextsForDigest(sha)}
            .filter{it.module=="Artworks"}
            .mapNotNull{context->
                val meta=runCatching{JSONObject(context.metadata)}.getOrNull()?:return@mapNotNull null
                // Only an actual attributed publication URL, not a local
                // filename, title guess, inferred tag or personal preference.
                val url=meta.optString("workUrl")
                if(NexusPublicIdentityLead.publisher(url)==null)return@mapNotNull null
                val tags=meta.optJSONArray("tags")?:return@mapNotNull null
                (0 until tags.length()).mapNotNull{index->
                    (tags.opt(index) as? String)?.trim()?.takeIf{it.isNotBlank()&&it.none(Char::isISOControl)}
                }.toSet()
            }
        return contexts.reduceOrNull{left,right->left.intersect(right)}.orEmpty()
    }
    private fun retainTopics(db:SQLiteDatabase,scope:String,source:Source,topics:Set<String>){
        val prior=db.rawQuery("SELECT topic FROM nx_ordinary_motif_source_topic WHERE scope=? AND image=?",
            arrayOf(scope,source.image.toString())).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
        for(topic in prior-topics)db.execSQL("DELETE FROM nx_ordinary_motif_source_topic WHERE scope=? AND image=? AND topic=?",arrayOf(scope,source.image,topic))
        for(topic in topics-prior)db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif_source_topic VALUES(?,?,?)",
            arrayOf(scope,source.image,topic))
    }
    private fun comparison(db:SQLiteDatabase,scope:String,id:String,source:Source,matched:Boolean){
        // Repeated or byte/pixel/feature/location aliases may not strengthen
        // a statistical association merely through another catalogue row.
        db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif_support VALUES(?,?,?,?,?,?,?,?,?)",arrayOf(scope,id,source.image,
            source.partition,if(matched)1 else 0,source.group,source.pin.getString("raster"),
            source.pin.getString("location"),source.pin.getString("projectionDigest")))
    }
    private data class Observation(val hits:List<JSONObject>,val compared:Set<String>)
    private fun observe(native:NativePackage,revision:String,source:JSONObject,phase:String,models:List<Motif>):Observation{
        if(models.isEmpty())return Observation(emptyList(),emptySet())
        val out=request(native,revision,"ordinaryMotifObserve",JSONObject().put("phase",phase).put("source",source)
            .put("models",JSONArray(models.map(Motif::wire))))
        require(out.get("canonicalWrite")==false)
        val tested=out.getJSONArray("compared").let{a->(0 until a.length()).map(a::getString).toSet()}
        require(tested.all{id->models.any{it.id==id}})
        val hits=rows(out.getJSONArray("matches"))
        require(hits.all{hit->hit.getString("id") in tested&&models.any{validMatch(hit,it.id)}})
        return Observation(hits,tested)
    }
    private fun retainComparisons(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,source:Source,observed:Observation,models:List<Motif>){
        val scope=scope(ref);val hits=observed.hits.map{it.getString("id")}.toSet()
        require(current(db,ref,source))
        db.beginTransactionNonExclusive();try{
            for(id in observed.compared){
                val m=models.single{it.id==id}
                if(current(db,ref,m,false))comparison(db,scope,id,source,id in hits)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    /** Source-level associations are fitted by actual ordinary visual
     * match/contrast observations. SQL aggregates exact distinct sources
     * without loading feature vectors, publication texts or entire Library
     * into memory. The native ranker uses study lift only and separately
     * corroborates on prepartitioned held source topics. */
    private fun weakTopics(db:SQLiteDatabase,scope:String,m:Motif,native:NativePackage,revision:String):JSONArray{
        val basis="""FROM nx_ordinary_motif_support s JOIN $TABLE r ON r.scope=s.scope AND r.image=s.image
            JOIN images i ON i.image_id=r.image AND i.active=1
            JOIN fusion_image_fingerprints f ON f.image_id=i.image_id AND f.sha256=r.sha AND f.source_size_bytes=i.size_bytes AND
                (f.source_modified_ms=(CASE WHEN i.modified_at_ms>0 THEN i.modified_at_ms WHEN i.last_modified_ms>0 THEN i.last_modified_ms ELSE 0 END) OR
                 (f.source_modified_ms IS NULL AND f.updated_at_ms>=i.scanned_at_ms))
            JOIN fusion_native_recognition_evidence e ON e.image_id=r.image AND e.source_revision=r.revision AND e.proof=r.proof
                AND (e.edition||':'||e.authority)=r.scope"""
        val where=" WHERE s.scope=? AND s.id=?"
        val args=arrayOf(scope,m.id)
        fun key(partition:String,matched:Boolean)=(if(partition=="held")"held" else "study")+(if(matched)"Match" else "Other")
        val totals=JSONObject().put("studyMatch",0).put("studyOther",0).put("heldMatch",0).put("heldOther",0)
        db.rawQuery("""SELECT s.partition,s.matched,COUNT(*) $basis $where
            AND EXISTS(SELECT 1 FROM nx_ordinary_motif_source_topic t WHERE t.scope=s.scope AND t.image=s.image)
            GROUP BY s.partition,s.matched""",args).use{r->while(r.moveToNext())totals.put(key(r.getString(0),r.getInt(1)!=0),r.getLong(2))}
        if(totals.getLong("studyMatch")<2||totals.getLong("studyOther")<2||totals.getLong("heldMatch")<1||totals.getLong("heldOther")<1)return JSONArray()
        val tags=linkedMapOf<String,JSONObject>()
        db.rawQuery("""SELECT t.topic,s.partition,s.matched,COUNT(*) $basis
            JOIN nx_ordinary_motif_source_topic t ON t.scope=s.scope AND t.image=s.image $where GROUP BY t.topic,s.partition,s.matched""",
            args).use{r->while(r.moveToNext()){
                val topic=r.getString(0)
                val row=tags.getOrPut(topic){JSONObject().put("topic",topic).put("studyMatch",0).put("studyOther",0).put("heldMatch",0).put("heldOther",0)}
                row.put(key(r.getString(1),r.getInt(2)!=0),r.getLong(3))
            }}
        val actual=request(native,revision,"ordinaryMotifTopics",JSONObject().put("totals",totals).put("topics",JSONArray(tags.values.toList())))
        require(actual.get("semanticLabelEstablished")==false&&actual.get("heldUsedByFit")==false&&actual.get("canonicalWrite")==false)
        return actual.getJSONArray("topics")
    }
    private var topicTurn=0
    private fun topicSlice(c:Context,db:SQLiteDatabase,engine:NexusCoreRecognitionNative,ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):Boolean{
        val scope=scope(ref)
        val pending=db.rawQuery("""SELECT t.id,t.epoch FROM nx_ordinary_motif_topics t JOIN nx_ordinary_motif m ON m.scope=t.scope AND m.id=t.id
            WHERE t.scope=? AND t.epoch<>t.accepted AND t.due<=? AND m.held IS NOT NULL ORDER BY t.due,t.id LIMIT 1""",
            arrayOf(scope,System.currentTimeMillis().toString())).use{r->if(r.moveToFirst())r.getString(0) to r.getLong(1)else null}?:return false
        val (id,epoch)=pending;val m=motif(db,scope,id)?:return false
        fun check(){
            signal.throwIfCanceled()
            require(engine.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref)&&current(db,ref,m,true)&&permittedMotifs(c,listOf(m),signal).isNotEmpty()&&
                db.rawQuery("SELECT 1 FROM nx_ordinary_motif_topics WHERE scope=? AND id=? AND epoch=?",arrayOf(scope,id,epoch.toString())).use{it.moveToFirst()})
        }
        try{
            check()
            val found=NexusPhoneBudget.exclusive(c,signal){engine.ordinaryMotifSession(ref,signal,::check){native,revision,_->
                weakTopics(db,scope,m,native,revision)
            }}
            check()
            db.beginTransactionNonExclusive();try{
                check()
                db.execSQL("UPDATE nx_ordinary_motif_topics SET result=?,accepted=? WHERE scope=? AND id=? AND epoch=?",
                    arrayOf(found.toString(),epoch,scope,id,epoch))
                db.execSQL("DELETE FROM nx_ordinary_motif_topic_index WHERE scope=? AND id=?",arrayOf(scope,id))
                for(topic in rows(found)){
                    val name=NexusK07Wikidata.normalized(topic.getString("topic"))
                    if(name.isNotEmpty())db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif_topic_index VALUES(?,?,?)",arrayOf(scope,name,id))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE nx_ordinary_motif_topics SET due=? WHERE scope=? AND id=? AND epoch=?",
            arrayOf(System.currentTimeMillis()+30*60*1000L,scope,id,epoch));return false}
    }
    private fun cachedTopics(db:SQLiteDatabase,scope:String,id:String):JSONArray?=
        db.rawQuery("SELECT result FROM nx_ordinary_motif_topics WHERE scope=? AND id=? AND accepted=epoch AND result IS NOT NULL",
            arrayOf(scope,id)).use{r->if(r.moveToFirst())JSONArray(r.getString(0))else null}

    private fun qualify(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,native:NativePackage,revision:String,h:Source,models:List<Motif>,signal:CancellationSignal){
        val scope=scope(ref)
        require(h.partition=="held"&&current(db,ref,h))
        // Held source search is observational retrieval, independent of
        // fitting but not an independently labelled test of class accuracy.
        val eligible=models.filter{m->current(db,ref,m,false)}
        for(batch in eligible.chunked(16)){
            signal.throwIfCanceled()
            val observed=observe(native,revision,h.wire(),"held",batch)
            retainComparisons(db,ref,h,observed,batch)
            for(hit in observed.hits){
                val m=batch.single{it.id==hit.getString("id")}
                require(current(db,ref,h)&&current(db,ref,m,false))
                db.execSQL("UPDATE nx_ordinary_motif SET held=?,held_pin=?,held_match=? WHERE scope=? AND id=? AND held IS NULL",
                    arrayOf(h.image,h.pin.toString(),hit.toString(),scope,m.id))
            }
        }
    }

    /**
     * Cross the actual retained sparse locality population in both directions.
     *
     * A new source must compete with every matching retained model, and a
     * new model must compete with the earlier sources which did not yet know
     * about it. The ordinary first-pass fit page is still the fast path; it is
     * not the terminal evidence population. Each independent sweep owns a
     * durable generation, one locality bucket and a keyset cursor. A real
     * source/model arriving behind a cursor is covered by the *other* sweep.
     */
    private fun installSweeps(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_ordinary_motif_model_sweep'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive();try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_source_sweep(
                scope TEXT NOT NULL,image INTEGER NOT NULL,generation TEXT NOT NULL,
                band_step INTEGER NOT NULL DEFAULT 0,after_id TEXT NOT NULL DEFAULT '',
                high_id TEXT NOT NULL,due INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,image)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_model_sweep(
                scope TEXT NOT NULL,id TEXT NOT NULL,generation TEXT NOT NULL,
                band_step INTEGER NOT NULL DEFAULT 0,after_image INTEGER NOT NULL DEFAULT 0,
                high_image INTEGER NOT NULL,due INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,id)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_source_sweep_due ON nx_ordinary_motif_source_sweep(scope,due,image)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_model_sweep_due ON nx_ordinary_motif_model_sweep(scope,due,id)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_sweep_seed(
                scope TEXT PRIMARY KEY,after_id TEXT NOT NULL,complete INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID""")
            // Triggers run in the transaction that publishes/removes the
            // corresponding compact immutable projection or motif.
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_source_sweep_insert AFTER INSERT ON $TABLE BEGIN
                INSERT OR REPLACE INTO nx_ordinary_motif_source_sweep(scope,image,generation,high_id)
                SELECT NEW.scope,NEW.image,lower(hex(randomblob(16))),
                    COALESCE((SELECT MAX(id) FROM nx_ordinary_motif WHERE scope=NEW.scope),'');
                END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_source_sweep_delete AFTER DELETE ON $TABLE BEGIN
                DELETE FROM nx_ordinary_motif_source_sweep WHERE scope=OLD.scope AND image=OLD.image; END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_model_sweep_insert AFTER INSERT ON nx_ordinary_motif BEGIN
                INSERT OR REPLACE INTO nx_ordinary_motif_model_sweep(scope,id,generation,high_image)
                SELECT NEW.scope,NEW.id,lower(hex(randomblob(16))),
                    COALESCE((SELECT MAX(image) FROM $TABLE WHERE scope=NEW.scope),0);
                END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_model_sweep_delete AFTER DELETE ON nx_ordinary_motif BEGIN
                DELETE FROM nx_ordinary_motif_model_sweep WHERE scope=OLD.scope AND id=OLD.id; END""")
            // A corrected/withdrawn held source must not permanently deprive
            // a still-valid fit of the rest of its held evidence population.
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_model_sweep_rehold AFTER UPDATE OF held ON nx_ordinary_motif
                WHEN OLD.held IS NOT NULL AND NEW.held IS NULL BEGIN
                INSERT OR REPLACE INTO nx_ordinary_motif_model_sweep(scope,id,generation,high_image)
                SELECT NEW.scope,NEW.id,lower(hex(randomblob(16))),
                    COALESCE((SELECT MAX(image) FROM $TABLE WHERE scope=NEW.scope),0);
                END""")
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    /** One-time bounded migration: every previously retained model receives
     * a sweep across earlier compact sources. No original raster is reopened. */
    private fun seedSweeps(db:SQLiteDatabase,scope:String,signal:CancellationSignal):Boolean{
        val state=db.rawQuery("SELECT after_id,complete FROM nx_ordinary_motif_sweep_seed WHERE scope=?",arrayOf(scope),signal)
            .use{if(it.moveToFirst())it.getString(0) to (it.getInt(1)!=0) else "" to false}
        if(state.second)return false
        val page=db.rawQuery("SELECT id FROM nx_ordinary_motif WHERE scope=? AND id>? ORDER BY id LIMIT 64",
            arrayOf(scope,state.first),signal).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        db.beginTransactionNonExclusive();try{
            for(id in page){
                signal.throwIfCanceled()
                db.execSQL("""INSERT OR IGNORE INTO nx_ordinary_motif_model_sweep(scope,id,generation,high_image)
                    SELECT scope,id,lower(hex(randomblob(16))),
                        COALESCE((SELECT MAX(image) FROM $TABLE WHERE scope=?),0)
                    FROM nx_ordinary_motif WHERE scope=? AND id=?""",arrayOf(scope,scope,id))
            }
            db.execSQL("INSERT OR REPLACE INTO nx_ordinary_motif_sweep_seed VALUES(?,?,?)",
                arrayOf(scope,page.lastOrNull()?:state.first,if(page.size<64)1 else 0))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return page.isNotEmpty()
    }
    private fun comparisonsAlreadyObserved(db:SQLiteDatabase,scope:String,m:Motif,source:Source,signal:CancellationSignal):Boolean{
        // When a fit lost independent held evidence, an existing positive
        // held result is eligible for a fresh native measurement, not a
        // resurrected receipt. Otherwise identical source pairs are reused.
        return db.rawQuery("""SELECT matched FROM nx_ordinary_motif_support
            WHERE scope=? AND id=? AND image=? AND group_key=? AND raster=? AND location=? AND feature_digest=?""",
            arrayOf(scope,m.id,source.image.toString(),source.group,source.pin.getString("raster"),
                source.pin.getString("location"),source.pin.getString("projectionDigest")),signal).use{r->
            r.moveToFirst()&&!(source.partition=="held"&&m.held==null&&r.getInt(0)!=0)
        }
    }
    private fun motifRoots(m:Motif)=rows(m.model.getJSONArray("fit")).map{it.getString("source")}.toSet()+
        listOfNotNull(m.heldPin?.getString("source"))
    private fun independentFit(source:Source,m:Motif)=rows(m.model.getJSONArray("fit")).all{disjoint(source.pin,it)}&&
        (m.heldPin?.let{disjoint(source.pin,it)}?:true)

    /** Native source measurement and subsequent exact receipts share the
     * existing lesson custody lock. An excluded root, including one reserved
     * after queueing, supplies neither positive nor negative ordinary evidence. */
    private fun sweepCompare(c:Context,db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,
                             native:NativePackage,revision:String,source:Source,
                             models:List<Motif>,signal:CancellationSignal){
        if(models.isEmpty())return
        NexusLessonCustody.enroll(c,signal){
            signal.throwIfCanceled();require(current(db,ref,source))
            val excluded=NexusVisualLessonVault.ordinaryStudyExclusions(c,signal)+
                NexusCreatorPersonalVault.ordinaryStudyExclusions(c,signal)
            // Persist a newly observed exclusion as well as withholding it.
            // Even a short-lived reservation can later release these jobs.
            syncRights(db,excluded)
            if(source.sha in excluded)return@enroll
            val scope=scope(ref)
            val allowed=models.mapNotNull{motif(db,scope,it.id)}.filter{m->
                current(db,ref,m,false)&&independentFit(source,m)&&
                    motifRoots(m).none{it in excluded}&&!comparisonsAlreadyObserved(db,scope,m,source,signal)
            }
            if(allowed.isEmpty())return@enroll
            val roots=allowed.flatMap(::motifRoots).toSet()+source.sha
            NexusVisualLessonVault.enforceBoundaries(c,roots,emptySet(),signal)
            NexusCreatorPersonalVault.enforceBoundaries(c,roots,emptySet(),signal)
            if(source.partition=="held"){
                qualify(db,ref,native,revision,source,allowed,signal)
            }else{
                require(source.partition=="study")
                val observed=observe(native,revision,source.wire(),"study",allowed)
                retainComparisons(db,ref,source,observed,allowed)
            }
        }
    }

    private data class SourceSweep(val image:Int,val generation:String,val step:Int,val after:String,val high:String)
    private data class ModelSweep(val id:String,val generation:String,val step:Int,val after:Int,val high:Int)
    private fun sourceSweepSlice(c:Context,db:SQLiteDatabase,engine:NexusCoreRecognitionNative,
                                 ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):Boolean{
        val scope=scope(ref)
        val job=db.rawQuery("""SELECT j.image,j.generation,j.band_step,j.after_id,j.high_id
            FROM nx_ordinary_motif_source_sweep j JOIN $TABLE s ON s.scope=j.scope AND s.image=j.image
            WHERE j.scope=? AND j.due<=? ORDER BY j.due,j.image LIMIT 1""",
            arrayOf(scope,System.currentTimeMillis().toString()),signal).use{r->
            if(r.moveToFirst())SourceSweep(r.getInt(0),r.getString(1),r.getInt(2),r.getString(3),r.getString(4))else null
        }?:return false
        fun finish()=db.execSQL("DELETE FROM nx_ordinary_motif_source_sweep WHERE scope=? AND image=? AND generation=?",
            arrayOf(scope,job.image,job.generation))
        fun defer()=db.execSQL("UPDATE nx_ordinary_motif_source_sweep SET due=? WHERE scope=? AND image=? AND generation=?",
            arrayOf(System.currentTimeMillis()+30L*60L*1000L,scope,job.image,job.generation))
        try{
            signal.throwIfCanceled()
            val header=load(db,scope,job.image)?:run{finish();return true}
            if(!current(db,ref,header)){defer();return false}
            val denied=rights(c,signal);syncRights(db,denied)
            if(header.sha in denied){finish();return true}
            // Locality rows were published atomically from this exact pin.
            // Reopen the full retained projection only if actual candidates
            // need native comparison in this quantum.
            val keys=db.rawQuery("""SELECT band,bucket FROM nx_ordinary_motif_source_band
                WHERE scope=? AND image=? AND partition=? ORDER BY band,bucket""",
                arrayOf(scope,job.image.toString(),header.partition),signal)
                .use{r->buildList{while(r.moveToNext())add(r.getInt(0) to r.getInt(1))}}
            if(job.step !in keys.indices||job.high.isEmpty()){finish();return true}
            val (band,bucket)=keys[job.step]
            val page=db.rawQuery("""SELECT id FROM nx_ordinary_motif_band WHERE scope=? AND band=? AND bucket=?
                AND id>? AND id<=? ORDER BY id LIMIT 16""",
                arrayOf(scope,band.toString(),bucket.toString(),job.after,job.high),signal)
                .use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
            val candidates=page.mapNotNull{motif(db,scope,it)}.filter{m->
                current(db,ref,m,false)&&independentFit(header,m)&&motifRoots(m).none{it in denied}&&
                    !comparisonsAlreadyObserved(db,scope,m,header,signal)
            }
            fun checkLive(){signal.throwIfCanceled();require(engine.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref)&&current(db,ref,header))}
            if(candidates.isNotEmpty()){
                val source=load(db,scope,job.image,true)?:run{defer();return false}
                require(source.proof==header.proof&&current(db,ref,source)&&
                    bands(checkNotNull(source.projection)).sortedWith(compareBy({it.first},{it.second}))==keys)
                NexusPhoneBudget.exclusive(c,signal){
                    engine.ordinaryMotifSession(ref,signal,::checkLive){native,revision,_->
                        sweepCompare(c,db,ref,native,revision,source,candidates,signal)
                    }
                }
            }
            checkLive()
            val exhausted=page.size<16
            if(exhausted&&job.step+1>=keys.size){finish();return true}
            db.execSQL("""UPDATE nx_ordinary_motif_source_sweep SET band_step=?,after_id=?,due=?
                WHERE scope=? AND image=? AND generation=?""",arrayOf(if(exhausted)job.step+1 else job.step,
                    if(exhausted)"" else page.last(),System.currentTimeMillis(),scope,job.image,job.generation))
            return true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();defer();return false}
    }

    private fun modelSweepSlice(c:Context,db:SQLiteDatabase,engine:NexusCoreRecognitionNative,
                                ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):Boolean{
        val scope=scope(ref)
        val job=db.rawQuery("""SELECT id,generation,band_step,after_image,high_image FROM nx_ordinary_motif_model_sweep
            WHERE scope=? AND due<=? ORDER BY due,id LIMIT 1""",arrayOf(scope,System.currentTimeMillis().toString()),signal)
            .use{r->if(r.moveToFirst())ModelSweep(r.getString(0),r.getString(1),r.getInt(2),r.getInt(3),r.getInt(4))else null}?:return false
        fun finish()=db.execSQL("DELETE FROM nx_ordinary_motif_model_sweep WHERE scope=? AND id=? AND generation=?",
            arrayOf(scope,job.id,job.generation))
        fun defer()=db.execSQL("UPDATE nx_ordinary_motif_model_sweep SET due=? WHERE scope=? AND id=? AND generation=?",
            arrayOf(System.currentTimeMillis()+30L*60L*1000L,scope,job.id,job.generation))
        try{
            signal.throwIfCanceled()
            val model=motif(db,scope,job.id)?:run{finish();return true}
            if(!current(db,ref,model,false)){defer();return false}
            val denied=rights(c,signal);syncRights(db,denied)
            if(motifRoots(model).any{it in denied}){finish();return true}
            val keys=bands(model.model.getString("direction")).sortedWith(compareBy({it.first},{it.second}))
            val partitions=listOf("study","held")
            val total=keys.size*partitions.size
            if(job.step !in 0 until total||job.high<=0){finish();return true}
            val (band,bucket)=keys[job.step%keys.size];val partition=partitions[job.step/keys.size]
            val page=db.rawQuery("""SELECT image FROM nx_ordinary_motif_source_band
                WHERE scope=? AND partition=? AND band=? AND bucket=? AND image>? AND image<=?
                ORDER BY image LIMIT 8""",arrayOf(scope,partition,band.toString(),bucket.toString(),job.after.toString(),job.high.toString()),signal)
                .use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
            val candidates=page.mapNotNull{load(db,scope,it)}.filter{source->
                source.sha !in denied&&current(db,ref,source)&&independentFit(source,model)&&
                    !comparisonsAlreadyObserved(db,scope,model,source,signal)
            }
            fun checkLive(){signal.throwIfCanceled();require(engine.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref)&&
                motif(db,scope,job.id)?.let{current(db,ref,it,false)}==true)}
            if(candidates.isNotEmpty())NexusPhoneBudget.exclusive(c,signal){
                engine.ordinaryMotifSession(ref,signal,::checkLive){native,revision,_->
                    for(header in candidates){
                        checkLive()
                        val source=load(db,scope,header.image,true)?:continue
                        if(source.proof!=header.proof||!current(db,ref,source))continue
                        val now=motif(db,scope,job.id)?:break
                        sweepCompare(c,db,ref,native,revision,source,listOf(now),signal)
                    }
                }
            }
            checkLive()
            val exhausted=page.size<8
            if(exhausted&&job.step+1>=total){finish();return true}
            db.execSQL("""UPDATE nx_ordinary_motif_model_sweep SET band_step=?,after_image=?,due=?
                WHERE scope=? AND id=? AND generation=?""",arrayOf(if(exhausted)job.step+1 else job.step,
                    if(exhausted)0 else page.last(),System.currentTimeMillis(),scope,job.id,job.generation))
            return true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();defer();return false}
    }

    private var sweepSourceTurn=false
    private fun sweepSlice(c:Context,db:SQLiteDatabase,engine:NexusCoreRecognitionNative,
                           ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):Boolean{
        val seeded=seedSweeps(db,scope(ref),signal)
        sweepSourceTurn=!sweepSourceTurn
        return if(sweepSourceTurn)sourceSweepSlice(c,db,engine,ref,signal)||modelSweepSlice(c,db,engine,ref,signal)||seeded
        else modelSweepSlice(c,db,engine,ref,signal)||sourceSweepSlice(c,db,engine,ref,signal)||seeded
    }

    /** Acquisition from the normal retained E08 observations. Every image
     * is processed at most once per exact source/edition; no replay of the
     * original decode. A legacy receipt lacking compact projection can be
     * recovered from the same sealed native task result. */
    @Synchronized fun runSlice(c:Context,signal:CancellationSignal):Boolean=LocalDatabase(c).use{local->
        val engine=NexusCoreRecognitionNative(c)
        val ref=(engine.selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return@use false
        // The acquired raw semantic bank owns a separate exact projection
        // space and must never be treated as a completed signed task graph.
        if(NexusRawOrdinaryE08Motifs.semanticSelection(c)==ref)return@use false
        val scope=scope(ref);val db=local.writableDatabase;install(db)
        val seeded=seed(db,ref)
        identityInstall(db)
        topicTurn=(topicTurn+1)%4
        if(topicTurn==1&&topicSlice(c,db,engine,ref,signal))return@use true
        if(topicTurn==2&&identitySlice(c,db,engine,ref,signal))return@use true
        if(topicTurn==3&&sweepSlice(c,db,engine,ref,signal))return@use true
        val pending=db.rawQuery("SELECT image,ticket FROM nx_ordinary_motif_pending WHERE scope=? AND due<=? ORDER BY due,image LIMIT 1",
            arrayOf(scope,System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getInt(0) to it.getString(1)else null}
            ?:return@use (when(topicTurn){0->identitySlice(c,db,engine,ref,signal)||topicSlice(c,db,engine,ref,signal);1->identitySlice(c,db,engine,ref,signal);else->topicSlice(c,db,engine,ref,signal)}||sweepSlice(c,db,engine,ref,signal)||seeded)
        val (id,ticket)=pending
        fun finish(){
            db.execSQL("DELETE FROM nx_ordinary_motif_pending WHERE scope=? AND image=? AND ticket=?",arrayOf(scope,id,ticket))
        }
        fun noSource():Boolean{db.beginTransactionNonExclusive();try{remove(db,scope,id);finish();db.setTransactionSuccessful()}finally{db.endTransaction()};return true}
        try{
            signal.throwIfCanceled()
            val live=StandaloneRuntime.nexusRatingSource(id)?:return@use noSource()
            val sha=live.sha256?.takeIf(p.sha::matches)?:return@use noSource()
            val bytes=live.bytes?.takeIf{it>0}?:return@use noSource()
            val revision=exactReviewSourceRevision(id,live)?:return@use noSource()
            val src=StandaloneRuntime.E08SemanticOriginal(id,sha,bytes)
            val actual=db.rawQuery("""SELECT proof,evidence FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND edition=? AND authority=?""",
                arrayOf(id.toString(),revision,ref.edition,ref.authority.toString()),signal).use{r->if(r.moveToFirst())r.getString(0) to JSONObject(r.getString(1))else null}
                ?:return@use noSource()
            val (proof,evidence)=actual
            if(p.digest(evidence)!=proof||evidence.optJSONObject("original")?.optString("sha256")!=sha||
                evidence.getJSONObject("original").getLong("size")!=bytes||!StandaloneRuntime.e08SemanticOriginalCurrent(src)||
                !permitted(c,sha,signal))return@use noSource()
            val raster=raster(evidence.optJSONObject("decodedRasterWitness"),sha)?:return@use noSource()
            val previous=load(db,scope,id)
            if(previous!=null&&previous.done&&previous.proof==proof&&current(db,ref,previous)){finish();return@use true}
            val group=StandaloneRuntime.e08ReviewSourceFamily(sha);val partition=if(held(group))"held" else "study"
            fun checkLive(){
                signal.throwIfCanceled()
                require(engine.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref)&&live.matchesRevision(StandaloneRuntime.nexusRatingSource(id))&&
                    StandaloneRuntime.e08SemanticOriginalCurrent(src)&&StandaloneRuntime.e08ReviewSourceFamily(sha)==group&&
                    db.rawQuery("SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND edition=? AND authority=? AND proof=?",
                        arrayOf(id.toString(),revision,ref.edition,ref.authority.toString(),proof)).use{it.moveToFirst()})
            }
            checkLive()
            NexusPhoneBudget.exclusive(c,signal){engine.ordinaryMotifSession(ref,signal,::checkLive){native,producerRevision,replay->
                val retainedProjection=evidence.optJSONObject("learnedFeatures")?.optJSONObject("ordinaryRegions")?.takeIf(::validProjection)
                val projection=retainedProjection?:replay(proof,evidence)
                if(projection==null||!validProjection(projection)||projection.getJSONArray("regions").length()<2){
                    noSource();return@ordinaryMotifSession
                }
                checkLive()
                val source=Source(id,revision,proof,sourcePin(sha,group,raster,location(live),projection,partition,perceptual(db,id,sha)),projection)
                val available=NexusPhoneBudget.spendable(c.noBackupFilesDir)
                require(available>p.utf8(projection.toString()).size.toLong()*4L+4096L){"Ordinary E08 projection storage deferred"}
                val buckets=bands(projection)
                val topics=try{publicationTopics(c,sha)}catch(cancel:OperationCanceledException){throw cancel}
                    catch(_:Exception){signal.throwIfCanceled();emptySet()}
                // Publish compact source once. If a later native step is
                // interrupted, it remains a searchable exact observation;
                // pending work stays in the queue until genuine completion.
                db.beginTransactionNonExclusive();try{
                    if(previous==null||!p.same(previous.pin,source.pin)){
                        remove(db,scope,id);retain(db,scope,source,retainedProjection!=null)
                    }else{
                        db.execSQL("UPDATE $TABLE SET proof=?,revision=?,projection=? WHERE scope=? AND image=?",
                            arrayOf(proof,revision,if(retainedProjection!=null)"" else projection.toString(),scope,id))
                    }
                    retainTopics(db,scope,source,topics)
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                if(previous?.done==true&&p.same(previous.pin,source.pin)){checkLive();finish();return@ordinaryMotifSession}
                if(partition=="held"){
                    val candidates=motifCandidates(db,scope,buckets,false,p.digest("held:"+sha)).asSequence().mapNotNull{motif(db,scope,it)}
                        .filter{current(db,ref,it,false)}.take(32).toList()
                    qualify(db,ref,native,producerRevision,source,permittedMotifs(c,candidates,signal),signal)
                }else{
                    // Avoid redundant new modes for the actual region rows
                    // already explained by a current transferable motif.
                    val existing=motifCandidates(db,scope,buckets,false,p.digest("study:"+sha)).asSequence().mapNotNull{motif(db,scope,it)}
                        .filter{current(db,ref,it,false)}.take(32).toList()
                    val allowed=permittedMotifs(c,existing,signal)
                    val observed=observe(native,producerRevision,source.wire(),"study",allowed)
                    retainComparisons(db,ref,source,observed,allowed)
                    val qualified=allowed.filter{it.held!=null}.map{it.id}.toSet()
                    val represented=observed.hits.filter{it.getString("id") in qualified}.map{it.getInt("region")}.toSet()
                    val candidates=sourceCandidates(db,scope,"study",buckets,true).asSequence().filter{it!=id}.mapNotNull{load(db,scope,it,true)}
                        .filter{disjoint(source.pin,it.pin)&&current(db,ref,it)}.take(4).toList()
                    // A small independent work page; modes grow on demand
                    // from every newly arriving/resolved source over time.
                    for(other in candidates){
                        signal.throwIfCanceled()
                        if(!permitted(c,setOf(source.sha,other.sha),signal))continue
                        val fit=request(native,producerRevision,"ordinaryMotifFit",JSONObject().put("sources",JSONArray().put(other.wire()).put(source.wire())))
                        require(fit.get("canonicalWrite")==false)
                        var added=false
                        for(m in rows(fit.getJSONArray("models"))){
                            require(validModel(m))
                            val pins=rows(m.getJSONArray("fit"));require(pins.size==2&&p.same(pins[0],other.pin)&&p.same(pins[1],source.pin))
                            if(m.getJSONArray("fitRows").getInt(1) in represented)continue
                            checkLive();require(current(db,ref,other))
                            val key=p.digest(m)
                            db.beginTransactionNonExclusive();try{
                                db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif(scope,id,model,a,z) VALUES(?,?,?,?,?)",
                                    arrayOf(scope,key,m.toString(),other.image,id))
                                for((band,bucket) in bands(m.getString("direction")))db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif_band VALUES(?,?,?,?)",
                                    arrayOf(scope,band,bucket,key))
                                // Native fit already measured these exact
                                // reciprocal local matches on the fit-only
                                // views, before any topic lookup.
                                comparison(db,scope,key,other,true);comparison(db,scope,key,source,true)
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                            // Held sources may precede the fit pair in the
                            // Library. Retrieve a different prepartitioned
                            // held view; never refit on evaluation data.
                            val ready=checkNotNull(motif(db,scope,key))
                            for(h in sourceCandidates(db,scope,"held",bands(m.getString("direction")),true).asSequence()
                                .mapNotNull{load(db,scope,it,true)}.filter{current(db,ref,it)&&disjoint(it.pin,other.pin)&&disjoint(it.pin,source.pin)}.take(4)){
                                if(!permitted(c,setOf(source.sha,other.sha,h.sha),signal))continue
                                qualify(db,ref,native,producerRevision,h,listOf(ready),signal)
                                if(motif(db,scope,key)?.held!=null)break
                            }
                            added=true
                        }
                        if(added)break
                    }
                }
                checkLive();require(permitted(c,sha,signal))
                db.beginTransactionNonExclusive();try{
                    db.execSQL("UPDATE $TABLE SET done=1 WHERE scope=? AND image=? AND proof=?",arrayOf(scope,id,proof))
                    finish();db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }}
            true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE nx_ordinary_motif_pending SET due=? WHERE scope=? AND image=? AND ticket=?",
            arrayOf(System.currentTimeMillis()+30*60*1000L,scope,id,ticket));seeded}
    }

    /** A later exact owner-corrected taxonomy proposal can inherit the
     * independent ordinary visual recurrence which supported its source,
     * without implying that the visual pattern already localized that label
     * or discovered its canonical family. No manual annotation is required
     * for the recurrence itself. */
    fun taxonomyContext(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,sha:String,expected:String,signal:CancellationSignal):JSONObject?{
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_ordinary_motif_support'",null).use{it.moveToFirst()})return null
        val scope=scope(ref);val name=NexusK07Wikidata.normalized(expected)
        return db.rawQuery("""SELECT s.id,r.image FROM nx_ordinary_motif_support s JOIN $TABLE r ON r.scope=s.scope AND r.image=s.image
            JOIN nx_ordinary_motif m ON m.scope=s.scope AND m.id=s.id WHERE s.scope=? AND r.sha=? AND s.matched=1 AND m.held IS NOT NULL ORDER BY s.id""",
            arrayOf(scope,sha),signal).use{r->
            while(r.moveToNext()){
                signal.throwIfCanceled()
                val m=motif(db,scope,r.getString(0))?:continue
                val source=load(db,scope,r.getInt(1))?:continue
                if(!current(db,ref,source)||!current(db,ref,m,true))continue
                val topics=cachedTopics(db,scope,m.id)?:continue
                val label=rows(topics).singleOrNull{NexusK07Wikidata.normalized(it.getString("topic"))==name}?:continue
                return@use JSONObject().put("schema","nexus.k07-ordinary-source-topic-context/1").put("motif",m.id)
                    .put("source",source.pin).put("fit",m.model.getJSONArray("fit")).put("fitRows",m.model.getJSONArray("fitRows"))
                    .put("heldSource",m.heldPin).put("heldLocalMatch",m.heldMatch).put("topicAssociation",label)
                    .put("familyAttributionEstablished",false).put("semanticLabelEstablished",false)
                    .put("independentlyCalibrated",false).put("canonicalWrite",false)
            };null
        }
    }

    /** Ordinary, unsigned whole-source topics are consultable in existing
     * living K07 Q&A without becoming (or replacing) signed canonical facts.
     * The owner does not have to create a regional annotation to discover
     * these hypotheses. Exact-name queries use the incremental topic index. */
    fun exactQuestions(c:Context,text:String,signal:CancellationSignal):List<NexusKnowledgeQuestionSearch.Fact> = LocalDatabase(c).use{local->
        val db=local.readableDatabase
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_ordinary_motif_topic_index'",null).use{it.moveToFirst()})return@use emptyList()
        val ref=(NexusCoreRecognitionNative(c).selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return@use emptyList()
        val scope=scope(ref);val name=NexusK07Wikidata.normalized(text)
        val out=mutableListOf<NexusKnowledgeQuestionSearch.Fact>()
        db.rawQuery("""SELECT i.id FROM nx_ordinary_motif_topic_index i JOIN nx_ordinary_motif_topics t ON t.scope=i.scope AND t.id=i.id
            WHERE i.scope=? AND i.topic=? AND t.accepted=t.epoch ORDER BY i.id""",arrayOf(scope,name),signal).use{r->
            while(r.moveToNext()){
                signal.throwIfCanceled()
                val m=motif(db,scope,r.getString(0))?:continue
                if(!current(db,ref,m,true)||permittedMotifs(c,listOf(m),signal).isEmpty())continue
                val topics=cachedTopics(db,scope,m.id)?:continue
                for(topic in rows(topics).filter{NexusK07Wikidata.normalized(it.getString("topic"))==name}){
                    val label=topic.getString("topic")
                    val detail="$label · ordinary local pattern, source-topic association only; study tagged matches "+
                        topic.getLong("studyTopicMatches")+"/"+topic.getLong("studyTaggedMatches")+
                        ", compared other tagged works "+topic.getLong("studyTopicOther")+"/"+topic.getLong("studyTaggedOther")+
                        "; held tagged matches "+topic.getLong("heldTopicMatches")+"/"+topic.getLong("heldTaggedMatches")+
                        ", held comparison "+topic.getLong("heldTopicOther")+"/"+topic.getLong("heldTaggedOther")+
                        ". No local label, identity or canonical family established."
                    out.add(NexusKnowledgeQuestionSearch.Fact("Unaccepted ordinary Library concept association",detail,m.id,"/ordinaryVisualMotifs/associatedPublicationTopics"))
                }
            }
        }
        require(NexusCoreRecognitionNative(c).selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref))
        out
    }

    private fun hashBands(hash:String)=List(5){part->part to (hash.length.toString()+":"+hash.substring(hash.length*part/5,hash.length*(part+1)/5))}
    private fun nearHash(a:String,z:String)=a.length==z.length&&a.indices.sumOf{i->Integer.bitCount(a[i].digitToInt(16) xor z[i].digitToInt(16))}<=4

    /** Fitted statistics are acquired in the background only when a
     * dependency changes. Foreground retrieval reads the compact result
     * and indexed alias constraints; no owner-labelled population scan. */
    private data class IdentityFit(val result:JSONObject,val statistics:JSONObject,val hashes:Set<String>,val openContextComplete:Boolean)
    private fun observationContexts(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,source:Source):List<NexusE08OpenObservationContext.State>{
        val scope=scope(ref)
        val old=db.rawQuery("SELECT contexts FROM nx_ordinary_open_observation_source WHERE scope=? AND image=? AND proof=?",
            arrayOf(scope,source.image.toString(),source.proof)).use{r->if(r.moveToFirst())r.getString(0)else null}
        if(old!=null)return rows(JSONArray(old)).map{NexusE08OpenObservationContext.State.read(it)}
        val evidence=db.rawQuery("SELECT evidence FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND proof=? AND edition=? AND authority=?",
            arrayOf(source.image.toString(),source.revision,source.proof,ref.edition,ref.authority.toString())).use{r->if(r.moveToFirst())JSONObject(r.getString(0))else null}
            ?:return emptyList()
        if(p.digest(evidence)!=source.proof||evidence.optJSONObject("original")?.optString("sha256")!=source.sha)return emptyList()
        val contexts=NexusE08OpenObservationContext.states(evidence)
        db.execSQL("INSERT OR REPLACE INTO nx_ordinary_open_observation_source(scope,image,proof,contexts) VALUES(?,?,?,?)",
            arrayOf(scope,source.image,source.proof,JSONArray(contexts.map{it.wire()}).toString()))
        return contexts
    }

    private fun identityStatistics(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,m:Motif,protected:Set<String>,
                                   native:NativePackage,revision:String,signal:CancellationSignal):IdentityFit{
        data class Counts(var hit:Long=0,var other:Long=0)
        data class ClassCounts(val study:Counts=Counts(),val hold:Counts=Counts())
        val classes=linkedMapOf<String,ClassCounts>();val topics=linkedMapOf<String,ClassCounts>()
        val attributes=NexusOrdinaryAttributeContrast()
        val attributeNear=hashMapOf<Pair<Int,String>,MutableSet<String>>()
        data class OpenContrast(val state:NexusE08OpenObservationContext.State,val target:String,
                                val total:ClassCounts=ClassCounts(),val unresolved:ClassCounts=ClassCounts())
        val open=linkedMapOf<String,OpenContrast>();val contextNear=hashMapOf<Pair<Int,String>,MutableSet<String>>()
        val ownerNear=hashMapOf<Pair<Int,String>,MutableSet<String>>();val topicNear=hashMapOf<Pair<Int,String>,MutableSet<String>>();val aliases=hashSetOf<String>()
        val study=Counts();val hold=Counts();val topicStudy=Counts();val topicHold=Counts()
        fun recurrent(hash:String,near:Map<Pair<Int,String>,Set<String>>)=hash.isNotEmpty()&&hashBands(hash).any{b->near[b]?.any{prior->nearHash(hash,prior)}==true}
        fun remember(hash:String,near:MutableMap<Pair<Int,String>,MutableSet<String>>){if(hash.isNotEmpty())for(b in hashBands(hash))near.getOrPut(b){hashSetOf()}.add(hash)}
        fun add(row:ClassCounts,held:Boolean,hit:Boolean){val count=if(held)row.hold else row.study;if(hit)count.hit++else count.other++}
        fun addTotal(row:Counts,hit:Boolean){if(hit)row.hit++else row.other++}
        val scope=scope(ref)
        val sql="""SELECT s.image,s.matched,n.character_id,n.series_code FROM nx_ordinary_motif_support s
            JOIN $TABLE r ON r.scope=s.scope AND r.image=s.image
            LEFT JOIN fusion_native_series_membership n ON n.image_id=s.image AND n.source_sha=r.sha
                AND n.source_revision=r.revision AND n.proof=r.proof AND n.owner_confirmed=1
                AND NOT EXISTS(SELECT 1 FROM fusion_native_series_membership x WHERE x.image_id=s.image AND x.subject_index<>n.subject_index)
                AND NOT EXISTS(SELECT 1 FROM fusion_image_subjects x WHERE x.image_id=s.image AND
                    (x.subject_index<>n.subject_index OR x.status NOT IN ('resolved','corrected','identified-inferred')))
            WHERE s.scope=? AND s.id=? ORDER BY CASE s.partition WHEN 'study' THEN 0 ELSE 1 END,s.image"""
        db.rawQuery(sql,arrayOf(scope,m.id),signal).use{r->while(r.moveToNext()){
            signal.throwIfCanceled()
            val source=load(db,scope,r.getInt(0))?:continue
            val hash=source.pin.optString("perceptualHash")
            // Preserve a conservative negative alias for every support,
            // even those not admitted to either statistical population.
            if(hash.isNotEmpty())aliases.add(hash)
            if(source.sha in protected||!current(db,ref,source))continue
            val identity=r.getString(2);val series=r.getString(3)
            val labels=db.rawQuery("SELECT topic FROM nx_ordinary_motif_source_topic WHERE scope=? AND image=?",arrayOf(scope,source.image.toString()),signal).use{q->buildList{while(q.moveToNext())add(q.getString(0))}}
            val owner=identity!=null&&series!=null&&identity.matches(Regex("CH[0-9]+(?:-[0-9]+)?"))&&series.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))
            val held=source.partition=="held";val hit=r.getInt(1)!=0
            // Do not admit unrelated missing tags or ungrounded family
            // observations as negatives. Preserve each current signed
            // observation state, separated by taxonomy/calibration scope.
            if(!recurrent(hash,contextNear)){
                val states=observationContexts(db,ref,source)
                if(states.isNotEmpty()){
                    remember(hash,contextNear)
                    for(state in states)for(target in NexusE08OpenObservationContext.targets(state)){
                        val key=state.key(target)
                        val contrast=open.getOrPut(key){OpenContrast(state,target)}
                        add(contrast.total,held,hit)
                        if(state.state==target)add(contrast.unresolved,held,hit)
                    }
                }
            }
            // Explicit ordinary whole-view review rows give actual
            // positive and negative contrasts. No publisher topic, prior
            // prediction, missing tag or automatic character label is used
            // as semantic ground truth.
            if(!recurrent(hash,attributeNear)&&m.heldPin?.let{disjoint(source.pin,it)}==true&&
                rows(m.model.getJSONArray("fit")).all{disjoint(source.pin,it)}){
                val reviews=db.rawQuery("""SELECT term,scope,positive FROM fusion_e08_concept_review
                    WHERE edition=? AND authority=? AND source_sha=? AND proof=? AND scope IN ('subject','image')""",
                    arrayOf(ref.edition,ref.authority.toString(),source.sha,source.proof),signal).use{review->
                    buildList{while(review.moveToNext())add(Triple(review.getString(0),review.getString(1),review.getInt(2)==1))}
                }
                if(reviews.isNotEmpty()){
                    val evidence=db.rawQuery("""SELECT evidence FROM fusion_native_recognition_evidence
                        WHERE image_id=? AND source_revision=? AND edition=? AND authority=? AND proof=?""",
                        arrayOf(source.image.toString(),source.revision,ref.edition,ref.authority.toString(),source.proof),signal).use{q->
                        if(q.moveToFirst())JSONObject(q.getString(0))else null
                    }
                    if(evidence!=null&&p.digest(evidence)==source.proof&&evidence.optJSONObject("original")?.optString("sha256")==source.sha){
                        remember(hash,attributeNear)
                        attributes.add(evidence,identity?.takeIf{owner}?.substringBefore('-'),held,hit,reviews)
                    }
                }
            }
            if(!owner&&labels.isEmpty())continue
            if(owner&&!recurrent(hash,ownerNear)){
                remember(hash,ownerNear)
                // Forms of a Character are not competing people.
                add(classes.getOrPut(identity!!.substringBefore('-')){ClassCounts()},held,hit)
                addTotal(if(held)hold else study,hit)
            }
            if(labels.isNotEmpty()&&!recurrent(hash,topicNear)){
                remember(hash,topicNear);addTotal(if(held)topicHold else topicStudy,hit)
                for(topic in labels)add(topics.getOrPut(topic){ClassCounts()},held,hit)
            }
        }}
        fun wire(row:ClassCounts)=JSONObject().put("studyMatch",row.study.hit).put("studyOther",row.study.other)
            .put("heldMatch",row.hold.hit).put("heldOther",row.hold.other)
        fun confusion(pos:Counts,total:Counts)=JSONObject().put("trueMatches",pos.hit).put("missedIdentity",pos.other)
            .put("competingMatches",total.hit-pos.hit).put("competingMisses",total.other-pos.other)
        val ownerResults=classes.mapNotNull{(identity,row)->
            val a=row.study;val z=row.hold
            val positives=a.hit+a.other;val competitors=study.hit+study.other-positives
            val heldPos=z.hit+z.other;val heldOther=hold.hit+hold.other-heldPos
            if(a.hit<2||competitors<2||z.hit<1||heldOther<1||heldPos<1)return@mapNotNull null
            val tpr=(a.hit+0.5)/(positives+1.0);val fpr=(study.hit-a.hit+0.5)/(competitors+1.0)
            val likelihood=kotlin.math.ln(tpr/fpr)
            val heldDiscrimination=z.hit.toDouble()/heldPos-(hold.hit-z.hit).toDouble()/heldOther
            if(!likelihood.isFinite()||likelihood<=0||heldDiscrimination<=0)return@mapNotNull null
            JSONObject().put("identity",identity).put("motif",m.id).put("studyLogLikelihoodRatio",likelihood)
                .put("study",confusion(a,study)).put("held",confusion(z,hold)).put("heldDiscrimination",heldDiscrimination)
                .put("basis","owner-confirmed-single-identity-contrast").put("heldUsedByFit",false)
                .put("confidenceCalibrated",false).put("canonicalWrite",false)
        }.sortedByDescending{it.getDouble("studyLogLikelihoodRatio")}
        val totals=wire(ClassCounts(topicStudy,topicHold))
        val weak=request(native,revision,"ordinaryMotifTopics",JSONObject().put("totals",totals)
            .put("topics",JSONArray(topics.map{(name,row)->wire(row).put("topic",name)})))
        require(weak.get("heldUsedByFit")==false&&weak.get("canonicalWrite")==false)
        val weakResults=rows(weak.getJSONArray("topics")).map{topic->JSONObject().put("alias",topic.getString("topic")).put("motif",m.id)
            .put("studyLogLikelihoodRatio",topic.getDouble("studySmoothedLogLift")).put("basis","held-publication-topic-contrast")
            .put("association",topic).put("heldUsedByFit",false).put("confidenceCalibrated",false).put("canonicalWrite",false)}
        val openCounts=JSONArray(open.map{(key,value)->value.state.wire().put("context",key).put("state",value.target)
            .put("sameScopeExplicitKnownControl",true).put("totals",wire(value.total)).put("unresolved",wire(value.unresolved))})
        val openContexts=try{
            val openResult=request(native,revision,"ordinaryMotifOpenContext",JSONObject().put("contexts",openCounts))
            require(openResult.getString("schema")=="asterion.e08-ordinary-open-observation-contrast/1"&&
                !openResult.getBoolean("canonicalWrite")&&!openResult.getBoolean("heldUsedByFit")&&!openResult.getBoolean("semanticNoveltyEstablished"))
            openResult.getJSONArray("contexts")
        }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();null}
        val (attributeResults,attributeStatistics)=attributes.fit(m.id)
        val sufficient=JSONObject().put("schema","nexus.e08-ordinary-identity-sufficient-statistics/1")
            .put("attributeContrasts",attributeStatistics)
            .put("ownerPopulation",wire(ClassCounts(study,hold))).put("publicationPopulation",totals)
            .put("ownerClasses",JSONArray(classes.map{(id,row)->wire(row).put("identity",id)}))
            .put("publicationTopics",JSONArray(topics.map{(name,row)->wire(row).put("topic",name)})).put("openObservationContexts",openCounts)
        val candidates=JSONObject().put("schema","nexus.e08-ordinary-identity-statistics/1")
            .put("ownerCandidates",JSONArray(ownerResults)).put("publicationCandidates",JSONArray(weakResults))
            .put("attributeCandidates",attributeResults)
            .apply{if(openContexts!=null)put("openObservationContexts",openContexts)}
        return IdentityFit(candidates,sufficient,aliases,openContexts!=null)
    }
    private fun identitySlice(c:Context,db:SQLiteDatabase,engine:NexusCoreRecognitionNative,ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):Boolean{
        val scope=scope(ref)
        val protected=try{rights(c,signal).also{syncRights(db,it)}}
            catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();return false}
        val seeded=identitySeed(db,scope)
        val pending=db.rawQuery("""SELECT t.id,t.epoch FROM nx_ordinary_identity_model t JOIN nx_ordinary_motif m ON m.scope=t.scope AND m.id=t.id
            WHERE t.scope=? AND (t.epoch<>t.accepted OR t.open_context_version<2) AND t.due<=? AND m.held IS NOT NULL ORDER BY t.due,t.id LIMIT 1""",
            arrayOf(scope,System.currentTimeMillis().toString())).use{r->if(r.moveToFirst())r.getString(0) to r.getLong(1)else null}?:return seeded
        val (id,epoch)=pending;val m=motif(db,scope,id)?:return seeded
        fun check(){
            signal.throwIfCanceled()
            require(engine.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref)&&current(db,ref,m,true)&&permittedMotifs(c,listOf(m),signal).isNotEmpty()&&
                db.rawQuery("SELECT 1 FROM nx_ordinary_identity_model WHERE scope=? AND id=? AND epoch=?",arrayOf(scope,id,epoch.toString())).use{it.moveToFirst()})
        }
        try{
            check()
            val fit=NexusPhoneBudget.exclusive(c,signal){engine.ordinaryMotifSession(ref,signal,::check){native,revision,_->identityStatistics(db,ref,m,protected,native,revision,signal)}}
            val finalRights=rights(c,signal);syncRights(db,finalRights)
            require(finalRights==protected);check()
            db.beginTransactionNonExclusive();try{
                check()
                db.execSQL("DELETE FROM nx_ordinary_identity_alias WHERE scope=? AND id=?",arrayOf(scope,id))
                for(hash in fit.hashes)for((band,bucket) in hashBands(hash))db.execSQL("INSERT OR IGNORE INTO nx_ordinary_identity_alias VALUES(?,?,?,?,?)",arrayOf(scope,id,band,bucket,hash))
                db.execSQL("UPDATE nx_ordinary_identity_model SET result=?,statistics=?,accepted=?,open_context_version=?,due=? WHERE scope=? AND id=? AND epoch=?",
                    arrayOf(fit.result.toString(),fit.statistics.toString(),epoch,if(fit.openContextComplete)2 else 0,
                        if(fit.openContextComplete)0L else System.currentTimeMillis()+30*60*1000L,scope,id,epoch))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE nx_ordinary_identity_model SET due=? WHERE scope=? AND id=? AND epoch=?",
            arrayOf(System.currentTimeMillis()+30*60*1000L,scope,id,epoch));return seeded}
    }
    /** Reject any overlap rather than trying to subtract the query from a
     * fitted model after seeing it. All support aliases have indexed exact
     * keys; a <=4-bit perceptual alias must share at least one of five
     * indexed disjoint partitions. No complete source/population scan. */
    private fun independentQuery(db:SQLiteDatabase,scope:String,id:String,pin:JSONObject,signal:CancellationSignal):Boolean{
        val args=arrayOf(scope,id)
        for((column,key) in listOf("group_key" to "group","raster" to "raster","location" to "location","feature_digest" to "projectionDigest")){
            if(db.rawQuery("SELECT 1 FROM nx_ordinary_motif_support WHERE scope=? AND id=? AND $column=?",args+pin.getString(key),signal).use{it.moveToFirst()})return false
        }
        if(db.rawQuery("""SELECT 1 FROM $TABLE r JOIN nx_ordinary_motif_support s ON s.scope=r.scope AND s.image=r.image
            WHERE r.scope=? AND s.id=? AND r.sha=?""",args+pin.getString("source"),signal).use{it.moveToFirst()})return false
        val hash=pin.optString("perceptualHash");if(hash.isEmpty())return true
        for((band,bucket) in hashBands(hash)){
            if(db.rawQuery("SELECT hash FROM nx_ordinary_identity_alias WHERE scope=? AND id=? AND band=? AND bucket=?",
                    args+arrayOf(band.toString(),bucket),signal).use{r->while(r.moveToNext()){signal.throwIfCanceled();if(nearHash(hash,r.getString(0)))return@use true};false})return false
        }
        return true
    }
    private fun identityVotes(db:SQLiteDatabase,scope:String,id:String,pin:JSONObject,signal:CancellationSignal):List<JSONObject>{
        if(!identityInstalled(db))return emptyList()
        val retained=db.rawQuery("SELECT epoch,result FROM nx_ordinary_identity_model WHERE scope=? AND id=? AND epoch=accepted AND result IS NOT NULL",arrayOf(scope,id),signal).use{r->
            if(r.moveToFirst())r.getLong(0) to JSONObject(r.getString(1))else null}?:return emptyList()
        if(!independentQuery(db,scope,id,pin,signal)||!identityCurrent(db,scope,id,retained.first))return emptyList()
        val result=retained.second;require(result.getString("schema")=="nexus.e08-ordinary-identity-statistics/1")
        return (rows(result.getJSONArray("ownerCandidates"))+rows(result.getJSONArray("publicationCandidates"))+
            (result.optJSONArray("attributeCandidates")?.let(::rows)?:emptyList()))
            .map{p.copy(it).put("statisticsEpoch",retained.first)}
    }
    private fun currentOpenContexts(db:SQLiteDatabase,scope:String,id:String):Pair<Long,List<JSONObject>>?{
        if(!identityInstalled(db))return null
        return db.rawQuery("SELECT epoch,result FROM nx_ordinary_identity_model WHERE scope=? AND id=? AND epoch=accepted AND result IS NOT NULL",
            arrayOf(scope,id)).use{r->
            if(!r.moveToFirst())null else {
                val result=JSONObject(r.getString(1))
                val values=result.optJSONArray("openObservationContexts")?:return@use null
                r.getLong(0) to rows(values)
            }
        }
    }
    /** Existing autonomous named K07 investigation may retain an anonymous
     * motif's held, same-family uncertainty context; the owner's actual
     * label is still required independently and never inferred here. */
    fun openFamilyContext(c:Context,db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,sha:String,family:String,signal:CancellationSignal):JSONObject?{
        if(!identityInstalled(db))return null
        val protected=rights(c,signal).also{syncRights(db,it)}
        if(sha in protected)return null
        val scope=scope(ref)
        return db.rawQuery("""SELECT s.id,r.image FROM nx_ordinary_motif_support s JOIN $TABLE r ON r.scope=s.scope AND r.image=s.image
            JOIN nx_ordinary_motif m ON m.scope=s.scope AND m.id=s.id WHERE s.scope=? AND r.sha=? AND s.matched=1 AND m.held IS NOT NULL ORDER BY s.id""",
            arrayOf(scope,sha),signal).use{r->
                while(r.moveToNext()){
                    signal.throwIfCanceled()
                    val m=motif(db,scope,r.getString(0))?:continue;val source=load(db,scope,r.getInt(1))?:continue
                    if(!current(db,ref,source)||!current(db,ref,m,true)||permittedMotifs(c,listOf(m),signal).isEmpty())continue
                    val contexts=currentOpenContexts(db,scope,m.id)?:continue
                    val keys=observationContexts(db,ref,source).filter{it.family==family&&it.kind=="subject-family"&&it.state=="visible-applicable-deferred-review"}
                        .map{it.key(it.state)}.toSet()
                    val hit=contexts.second.firstOrNull{it.optString("context") in keys}?:continue
                    return@use JSONObject().put("schema","nexus.k07-ordinary-unresolved-family-context/1").put("motif",m.id)
                        .put("source",source.pin).put("proof",source.proof).put("statisticsEpoch",contexts.first)
                        .put("contrast",hit).put("localLabelEstablished",false).put("semanticNoveltyEstablished",false)
                        .put("sourceAlreadyStudied",true).put("canonicalWrite",false)
                };null
            }
    }
    private fun identityCurrent(db:SQLiteDatabase,scope:String,id:String,epoch:Long)=db.rawQuery(
        "SELECT 1 FROM nx_ordinary_identity_model WHERE scope=? AND id=? AND epoch=? AND accepted=epoch AND result IS NOT NULL",
        arrayOf(scope,id,epoch.toString())).use{it.moveToFirst()}

    /** Ordinary native E08 can consult learned local visual vocabulary
     * during its existing feature projection; no model-specific original
     * transfer or additional decode. Results remain unlabelled region cues. */
    fun suggest(c:Context,native:NativePackage,revision:String,ref:CoreOwnerArtworkAnalysis.Ref,sha:String,bytes:Long,
                rasterWitness:JSONObject?,projection:JSONObject,signal:CancellationSignal,recognitionContext:JSONObject?=null):JSONObject?=LocalDatabase(c).use{local->
        val db=local.readableDatabase;if(!exists(db)||!validProjection(projection))return@use null
        val scope=scope(ref);val group=StandaloneRuntime.e08ReviewSourceFamily(sha)
        val rs=raster(rasterWitness,sha)?:return@use null
        val src=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)?.takeIf{it.bytes==bytes}?:return@use null
        val originalLocation=StandaloneRuntime.nexusRatingSource(src.imageId)?:return@use null
        if(!StandaloneRuntime.e08SemanticOriginalCurrent(src)||!permitted(c,sha,signal))return@use null
        val pin=sourcePin(sha,group,rs,location(originalLocation),projection,"query",perceptual(db,src.imageId,sha))
        val selectionRights=if(identityInstalled(db))try{rights(c,signal).also{syncRights(local.writableDatabase,it)}}
            catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();null}else null
        // Native query observation is optional evidence, not a condition for
        // filing. Avoid a fixed first-32 terminal shortlist: carry each
        // indexed population page through the actual native comparison and
        // keep only the strongest observation per local region and retrieval
        // basis/label. Core retains full authority over the canonical result.
        val strongestByRegion=linkedMapOf<Int,JSONObject>()
        val strongestByLabel=linkedMapOf<Pair<String,String>,JSONObject>()
        val queryKeys=recognitionContext?.let(NexusE08OpenObservationContext::queryKeys).orEmpty()
        val subjectRegions=recognitionContext?.let(com.ailm.android.runtime.CoreE08ReviewPriority::subjectRegionMap).orEmpty()
        var compared=0L
        var queryHold:String?=null
        val runtime=Runtime.getRuntime()
        val retentionGrant=(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())).coerceAtLeast(0L)/8L
        var retainedBytes=0L
        fun retainExtent(value:JSONObject,previous:JSONObject?){
            fun size(row:JSONObject)=Math.addExact(Math.multiplyExact(p.utf8(row.toString()).size.toLong(),4L),1024L)
            val delta=size(value)-(previous?.let(::size)?:0L)
            val next=Math.addExact(retainedBytes,delta)
            val liveHeadroom=(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())).coerceAtLeast(0L)/4L
            if(next>retentionGrant||delta>liveHeadroom)throw QueryWorkspaceHold()
            retainedBytes=next
        }
        fun queryCurrent()=StandaloneRuntime.e08SemanticOriginalCurrent(src)&&
            StandaloneRuntime.e08ReviewSourceFamily(sha)==group&&
            originalLocation.matchesRevision(StandaloneRuntime.nexusRatingSource(src.imageId))&&
            perceptual(db,src.imageId,sha)==pin.optString("perceptualHash").takeIf(String::isNotEmpty)
        try{
            for(page in queriedMotifPages(db,scope,bands(projection),signal)){
                signal.throwIfCanceled()
                if(!queryCurrent())return@use null
                val candidates=page.mapNotNull{motif(db,scope,it)}.filter{m->
                    m.heldPin?.let{disjoint(pin,it)}==true&&current(db,ref,m,true)
                }
                val batch=permittedMotifs(c,candidates,signal)
                if(batch.isEmpty())continue
                require(permitted(c,sha,signal))
                val observed=observe(native,revision,p.copy(pin).put("projection",projection),"query",batch)
                compared=Math.addExact(compared,observed.compared.size.toLong())
                for(hit in observed.hits){
                    val m=batch.single{it.id==hit.getString("id")}
                    if(!current(db,ref,m,true))continue
                    val row=p.copy(hit).put("heldSource",m.heldPin!!.getString("source"))
                        .put("heldTransferObserved",true).put("semanticLabelEstablished",false)
                    val region=hit.getInt("region")
                    val prior=strongestByRegion[region]
                    val retain=prior==null||row.getDouble("margin")>prior.getDouble("margin")
                    try{
                        if(selectionRights!=null){
                            for(vote in identityVotes(db,scope,m.id,pin,signal)){
                                val basis=vote.getString("basis")
                                val label=when(basis){
                                    "owner-confirmed-single-identity-contrast"->vote.optString("identity")
                                    "owner-reviewed-attribute-contrast"->vote.optString("taxonomyNamespace")+":"+vote.optString("taxonomyRevision")+":"+vote.optString("scope")+":"+vote.optString("term")
                                    else->vote.optString("alias")
                                }
                                if(label.isBlank())continue
                                val subject=if(basis=="owner-reviewed-attribute-contrast"&&vote.optString("scope")=="subject")
                                    subjectRegions[region]?:continue else null
                                val key=basis to if(subject==null)label else "$label:subject:$subject"
                                if(basis=="owner-reviewed-attribute-contrast"){
                                    vote.put("matchedRegion",region)
                                    subject?.let{vote.put("subjectIndex",it)}
                                }
                                val previous=strongestByLabel[key]
                                if(previous==null||vote.getDouble("studyLogLikelihoodRatio")>previous.getDouble("studyLogLikelihoodRatio")){
                                    retainExtent(vote,previous);strongestByLabel[key]=vote
                                }
                            }
                            if(retain&&queryKeys.isNotEmpty()&&independentQuery(db,scope,m.id,pin,signal)){
                                currentOpenContexts(db,scope,m.id)?.let{(epoch,contexts)->
                                    val matches=contexts.filter{it.optString("context") in queryKeys}
                                    if(matches.isNotEmpty())row.put("openObservationContexts",JSONArray(matches)).put("openContextEpoch",epoch)
                                }
                            }
                        }
                        if(retain)cachedTopics(db,scope,m.id)?.takeIf{it.length()>0}?.let{row.put("associatedPublicationTopics",it)}
                    }catch(cancel:OperationCanceledException){throw cancel}
                    catch(hold:QueryWorkspaceHold){throw hold}
                    catch(_:Exception){signal.throwIfCanceled()}
                    if(retain){retainExtent(row,prior);strongestByRegion[region]=row}
                }
            }
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(failure:Exception){
            signal.throwIfCanceled()
            // An actual denied native/SQLite/resource operation leaves the
            // accumulated provisional evidence incomplete. Never turn this
            // into a negative identity assertion or fail a valid Core result.
            queryHold=failure.javaClass.simpleName
        }
        if(!queryCurrent())return@use null
        val strongest=strongestByRegion.values.filter{row->
            motif(db,scope,row.getString("id"))?.let{m->
                m.heldPin?.optString("source")==row.optString("heldSource")&&
                current(db,ref,m,true)&&permittedMotifs(c,listOf(m),signal).isNotEmpty()
            }==true
        }.sortedBy{it.getInt("region")}
        if(strongest.isEmpty()||!permitted(c,sha,signal))return@use null
        val retrievedVotes=strongestByLabel.values.toMutableList()
        fun clearContexts(){for(row in strongest){row.remove("openObservationContexts");row.remove("openContextEpoch")}}
        // Revalidate current statistical authority and the independent held
        // source of every retained cue, including those whose model was
        // displaced by a stronger region-level observation.
        try{
            val finalRights=rights(c,signal)
            if(identityInstalled(db))syncRights(local.writableDatabase,finalRights)
            if(finalRights!=selectionRights){retrievedVotes.clear();clearContexts()}
            else{
                retrievedVotes.removeAll{vote->
                    val id=vote.getString("motif")
                    !identityCurrent(db,scope,id,vote.getLong("statisticsEpoch"))||
                        motif(db,scope,id)?.let{m->!current(db,ref,m,true)||motifRoots(m).any{it in finalRights}}!=false
                }
                for(row in strongest.filter{it.has("openObservationContexts")})if(!identityCurrent(db,scope,row.getString("id"),row.getLong("openContextEpoch"))){
                    row.remove("openObservationContexts");row.remove("openContextEpoch")
                }
            }
            if(sha in finalRights||strongest.any{row->motif(db,scope,row.getString("id"))?.let{motifRoots(it).any{root->root in finalRights}}!=false})
                return@use null
            for(row in strongest){
                row.remove("associatedPublicationTopics")
                cachedTopics(db,scope,row.getString("id"))?.takeIf{it.length()>0}?.let{row.put("associatedPublicationTopics",it)}
            }
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();return@use null}
        if(!queryCurrent())return@use null
        JSONObject().put("schema","nexus.core-ordinary-motif-evidence/1").put("source",sha).put("bytes",bytes)
            .put("producer",ref.edition).put("observations",JSONArray(strongest)).put("identityRetrievalVotes",JSONArray(retrievedVotes))
            .put("nativeComparisonsObserved",compared).put("localityQueryHold",queryHold?:JSONObject.NULL)
            .put("retrievalComplete",false)
            .put("provisionalOnly",true).put("semanticLabelEstablished",false).put("independentlyCalibrated",false)
            .put("subjectIdentityEstablished",false).put("canonicalWrite",false).put("automaticFilingAuthority",false)
    }
}
