package com.asterion.nexus

import android.app.Instrumentation
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.NexusCorpusCanonicalTags
import com.ailm.android.runtime.NexusCorpusFusion
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Runs in the existing Android acceptance runner against an isolated real
 * SQLite Fusion database, never the owner's installed canonical database.
 * This is not a substitute for live two-package and TeraBox acceptance. */
object NexusCorpusInteropSimulation{
    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        val P=NexusCorpusProtocol
        val pin=JSONObject().put("id","fixture-a").put("queryDigest",P.digest("query"))
        val secret="fixture-private-secret"
        val cursor=P.cursor(pin,secret,"assets",12)
        check(P.ordinal(pin,secret,"assets",cursor)==12L)
        check(runCatching{P.ordinal(pin,"different-secret","assets",cursor)}.isFailure)
        check(runCatching{P.ordinal(pin,secret,"taxonomy",cursor)}.isFailure)
        check(runCatching{P.ordinal(JSONObject(pin.toString()).put("id","fixture-b"),secret,"assets",cursor)}.isFailure)
        check(P.same(JSONObject("{\"b\":2,\"a\":1}"),JSONObject("{\"a\":1,\"b\":2}")))
        check(P.inside("/Authorized","/Authorized/a.png"))
        check(!P.inside("/Authorized","/AuthorizedOther/a.png"))
        check(runCatching{P.root("/")}.isFailure)
        check(runCatching{P.root("/Authorized/../Other")}.isFailure)
        status("NEXUS_CORPUS_CURSOR_SCOPE_OK")
        val c=instrumentation.targetContext
        val dbName="corpus-contract-fixture-"+UUID.randomUUID()+".sqlite"
        try{
            LocalDatabase(c,dbName).use{h->
                val db=h.writableDatabase
                val now=System.currentTimeMillis()
                db.execSQL("INSERT INTO fusion_tags(tag_id,canonical_name,category,created_at_ms,updated_at_ms) VALUES(?,?,?,?,?)",
                    arrayOf("ZZ001","Fixture original tag","Fixture family",now,now))
                val projection=NexusCorpusFusion(db)
                val before=projection.taxonomyRevision()
                val engine=NexusCorpusCanonicalTags(h)
                fun add(name:String)=JSONObject().put("operation","add-entity").put("allocateLocally",false)
                    .put("arguments",JSONObject().put("operation","add").put("canonicalNamespace","ZZ")
                        .put("entry",JSONObject().put("canonicalName",name).put("aliases",JSONArray())))
                fun mutation(key:String,expected:String,ops:JSONArray)=JSONObject().put("idempotencyKey",key)
                    .put("canonicalAuthority",P.AUTHORITY).put("authorityEpoch","fixture-epoch")
                    .put("expectedRevision",expected).put("ownerAuthorization","fixture-only").put("operations",ops)
                fun apply(m:JSONObject)=engine.mutate("fixture-epoch","fixture-caller",m.getString("idempotencyKey"),P.digest(m),m){}
                val first=mutation("fixture-1",before,JSONArray().put(add("Fixture added tag")))
                val committed=apply(first)
                check(committed.getString("state")=="committed")
                val id=committed.getJSONArray("effects").getJSONObject(0).getString("canonicalId")
                check(id=="ZZ002")
                check(P.same(committed,apply(first)))
                check(P.same(committed,engine.status("fixture-epoch","fixture-caller","fixture-1",P.digest(first))))
                val changedKey=JSONObject(first.toString()).put("operations",JSONArray().put(add("Different effects")))
                check(apply(changedKey).getString("state")=="conflict")
                val stale=mutation("fixture-stale",before,JSONArray().put(add("Fixture stale tag")))
                check(apply(stale).getString("state")=="conflict")
                val current=projection.taxonomyRevision()
                val invalid=JSONObject().put("operation","retire-entity").put("allocateLocally",false).put("arguments",JSONObject())
                val rollback=mutation("fixture-rollback",current,JSONArray().put(add("Fixture must roll back")).put(invalid))
                check(apply(rollback).getString("state")=="rejected")
                check(projection.taxonomyRevision()==current)
                check(db.rawQuery("SELECT COUNT(*) FROM fusion_tags",null).use{it.moveToFirst();it.getInt(0)}==2)
                check(engine.status("fixture-epoch","different-caller","fixture-1",P.digest(first)).getString("state")=="pending")
            }
        }finally{check(c.deleteDatabase(dbName))}
        status("NEXUS_CORPUS_CANONICAL_SQLITE_OK")
    }
}
