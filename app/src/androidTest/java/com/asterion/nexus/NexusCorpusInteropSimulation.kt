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
        check(P.inside("/","/direct.png"))
        check(P.inside("/","/Folder/nested.png"))
        check(!P.inside("/","relative"))
        val automatic=NexusCorpusConsent.Scope("fixture","nexus","signer","terabox","fixture","/",
            listOf("library_read"),true,Long.MAX_VALUE,true)
        check(automatic.allowsPurpose("recognition")&&automatic.allowsPurpose("train_owned_candidate"))
        check(automatic.allowsCanonicalRead())
        check(NexusCorpusConsent.inheritedId("terabox","a","/")==NexusCorpusConsent.inheritedId("terabox","a","/"))
        check(NexusCorpusConsent.inheritedId("terabox","a","/")!=NexusCorpusConsent.inheritedId("terabox","b","/"))
        check(runCatching{P.root("/")}.isFailure)
        check(runCatching{P.root("/Authorized/../Other")}.isFailure)
        status("NEXUS_CORPUS_CURSOR_SCOPE_OK")
        val c=instrumentation.targetContext
        // Replacing an edge at the same timestamp and population used to
        // reuse a completed audit. Check legacy reads and the writer epoch.
        val relationFile=java.io.File.createTempFile("corpus-relation-", ".sqlite",c.cacheDir)
        try{
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(relationFile,null).use{ graph->
                graph.execSQL("CREATE TABLE content_relations(output_sha TEXT,source_sha TEXT,kind TEXT,operation TEXT,created_at INTEGER)")
                graph.execSQL("CREATE TABLE pdf_source_receipts(output_sha TEXT,source_sha TEXT,source_bytes INTEGER,format TEXT,created_at INTEGER)")
                graph.execSQL("INSERT INTO content_relations VALUES('a','b','derived_from','fixture',10)")
                val legacy=NexusRelationRevision.stamp(graph)
                graph.execSQL("UPDATE content_relations SET source_sha='c'")
                check(legacy!=NexusRelationRevision.stamp(graph))
                NexusRelationRevision.install(graph)
                val installed=NexusRelationRevision.stamp(graph)
                check(installed==NexusRelationRevision.stamp(graph))
                graph.execSQL("UPDATE content_relations SET source_sha='b'")
                val changed=NexusRelationRevision.stamp(graph)
                check(installed!=changed)
                graph.beginTransaction()
                try{graph.execSQL("DELETE FROM content_relations")}finally{graph.endTransaction()}
                check(changed==NexusRelationRevision.stamp(graph))
                graph.execSQL("INSERT INTO pdf_source_receipts VALUES('a','p',12,'EPUB',10)")
                val pdf=NexusRelationRevision.stamp(graph)
                check(pdf!=changed)
                graph.execSQL("DELETE FROM pdf_source_receipts")
                check(pdf!=NexusRelationRevision.stamp(graph))
            }
        }finally{android.database.sqlite.SQLiteDatabase.deleteDatabase(relationFile)}
        status("NEXUS_CORPUS_RELATION_REVISION_OK")
        android.database.sqlite.SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE inventory_entries(inventory_id TEXT,ordinal INTEGER)")
            db.execSQL("CREATE TABLE inventory_facts(inventory_id TEXT,ordinal INTEGER,sha TEXT,availability TEXT,integrity TEXT,provenance TEXT,eligibility TEXT,modality TEXT)")
            db.execSQL("CREATE TABLE verification(inventory_id TEXT,ordinal INTEGER,state TEXT,sha TEXT)")
            db.execSQL("INSERT INTO inventory_entries VALUES('a',0),('a',1),('b',0),('b',1),('b',2),('historical',0)")
            db.execSQL("INSERT INTO inventory_facts VALUES('a',0,'same','local-present-not-reopened','retained-byte-proof','unknown','authorization-unestablished','image'),('b',0,'same','provider-listed-not-reopened','retained-byte-proof','unknown','authorization-unestablished','image'),('b',1,'old','provider-listed-not-reopened','retained-byte-proof','unknown','authorization-unestablished','image'),('historical',0,'not-current','local-present-not-reopened','retained-byte-proof','unknown','authorization-unestablished','image')")
            db.execSQL("INSERT INTO verification VALUES('b',1,'FAILED',NULL),('b',2,'READY','new')")
            val whole=NexusInventoryReconciliation.summarize(db,listOf("a","b"))
            check(whole.getLong("observedSourceLocations")==5L)
            check(whole.getLong("distinctKnownContentHashes")==2L)
            check(whole.getLong("knownHashesPresentInMultipleSources")==1L)
            check(whole.getLong("locationsWithUnresolvedContentHash")==2L)
            check(whole.getLong("distinctVerifiedContentHashes")==1L)
            check(whole.getJSONObject("dimensions").getJSONObject("integrity").getLong("verification-failed")==1L)
        }
        status("NEXUS_CORPUS_CROSS_SOURCE_RECONCILIATION_OK")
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
                val uri="content://fixture/artwork"
                val sha=P.digest("fixture-original")
                db.execSQL("INSERT INTO images(image_id,uri,filename,folder_uri,size_bytes,width,height,imported_order,scanned_at_ms) VALUES(1,?,?,?,?,?,?,?,?)",
                    arrayOf(uri,"artwork.png","content://fixture/folder",32,4,8,1,now))
                db.execSQL("INSERT OR REPLACE INTO fusion_image_fingerprints(image_id,sha256,source_size_bytes,updated_at_ms) VALUES(1,?,?,?)",
                    arrayOf(sha,32,now))
                db.execSQL("INSERT OR REPLACE INTO fusion_image_profiles(image_id,source_uri,rating,metadata_json,updated_at_ms) VALUES(1,?,0,'{}',?)",arrayOf(uri,now))
                check(projection.imageEvidence("",0,"","",uri,sha,32).optJSONObject("ownerRating")==null)
                db.execSQL("UPDATE fusion_image_profiles SET metadata_json=? WHERE image_id=1",
                    arrayOf(JSONObject().put("precision_overall_set",true).put("precision_overall_updated_at_ms",now).toString()))
                val rated=projection.imageEvidence("",0,"","",uri,sha,32)
                check(rated.optJSONObject("ownerRating")?.getInt("score")==0)
                check(projection.imageEvidence("",0,"","","content://fixture/other",sha,32).optJSONObject("ownerRating")==null)
            }
        }finally{check(c.deleteDatabase(dbName))}
        status("NEXUS_CORPUS_LEGACY_READ_ONLY_SQLITE_OK")
    }
}
