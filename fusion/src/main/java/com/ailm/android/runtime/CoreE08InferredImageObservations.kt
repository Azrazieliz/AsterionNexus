package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** Weak, source-disjoint pixel evidence is usable as a whole-image
 * observation, not a certified regional attribute, canonical tag, identity,
 * content-classification decision, or preference answer. */
internal object CoreE08InferredImageObservations {
    private val sha = Regex("[a-f0-9]{64}")
    data class Observation(val term:String,val name:String,val model:String,val bank:String,val basis:String,
                           val confidence:Double,val margin:Double,val evidence:String,val taxonomy:String)
    fun parse(body:JSONObject,source:String):List<Observation> {
        val bank=body.optString("bankScope").takeIf{it.isNotBlank()}?:return emptyList()
        val basis=body.optString("basis").takeIf(sha::matches)?:return emptyList()
        if(body.optString("schema")!="nexus.e08-ordinary-semantic-candidates/1"||body.optString("source")!=source||
            !sha.matches(source)||body.opt("canonicalWrite")!=false||body.opt("semanticLabelEstablished")!=false)return emptyList()
        val hits=body.optJSONArray("observations")?:return emptyList()
        return (0 until hits.length()).mapNotNull{index->
            val row=hits.optJSONObject(index)?:return@mapNotNull null
            val term=row.optString("concept");val family=Regex("^[A-Z]{2}").find(term)?.value?:return@mapNotNull null
            val model=row.optString("id")
            val name=row.optString("name")
            val pin=row.optJSONObject("taxonomyPin")?:return@mapNotNull null
            val q=row.optJSONObject("qualification")?:return@mapNotNull null
            val confidence=row.optDouble("confidence",Double.NaN);val margin=row.optDouble("margin",Double.NaN)
            val bounds=row.optJSONArray("sourceBounds")?:return@mapNotNull null
            if(family in setOf("CH","SE","RT")||name.isBlank()||!sha.matches(model)||row.optString("taxonomyScope")!="image"||
                row.optString("scope")!="local-candidate"||row.opt("canonicalWrite")!=false||
                row.opt("semanticLabelEstablished")!=false||pin.optString("schema")!="nexus.signed-k07-image-term/1"||
                pin.optString("scope")!="image"||pin.optString("term")!=term||pin.optString("family")!=family||pin.optString("name")!=name||
                pin.opt("canonicalWrite")!=false||!sha.matches(pin.optString("sha256"))||!sha.matches(pin.optString("entryDigest"))||
                q.opt("admitted")!=true||q.opt("heldUsedByFit")!=false||q.opt("heldSourceGroupsIndependent")!=true||
                q.opt("semanticAccuracyEstablished")!=false||q.opt("localizedRegionGroundTruth")!=false||q.opt("absenceIsUnknown")!=true||
                q.optJSONArray("studyConfounders")?.length()!=0||q.optJSONArray("heldConfounders")?.length()!=0||
                row.optString("confidenceKind")!="conservative-recorded-positive-vs-unlabeled-local-association"||
                !confidence.isFinite()||confidence<=0.0||confidence>1.0||!margin.isFinite()||margin<=0.0||
                confidence>q.optDouble("heldAdjustedConservativeLift",0.0)+1e-12||
                confidence>(q.optJSONObject("study")?.optDouble("conservativeLift90",0.0)?:0.0)+1e-12||
                bounds.length()!=4||(0..3).any{!bounds.optDouble(it,Double.NaN).isFinite()||bounds.optDouble(it)<0.0}||
                bounds.optDouble(2)<=0.0||bounds.optDouble(3)<=0.0)return@mapNotNull null
            Observation(term,name,model,bank,basis,confidence,margin,row.toString(),pin.getString("sha256"))
        }.groupBy{it.term to it.model}.mapNotNull{(_,rows)->rows.maxWithOrNull(compareBy<Observation>{it.confidence}.thenBy{it.margin})}
    }
    fun schema(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_inferred_epoch(slot INTEGER PRIMARY KEY,epoch INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO nx_e08_inferred_epoch VALUES(1,0)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_e08_inferred_image_observation(
            image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,source_sha TEXT NOT NULL,proof TEXT NOT NULL,
            term TEXT NOT NULL,name TEXT NOT NULL,model TEXT NOT NULL,bank TEXT NOT NULL,basis TEXT NOT NULL,
            confidence REAL NOT NULL,margin REAL NOT NULL,evidence TEXT NOT NULL,taxonomy TEXT NOT NULL,PRIMARY KEY(image_id,term,model))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_inferred_model ON nexus_e08_inferred_image_observation(bank,basis,model)")
        for(event in listOf("INSERT","UPDATE","DELETE"))db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_e08_inferred_change_$event AFTER $event ON nexus_e08_inferred_image_observation
            BEGIN UPDATE nx_e08_inferred_epoch SET epoch=epoch+1 WHERE slot=1; END""")
    }
    fun replace(db:SQLiteDatabase,image:Int,source:String,proof:String,body:JSONObject?){
        // A new exact analysis replaces the old positive inferences. Partial
        // retrieval must not erase unrelated still-valid previous results.
        if(body==null)return
        if(body.optBoolean("retrievalComplete"))db.delete("nexus_e08_inferred_image_observation","image_id=?",arrayOf(image.toString()))
        else db.delete("nexus_e08_inferred_image_observation","image_id=? AND source_sha<>?",arrayOf(image.toString(),source))
        for(row in parse(body,source)){
            db.execSQL("""INSERT OR REPLACE INTO nexus_e08_inferred_image_observation VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                arrayOf(image,source,proof,row.term,row.name,row.model,row.bank,row.basis,row.confidence,row.margin,row.evidence,row.taxonomy))
        }
    }
    /** Current model row + original fingerprint, owner rejection and signed
     * tag authority are checked in the same indexed read. Unqualified,
     * superseded and corrected observations cannot affect browsing. */
    fun retained(db:SQLiteDatabase,image:Int,source:String):List<Observation>{
        if(!sha.matches(source)||!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_semantic_model'",null).use{it.moveToFirst()})return emptyList()
        return db.rawQuery("""SELECT a.term,a.name,a.model,a.bank,a.basis,a.confidence,a.margin,a.evidence,a.taxonomy
            FROM nexus_e08_inferred_image_observation a
            JOIN nx_e08_semantic_model m ON m.scope=a.bank AND m.basis=a.basis AND m.concept=a.term AND m.id=a.model
            JOIN nx_e08_semantic_taxonomy t_head ON t_head.scope=a.bank AND t_head.basis=a.basis AND t_head.head=a.taxonomy
            WHERE a.image_id=? AND a.source_sha=?
            AND NOT EXISTS(SELECT 1 FROM nexus_e08_owner_field_decisions d WHERE d.image_id=a.image_id
                AND d.source_sha=a.source_sha AND d.term=a.term AND d.scope='illustration' AND d.group_id='')
            AND NOT EXISTS(SELECT 1 FROM fusion_image_canonical_tags t WHERE t.image_id=a.image_id AND t.tag_id=a.term
                AND t.tag_scope='illustration' AND t.source IN ('manual','e08-native'))
            ORDER BY a.term,a.confidence DESC,a.margin DESC""",arrayOf(image.toString(),source)).use{r->buildList{
            val seen=hashSetOf<String>()
            while(r.moveToNext())if(seen.add(r.getString(0)))add(Observation(r.getString(0),r.getString(1),r.getString(2),
                r.getString(3),r.getString(4),r.getDouble(5),r.getDouble(6),r.getString(7),r.getString(8)))
        }}
    }
}
