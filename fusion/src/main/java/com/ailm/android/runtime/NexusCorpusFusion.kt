package com.ailm.android.runtime

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/** Projection of the actual Fusion authority, not a second canonical store.
 * A caller holds one read transaction over the retained database for the
 * entire projection. Canonical and image-scoped observations stay separate. */
class NexusCorpusFusion(private val db:SQLiteDatabase,private val reviewedRegionAuthority:CoreOwnerArtworkAnalysis.Ref?=null) {
    private data class Domain(val table:String,val key:String,val namespace:String)
    private val domains=listOf(
        Domain("fusion_franchises","franchise_id","franchise"),
        Domain("fusion_series","series_code","SE"),
        Domain("fusion_characters","character_id","CH"),
        Domain("fusion_tags","tag_id","tag"),
        Domain("fusion_outfits","outfit_id","outfit"),
        Domain("fusion_weapons","weapon_id","weapon"),
        Domain("fusion_artists","artist_id","artist")
    )
    internal fun canonical(v:Any?):String=when(v){
        null,JSONObject.NULL->"null"
        is JSONObject->v.keys().asSequence().toList().sorted().joinToString(",","{","}"){
            JSONObject.quote(it)+":"+canonical(v.get(it))
        }
        is JSONArray->(0 until v.length()).joinToString(",","[","]"){canonical(v.get(it))}
        is String->JSONObject.quote(v)
        is Number->JSONObject.numberToString(v)
        is Boolean->v.toString()
        else->error("Unsupported canonical JSON")
    }
    private fun revision(v:JSONObject):String=MessageDigest.getInstance("SHA-256")
        .digest(canonical(v).toByteArray(StandardCharsets.UTF_8))
        .joinToString(""){String.format(Locale.ROOT,"%02x",it.toInt() and 255)}
    private fun value(c:Cursor,i:Int):Any=when(c.getType(i)){
        Cursor.FIELD_TYPE_NULL->JSONObject.NULL
        Cursor.FIELD_TYPE_INTEGER->c.getLong(i)
        Cursor.FIELD_TYPE_FLOAT->c.getDouble(i)
        Cursor.FIELD_TYPE_STRING->{
            val raw=c.getString(i)
            if(c.getColumnName(i).endsWith("_json")){
                // Invalid historical JSON remains visible as its exact string,
                // rather than being replaced by a fabricated empty value.
                runCatching{JSONTokener(raw).nextValue()?:JSONObject.NULL}.getOrDefault(raw)
            }else raw
        }
        else->error("Unexpected binary value in canonical metadata projection")
    }
    private fun row(c:Cursor):JSONObject=JSONObject().also { out->
        for(i in 0 until c.columnCount)out.put(c.getColumnName(i),value(c,i))
    }
    private fun rows(sql:String,vararg args:String):JSONArray=JSONArray().also{out->
        db.rawQuery(sql,args).use{c->while(c.moveToNext())out.put(row(c))}
    }
    private fun strings(sql:String,vararg args:String):JSONArray=JSONArray().also{out->
        db.rawQuery(sql,args).use{c->while(c.moveToNext())if(!c.isNull(0))out.put(c.getString(0))}
    }
    private fun jsonArray(v:Any?):JSONArray=if(v is JSONArray)v else JSONArray()
    private fun jsonObject(v:Any?):JSONObject=if(v is JSONObject)v else JSONObject()
    private fun append(target:JSONArray,source:JSONArray){
        for(i in 0 until source.length())target.put(source.get(i))
    }
    private fun namespace(domain:Domain,id:String):String=when(domain.table){
        "fusion_tags"->if(id.matches(Regex("^[A-Z]{2}[0-9]{2,}(?:-[0-9]+)*$")))id.take(2) else "legacy-fusion-tag"
        // Do not renumber or strip transformation suffixes. The exact CH
        // namespace and identifier are exported, even if a consumer rejects
        // a historically valid identifier spelling.
        else->domain.namespace
    }
    private fun aliases(domain:Domain,id:String,payload:JSONObject):JSONArray=when(domain.table){
        "fusion_tags"->strings("SELECT alias_value FROM fusion_tag_aliases WHERE tag_id=? ORDER BY alias_value,alias_id",id)
        "fusion_characters"->JSONArray().also{out->
            val seen=linkedSetOf<String>()
            val recorded=strings("SELECT alias_value FROM fusion_character_aliases WHERE character_id=? ORDER BY alias_value",id)
            val profile=jsonObject(payload.opt("recognition_profile_json"))
            for(arr in listOf(recorded,jsonArray(profile.opt("aliases")))){
                for(i in 0 until arr.length())if(arr.opt(i) is String&&seen.add(arr.getString(i)))out.put(arr.getString(i))
            }
        }
        else->jsonArray(payload.opt("aliases_json"))
    }
    private fun relations(domain:Domain,id:String,payload:JSONObject):JSONArray{
        val out=JSONArray()
        fun add(kind:String,values:JSONArray){
            for(i in 0 until values.length())out.put(JSONObject().put("kind",kind).put("record",values.get(i)))
        }
        fun reference(kind:String,key:String){
            val target=payload.opt(key)
            if(target is String&&target.isNotBlank())out.put(JSONObject().put("kind",kind).put("target",target))
        }
        when(domain.table){
            "fusion_tags"->reference("parent-tag","parent_tag_id")
            "fusion_franchises"->reference("parent-franchise","parent_franchise_id")
            "fusion_series"->{
                reference("franchise","franchise_id");reference("parent-series","parent_series_code")
                add("series-link",rows("SELECT related_series_code,relation_kind,metadata_json,added_at_ms FROM fusion_series_links WHERE series_code=? ORDER BY related_series_code",id))
            }
            "fusion_characters"->{
                reference("primary-series","primary_series_code")
                add("character-series",rows("SELECT series_code,relation_kind,added_at_ms FROM fusion_character_series WHERE character_id=? ORDER BY series_code",id))
                add("canonical-feature",rows("SELECT feature_id,canonical_weight FROM fusion_character_features WHERE character_id=? ORDER BY feature_id",id))
                add("character-outfit",rows("SELECT outfit_id,relation_kind,metadata_json,added_at_ms FROM fusion_character_outfits WHERE character_id=? ORDER BY outfit_id",id))
                add("character-weapon",rows("SELECT weapon_id,relation_kind,metadata_json,added_at_ms FROM fusion_character_weapons WHERE character_id=? ORDER BY weapon_id",id))
                // Retain original relationship distinctions; no inferred
                // transformation or identity merging.
                val meta=jsonObject(payload.opt("metadata_json"))
                for(k in listOf("parent_character_id","identity_group_id","workbook_relationship_target","workbook_relationship_type","entry_type")){
                    if(meta.has(k)&&!meta.isNull(k))out.put(JSONObject().put("kind","recorded-character-lineage").put("field",k).put("value",meta.get(k)))
                }
                add("character-sheet-receipt",rows("SELECT sheet_asset_id,sha256,updated_at_ms FROM fusion_character_sheets WHERE character_id=? ORDER BY sheet_asset_id",id))
            }
        }
        return out
    }
    /** Snapshot and write CAS share exactly the same canonical record digest. */
    fun taxonomyRevision():String{
        val md=MessageDigest.getInstance("SHA-256")
        fun feed(record:JSONObject){
            val bytes=canonical(record).toByteArray(StandardCharsets.UTF_8)
            md.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());md.update(bytes)
        }
        feed(header());forEachEntry{feed(it)}
        return md.digest().joinToString(""){String.format(Locale.ROOT,"%02x",it.toInt() and 255)}
    }
    fun tagRevision(id:String):String{
        val domain=domains.single{it.table=="fusion_tags"}
        val payload=db.rawQuery("SELECT * FROM fusion_tags WHERE tag_id=?",arrayOf(id)).use{
            check(it.moveToFirst());row(it)
        }
        val entry=JSONObject().put("canonicalNamespace",namespace(domain,id)).put("canonicalId",id)
            .put("payload",payload).put("aliases",aliases(domain,id,payload))
            .put("relationships",relations(domain,id,payload)).put("sourceTable",domain.table)
        return revision(entry)
    }
    /** Exact, deterministic keyset order of installed canonical tables. */
    fun forEachEntry(accept:(JSONObject)->Unit){
        for(domain in domains){
            db.rawQuery("SELECT * FROM "+domain.table+" ORDER BY "+domain.key,null).use{c->
                while(c.moveToNext()){
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Canonical export interrupted")
                    val payload=row(c)
                    val id=payload.getString(domain.key)
                    val entry=JSONObject().put("canonicalNamespace",namespace(domain,id)).put("canonicalId",id)
                        .put("payload",payload).put("aliases",aliases(domain,id,payload))
                        .put("relationships",relations(domain,id,payload))
                        .put("sourceTable",domain.table)
                    entry.put("revision",revision(entry))
                    accept(entry)
                }
            }
        }
    }
    /** Actual family metadata, current native recognition precedence, and
     * observed identifier high-water marks. No missing family is fabricated. */
    fun header():JSONObject{
        val families=linkedMapOf<String,JSONObject>()
        val high=linkedMapOf<String,Long>()
        val counts=linkedMapOf<String,Long>()
        val charFamilies=linkedSetOf<String>()
        for(domain in domains)db.rawQuery("SELECT "+domain.key+" FROM "+domain.table+" ORDER BY "+domain.key,null).use{c->
            while(c.moveToNext()){
                val id=c.getString(0);val ns=namespace(domain,id)
                counts[ns]=(counts[ns]?:0)+1
                val number=Regex("^[A-Z]{2}([0-9]+)(?:-[0-9]+)*$").matchEntire(id)?.groupValues?.get(1)?.toLongOrNull()
                if(number!=null)high[ns]=maxOf(high[ns]?:0,number)
            }
        }
        db.rawQuery("SELECT tag_id,category,metadata_json FROM fusion_tags ORDER BY tag_id",null).use{c->
            while(c.moveToNext()){
                val id=c.getString(0)
                if(!id.matches(Regex("^[A-Z]{2}[0-9]{2,}(?:-[0-9]+)*$")))continue
                val code=id.take(2)
                val entry=families.getOrPut(code){JSONObject().put("code",code)
                    .put("categories",JSONArray()).put("recordedScopes",JSONArray())}
                val categories=entry.getJSONArray("categories")
                val category=c.getString(1)
                if((0 until categories.length()).none{categories.getString(it)==category})categories.put(category)
                val metadata=runCatching{JSONObject(c.getString(2))}.getOrNull()
                val scope=listOf("tag_scope","scope","applies_to").mapNotNull{metadata?.optString(it)?.takeIf(String::isNotBlank)}.firstOrNull()
                if(scope!=null){
                    val recorded=entry.getJSONArray("recordedScopes")
                    if((0 until recorded.length()).none{recorded.getString(it)==scope})recorded.put(scope)
                    if(scope.lowercase(Locale.ROOT) in setOf("character","corporal","subject","both"))charFamilies.add(code)
                }
            }
        }
        val names=JSONArray()
        for((ns,count) in counts.toSortedMap()){
            names.put(JSONObject().put("namespace",ns).put("entryCount",count)
                .put("observedHighWater",high[ns]?:JSONObject.NULL))
        }
        val order=FusionTagFamilyOrder.ordered(families.keys,charFamilies)
        val actual=JSONArray()
        for(code in order)families[code]?.let{actual.put(it)}
        return JSONObject().put("namespaces",names).put("families",actual)
            .put("recognitionOrder",JSONArray(order)).put("sourceAuthority","Fusion")
            .put("coverage","installed-canonical-tables")
    }
    /** A read-only legacy projection cannot install newer schema. Missing
     * authority tables mean no artwork evidence, not implicit access. */
    private val currentImage by lazy {
        val scopes=db.rawQuery("""SELECT count(*) FROM sqlite_master WHERE type='table' AND name IN
            ('library_folders','nexus_artwork_catalog_accounts','nexus_artwork_catalog_bindings',
            'nexus_artwork_catalog_exclusions','nexus_artwork_catalog_roots')""",null).use{
            it.moveToFirst() && it.getInt(0)==5
        }
        val clock=db.rawQuery("PRAGMA table_info(fusion_image_fingerprints)",null).use{c->
            var found=false
            while(c.moveToNext())if(c.getString(1)=="source_modified_ms")found=true
            found
        }
        if(!scopes)null else {
            val fresh=if(clock)FusionArtworkOrder.currentFingerprint else
                "length(f.sha256)=64 AND f.source_size_bytes>0 AND f.source_size_bytes=i.size_bytes AND f.updated_at_ms>=i.scanned_at_ms"
            "($fresh) AND (${NexusArtworkCatalogStore.ELIGIBLE_SCOPE})"
        }
    }

    /** Exact active source binding permits reading an already observed
     * digest/rating even before the registry has a separate SHA receipt. */
    fun exactCloudDigest(account:String,remoteId:Long,path:String,checksum:String,bytes:Long):String?{
        if(!checksum.matches(Regex("^[0-9a-f]{32}$")))return null
        val current=currentImage?:return null
        return db.rawQuery("SELECT f.sha256 FROM nexus_artwork_catalog_bindings b "+
            "JOIN nexus_artwork_catalog_accounts a ON a.account=b.account JOIN images i ON i.image_id=b.image_id "+
            "JOIN fusion_image_fingerprints f ON f.image_id=i.image_id "+
            "WHERE b.account=? AND b.remote_id=? AND b.path=? AND b.checksum=? AND b.authorized=1 AND b.conflicted=0 "+
            "AND a.authorized=1 AND i.active=1 AND f.source_size_bytes=? AND $current LIMIT 2",
            arrayOf(account,remoteId.toString(),path,checksum,bytes.toString())).use{r->
            if(!r.moveToFirst())null else r.getString(0)?.takeIf{it.matches(Regex("^[0-9a-f]{64}$"))&&!r.moveToNext()}
        }
    }
    private val reviewedRegionSupportAvailable by lazy{
        db.rawQuery("PRAGMA table_info(fusion_e08_region_teaching)",null).use{cursor->
            var found=false;while(cursor.moveToNext())if(cursor.getString(1)=="source_support_json")found=true;found
        }
    }
    private fun reviewedRegions(sha:String,observations:JSONArray){
        val authority=reviewedRegionAuthority?:return
        if(!reviewedRegionSupportAvailable)return
        // Read exact current reviewed positive apertures only, after the
        // underlying image binding and original SHA have been verified.
        // Negative/retired corrections never become detail supervision;
        // no acquired embeddings, model parameters or full pixels are copied.
        val found=rows("""SELECT edition,authority,source_sha,aperture,scope,term,positive,proof,event,source_support_json
            FROM fusion_e08_region_teaching WHERE edition=? AND authority=? AND source_sha=? AND scope='subject' AND positive=1
            AND source_support_json<>'null' ORDER BY aperture,term""",authority.edition,authority.authority.toString(),sha)
        for(i in 0 until found.length()){
            val row=found.getJSONObject(i);val support=row.optJSONObject("source_support_json")?:continue
            if(support.optString("schema")!="nexus.reviewed-source-region/1"||support.optString("sourceSha256")!=sha||
                support.optString("aperture")!=row.getString("aperture")||support.opt("actualOriginalSupport")!=true||
                support.opt("claimsCanonicalTruth")!=false)continue
            observations.put(JSONObject().put("scope","reviewed-region").put("sourceTable","fusion_e08_region_teaching").put("record",row))
        }
    }
    fun imageEvidence(account:String,remoteId:Long,path:String,checksum:String,uri:String,sha:String,bytes:Long):JSONObject{
        val associations=JSONArray();val observations=JSONArray();val corrections=JSONArray()
        val out=JSONObject().put("canonicalAssociations",associations).put("observations",observations)
            .put("corrections",corrections)
        val current=currentImage?:return out.put("knowledgeStatus","source-authority-unavailable")
        val sql=if(remoteId>0)
            "SELECT i.image_id,i.width,i.height,f.pixel_width,f.pixel_height,f.updated_at_ms "+
                "FROM nexus_artwork_catalog_bindings b JOIN nexus_artwork_catalog_accounts a ON a.account=b.account "+
                "JOIN images i ON i.image_id=b.image_id JOIN fusion_image_fingerprints f ON f.image_id=i.image_id "+
                "WHERE b.account=? AND b.remote_id=? AND b.path=? AND b.checksum=? AND b.authorized=1 AND b.conflicted=0 "+
                "AND a.authorized=1 AND i.active=1 AND f.sha256=? AND f.source_size_bytes=? AND $current LIMIT 2"
        else "SELECT i.image_id,i.width,i.height,f.pixel_width,f.pixel_height,f.updated_at_ms "+
                "FROM images i JOIN fusion_image_fingerprints f ON f.image_id=i.image_id "+
                "WHERE i.uri=? AND i.active=1 AND f.sha256=? AND f.source_size_bytes=? AND $current LIMIT 2"
        val args=if(remoteId>0)arrayOf(account,remoteId.toString(),path,checksum,sha,bytes.toString())
            else arrayOf(uri,sha,bytes.toString())
        var id:String?=null
        db.rawQuery(sql,args).use{c->
            if(c.moveToFirst()){
                val evidence=row(c)
                if(!c.moveToNext()){
                    id=evidence.getLong("image_id").toString()
                    out.put("fingerprintMetadata",evidence)
                }else out.put("knowledgeStatus","ambiguous-source-binding")
            }
        }
        // Only a genuinely absent registration may consult the old
        // content-addressed alias. Never substitute it for a present but
        // disabled, stale or otherwise ineligible selected location.
        if(id==null && remoteId<=0 && db.rawQuery("SELECT 1 FROM images WHERE uri=? LIMIT 1",
                arrayOf(uri)).use{it.moveToFirst()})
            return out.put("knowledgeStatus","selected-binding-unavailable")
        val image=id?:return out.put("knowledgeStatus",out.optString("knowledgeStatus","unindexed-or-unverified-binding"))
        out.put("knowledgeStatus","exact-source-and-digest-bound")
        for((table,key) in listOf("fusion_image_series" to "series_code",
                "fusion_image_characters" to "character_id","fusion_image_outfits" to "outfit_id",
                "fusion_image_weapons" to "weapon_id","fusion_image_artists" to "artist_id")){
            val found=rows("SELECT "+key+",confidence,source,added_at_ms FROM "+table+" WHERE image_id=? ORDER BY "+key,image)
            for(i in 0 until found.length())associations.put(JSONObject().put("scope","image")
                .put("sourceTable",table).put("record",found.get(i)))
        }
        for((table,query) in listOf(
            "fusion_image_tags" to "SELECT tag_id,confidence,source,added_at_ms FROM fusion_image_tags WHERE image_id=? ORDER BY tag_id",
            "fusion_image_canonical_tags" to "SELECT tag_id,tag_name,tag_scope,confidence,source,added_at_ms FROM fusion_image_canonical_tags WHERE image_id=? ORDER BY tag_id,tag_scope",
            "fusion_image_subjects" to "SELECT subject_index,prominence,observations_json,candidates_json,resolved_character_id,resolution_confidence,status,updated_at_ms FROM fusion_image_subjects WHERE image_id=? ORDER BY subject_index",
            "fusion_character_visual_evidence" to "SELECT evidence_id,character_id,evidence_kind,attributes_json,validated,weight,added_at_ms FROM fusion_character_visual_evidence WHERE image_id=? ORDER BY evidence_id",
            "fusion_visual_checkpoints" to "SELECT stage,revision,scores_json FROM fusion_visual_checkpoints WHERE image_id=? ORDER BY stage",
            "fusion_image_profiles" to "SELECT metadata_json,updated_at_ms FROM fusion_image_profiles WHERE image_id=?"
        )){
            val found=rows(query,image)
            for(i in 0 until found.length())observations.put(JSONObject().put("scope","image")
                .put("sourceTable",table).put("record",found.get(i)))
        }
        for((table,query) in listOf(
            "fusion_review_decisions" to "SELECT review_type,cause,status,correction_json FROM fusion_review_decisions WHERE image_id=? ORDER BY review_type,cause",
            "review_items" to "SELECT review_id,status,review_type,reason,payload_json,correction_json,last_updated_ms FROM review_items WHERE image_id=? ORDER BY review_id"
        )){
            val found=rows(query,image)
            for(i in 0 until found.length())corrections.put(JSONObject().put("sourceTable",table).put("record",found.get(i)))
        }
        reviewedRegions(sha,observations)
        // Match StandaloneRuntime.manualArtworkRating exactly. A default
        // legacy zero is not an owner rating; an explicit zero is.
        out.put("artworkRatingAuthority",true)
        db.rawQuery("SELECT rating,metadata_json FROM fusion_image_profiles WHERE image_id=?",arrayOf(image)).use{c->
            if(c.moveToFirst()){
                val meta=runCatching{JSONObject(c.getString(1))}.getOrNull()
                val score=c.getInt(0)
                if(meta!=null&&meta.optString("precision_overall_scale")==PersonalRating.SCHEMA&&!meta.optBoolean(ArtworkAutomaticEvidence.REAPPROVAL,false)){
                    val manual=ArtworkAutomaticEvidence.currentOwnerScore(meta,score)
                    val stamp=meta.optLong("precision_overall_updated_at_ms",0)
                    if(manual!=null||(!meta.optBoolean("precision_overall_set",false)&&stamp>0)){
                        val decision=JSONObject().put("score",manual?:JSONObject.NULL).put("kind","owner").put("ratingScale",PersonalRating.SCHEMA)
                            .put("source","Fusion.explicit_precision_overall").put("updatedAtEpochMs",stamp)
                        out.put("ownerRatingDecision",decision)
                        if(manual!=null)out.put("ownerRating",decision)
                    }
                }
            }
        }
        out.put("ratingAuthority","Fusion explicit overall override for exact artwork; generic content scores separate")
        return out
    }
}
