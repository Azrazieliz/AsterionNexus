package com.ailm.android.runtime

import android.os.CancellationSignal
import org.json.JSONObject

/** Incremental demand projection over authoritative Core identity membership.
 * A Character demand is not itself a recognition or admission. */
class NexusCharacterNeeds(private val store:LocalDatabase){
    data class Need(val series:String,val character:String,val event:Long,val namespace:String?)
    data class Source(val image:Int,val series:String,val character:String,val seriesName:String,
                      val name:String,val sha:String,val proof:String,val uri:String,val size:Long,
                      val modified:Long,val account:String?,val path:String?,val fileId:String?,val md5:String?,
                      val fingerprint:String,val width:Int,val height:Int,val confirmed:Boolean)
    fun install(){
        val db=store.writableDatabase
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nexus_character_downstream_witness'",null).use{it.moveToFirst()}){ensureWitnessQueue();ensureAlternativeDependencies();return}
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_character_need(sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                series TEXT NOT NULL,character TEXT NOT NULL,UNIQUE(series,character))""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_character_knowledge_task(series TEXT NOT NULL,character TEXT NOT NULL,
                namespace TEXT,state TEXT NOT NULL DEFAULT 'pending',next_attempt INTEGER NOT NULL DEFAULT 0,
                evidence TEXT NOT NULL DEFAULT '',detail TEXT NOT NULL DEFAULT '',PRIMARY KEY(series,character))""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_character_need_frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),
                series TEXT NOT NULL,character TEXT NOT NULL,complete INTEGER NOT NULL)""")
            db.execSQL("INSERT OR IGNORE INTO nexus_character_need_frontier VALUES(1,'','',0)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nexus_character_task_due ON nexus_character_knowledge_task(next_attempt,state)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_character_downstream_witness(namespace TEXT NOT NULL,revision TEXT NOT NULL,
                knowledge_sha TEXT NOT NULL,original_sha TEXT NOT NULL,receipt_sha TEXT NOT NULL,owner_confirmed INTEGER NOT NULL,
                PRIMARY KEY(namespace,revision,original_sha,receipt_sha))""")
            for(event in listOf("INSERT","UPDATE","DELETE")){
                val membership=buildString{
                    if(event!="INSERT")append("INSERT OR REPLACE INTO nexus_character_need(series,character) VALUES(OLD.series_code,OLD.character_id);")
                    if(event!="DELETE")append("INSERT OR REPLACE INTO nexus_character_need(series,character) VALUES(NEW.series_code,NEW.character_id);")
                }
                val reset=buildString{
                    if(event!="INSERT")append("UPDATE nexus_character_knowledge_task SET next_attempt=0 WHERE series=OLD.series_code AND character=OLD.character_id;")
                    if(event!="DELETE")append("UPDATE nexus_character_knowledge_task SET next_attempt=0 WHERE series=NEW.series_code AND character=NEW.character_id;")
                }
                db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_character_need_membership_$event AFTER $event ON fusion_native_series_membership BEGIN $membership $reset END")
                for(table in listOf("fusion_image_fingerprints","fusion_image_subjects","nexus_artwork_catalog_bindings")){
                    val ref=if(event=="DELETE")"OLD" else "NEW"
                    db.execSQL("""CREATE TRIGGER IF NOT EXISTS nexus_character_need_${table}_$event AFTER $event ON $table
                        BEGIN INSERT OR REPLACE INTO nexus_character_need(series,character)
                        SELECT series_code,character_id FROM fusion_native_series_membership WHERE image_id=$ref.image_id; END""")
                }
            }
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nexus_character_need_original
                AFTER UPDATE OF active,uri,size_bytes,modified_at_ms,last_modified_ms ON images
                WHEN OLD.active IS NOT NEW.active OR OLD.uri IS NOT NEW.uri OR OLD.size_bytes IS NOT NEW.size_bytes OR
                     OLD.modified_at_ms IS NOT NEW.modified_at_ms OR OLD.last_modified_ms IS NOT NEW.last_modified_ms
                BEGIN INSERT OR REPLACE INTO nexus_character_need(series,character)
                SELECT series_code,character_id FROM fusion_native_series_membership WHERE image_id=NEW.image_id; END""")
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        ensureWitnessQueue()
        ensureAlternativeDependencies()
    }

    /** Independent negative controls may arrive under a different Character's
     * identity. Wake only study tasks that can use those same-series controls;
     * their private candidate checkpoints remain intact. The installation is
     * an incremental schema migration, not a Gallery reanalysis. */
    private fun ensureAlternativeDependencies(){
        val db=store.writableDatabase
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='trigger' AND name='nx_chr_control_INSERT'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_chr_control_wait ON nexus_character_knowledge_task(series,state,character)")
            // Old releases discharged an exhausted negative search as an
            // ordinary existing file. Reconsider them once under the actual
            // source/Knowledge checks; future work is event-keyed.
            db.execSQL("""INSERT OR IGNORE INTO nexus_character_need(series,character)
                SELECT series,character FROM nexus_character_knowledge_task
                WHERE state='existing' AND namespace IS NOT NULL""")
            for(event in listOf("INSERT","UPDATE")){
                val changed=if(event=="INSERT")"" else " AND (OLD.owner_confirmed<>NEW.owner_confirmed OR OLD.source_sha<>NEW.source_sha OR OLD.proof<>NEW.proof OR OLD.character_id<>NEW.character_id OR OLD.series_code<>NEW.series_code)"
                // Compare exact canonical Character families, including forms.
                val family="CASE WHEN instr(character,'-')>0 THEN substr(character,1,instr(character,'-')-1) ELSE character END"
                val incoming="CASE WHEN instr(NEW.character_id,'-')>0 THEN substr(NEW.character_id,1,instr(NEW.character_id,'-')-1) ELSE NEW.character_id END"
                val affected="series=NEW.series_code AND state IN ('waiting-alternative-evidence','study-searching') AND $family<>$incoming"
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_chr_control_$event AFTER $event ON fusion_native_series_membership
                    WHEN NEW.owner_confirmed=1$changed BEGIN
                    DELETE FROM nexus_character_need WHERE (series,character) IN(SELECT series,character FROM nexus_character_knowledge_task WHERE $affected);
                    INSERT INTO nexus_character_need(series,character) SELECT series,character FROM nexus_character_knowledge_task WHERE $affected;
                    UPDATE nexus_character_knowledge_task SET next_attempt=0 WHERE $affected; END""")
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Actual recognition completions are independent of how many new
     * teaching views the Character worker needs. A separate image-keyed
     * frontier preserves every changed receipt and reviews old source
     * metadata once; it never reopens or decodes the original. */
    data class WitnessWork(val sequence:Long,val image:Int)
    data class WitnessPin(val namespace:String,val revision:String,val sha:String)
    private fun ensureWitnessQueue(){
        val db=store.writableDatabase
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nexus_character_witness_dirty'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_character_witness_dirty(sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                image_id INTEGER NOT NULL UNIQUE,retry_after INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_chr_witness_due ON nexus_character_witness_dirty(retry_after,sequence)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_character_witness_frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),
                last_image INTEGER NOT NULL,complete INTEGER NOT NULL)""")
            db.execSQL("INSERT OR IGNORE INTO nexus_character_witness_frontier VALUES(1,0,0)")
            for(table in listOf("fusion_native_recognition_evidence","fusion_native_series_membership","fusion_image_fingerprints",
                "fusion_image_subjects","nexus_artwork_catalog_bindings"))for(event in listOf("INSERT","UPDATE","DELETE")){
                val ref=if(event=="DELETE")"OLD"else "NEW"
                // Explicit UPSERT replacement sequence is needed even under an
                // outer INSERT OR REPLACE/IGNORE trigger conflict policy.
                // DELETE+INSERT are in the same original mutation transaction.
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_chr_witness_${table}_$event AFTER $event ON $table
                    WHEN EXISTS(SELECT 1 FROM fusion_native_series_membership WHERE image_id=$ref.image_id)
                    BEGIN DELETE FROM nexus_character_witness_dirty WHERE image_id=$ref.image_id;
                    INSERT INTO nexus_character_witness_dirty(image_id) VALUES($ref.image_id); END""")
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun bootstrapWitnesses(limit:Int):Boolean{
        val db=store.writableDatabase;db.beginTransactionNonExclusive()
        try{
            val cursor=db.rawQuery("SELECT last_image,complete FROM nexus_character_witness_frontier WHERE slot=1",null).use{q->
                check(q.moveToFirst());q.getInt(0) to (q.getInt(1)!=0)}
            if(cursor.second){db.setTransactionSuccessful();return false}
            val rows=db.rawQuery("""SELECT DISTINCT image_id FROM fusion_native_series_membership
                WHERE image_id>? ORDER BY image_id LIMIT ?""",arrayOf(cursor.first.toString(),limit.toString())).use{q->
                buildList{while(q.moveToNext())add(q.getInt(0))}}
            for(image in rows)db.execSQL("INSERT OR IGNORE INTO nexus_character_witness_dirty(image_id) VALUES(?)",arrayOf(image))
            db.execSQL("UPDATE nexus_character_witness_frontier SET last_image=?,complete=? WHERE slot=1",
                arrayOf(rows.lastOrNull()?:cursor.first,if(rows.size<limit)1 else 0))
            db.setTransactionSuccessful();return rows.isNotEmpty()
        }finally{db.endTransaction()}
    }
    fun nextWitnesses(limit:Int):List<WitnessWork> = store.readableDatabase.rawQuery(
        "SELECT sequence,image_id FROM nexus_character_witness_dirty WHERE retry_after<=? ORDER BY sequence LIMIT ?",arrayOf(System.currentTimeMillis().toString(),limit.toString())).use{q->
        buildList{while(q.moveToNext())add(WitnessWork(q.getLong(0),q.getInt(1)))}}
    fun finishWitness(work:WitnessWork){store.writableDatabase.delete("nexus_character_witness_dirty","sequence=? AND image_id=?",
        arrayOf(work.sequence.toString(),work.image.toString()))}
    fun deferWitness(work:WitnessWork,delay:Long){
        store.writableDatabase.execSQL("UPDATE nexus_character_witness_dirty SET retry_after=? WHERE sequence=? AND image_id=?",
            arrayOf(System.currentTimeMillis()+delay,work.sequence,work.image))
    }
    fun witnessPin(source:Source):WitnessPin?{
        val evidence=store.readableDatabase.rawQuery("SELECT proof,evidence FROM fusion_native_recognition_evidence WHERE image_id=?",
            arrayOf(source.image.toString())).use{q->
            if(!q.moveToFirst()||q.getString(0)!=source.proof)return null
            runCatching{JSONObject(q.getString(1))}.getOrNull()?:return null
        }
        if(evidence.optJSONObject("original")?.optString("sha256")!=source.sha)return null
        val accepted=evidence.optJSONArray("acceptedSeriesSubjects")?:return null
        val match=(0 until accepted.length()).map(accepted::getJSONObject).singleOrNull{
            it.optString("identity")==source.character&&it.optString("seriesCode")==source.series}?:return null
        val subject=evidence.optJSONArray("subjects")?.optJSONObject(match.optInt("subjectIndex",-1))?:return null
        if(subject.optString("identity")!=source.character||subject.optString("status")!="identified-inferred")return null
        val pin=match.optJSONObject("knowledge")?:return null
        val namespace=pin.optString("namespace");val revision=pin.optString("revision");val sha=pin.optString("sha")
        if(!namespace.matches(Regex("[0-9a-fA-F-]{36}"))||revision.isBlank()||!sha.matches(Regex("[0-9a-f]{64}")))return null
        return WitnessPin(namespace,revision,sha)
    }
    /** A signed roster registration is a concrete identity gap candidate,
     * not evidence of its appearance. Existing resolved work stays resolved. */
    fun roster(entries:Collection<Pair<String,String>>,changed:Boolean=false){
        val db=store.writableDatabase;db.beginTransactionNonExclusive()
        try{
            db.compileStatement("""INSERT OR IGNORE INTO nexus_character_need(series,character)
                SELECT ?,? WHERE NOT EXISTS(SELECT 1 FROM nexus_character_knowledge_task WHERE series=? AND character=?
                    AND (namespace IS NOT NULL OR state NOT IN ('awaiting-evidence','waiting-public-source','awaiting-public-authorization','waiting-roster-reference')))""").use{sql->
                for((series,character) in entries){
                    require(series.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))&&character.matches(Regex("CH[0-9]+(?:-[0-9]+)?")))
                    sql.bindString(1,series);sql.bindString(2,character);sql.bindString(3,series);sql.bindString(4,character)
                    if(changed){
                        // A changed signed roster may repair or conflict with
                        // an existing association, not just add a new file.
                        db.delete("nexus_character_need","series=? AND character=?",arrayOf(series,character))
                        db.execSQL("INSERT INTO nexus_character_need(series,character) VALUES(?,?)",arrayOf(series,character))
                        db.execSQL("UPDATE nexus_character_knowledge_task SET next_attempt=0 WHERE series=? AND character=?",arrayOf(series,character))
                    }else sql.executeInsert()
                }
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun request(series:String,character:String){
        val db=store.writableDatabase;db.beginTransactionNonExclusive()
        try{
            db.execSQL("INSERT OR REPLACE INTO nexus_character_need(series,character) VALUES(?,?)",arrayOf(series,character))
            db.execSQL("UPDATE nexus_character_knowledge_task SET next_attempt=0 WHERE series=? AND character=?",arrayOf(series,character))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun witnessCount(namespace:String,revision:String):Int=store.readableDatabase.rawQuery(
        """SELECT count(DISTINCT w.original_sha) FROM nexus_character_downstream_witness w WHERE w.namespace=? AND w.revision=?
         AND EXISTS($sourceSql AND n.source_sha=w.original_sha AND n.proof=w.receipt_sha)""",arrayOf(namespace,revision)).use{r->check(r.moveToFirst());r.getInt(0)}
    fun bindExisting(series:String,character:String,namespace:String){
        val db=store.writableDatabase;db.beginTransactionNonExclusive()
        try{
            db.execSQL("INSERT OR IGNORE INTO nexus_character_knowledge_task(series,character,namespace,state) VALUES(?,?,?,'existing')",
                arrayOf(series,character,namespace))
            db.execSQL("UPDATE nexus_character_knowledge_task SET namespace=? WHERE series=? AND character=? AND namespace IS NULL",
                arrayOf(namespace,series,character))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun status(series:String,character:String):JSONObject=store.readableDatabase.rawQuery(
        "SELECT namespace,state,detail,next_attempt FROM nexus_character_knowledge_task WHERE series=? AND character=?",
        arrayOf(series,character)).use{r->
        JSONObject().put("series",series).put("character",character).put("qualityAccepted",false).apply{
            if(r.moveToFirst()){
                put("namespace",r.getString(0)?:JSONObject.NULL);put("state",r.getString(1))
                put("detail",r.getString(2));put("nextAttempt",r.getLong(3))
            }else put("state","pending-or-unobserved")
        }
    }
    fun discover(limit:Int):Boolean{
        val db=store.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val cursor=db.rawQuery("SELECT series,character,complete FROM nexus_character_need_frontier WHERE slot=1",null).use{
                check(it.moveToFirst());Triple(it.getString(0),it.getString(1),it.getInt(2)!=0)
            }
            if(cursor.third){db.setTransactionSuccessful();return false}
            val subjects=db.rawQuery("""SELECT DISTINCT series_code,character_id FROM fusion_native_series_membership
                WHERE series_code>? OR (series_code=? AND character_id>?) ORDER BY series_code,character_id LIMIT ?""",
                arrayOf(cursor.first,cursor.first,cursor.second,limit.toString())).use{rows->buildList{
                while(rows.moveToNext())add(rows.getString(0) to rows.getString(1))
            }}
            for((series,character) in subjects)
                db.execSQL("INSERT OR IGNORE INTO nexus_character_need(series,character) VALUES(?,?)",arrayOf(series,character))
            val last=subjects.lastOrNull()?: (cursor.first to cursor.second)
            db.execSQL("UPDATE nexus_character_need_frontier SET series=?,character=?,complete=? WHERE slot=1",
                arrayOf<Any>(last.first,last.second,if(subjects.size<limit)1 else 0))
            db.setTransactionSuccessful()
            return subjects.isNotEmpty()
        }finally{db.endTransaction()}
    }
    /** One incremental migration for prior roster-only tasks that were
     * discharged before the public reference route existed. The actual
     * canonical provider/watch/source check occurs outside SQL. */
    fun recoverRosterOnly(limit:Int):Boolean{
        val db=store.writableDatabase;db.beginTransactionNonExclusive()
        try{
            db.execSQL("CREATE TABLE IF NOT EXISTS nx_character_public_frontier(slot INTEGER PRIMARY KEY,series TEXT NOT NULL,character TEXT NOT NULL,complete INTEGER NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO nx_character_public_frontier VALUES(1,'','',0)")
            val cursor=db.rawQuery("SELECT series,character,complete FROM nx_character_public_frontier WHERE slot=1",null).use{
                check(it.moveToFirst());Triple(it.getString(0),it.getString(1),it.getInt(2)!=0)
            }
            if(cursor.third){db.setTransactionSuccessful();return false}
            val rows=db.rawQuery("""SELECT series,character FROM nexus_character_knowledge_task
                WHERE namespace IS NULL AND state='awaiting-evidence'
                AND (series>? OR (series=? AND character>?)) ORDER BY series,character LIMIT ?""",
                arrayOf(cursor.first,cursor.first,cursor.second,limit.toString())).use{r->buildList{
                    while(r.moveToNext())add(r.getString(0) to r.getString(1))
                }}
            for((series,character) in rows)
                db.execSQL("INSERT OR IGNORE INTO nexus_character_need(series,character) VALUES(?,?)",arrayOf(series,character))
            val last=rows.lastOrNull()?: (cursor.first to cursor.second)
            db.execSQL("UPDATE nx_character_public_frontier SET series=?,character=?,complete=? WHERE slot=1",
                arrayOf<Any>(last.first,last.second,if(rows.size<limit)1 else 0))
            db.setTransactionSuccessful();return rows.isNotEmpty()
        }finally{db.endTransaction()}
    }
    fun stillCurrent(need:Need):Boolean=store.readableDatabase.rawQuery(
        """SELECT 1 FROM nexus_character_need q LEFT JOIN nexus_character_knowledge_task t
            ON t.series=q.series AND t.character=q.character
           WHERE q.sequence=? AND q.series=? AND q.character=? AND t.namespace IS NULL""",
        arrayOf(need.event.toString(),need.series,need.character)).use{it.moveToFirst()}
    fun next():Need?=store.readableDatabase.rawQuery("""SELECT q.series,q.character,q.sequence,t.namespace
        FROM nexus_character_need q LEFT JOIN nexus_character_knowledge_task t
          ON t.series=q.series AND t.character=q.character
        WHERE COALESCE(t.next_attempt,0)<=? ORDER BY q.sequence LIMIT 1""",arrayOf(System.currentTimeMillis().toString())).use{
        if(it.moveToFirst())Need(it.getString(0),it.getString(1),it.getLong(2),it.getString(3))else null
    }
    private val sourceSql="""SELECT n.image_id,n.series_code,n.character_id,n.series_name,n.character_name,n.source_sha,n.proof,
         i.uri,i.size_bytes,COALESCE(i.modified_at_ms,i.last_modified_ms,0),b.account,b.path,CAST(b.remote_id AS TEXT),b.checksum,
         f.perceptual_hash,f.pixel_width,f.pixel_height,n.owner_confirmed
         FROM fusion_native_series_membership n JOIN images i ON i.image_id=n.image_id
         JOIN fusion_image_fingerprints f ON f.image_id=n.image_id AND f.sha256=n.source_sha
         LEFT JOIN nexus_artwork_catalog_bindings b ON b.image_id=n.image_id
         WHERE i.active=1 AND (${FusionArtworkOrder.currentFingerprint}) AND (${NexusArtworkCatalogStore.ELIGIBLE_SCOPE})
         AND (${NexusArtworkCatalogStore.VISUAL_BINDING}) AND i.mime_type LIKE 'image/%'
         AND (b.image_id IS NULL OR (b.remote_id>0 AND COALESCE(i.modified_at_ms,i.last_modified_ms,0)>0
             AND length(b.checksum)=32 AND lower(b.checksum) NOT GLOB '*[^a-f0-9]*'))
         AND NOT EXISTS(SELECT 1 FROM fusion_native_series_membership m WHERE m.image_id=n.image_id AND m.subject_index<>n.subject_index)
         AND NOT EXISTS(SELECT 1 FROM fusion_image_subjects x WHERE x.image_id=n.image_id AND
             (x.subject_index<>n.subject_index OR x.status NOT IN ('resolved','corrected','identified-inferred')))"""
    private fun read(sql:String,args:Array<String>,s:CancellationSignal):List<Source> =
        store.readableDatabase.rawQuery(sql,args,s).use{rows->buildList{
            while(rows.moveToNext())add(Source(rows.getInt(0),rows.getString(1),rows.getString(2),
                rows.getString(3),rows.getString(4),rows.getString(5),rows.getString(6),rows.getString(7),
                rows.getLong(8),rows.getLong(9),rows.getString(10),rows.getString(11),rows.getString(12),rows.getString(13),
                rows.getString(14).orEmpty(),rows.getInt(15),rows.getInt(16),rows.getInt(17)!=0))
        }}
    /** Exact appearance-study search checkpoint. It stores only at most
     * the required independent candidate IDs/receipts and two keyset cursors,
     * never originals. A completed page is not a permanent source limit. */
    private fun variationDb():android.database.sqlite.SQLiteDatabase=store.writableDatabase.also{db->
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_character_variation_progress(
            series TEXT NOT NULL,character TEXT NOT NULL,basis TEXT NOT NULL,payload TEXT NOT NULL,
            PRIMARY KEY(series,character))""")
    }
    fun variationProgress(need:Need,basis:String):JSONObject?=variationDb().rawQuery(
        "SELECT payload FROM nx_character_variation_progress WHERE series=? AND character=? AND basis=?",
        arrayOf(need.series,need.character,basis)).use{r->if(r.moveToFirst())JSONObject(r.getString(0))else null}
    fun saveVariationProgress(need:Need,basis:String,payload:JSONObject){
        variationDb().execSQL("INSERT OR REPLACE INTO nx_character_variation_progress VALUES(?,?,?,?)",
            arrayOf(need.series,need.character,basis,payload.toString()))
    }
    fun clearVariationProgress(need:Need){
        variationDb().delete("nx_character_variation_progress","series=? AND character=?",arrayOf(need.series,need.character))
    }
    fun visualDistance(first:Source,second:Source)=ImageFingerprinting.perceptualHashDistance(first.fingerprint,second.fingerprint)
    fun sameView(source:Source,hash:String,width:Int,height:Int)=source.width>0&&source.height>0&&
        source.width==width&&source.height==height&&ImageFingerprinting.perceptualHashDistance(source.fingerprint,hash)<=4
    fun wakeNamespace(namespace:String){
        store.writableDatabase.execSQL("""INSERT OR REPLACE INTO nexus_character_need(series,character)
            SELECT series,character FROM nexus_character_knowledge_task WHERE namespace=?""",arrayOf(namespace))
        store.writableDatabase.execSQL("UPDATE nexus_character_knowledge_task SET next_attempt=0 WHERE namespace=?",arrayOf(namespace))
    }
    fun sources(need:Need,after:Int,limit:Int,s:CancellationSignal)=read(
        "$sourceSql AND n.series_code=? AND n.character_id=? AND n.image_id>? ORDER BY n.image_id LIMIT ?",
        arrayOf(need.series,need.character,after.toString(),limit.toString()),s)
    /** New appearance teaching/controls require actual independent owner
     * confirmation. The native recognizer's inferred membership alone is
     * useful for filing, not a new identity teaching label. */
    fun confirmedSources(need:Need,after:Int,limit:Int,s:CancellationSignal)=read(
        "$sourceSql AND n.owner_confirmed=1 AND n.series_code=? AND n.character_id=? AND n.image_id>? ORDER BY n.image_id LIMIT ?",
        arrayOf(need.series,need.character,after.toString(),limit.toString()),s)
    /** Same-series distinct canonical Character is a challenging negative,
     * not a different alias/form of the same Character. Do not fetch any new
     * media or use unresolved/multi-subject works as negative examples. */
    fun confirmedAlternativeSources(need:Need,after:Int,limit:Int,s:CancellationSignal):List<Source>{
        val family=need.character.substringBefore('-')
        return read("$sourceSql AND n.owner_confirmed=1 AND n.series_code=? AND n.character_id<>? AND n.character_id NOT LIKE ? AND n.image_id>? ORDER BY n.image_id LIMIT ?",
            arrayOf(need.series,family,"$family-%",after.toString(),limit.toString()),s)
    }
    fun current(image:Int,s:CancellationSignal)=read("$sourceSql AND n.image_id=?",arrayOf(image.toString()),s).singleOrNull()
    fun correctionWitness(sha:String,character:String,s:CancellationSignal):JSONObject?{
        val sql="""SELECT i.image_id,u.subject_index,u.updated_at_ms,u.status,u.resolved_character_id,e.source_revision,e.proof,e.evidence
            FROM images i JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
            JOIN fusion_image_subjects u ON u.image_id=i.image_id
            JOIN fusion_native_recognition_evidence e ON e.image_id=i.image_id
            LEFT JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
            WHERE i.active=1 AND f.sha256=? AND (${FusionArtworkOrder.currentFingerprint}) AND (${NexusArtworkCatalogStore.ELIGIBLE_SCOPE})
            AND (${NexusArtworkCatalogStore.VISUAL_BINDING}) AND i.mime_type LIKE 'image/%'
            AND NOT EXISTS(SELECT 1 FROM fusion_image_subjects x WHERE x.image_id=i.image_id AND x.subject_index<>u.subject_index)
            AND ((u.status='corrected' AND u.resolved_character_id<>? AND EXISTS(
                SELECT 1 FROM fusion_native_series_membership m WHERE m.image_id=i.image_id AND m.subject_index=u.subject_index
                AND m.source_sha=f.sha256 AND m.source_revision=e.source_revision AND m.proof=e.proof AND m.owner_confirmed=1
                AND m.character_id=u.resolved_character_id))
                OR (u.status='original_character' AND EXISTS(SELECT 1 FROM nexus_exact_original_character_correction w
                    WHERE w.image_id=i.image_id AND w.source_sha=f.sha256 AND w.source_revision=e.source_revision AND w.proof=e.proof
                    AND w.subject_index=u.subject_index AND w.corrected_at=u.updated_at_ms)))
            ORDER BY u.updated_at_ms DESC,i.image_id,e.proof"""
        val db=store.readableDatabase
        return db.rawQuery(sql,arrayOf(sha,character),s).use{r->
            while(r.moveToNext()){
                val body=runCatching{JSONObject(r.getString(7))}.getOrNull()?:continue
                val slots=body.optJSONArray("nativeSubjectSlots")?:continue
                val hash=Regex("[0-9a-f]{64}")
                if(body.optJSONObject("original")?.optString("sha256")!=sha||slots.length()!=1||
                    slots.optJSONObject(0)?.optInt("subjectIndex",-1)!=r.getInt(1)||
                    !hash.matches(r.getString(5))||!hash.matches(r.getString(6)))continue
                return@use JSONObject().put("schema","nexus.owner-k01-source-correction/1")
                    .put("originalSha256",sha).put("sourceRevision",r.getString(5)).put("reviewProof",r.getString(6))
                    .put("imageId",r.getInt(0)).put("subjectIndex",r.getInt(1)).put("correctedAt",r.getLong(2))
                    .put("previousIdentity",character).put("outcome",if(r.getString(3)=="original_character")"original-character" else "different-character")
                    .put("correctedIdentity",r.getString(4)?:JSONObject.NULL).put("ownerConfirmed",true)
            }
            null
        }
    }
    fun contradiction(sha:String,character:String,s:CancellationSignal):Boolean=correctionWitness(sha,character,s)!=null
    companion object{
        internal fun ensureOriginalCorrections(db:android.database.sqlite.SQLiteDatabase){
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_exact_original_character_correction(
                image_id INTEGER PRIMARY KEY,source_sha TEXT NOT NULL,source_revision TEXT NOT NULL,proof TEXT NOT NULL,
                subject_index INTEGER NOT NULL,corrected_at INTEGER NOT NULL)""")
        }
        /** Only called inside a successful signed, source-exact owner review. */
        internal fun recordOriginalCorrection(db:android.database.sqlite.SQLiteDatabase,image:Int,sha:String,revision:String,proof:String){
            db.execSQL("""INSERT OR REPLACE INTO nexus_exact_original_character_correction
                SELECT image_id,?,?,?,subject_index,updated_at_ms FROM fusion_image_subjects WHERE image_id=? AND subject_index=0
                AND status='original_character'""",arrayOf(sha,revision,proof,image.toString()))
        }
    }
    /** Reuse the actual E08 retained recognition receipt. Having a file or
     * registration is not evidence that E08 used it successfully. */
    fun observeDownstream(source:Source,namespace:String,revision:String,sha:String):Boolean{
        val evidence=store.readableDatabase.rawQuery("SELECT proof,evidence FROM fusion_native_recognition_evidence WHERE image_id=?",
            arrayOf(source.image.toString())).use{r->
            if(!r.moveToFirst()||r.getString(0)!=source.proof)return false
            JSONObject(r.getString(1))
        }
        if(evidence.optJSONObject("original")?.optString("sha256")!=source.sha)return false
        val accepted=evidence.optJSONArray("acceptedSeriesSubjects")?:return false
        val matches=(0 until accepted.length()).map(accepted::getJSONObject).filter{it.optString("identity")==source.character&&
            it.optString("seriesCode")==source.series&&it.optJSONObject("knowledge")?.let{pin->
                pin.optString("namespace")==namespace&&pin.optString("revision")==revision&&pin.optString("sha")==sha}==true}
        if(matches.size!=1)return false
        val index=matches.single().getInt("subjectIndex")
        val actual=evidence.optJSONArray("subjects")?.optJSONObject(index)?:return false
        if(actual.optString("identity")!=source.character||actual.optString("status")!="identified-inferred")return false
        store.writableDatabase.execSQL("INSERT OR IGNORE INTO nexus_character_downstream_witness VALUES(?,?,?,?,?,?)",
            arrayOf<Any>(namespace,revision,sha,source.sha,source.proof,if(source.confirmed)1 else 0))
        return true
    }
    fun evidenceForNamespace(namespace:String):List<String> = store.readableDatabase.rawQuery(
        "SELECT evidence FROM nexus_character_knowledge_task WHERE namespace=?",arrayOf(namespace)).use{r->buildList{
            while(r.moveToNext())add(r.getString(0))
        }}
    fun evidence(need:Need)=store.readableDatabase.rawQuery(
        "SELECT evidence FROM nexus_character_knowledge_task WHERE series=? AND character=?",arrayOf(need.series,need.character)).use{if(it.moveToFirst())it.getString(0)else ""}
    fun finish(need:Need,state:String,namespace:String?,evidence:String,detail:String,delay:Long?){
        val db=store.writableDatabase
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""INSERT OR REPLACE INTO nexus_character_knowledge_task(series,character,namespace,state,next_attempt,evidence,detail)
                VALUES(?,?,?,?,?,?,?)""",arrayOf<Any?>(need.series,need.character,namespace,state,
                if(delay==null||!db.rawQuery("SELECT 1 FROM nexus_character_need WHERE sequence=?",arrayOf(need.event.toString())).use{it.moveToFirst()})0L
                else System.currentTimeMillis()+delay,evidence,detail))
            if(delay==null)db.delete("nexus_character_need","sequence=?",arrayOf(need.event.toString()))
            else if(delay==0L&&db.delete("nexus_character_need","sequence=?",arrayOf(need.event.toString()))>0)
                db.execSQL("INSERT OR IGNORE INTO nexus_character_need(series,character) VALUES(?,?)",arrayOf(need.series,need.character))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
}
