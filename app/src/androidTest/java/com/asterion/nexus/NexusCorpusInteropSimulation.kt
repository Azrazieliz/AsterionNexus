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
        abandonedOriginalStream()
        status("NEXUS_ABANDONED_ORIGINAL_STREAM_OK")
        val c=instrumentation.targetContext
        registryInventoryRevision(c.cacheDir)
        status("NEXUS_REGISTRY_INVENTORY_DELTA_OK")
        proofRevision(c.cacheDir)
        status("NEXUS_CORPUS_PROOF_FRONTIER_OK")
        retainedFactReuse()
        status("NEXUS_RETAINED_FACT_REUSE_OK")
        registeredVerificationHistory()
        status("NEXUS_REGISTERED_VERIFICATION_HISTORY_OK")
        deviceSubtreeDelta()
        status("NEXUS_DEVICE_SUBTREE_DELTA_OK")
        deviceDirectDirectoryDelta()
        status("NEXUS_DEVICE_DIRECT_DIRECTORY_DELTA_OK")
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
            db.execSQL("UPDATE verification SET state='REVALIDATION_REQUIRED',sha=NULL WHERE inventory_id='b' AND ordinal=2")
            val historical=NexusInventoryReconciliation.summarize(db,listOf("a","b"))
            check(historical.getLong("distinctVerifiedContentHashes")==0L)
            check(historical.getJSONObject("dimensions").getJSONObject("integrity").getLong("historical-revalidation-required")==1L)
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
    private fun retainedFactReuse(){
        android.database.sqlite.SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE inventory(id TEXT PRIMARY KEY,pkg TEXT,signer TEXT,collection_id TEXT,purpose TEXT,state TEXT,next_ordinal INTEGER)")
            db.execSQL("CREATE TABLE inventory_delta(inventory_id TEXT,baseline_id TEXT)")
            db.execSQL("CREATE TABLE device_layout(inventory_id TEXT,complete INTEGER,baseline TEXT)")
            db.execSQL("CREATE TABLE inventory_entries(inventory_id TEXT,ordinal INTEGER,asset_id TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,md5 TEXT,mime TEXT,revision TEXT,display_name TEXT,modified INTEGER,registered_donor TEXT,PRIMARY KEY(inventory_id,ordinal))")
            db.execSQL("CREATE TABLE inventory_facts(inventory_id TEXT,ordinal INTEGER,sha TEXT,availability TEXT,integrity TEXT,provenance TEXT,eligibility TEXT,modality TEXT,PRIMARY KEY(inventory_id,ordinal))")
            db.execSQL("CREATE TABLE fact_progress(inventory_id TEXT PRIMARY KEY,next_ordinal INTEGER,applied_evidence TEXT,target_evidence TEXT DEFAULT '',applied_proof TEXT,target_proof TEXT DEFAULT '')")
            db.execSQL("CREATE TABLE fact_dirty(inventory_id TEXT,ordinal INTEGER,PRIMARY KEY(inventory_id,ordinal))")
            db.execSQL("CREATE TABLE verification(inventory_id TEXT,ordinal INTEGER)")
            NexusInventoryFactReuse.install(db)
            db.execSQL("INSERT INTO inventory VALUES('old','pkg','signer','scope','library_read','READY',4),('new','pkg','signer','scope','library_read','READY',4)")
            db.execSQL("INSERT INTO inventory_delta VALUES('new','old')")
            val epoch=UUID.randomUUID().toString()
            val oldProof=epoch+":7";val currentProof=epoch+":9"
            check(NexusCorpusProofRevision.tracked(oldProof))
            db.execSQL("INSERT INTO fact_progress(inventory_id,next_ordinal,applied_evidence,applied_proof) VALUES('old',4,'none',?)",arrayOf(oldProof))
            fun row(inv:String,ordinal:Int,id:String,revision:String){
                db.execSQL("INSERT INTO inventory_entries VALUES(?,?,?,?,?,10,'','image/png',?,?,1,'')",
                    arrayOf(inv,ordinal,id,ordinal+1,id,revision,id))
            }
            row("old",0,"unchanged","a");row("old",1,"changed","b");row("old",2,"verified","c");row("old",3,"removed","d")
            row("new",0,"unchanged","a");row("new",1,"changed","e");row("new",2,"verified","c");row("new",3,"added","f")
            for(n in 0..3)db.execSQL("INSERT INTO inventory_facts VALUES('old',?,'sha','provider-listed-not-reopened','retained-byte-proof','unknown','authorization-unestablished','image')",arrayOf(n))
            db.execSQL("INSERT INTO verification VALUES('old',2)")
            db.beginTransaction()
            try{
                check(NexusInventoryFactReuse.seed(db,"new",4,"none",currentProof))
                val report=NexusInventoryFactReuse.report(db,"new")!!
                check(report.getLong("initialReusedFacts")==1L&&report.getLong("initialQueuedFacts")==3L)
                check(report.getString("reusedProofFrontier")==oldProof)
                db.rawQuery("SELECT ordinal FROM fact_dirty WHERE inventory_id='new' ORDER BY ordinal",null).use{
                    check(it.moveToFirst()&&it.getInt(0)==1)
                    check(it.moveToNext()&&it.getInt(0)==2)
                    check(it.moveToNext()&&it.getInt(0)==3&&!it.moveToNext())
                }
                db.rawQuery("SELECT COUNT(*) FROM inventory_facts WHERE inventory_id='old'",null).use{check(it.moveToFirst()&&it.getLong(0)==4L)}
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    private fun abandonedOriginalStream(){
        val source=android.os.ParcelFileDescriptor.createPipe()
        val executor=java.util.concurrent.Executors.newSingleThreadExecutor()
        val entered=java.util.concurrent.CountDownLatch(1)
        val released=java.util.concurrent.CountDownLatch(1)
        var transferred=false
        try{
            val reader=NexusSequentialSource.open(executor,source[0],-1,null,null,
                {entered.countDown()},{},{released.countDown()})
            transferred=true
            reader.use{
                check(entered.await(5,java.util.concurrent.TimeUnit.SECONDS))
            }
            // The producer remains open and silent: no write to the output
            // pipe is available to discover that its consumer went away.
            check(released.await(5,java.util.concurrent.TimeUnit.SECONDS))
        }finally{
            source[1].close()
            if(!transferred)source[0].close()
            executor.shutdownNow()
        }
    }
    private fun registeredVerificationHistory(){
        android.database.sqlite.SQLiteDatabase.create(null).use{db->
            db.setForeignKeyConstraintsEnabled(true)
            db.execSQL("CREATE TABLE inventory_entries(inventory_id TEXT,ordinal INTEGER,asset_id TEXT)")
            db.execSQL("CREATE TABLE verification(id TEXT PRIMARY KEY,inventory_id TEXT,ordinal INTEGER,state TEXT,sha TEXT,error TEXT,updated INTEGER)")
            db.execSQL("INSERT INTO inventory_entries VALUES('a',0,'registry-location:1'),('a',1,'terabox:other'),('a',2,'registry-location:2')")
            db.execSQL("INSERT INTO verification VALUES('registered','a',0,'READY','old-sha','',12),('other','a',1,'READY','other-sha','',13),('pending','a',2,'PENDING',NULL,'',14)")
            db.beginTransaction()
            try{NexusRegisteredVerificationHistory.migrate(db);db.setTransactionSuccessful()}finally{db.endTransaction()}
            db.rawQuery("SELECT state,sha FROM verification WHERE id='registered'",null).use{
                check(it.moveToFirst()&&it.getString(0)=="REVALIDATION_REQUIRED"&&it.isNull(1))
            }
            db.rawQuery("SELECT COUNT(*) FROM verification WHERE state='READY'",null).use{check(it.moveToFirst()&&it.getInt(0)==1)}
            val receipt=JSONObject().put("verificationId","registered")
            NexusRegisteredVerificationHistory.append(db,receipt)
            check(receipt.getJSONObject("historicalReceipt").getString("originalSha256")=="old-sha")
            check(receipt.getJSONObject("historicalReceipt").getLong("recordedAtEpochMs")==12L)
            db.execSQL("UPDATE verification SET state='READY',sha='fresh-sha' WHERE id='registered'")
            check(receipt.getJSONObject("historicalReceipt").getString("originalSha256")=="old-sha")
            db.delete("verification","id=?",arrayOf("registered"))
            db.rawQuery("SELECT COUNT(*) FROM registered_verification_history",null).use{check(it.moveToFirst()&&it.getInt(0)==0)}
        }
    }
    private fun registryInventoryRevision(dir:java.io.File){
        val f=java.io.File.createTempFile("corpus-registry-", ".sqlite",dir)
        try{
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(f,null).use{reg->
                reg.execSQL("CREATE TABLE locations(id INTEGER PRIMARY KEY,sha256 TEXT,display_name TEXT,source_kind TEXT)")
                reg.execSQL("CREATE INDEX locations_sha ON locations(sha256)")
                reg.execSQL("CREATE TABLE originals(sha256 TEXT PRIMARY KEY,mime TEXT,byte_length INTEGER,verified_at INTEGER)")
                reg.execSQL("CREATE TABLE publication_staging(sha256 TEXT PRIMARY KEY)")
                val sha=NexusCorpusProtocol.digest("original")
                reg.execSQL("INSERT INTO originals VALUES(?,?,?,?)",arrayOf(sha,"image/png",42,100))
                reg.execSQL("INSERT INTO locations VALUES(1,?,'one','device')",arrayOf(sha))
                reg.execSQL("INSERT INTO locations VALUES(2,?,'two','download')",arrayOf(sha))
                check(NexusRegistryInventoryRevision.stamp(reg)==null)
                NexusRegistryInventoryRevision.install(reg)
                val before=NexusRegistryInventoryRevision.stamp(reg)!!
                reg.beginTransaction()
                try{reg.execSQL("UPDATE locations SET display_name='rolled-back' WHERE id=1")}finally{reg.endTransaction()}
                check(NexusRegistryInventoryRevision.stamp(reg)!!.revision==before.revision)
                reg.execSQL("UPDATE locations SET display_name='renamed' WHERE id=1")
                reg.execSQL("DELETE FROM locations WHERE id=2")
                reg.execSQL("INSERT INTO locations VALUES(3,?,'third','device')",arrayOf(sha))
                reg.execSQL("INSERT INTO publication_staging VALUES(?)",arrayOf(sha))
                val hidden=NexusRegistryInventoryRevision.stamp(reg)!!
                NexusRegistryInventoryRevision.changes(reg,before.revision,hidden.revision).use{r->
                    val ids=mutableListOf<Long>()
                    while(r.moveToNext()){ids.add(r.getLong(0));check(r.isNull(1))}
                    check(ids==listOf(1L,2L,3L))
                }
                reg.execSQL("DELETE FROM publication_staging")
                val after=NexusRegistryInventoryRevision.stamp(reg)!!
                check(after.epoch==before.epoch&&after.revision>hidden.revision)
                android.database.sqlite.SQLiteDatabase.create(null).use{db->
                    db.execSQL("CREATE TABLE inventory_entries(inventory_id TEXT,ordinal INTEGER,asset_id TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,md5 TEXT,mime TEXT,revision TEXT,display_name TEXT,modified INTEGER,registered_donor TEXT,PRIMARY KEY(inventory_id,ordinal))")
                    fun row(id:Long,name:String,donor:String)=NexusCorpusInventory.Entry(0,"registry-location:"+id,id,id.toString()+":"+sha,42,"","image/png",NexusRegisteredSource.revision(id,sha,42),name,100,donor)
                    for(id in 1L..2L){
                        val e=row(id,if(id==1L)"one" else "two",if(id==1L)"device" else "download")
                        db.execSQL("INSERT INTO inventory_entries VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",arrayOf("old",id-1,e.id,e.fsId,e.path,e.bytes,e.md5,e.mime,e.revision,e.name,e.modified,e.registeredDonor))
                    }
                    NexusRegistryInventoryDelta.stage(db)
                    try{
                        NexusRegistryInventoryRevision.changes(reg,before.revision,after.revision).use{r->
                            while(r.moveToNext()){
                                val id=r.getLong(0)
                                NexusRegistryInventoryDelta.touch(db,id,if(r.isNull(1))null else row(id,r.getString(3),r.getString(7)))
                            }
                        }
                        val counts=NexusRegistryInventoryDelta.materialize(db,"new","old",2)
                        check(counts.getLong("population")==2L&&counts.getLong("added")==1L&&counts.getLong("updated")==1L&&counts.getLong("removed")==1L)
                        db.rawQuery("SELECT fs_id,display_name FROM inventory_entries WHERE inventory_id='new' ORDER BY ordinal",null).use{
                            check(it.moveToNext()&&it.getLong(0)==1L&&it.getString(1)=="renamed")
                            check(it.moveToNext()&&it.getLong(0)==3L&&!it.moveToNext())
                        }
                        db.rawQuery("SELECT display_name FROM inventory_entries WHERE inventory_id='old' ORDER BY ordinal",null).use{
                            check(it.moveToNext()&&it.getString(0)=="one")
                            check(it.moveToNext()&&it.getString(0)=="two")
                        }
                    }finally{NexusRegistryInventoryDelta.drop(db)}
                }
            }
        }finally{android.database.sqlite.SQLiteDatabase.deleteDatabase(f)}
    }
    private fun proofRevision(dir:java.io.File){
        val f=java.io.File.createTempFile("corpus-proof-", ".sqlite",dir)
        try{
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(f,null).use{db->
                db.execSQL("CREATE TABLE device_content_proofs(tree_uri TEXT,document_id TEXT,sha256 TEXT,PRIMARY KEY(tree_uri,document_id))")
                db.execSQL("CREATE TABLE remote_content_proofs(account TEXT,fs_id INTEGER,sha256 TEXT,PRIMARY KEY(account,fs_id))")
                db.execSQL("CREATE TABLE remote_locations(account TEXT,fs_id INTEGER,sha256 TEXT,PRIMARY KEY(account,fs_id))")
                for(table in listOf("local_evictions","locations","originals","publication_staging"))
                    db.execSQL("CREATE TABLE "+table+"(sha256 TEXT PRIMARY KEY)")
                check(NexusCorpusProofRevision.stamp(db)=="untracked")
                NexusCorpusProofRevision.install(db)
                val before=NexusCorpusProofRevision.stamp(db)
                check(NexusCorpusProofRevision.tracked(before))
                db.execSQL("INSERT INTO device_content_proofs VALUES('tree-a','same-id','a')")
                db.execSQL("INSERT OR REPLACE INTO device_content_proofs VALUES('tree-a','same-id','b')")
                db.execSQL("INSERT INTO device_content_proofs VALUES('tree-b','same-id','b')")
                db.execSQL("INSERT OR IGNORE INTO remote_locations VALUES('account-a',31,'a')")
                db.execSQL("INSERT OR REPLACE INTO remote_content_proofs VALUES('account-a',31,'a')")
                db.execSQL("UPDATE remote_locations SET account='account-b',sha256='b' WHERE account='account-a'")
                db.execSQL("INSERT INTO local_evictions VALUES('c')")
                val after=NexusCorpusProofRevision.stamp(db)
                fun keys(kind:String,scope:String):List<String>{
                    return NexusCorpusProofRevision.changed(db,kind,scope,before.substringAfter(':').toLong(),after.substringAfter(':').toLong(),"",100).use{r->
                        buildList{while(r.moveToNext())add(r.getString(0))}
                    }
                }
                check(keys("device-tree","tree-a")==listOf("same-id"))
                check(keys("device-tree","tree-b")==listOf("same-id"))
                check(keys("device-tree","tree-c").isEmpty())
                check(keys("terabox","account-a")==listOf("31"))
                check(keys("terabox","account-b")==listOf("31"))
                check(keys("registry-all","")==listOf("a","b","c"))
                db.beginTransaction()
                try{db.execSQL("DELETE FROM device_content_proofs")}finally{db.endTransaction()}
                check(NexusCorpusProofRevision.stamp(db)==after)
                db.execSQL("DELETE FROM remote_content_proofs WHERE account='account-a'")
                check(NexusCorpusProofRevision.stamp(db)!=after)
                NexusCorpusProofRevision.install(db)
                check(NexusCorpusProofRevision.tracked(NexusCorpusProofRevision.stamp(db)))
            }
        }finally{android.database.sqlite.SQLiteDatabase.deleteDatabase(f)}
    }

    private fun deviceDirectDirectoryDelta(){
        val d=NexusDeviceInventoryDelta
        val direct=NexusDeviceDirectoryDelta
        android.database.sqlite.SQLiteDatabase.create(null).use{db->
            db.setForeignKeyConstraintsEnabled(true)
            db.execSQL("CREATE TABLE inventory(id TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE folders(id INTEGER PRIMARY KEY AUTOINCREMENT,inventory_id TEXT,path TEXT,page INTEGER DEFAULT 1,complete INTEGER DEFAULT 0,boundary TEXT DEFAULT '',UNIQUE(inventory_id,path))")
            db.execSQL("CREATE TABLE inventory_entries(inventory_id TEXT,ordinal INTEGER,asset_id TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,md5 TEXT,mime TEXT,revision TEXT,display_name TEXT,modified INTEGER,registered_donor TEXT,PRIMARY KEY(inventory_id,ordinal),UNIQUE(inventory_id,asset_id),UNIQUE(inventory_id,path))")
            d.install(db);direct.install(db)
            db.execSQL("INSERT INTO inventory VALUES('base'),('next')")
            d.begin(db,"base","root")
            d.member(db,"base","root","keep-directory",true)
            d.member(db,"base","root","remove-directory",true)
            d.member(db,"base","root","edited-file",false)
            d.member(db,"base","keep-directory","nested-kept",false)
            d.member(db,"base","remove-directory","nested-removed",false)
            val tree="content://fixture/tree/root"
            for((index,child) in listOf("edited-file","nested-kept","nested-removed").withIndex()){
                val e=NexusCorpusDevice.Entry(child,child+".png","image/png",10,1)
                db.execSQL("INSERT INTO inventory_entries VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",arrayOf("base",index,
                    NexusCorpusDevice.assetId(tree,child),0,child,10,"",e.mime,NexusCorpusDevice.revision(tree,e),e.name,1,""))
            }
            for(folder in listOf("root","keep-directory","remove-directory"))db.execSQL("INSERT INTO folders(inventory_id,path,complete) VALUES('base',?,1)",arrayOf(folder))
            d.complete(db,"base",3)
            db.execSQL("INSERT INTO device_probe(collection,baseline,target,probe_key,state,updated) VALUES('scope','base','root','probe','READY',1)")
            direct.stage(db,"scope",tree,NexusCorpusDevice.Entry("keep-directory","keep","vnd.android.document/directory",-1,1))
            direct.stage(db,"scope",tree,NexusCorpusDevice.Entry("new-directory","new","vnd.android.document/directory",-1,1))
            direct.stage(db,"scope",tree,NexusCorpusDevice.Entry("edited-file","edited.png","image/png",12,2))
            check(direct.changed(db,"scope","base","root"))
            db.beginTransaction()
            try{
                check(direct.seed(db,"next","scope","base","root","probe",3,100,100)==2L)
                db.rawQuery("SELECT path,complete FROM folders WHERE inventory_id='next' ORDER BY path",null).use{
                    check(it.moveToFirst()&&it.getString(0)=="keep-directory"&&it.getInt(1)==1)
                    check(it.moveToNext()&&it.getString(0)=="new-directory"&&it.getInt(1)==0)
                    check(it.moveToNext()&&it.getString(0)=="root"&&it.getInt(1)==1&&!it.moveToNext())
                }
                db.rawQuery("SELECT path,bytes FROM inventory_entries WHERE inventory_id='next' ORDER BY path",null).use{
                    check(it.moveToFirst()&&it.getString(0)=="edited-file"&&it.getLong(1)==12L)
                    check(it.moveToNext()&&it.getString(0)=="nested-kept"&&!it.moveToNext())
                }
                db.execSQL("UPDATE folders SET complete=1 WHERE inventory_id='next'")
                d.complete(db,"next",2)
                val report=d.report(db,"next")!!
                check(report.getString("method")=="device-direct-directory-delta"&&!report.getBoolean("untouchedMetadataReobserved"))
                val counts=report.getJSONObject("delta")
                check(counts.getLong("removed")==1L&&counts.getLong("updated")==1L&&counts.getLong("unchanged")==1L)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    private fun deviceSubtreeDelta(){
        val D=NexusDeviceInventoryDelta
        android.database.sqlite.SQLiteDatabase.create(null).use{db->
            db.setForeignKeyConstraintsEnabled(true)
            db.execSQL("CREATE TABLE inventory(id TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE folders(id INTEGER PRIMARY KEY AUTOINCREMENT,inventory_id TEXT,path TEXT,page INTEGER DEFAULT 1,complete INTEGER DEFAULT 0,boundary TEXT DEFAULT '',UNIQUE(inventory_id,path))")
            db.execSQL("CREATE TABLE inventory_entries(inventory_id TEXT,ordinal INTEGER,asset_id TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,md5 TEXT,mime TEXT,revision TEXT,display_name TEXT,modified INTEGER,registered_donor TEXT,PRIMARY KEY(inventory_id,ordinal),UNIQUE(inventory_id,asset_id),UNIQUE(inventory_id,path))")
            D.install(db)
            db.execSQL("INSERT INTO inventory VALUES('old'),('new')")
            D.begin(db,"old","opaque-root")
            D.member(db,"old","opaque-root","subtree",true)
            D.member(db,"old","opaque-root","other",true)
            D.member(db,"old","subtree","unchanged-name",false)
            D.member(db,"old","subtree","removed",false)
            D.member(db,"old","other","not-path-prefixed",false)
            for(folder in listOf("opaque-root","subtree","other"))db.execSQL("INSERT INTO folders(inventory_id,path,complete) VALUES('old',?,1)",arrayOf(folder))
            fun row(id:String,ordinal:Int,document:String,revision:String,name:String){
                db.execSQL("INSERT INTO inventory_entries VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",arrayOf(id,ordinal,document,0,document,10,"","image/png",revision,name,1,""))
            }
            row("old",0,"unchanged-name","a","old.png");row("old",1,"removed","b","gone.png");row("old",2,"not-path-prefixed","c","keep.png")
            D.complete(db,"old",3)
            db.beginTransaction()
            try{
                check(D.seed(db,"new","old","subtree",3)==1L)
                D.member(db,"new","subtree","unchanged-name",false)
                D.member(db,"new","subtree","added",false)
                row("new",1,"unchanged-name","d","new.png");row("new",2,"added","e","added.png")
                db.execSQL("UPDATE folders SET complete=1 WHERE inventory_id='new' AND path='subtree'")
                D.complete(db,"new",3)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            val report=D.report(db,"new")!!
            check(!report.getBoolean("untouchedMetadataReobserved")&&!report.getBoolean("providerAtomicRevision"))
            val counts=report.getJSONObject("delta")
            check(counts.getLong("added")==1L&&counts.getLong("updated")==1L&&counts.getLong("removed")==1L&&counts.getLong("unchanged")==1L)
            check(db.rawQuery("SELECT COUNT(*) FROM inventory_entries WHERE inventory_id='old'",null).use{it.moveToFirst();it.getInt(0)}==3)
            check(runCatching{D.member(db,"new","subtree","not-path-prefixed",false)}.isFailure)
            check(runCatching{D.member(db,"new","subtree","opaque-root",true)}.isFailure)
        }
    }

}
