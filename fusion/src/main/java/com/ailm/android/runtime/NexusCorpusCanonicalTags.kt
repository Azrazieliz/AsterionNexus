package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Narrow authoritative transaction adapter for the actual Fusion tag editor.
 * No external canonical replica. The journal and tag mutations commit in
 * the same SQLite transaction. Unsupported semantics are rejected atomically.
 */
class NexusCorpusCanonicalTags(private val helper:LocalDatabase){
    private class Rejected(message:String):IllegalArgumentException(message)
    private fun need(ok:Boolean,message:String){if(!ok)throw Rejected(message)}
    private fun validName(raw:String):String{
        val n=raw.trim().replace(Regex("\\s+")," ")
        need(n==raw&&n.length in 2..100&&n.none{it.isISOControl()},"Use an exact nonempty Fusion tag name")
        return n
    }
    private fun normalize(s:String)=java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    private fun exactKeys(o:JSONObject,allowed:Set<String>){need(o.keys().asSequence().all{it in allowed},"Unsupported canonical field; no fields may be discarded")}
    private fun names(values:JSONArray):List<String>{
        need(values.length()<=64,"Alias budget exceeded")
        return (0 until values.length()).map{
            val v=values.get(it)
            when(v){
                is String->validName(v)
                is JSONObject->{
                    exactKeys(v,setOf("text","locale","scope"))
                    need(v.optString("locale","und") in setOf("","und")&&v.optString("scope").isEmpty(),
                        "Localized or scoped alias requires an authority mapping")
                    validName(v.getString("text"))
                }
                else->throw Rejected("Invalid alias")
            }
        }.distinctBy(::normalize)
    }
    private fun createJournal(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS nexus_canonical_receipts("+
            "authority_epoch TEXT NOT NULL,caller TEXT NOT NULL,mutation_key TEXT NOT NULL,"+
            "mutation_digest TEXT NOT NULL,receipt_json TEXT NOT NULL,created_at_ms INTEGER NOT NULL,"+
            "PRIMARY KEY(authority_epoch,caller,mutation_key))")
        db.execSQL("CREATE TABLE IF NOT EXISTS nexus_canonical_effect_provenance(authority_epoch TEXT NOT NULL,caller TEXT NOT NULL,mutation_key TEXT NOT NULL,mutation_digest TEXT NOT NULL,approved_request_json TEXT NOT NULL,PRIMARY KEY(authority_epoch,caller,mutation_key))")
    }
    private fun prior(db:SQLiteDatabase,epoch:String,caller:String,key:String,digest:String):JSONObject?=
        db.rawQuery("SELECT mutation_digest,receipt_json FROM nexus_canonical_receipts WHERE authority_epoch=? AND caller=? AND mutation_key=?",
            arrayOf(epoch,caller,key)).use{
            if(!it.moveToFirst())null
            else if(it.getString(0)!=digest)base(key,digest,"conflict").put("reason","Idempotency key already binds different effects")
            else JSONObject(it.getString(1))
        }
    private fun base(key:String,digest:String,state:String)=JSONObject().put("idempotencyKey",key).put("mutationDigest",digest).put("state",state)
    private fun record(db:SQLiteDatabase,epoch:String,caller:String,key:String,digest:String,receipt:JSONObject){
        db.execSQL("INSERT INTO nexus_canonical_receipts VALUES(?,?,?,?,?,?)",
            arrayOf(epoch,caller,key,digest,receipt.toString(),System.currentTimeMillis()))
    }
    fun status(epoch:String,caller:String,key:String,digest:String):JSONObject{
        val db=helper.writableDatabase;createJournal(db)
        return prior(db,epoch,caller,key,digest)?:base(key,digest,"pending")
    }
    private fun effect(db:SQLiteDatabase,engine:FusionTaxonomyEngine,operation:JSONObject):Pair<String,String>{
        exactKeys(operation,setOf("operation","arguments","allocateLocally"))
        need(operation.opt("allocateLocally")==false,"Only the installed authority allocates identities")
        val kind=operation.getString("operation")
        need(kind in setOf("add-tag","add-entity","update-entity"),"This authority adapter currently supports Fusion tag add/rename/alias only")
        val args=operation.getJSONObject("arguments")
        exactKeys(args,setOf("operation","canonicalNamespace","canonicalId","entry","changes","intent","contextId","evidence"))
        val family=args.getString("canonicalNamespace")
        need(family.matches(Regex("^[A-Z]{2}$"))&&family !in setOf("CH","SE"),"Only existing tag families are writable")
        val all=engine.allTags(db,refresh=true).filter{it.family==family}
        need(all.isNotEmpty(),"Unknown canonical family")
        val add=kind!="update-entity"
        need(args.optString("operation",if(add)"add" else "update")==if(add)"add" else "update","Conflicting operation semantics")
        val values=args.getJSONObject(if(add)"entry" else "changes")
        exactKeys(values,setOf("canonicalName","aliases","locale","scope"))
        need(values.optString("locale","und") in setOf("","und")&&values.optString("scope").isEmpty(),
            "Unmapped scope or locale; no silent normalization")
        val supplied=if(values.has("aliases"))names(values.getJSONArray("aliases"))else emptyList()
        val name=if(values.has("canonicalName"))validName(values.getString("canonicalName"))else null
        val target=if(add)null else all.singleOrNull{it.id==args.getString("canonicalId")}
        if(!add)need(target!=null,"Canonical tag no longer exists")
        else need(name!=null&&!args.has("canonicalId"),"New tags must not supply allocated identities")
        val proposed=listOfNotNull(name)+supplied
        need(proposed.isNotEmpty(),"No supported canonical change")
        val matching=all.filter{candidate->(listOf(candidate.name)+candidate.aliases).any{old->proposed.any{normalize(it)==normalize(old)}}}
        if(add&&matching.isNotEmpty()){
            val existing=matching.singleOrNull()
            // Never silently equate a different or ambiguous entity with an old one.
            need(existing!=null&&normalize(existing.name)==normalize(name!!)&&
                supplied.all{a->(listOf(existing.name)+existing.aliases).any{normalize(it)==normalize(a)}},"Existing or ambiguous canonical identity; resolve explicitly")
            return family to existing!!.id
        }
        if(!add)need(matching.none{it.id!=target!!.id},"Another canonical tag or alias already owns the requested name")
        val id=if(add){
            val result=engine.createTag(name!!,family)
            check(result["status"]=="created")
            result["id"] as String
        }else target!!.id
        if(!add&&name!=null&&normalize(name)!=normalize(target!!.name)){
            val result=engine.renameTag(id,name);check(result["status"]=="renamed")
        }
        for(alias in supplied){
            val fresh=engine.allTags(db,refresh=true).single{it.id==id}
            if((listOf(fresh.name)+fresh.aliases).none{normalize(it)==normalize(alias)}){
                check(engine.addAlias(id,alias)["status"]=="alias_added")
            }
        }
        return family to id
    }
    /** beginTransaction excludes competing authority edits for the entire CAS.
     * Nested editor transactions use this same helper and SQLite thread. */
    fun mutate(epoch:String,caller:String,key:String,digest:String,mutation:JSONObject,stillAuthorized:()->Unit):JSONObject{
        val db=helper.writableDatabase
        createJournal(db)
        var rejection:String?=null
        db.beginTransaction()
        try{
            stillAuthorized()
            prior(db,epoch,caller,key,digest)?.let{db.setTransactionSuccessful();return it}
            val projection=NexusCorpusFusion(db)
            val previous=projection.taxonomyRevision()
            if(previous!=mutation.getString("expectedRevision")){
                val receipt=base(key,digest,"conflict").put("reason","Canonical source revision changed")
                record(db,epoch,caller,key,digest,receipt);db.setTransactionSuccessful();return receipt
            }
            val operations=mutation.getJSONArray("operations")
            need(operations.length() in 1..16,"Canonical operation budget exceeded")
            val engine=FusionTaxonomyEngine(helper)
            val targets=mutableListOf<Pair<String,String>>()
            for(i in 0 until operations.length()){
                stillAuthorized()
                targets.add(effect(db,engine,operations.getJSONObject(i)))
            }
            val revision=projection.taxonomyRevision()
            val state=if(revision==previous)"unchanged" else "committed"
            val effects=JSONArray()
            for((family,id) in targets)effects.put(JSONObject().put("canonicalNamespace",family).put("canonicalId",id)
                .put("entryRevision",projection.tagRevision(id)).put("state",state))
            val receipt=base(key,digest,state).put("previousRevision",previous).put("revision",revision)
                .put("receiptId",UUID.randomUUID().toString()).put("atomic",true)
                .put("duplicateDetectionPerformed",true).put("relationshipsResolved",true).put("effects",effects)
            stillAuthorized();record(db,epoch,caller,key,digest,receipt)
            val approved=JSONObject(mutation.toString()).apply{remove("ownerAuthorization")}
            db.execSQL("INSERT INTO nexus_canonical_effect_provenance VALUES(?,?,?,?,?)",arrayOf(epoch,caller,key,digest,approved.toString()))
            db.setTransactionSuccessful();return receipt
        }catch(e:Rejected){
            rejection=e.message?:"Unsupported canonical operation"
        }finally{db.endTransaction()}
        // The rejected transaction rolled back all effects, including ID
        // allocations. Persist the exact terminal rejection separately.
        db.beginTransaction()
        try{
            stillAuthorized()
            prior(db,epoch,caller,key,digest)?.let{db.setTransactionSuccessful();return it}
            val receipt=base(key,digest,"rejected").put("reason",rejection)
            record(db,epoch,caller,key,digest,receipt);db.setTransactionSuccessful();return receipt
        }finally{db.endTransaction()}
    }
}
