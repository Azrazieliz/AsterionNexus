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
                val ids=mutableListOf<String>()
                projection.forEachEntry{ids.add(it.getString("canonicalId"))}
                check(ids==listOf("ZZ001"))
                check(projection.taxonomyRevision()==before)
                check(NexusCorpusCanonicalTags(h).status("fixture-epoch","fixture-caller","unknown",P.digest("unknown")).getString("state")=="pending")
                check(db.rawQuery("SELECT COUNT(*) FROM fusion_tags",null).use{it.moveToFirst();it.getInt(0)}==1)
                check(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='nexus_canonical_receipts'",null).use{it.moveToFirst()})
            }
        }finally{check(c.deleteDatabase(dbName))}
        status("NEXUS_CORPUS_LEGACY_READ_ONLY_SQLITE_OK")
    }
}
