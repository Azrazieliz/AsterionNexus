package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** A holdout consulted by a completed candidate, including a rejected one,
 * can never become new qualification or study evidence for that concept.
 * Keep exact source, publication, artist and indexed near-raster custody
 * across raw encoder bases. This is not a recognition or exclusion label. */
internal object NexusE08HeldExposure {
    const val MARKER="qualificationHeldExposed"
    private val p=NexusCorpusProtocol
    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_exposed_key(scope TEXT NOT NULL,concept TEXT NOT NULL,key TEXT NOT NULL,
            PRIMARY KEY(scope,concept,key)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_exposed_fingerprint(scope TEXT NOT NULL,concept TEXT NOT NULL,band TEXT NOT NULL,hash TEXT NOT NULL,
            PRIMARY KEY(scope,concept,band,hash)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_exposure_seed(scope TEXT NOT NULL,concept TEXT NOT NULL,unrecoverable INTEGER NOT NULL,
            PRIMARY KEY(scope,concept)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_candidate_exposure ON nx_e08_semantic_candidate(scope,concept)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_retained_exposure ON nx_e08_semantic_retained_mode(scope,concept)")
    }
    internal fun keys(pin:JSONObject):Set<String>{
        val value=linkedSetOf<String>()
        for(field in listOf("source","group","raster","location","projectionDigest","duplicateGroup"))
            pin.optString(field).takeIf(p.sha::matches)?.let{value+=p.digest("$field:$it")}
        // The group fallback was used by earlier pins without an explicit
        // physical duplicate family; keep its exact source custody.
        pin.optString("duplicateGroup").ifBlank{pin.optString("group")}.takeIf(p.sha::matches)?.let{value+=p.digest("duplicate-family:$it")}
        for(publication in NexusE08OrdinarySemantic.publications(pin))value+=p.digest("group:$publication")
        for(artist in NexusE08OrdinarySemantic.artists(pin))value+=p.digest("artist:$artist")
        return value
    }
    internal fun fingerprint(pin:JSONObject):String?=pin.optString("perceptualHash").takeIf{
        it.isNotEmpty()&&it.all{ch->ch in '0'..'9'||ch in 'a'..'f'}
    }
    /** <=4 differing bits imply identical one of five nonempty disjoint
     * nibble bands. Short historical hashes use a length bucket. */
    internal fun bands(hash:String):List<String> = if(hash.length<5)listOf("${hash.length}:0:")
        else List(5){i->"${hash.length}:$i:${hash.substring(hash.length*i/5,hash.length*(i+1)/5)}"}
    internal fun near(a:String,z:String):Boolean{
        if(a.length!=z.length||a.isEmpty())return false
        var distance=0
        for(i in a.indices){
            distance+=Integer.bitCount((a[i].digitToIntOrNull(16)?:return false) xor (z[i].digitToIntOrNull(16)?:return false))
            if(distance>4)return false
        }
        return true
    }
    private fun rememberPin(db:SQLiteDatabase,scope:String,concept:String,pin:JSONObject){
        require(pin.getString("partition")=="held"&&p.sha.matches(pin.getString("source")))
        for(key in keys(pin))db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_exposed_key VALUES(?,?,?)",arrayOf(scope,concept,key))
        fingerprint(pin)?.let{hash->
            for(band in bands(hash))db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_exposed_fingerprint VALUES(?,?,?,?)",arrayOf(scope,concept,band,hash))
        }
    }
    private fun rememberModel(db:SQLiteDatabase,scope:String,concept:String,model:JSONObject,signal:CancellationSignal){
        require(model.optString("concept")==concept)
        val rows=model.optJSONArray("heldSources")?:return
        for(i in 0 until rows.length()){signal.throwIfCanceled();rememberPin(db,scope,concept,rows.getJSONObject(i))}
    }
    fun rememberFit(db:SQLiteDatabase,scope:String,concept:String,result:JSONObject,signal:CancellationSignal){
        check(db.inTransaction())
        val models=result.getJSONArray("models")
        for(i in 0 until models.length()){signal.throwIfCanceled();rememberModel(db,scope,concept,models.getJSONObject(i),signal)}
        // Probabilistic studies are archival-only, never active models; their
        // consulted source families still spend the exact same holdout.
        result.optJSONObject("densityStudy")?.let{study->
            require(study.opt("candidateOnly")==true&&study.opt("admitted")==false&&study.opt("canonicalWrite")==false)
            rememberModel(db,scope,concept,study,signal)
        }
        result.optJSONArray("densityHeldExposed")?.let{pins->
            for(i in 0 until pins.length()){signal.throwIfCanceled();rememberPin(db,scope,concept,pins.getJSONObject(i))}
        }
    }
    /** Historical qualified banks and latest diagnostics are the only
     * recoverable old exposures; previous overwritten rejected receipts
     * are not fabricated. Seed lazily per concept without original reads. */
    fun seed(db:SQLiteDatabase,scope:String,concept:String,signal:CancellationSignal):Int{
        fun recorded()=db.rawQuery("SELECT unrecoverable FROM nx_e08_semantic_exposure_seed WHERE scope=? AND concept=?",arrayOf(scope,concept))
            .use{r->if(r.moveToFirst())r.getInt(0)else null}
        recorded()?.let{return it}
        var unavailable=0
        db.beginTransactionNonExclusive()
        try{
            recorded()?.let{db.setTransactionSuccessful();return it}
            for((query,isCandidate)in listOf(
                "SELECT diagnostics FROM nx_e08_semantic_candidate WHERE scope=? AND concept=?" to true,
                "SELECT model FROM nx_e08_semantic_retained_mode WHERE scope=? AND concept=?" to false)){
                db.rawQuery(query,arrayOf(scope,concept)).use{r->
                    while(r.moveToNext()){
                        signal.throwIfCanceled()
                        try{
                            val value=JSONObject(r.getString(0))
                            if(isCandidate)rememberFit(db,scope,concept,value,signal)
                            else rememberModel(db,scope,concept,value,signal)
                        }catch(cancel:android.os.OperationCanceledException){throw cancel}
                        catch(failure:Exception){
                            // Invalid historical JSON/pin is unavailable,
                            // but database/resource failures remain retryable.
                            if(failure is android.database.sqlite.SQLiteException)throw failure
                            unavailable++
                        }
                    }
                }
            }
            db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_exposure_seed VALUES(?,?,?)",arrayOf(scope,concept,unavailable))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return unavailable
    }
    fun exposed(db:SQLiteDatabase,scope:String,concept:String,pin:JSONObject):Boolean{
        for(part in keys(pin).chunked(64)){
            val args=listOf(scope,concept)+part
            if(db.rawQuery("SELECT 1 FROM nx_e08_semantic_exposed_key WHERE scope=? AND concept=? AND key IN ("+
                    part.joinToString(","){"?"}+") LIMIT 1",args.toTypedArray()).use{it.moveToFirst()})return true
        }
        val hash=fingerprint(pin)?:return false
        val bands=bands(hash)
        return db.rawQuery("SELECT hash FROM nx_e08_semantic_exposed_fingerprint WHERE scope=? AND concept=? AND band IN ("+
            bands.joinToString(","){"?"}+")",(listOf(scope,concept)+bands).toTypedArray()).use{r->
            while(r.moveToNext())if(near(hash,r.getString(0)))return@use true
            false
        }
    }
}
