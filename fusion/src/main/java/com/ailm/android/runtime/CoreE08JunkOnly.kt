package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** A separate, incremental source agenda for the Junk switch. It never
 * updates recognition attempts, canonical fields, training populations, or
 * the ordinary automation completion cursor. */
internal object CoreE08JunkOnly {
    data class Pending(val sequence:Long,val image:Int)
    fun ensure(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS core_junk_only_seed(slot INTEGER PRIMARY KEY CHECK(slot=1),basis TEXT NOT NULL,after_image INTEGER NOT NULL,complete INTEGER NOT NULL)""")
        db.execSQL("INSERT OR IGNORE INTO core_junk_only_seed VALUES(1,'',0,0)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS core_junk_only_pending(sequence INTEGER PRIMARY KEY AUTOINCREMENT,image INTEGER UNIQUE NOT NULL,retry_at INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS core_junk_only_due ON core_junk_only_pending(retry_at,sequence)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS core_junk_only_evidence(image INTEGER NOT NULL,revision TEXT NOT NULL,basis TEXT NOT NULL,
            producer TEXT NOT NULL,authority INTEGER NOT NULL,proof TEXT NOT NULL,evidence TEXT,PRIMARY KEY(image,revision,basis))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS core_junk_only_review ON core_junk_only_evidence(image,revision,producer,authority,proof)")
        for(table in listOf("images","nexus_artwork_catalog_bindings")){
            val changed=if(table=="images")
                "OLD.uri IS NOT NEW.uri OR OLD.size_bytes IS NOT NEW.size_bytes OR OLD.modified_at_ms IS NOT NEW.modified_at_ms OR OLD.last_modified_ms IS NOT NEW.last_modified_ms OR OLD.active IS NOT NEW.active"
            else "OLD.account IS NOT NEW.account OR OLD.path IS NOT NEW.path OR OLD.remote_id IS NOT NEW.remote_id OR OLD.checksum IS NOT NEW.checksum OR OLD.authorized IS NOT NEW.authorized OR OLD.conflicted IS NOT NEW.conflicted"
            for(event in listOf("INSERT","UPDATE")){
                val condition=if(event=="UPDATE")" WHEN $changed" else ""
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_junk_only_${table}_${event.lowercase()} AFTER $event ON $table$condition
                    BEGIN INSERT OR REPLACE INTO core_junk_only_pending(image,retry_at) VALUES(NEW.image_id,0); END""")
            }
        }
    }
    fun seed(db:SQLiteDatabase,basis:String):Boolean{
        db.execSQL("UPDATE core_junk_only_seed SET basis=?,after_image=0,complete=0 WHERE slot=1 AND basis<>?",arrayOf(basis,basis))
        val current=db.rawQuery("SELECT after_image,complete FROM core_junk_only_seed WHERE slot=1 AND basis=?",arrayOf(basis)).use{r->
            if(r.moveToFirst())r.getInt(0) to (r.getInt(1)!=0)else return false}
        if(current.second)return false
        // Bound the *ready* preparation window rather than accumulating
        // thousands of unprocessed queue rows ahead of the actual receiver.
        // Deferred originals remain retained and never starve later ones.
        if(db.rawQuery("SELECT 1 FROM core_junk_only_pending WHERE retry_at<=? LIMIT 1 OFFSET 127",
            arrayOf(System.currentTimeMillis().toString())).use{it.moveToFirst()})return true
        val ids=db.rawQuery("""SELECT i.image_id FROM images i JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
            WHERE i.image_id>? AND i.active=1 ORDER BY i.image_id LIMIT 128""",arrayOf(current.first.toString())).use{r->
            buildList{while(r.moveToNext())add(r.getInt(0))}}
        for(id in ids)db.execSQL("INSERT OR IGNORE INTO core_junk_only_pending(image) VALUES(?)",arrayOf(id))
        db.execSQL("UPDATE core_junk_only_seed SET after_image=?,complete=? WHERE slot=1 AND basis=?",
            arrayOf(ids.lastOrNull()?:current.first,if(ids.size<128)1 else 0,basis))
        return ids.size==128
    }
    fun due(db:SQLiteDatabase,now:Long):Pending?=db.rawQuery("SELECT sequence,image FROM core_junk_only_pending WHERE retry_at<=? ORDER BY retry_at,sequence LIMIT 1",arrayOf(now.toString())).use{
        if(it.moveToFirst())Pending(it.getLong(0),it.getInt(1))else null}
    fun finish(db:SQLiteDatabase,row:Pending,completed:Boolean,now:Long){
        if(completed)db.delete("core_junk_only_pending","sequence=?",arrayOf(row.sequence.toString()))
        else db.execSQL("UPDATE core_junk_only_pending SET retry_at=? WHERE sequence=?",arrayOf(now+15*60_000L,row.sequence))
    }
    fun earliest(db:SQLiteDatabase):Long?=db.rawQuery("SELECT MIN(retry_at) FROM core_junk_only_pending",null).use{
        if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
    fun checked(db:SQLiteDatabase,image:Int,revision:String,basis:String)=db.rawQuery(
        "SELECT 1 FROM core_junk_only_evidence WHERE image=? AND revision=? AND basis=?",arrayOf(image.toString(),revision,basis)).use{it.moveToFirst()}
    fun save(db:SQLiteDatabase,image:Int,revision:String,basis:String,ref:CoreOwnerArtworkAnalysis.Ref,proof:String,raw:String?){
        db.execSQL("INSERT OR IGNORE INTO core_junk_only_evidence VALUES(?,?,?,?,?,?,?)",arrayOf(image,revision,basis,ref.edition,ref.authority,proof,raw))
    }
    fun retained(db:SQLiteDatabase,image:Int,revision:String,ref:CoreOwnerArtworkAnalysis.Ref,proof:String):CoreOwnerArtworkAnalysis.RetainedLearning?{
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='core_junk_only_evidence'",null).use{it.moveToFirst()})return null
        return db.rawQuery("""SELECT evidence FROM core_junk_only_evidence WHERE image=? AND revision=? AND producer=? AND authority=? AND proof=?
            AND evidence IS NOT NULL LIMIT 1""",arrayOf(image.toString(),revision,ref.edition,ref.authority.toString(),proof)).use{
            if(it.moveToFirst())CoreOwnerArtworkAnalysis.RetainedLearning(proof,it.getString(0))else null}
    }
    fun currentProof(db:SQLiteDatabase,image:Int,revision:String,ref:CoreOwnerArtworkAnalysis.Ref,proof:String,basisPrefix:String):Boolean{
        return db.rawQuery("""SELECT 1 FROM core_junk_only_evidence WHERE image=? AND revision=? AND producer=? AND authority=? AND proof=?
            AND substr(basis,1,length(?))=? AND evidence IS NOT NULL LIMIT 1""",
            arrayOf(image.toString(),revision,ref.edition,ref.authority.toString(),proof,basisPrefix,basisPrefix)).use{it.moveToFirst()}
    }
    /** Keep the exact source/checkpoint and learned whole-image features
     * needed for a later explicit Junk correction, not identities, canonical
     * tags, character observations or a full recognition result. */
    fun correctionEvidence(raw:String):String{
        val value=JSONObject(raw)
        val out=JSONObject()
        for(key in listOf("schema","original","checkpoint","task","decodedRasterWitness"))if(value.has(key))out.put(key,value.get(key))
        value.optJSONObject("learnedFeatures")?.let{features->
            val keep=JSONObject().put("learningAllowed",features.optBoolean("learningAllowed"))
            features.optJSONArray("image")?.let{keep.put("image",it)}
            out.put("learnedFeatures",keep)
        }
        return out.toString()
    }
}
