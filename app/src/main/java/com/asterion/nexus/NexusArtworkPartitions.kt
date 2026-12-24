package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.asterion.runtime.NexusAcquisition
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NexusCorpusStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** Derive actual independent E01 populations from the same verified Library.
 * Identity, source-work and registered duplicate/derivative edges define
 * connected components; no file is chosen by content rating or classification.
 * This is a read-only evidence preparation, not a teaching grant or release. */
internal object NexusArtworkPartitions {
    private val p=NexusCorpusProtocol
    private val roles=listOf("construction","development","sealed")
    data class Progress(val status:String,val complete:Boolean=false)
    private fun job(id:String,profile:String)="${profile.lowercase(java.util.Locale.ROOT)}-library-partition-$id"
    fun schedule(c:Context,parent:JSONObject,profile:String="E01"){
        require(parent.getString("state")=="prepared"&&!parent.has("artworkPartitionRole"))
        if(!NexusArtworkLearning.enabled(c,profile))return
        val id=parent.getString("id")
        val request=OneTimeWorkRequestBuilder<NexusArtworkPartitionWorker>().setInputData(workDataOf("parent" to id,"profile" to profile))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(job(id,profile),ExistingWorkPolicy.KEEP,request)
    }
    fun stop(c:Context,profile:String="E01"){for(parent in NexusNativePreparation.records(c).filter{!it.has("artworkPartitionRole")})
        WorkManager.getInstance(c).cancelUniqueWork(job(parent.getString("id"),profile))}
    private class Database(c:Context):SQLiteOpenHelper(c,"nexus-artwork-partition-plan.sqlite",null,3){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE plans(id TEXT PRIMARY KEY,phase INTEGER NOT NULL DEFAULT 0,next_ordinal INTEGER NOT NULL DEFAULT 0,requests TEXT NOT NULL)")
            db.execSQL("CREATE TABLE nodes(plan TEXT NOT NULL,id TEXT NOT NULL,kind TEXT NOT NULL,value TEXT NOT NULL,parent TEXT NOT NULL,component_root TEXT,processed INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(plan,id))")
            db.execSQL("CREATE INDEX artwork_partition_frontier ON nodes(plan,processed,id)")
            db.execSQL("CREATE TABLE assets(plan TEXT NOT NULL,ordinal INTEGER NOT NULL,id TEXT NOT NULL,node TEXT NOT NULL,root TEXT,grouped INTEGER NOT NULL DEFAULT 1,fresh INTEGER NOT NULL DEFAULT 1,direction TEXT NOT NULL DEFAULT '',PRIMARY KEY(plan,ordinal),UNIQUE(plan,id))")
            db.execSQL("CREATE TABLE components(plan TEXT NOT NULL,root TEXT NOT NULL,role TEXT,inherited TEXT,PRIMARY KEY(plan,root))")
            db.execSQL("CREATE TABLE history(node TEXT PRIMARY KEY,role TEXT NOT NULL)")
            priorTables(db)
        }
        private fun priorTables(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE prior_seen(plan TEXT NOT NULL,sha TEXT NOT NULL,direction TEXT NOT NULL,PRIMARY KEY(plan,sha,direction))")
            db.execSQL("CREATE TABLE prior_progress(plan TEXT PRIMARY KEY,next_ordinal INTEGER NOT NULL DEFAULT 0)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            require(old in 1..2&&new==3)
            if(old==1)db.execSQL("ALTER TABLE assets ADD COLUMN grouped INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE assets ADD COLUMN fresh INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE assets ADD COLUMN direction TEXT NOT NULL DEFAULT ''")
            priorTables(db)
        }
    }
    private fun transaction(db:SQLiteDatabase,body:()->Unit){db.beginTransactionNonExclusive();try{body();db.setTransactionSuccessful()}finally{db.endTransaction()}}
    private fun node(db:SQLiteDatabase,plan:String,kind:String,value:String):String{
        require(value.isNotBlank()&&(kind!="sha"||p.sha.matches(value)))
        val id=p.digest(JSONObject().put("kind",kind).put("value",value))
        db.execSQL("INSERT OR IGNORE INTO nodes(plan,id,kind,value,parent) VALUES(?,?,?,?,?)",arrayOf(plan,id,kind,value,id));return id
    }
    private fun root(db:SQLiteDatabase,plan:String,id:String):String{
        fun next(key:String)=db.rawQuery("SELECT parent FROM nodes WHERE plan=? AND id=?",arrayOf(plan,key)).use{require(it.moveToFirst());it.getString(0)}
        var r=id
        while(true){val parent=next(r);if(parent==r)break;require(parent<r){"Invalid Artwork group graph"};r=parent}
        var at=id
        while(at!=r){val parent=next(at);db.execSQL("UPDATE nodes SET parent=? WHERE plan=? AND id=?",arrayOf(r,plan,at));at=parent}
        return r
    }
    private fun link(db:SQLiteDatabase,plan:String,a:String,z:String){
        val one=root(db,plan,a);val two=root(db,plan,z)
        if(one!=two)db.execSQL("UPDATE nodes SET parent=? WHERE plan=? AND id=?",arrayOf(minOf(one,two),plan,maxOf(one,two)))
    }
    private data class Plan(val id:String,val evidence:String,val relations:String,val phase:Int,val requests:JSONObject)
    private fun current(c:Context,plan:Plan){
        require(NexusCorpusEvidence.revision(c)==plan.evidence){"Artwork source groups changed; rebuild the partition"}
        NexusRegistry(c).corpusReadDatabase().use{registry->
            if(android.os.Build.VERSION.SDK_INT>=35)registry.beginTransactionReadOnly()else registry.beginTransactionNonExclusive()
            try{require(NexusRelationRevision.stamp(registry)==plan.relations){"Artwork source relations changed; rebuild the partition"}}finally{registry.endTransaction()}
        }
    }
    private fun build(c:Context,store:NexusCorpusStore,inventory:String,snapshot:String,parent:JSONObject,prior:NexusArtworkTrainingSetup.Prior?,selection:JSONObject,signal:CancellationSignal):Plan{
        val total=parent.getLong("count")
        return NexusRegistry(c).corpusReadDatabase().use{registry->
            if(android.os.Build.VERSION.SDK_INT>=35)registry.beginTransactionReadOnly()else registry.beginTransactionNonExclusive()
            try{NexusCorpusEvidence.Reader(c).use{evidence->
                val relations=NexusRelationRevision.stamp(registry)
                val identity=JSONObject().put("schema","nexus.e01-source-partition/3").put("inventory",inventory).put("snapshot",snapshot)
                    .put("parent",parent.getString("digest")).put("evidence",evidence.revision).put("relations",relations).put("sourceSelection",selection)
                prior?.let{identity.put("incrementalParent",it.proof)}
                val id=p.digest(identity)
                Database(c).use database@{helper->
                    val db=helper.writableDatabase
                    val generated=JSONObject().also{j->roles.forEach{j.put(it,UUID.randomUUID().toString())}}
                    db.execSQL("INSERT OR IGNORE INTO plans(id,requests) VALUES(?,?)",arrayOf(id,generated.toString()))
                    val state=db.rawQuery("SELECT phase,next_ordinal,requests FROM plans WHERE id=?",arrayOf(id)).use{
                        require(it.moveToFirst());Triple(it.getInt(0),it.getLong(1),JSONObject(it.getString(2)))}
                    var phase=state.first;var cursor=state.second
                    // Reuse the already retained metadata of the last real
                    // completely learned construction population. No provider
                    // scan, original download or parameter initialization.
                    if(prior!=null){
                        db.execSQL("INSERT OR IGNORE INTO prior_progress(plan) VALUES(?)",arrayOf(prior.digest))
                        var old=db.rawQuery("SELECT next_ordinal FROM prior_progress WHERE plan=?",arrayOf(prior.digest)).use{require(it.moveToFirst());it.getLong(0)}
                        repeat(4){
                            if(old>=prior.count)return@repeat
                            signal.throwIfCanceled();val page=store.selectedAssets(prior.inventory,prior.snapshot,old,minOf(64L,prior.count-old).toInt())
                            require(page.length()>0)
                            transaction(db){for(i in 0 until page.length()){
                                val a=page.getJSONObject(i);val sha=a.getString("originalSha256");require(p.sha.matches(sha))
                                db.execSQL("INSERT OR IGNORE INTO prior_seen(plan,sha,direction) VALUES(?,?,?)",arrayOf(prior.digest,sha,NexusArtworkTrainingSetup.learnedDirection(a)))
                            };old+=page.length();db.execSQL("UPDATE prior_progress SET next_ordinal=? WHERE plan=?",arrayOf(old,prior.digest))}
                        }
                        if(old<prior.count)return@database Plan(id,evidence.revision,relations,-1,state.third)
                    }
                    if(phase==0){repeat(4){
                        if(phase!=0||cursor>=total)return@repeat
                        signal.throwIfCanceled();val page=store.selectedAssets(inventory,snapshot,cursor,minOf(64L,total-cursor).toInt())
                        transaction(db){for(i in 0 until page.length()){
                            signal.throwIfCanceled();val asset=page.getJSONObject(i);val keys=NexusCorpusEvidence.groupingKeys(asset)
                            val groups=asset.optJSONArray("groups")
                            val included=NexusCorpusStore.artworkFolderMatches(asset,selection)
                            val grouped=included&&!asset.optJSONObject("provenance")?.optString("sourceWork").isNullOrBlank()&&groups!=null&&groups.length()>0&&
                                (0 until groups.length()).all{(groups.opt(it) as? String)?.isNotBlank()==true}
                            NexusCorpusEvidence.checkPinned(evidence,asset)
                            val sha=node(db,id,"sha",asset.getString("originalSha256"))
                            for(key in keys)link(db,id,sha,node(db,id,"key",key))
                            val direction=NexusArtworkTrainingSetup.learnedDirection(asset)
                            val fresh=prior==null||!db.rawQuery("SELECT 1 FROM prior_seen WHERE plan=? AND sha=? AND direction=? LIMIT 1",
                                arrayOf(prior.digest,asset.getString("originalSha256"),direction)).use{it.moveToFirst()}
                            db.execSQL("INSERT INTO assets(plan,ordinal,id,node,grouped,fresh,direction) VALUES(?,?,?,?,?,?,?)",arrayOf(id,cursor+i,asset.getString("assetId"),sha,if(grouped)1 else 0,if(fresh)1 else 0,direction))
                        };cursor+=page.length();if(cursor==total){phase=1;cursor=0};db.execSQL("UPDATE plans SET phase=?,next_ordinal=? WHERE id=?",arrayOf(phase,cursor,id))}
                        if(phase!=0)return@repeat
                    }}else if(phase==1){repeat(4){
                        if(phase!=1)return@repeat
                        signal.throwIfCanceled();val todo=db.rawQuery("SELECT id,kind,value FROM nodes WHERE plan=? AND processed=0 ORDER BY id LIMIT 32",arrayOf(id)).use{rows->
                            buildList{while(rows.moveToNext())add(Triple(rows.getString(0),rows.getString(1),rows.getString(2)))}}
                        transaction(db){for((key,kind,value) in todo){signal.throwIfCanceled()
                            if(kind=="sha"){
                                evidence.keysForShas(listOf(value)){v->link(db,id,key,node(db,id,"key",v))}
                                NexusCorpusPartition.neighbors(registry,listOf(value)){v->link(db,id,key,node(db,id,"sha",v))}
                            }else evidence.shasForKeys(listOf(value)){v->link(db,id,key,node(db,id,"sha",v))}
                            db.execSQL("UPDATE nodes SET processed=1 WHERE plan=? AND id=?",arrayOf(id,key))
                        };if(todo.isEmpty()){phase=2;db.execSQL("UPDATE plans SET phase=2,next_ordinal=0 WHERE id=?",arrayOf(id))}}
                    }}else if(phase==2){repeat(4){
                        if(phase!=2)return@repeat
                        signal.throwIfCanceled();val page=db.rawQuery("SELECT ordinal,node,grouped FROM assets WHERE plan=? AND ordinal>=? ORDER BY ordinal LIMIT 128",arrayOf(id,cursor.toString())).use{rows->
                            buildList{while(rows.moveToNext())add(Triple(rows.getLong(0),rows.getString(1),rows.getInt(2)!=0))}}
                        transaction(db){for((ordinal,node,grouped) in page){val r=root(db,id,node);db.execSQL("UPDATE assets SET root=? WHERE plan=? AND ordinal=?",arrayOf(r,id,ordinal));if(grouped)db.execSQL("INSERT OR IGNORE INTO components(plan,root) VALUES(?,?)",arrayOf(id,r));cursor=ordinal+1}
                            if(cursor==total){phase=3;cursor=0};db.execSQL("UPDATE plans SET phase=?,next_ordinal=? WHERE id=?",arrayOf(phase,cursor,id))}
                    }}else if(phase==3){repeat(4){
                        if(phase!=3)return@repeat
                        signal.throwIfCanceled()
                        val page=db.rawQuery("SELECT rowid,id FROM nodes WHERE plan=? AND rowid>? ORDER BY rowid LIMIT 256",arrayOf(id,cursor.toString())).use{rows->
                            buildList{while(rows.moveToNext())add(rows.getLong(0) to rows.getString(1))}}
                        transaction(db){for((ordinal,node) in page){val r=root(db,id,node)
                            db.execSQL("UPDATE nodes SET component_root=? WHERE plan=? AND id=?",arrayOf(r,id,node))
                            val prior=db.rawQuery("SELECT role FROM history WHERE node=?",arrayOf(node)).use{if(it.moveToFirst())it.getString(0) else null}
                            if(prior!=null)db.rawQuery("SELECT inherited FROM components WHERE plan=? AND root=?",arrayOf(id,r)).use{existing->
                                if(existing.moveToFirst()){
                                    require(existing.isNull(0)||existing.getString(0)==prior){"A newly connected Artwork work group crosses previously independent learning and evaluation populations"}
                                    db.execSQL("UPDATE components SET inherited=? WHERE plan=? AND root=?",arrayOf(prior,id,r))
                                }
                            };cursor=ordinal
                        };if(page.isEmpty()){phase=4;cursor=0};db.execSQL("UPDATE plans SET phase=?,next_ordinal=? WHERE id=?",arrayOf(phase,cursor,id))}
                    }}else if(phase==4){
                        val count=db.rawQuery("SELECT COUNT(*) FROM components WHERE plan=?",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
                        require(count>=3){"Artwork learning needs three actually independent source-work groups"}
                        transaction(db){
                            db.execSQL("UPDATE components SET role=inherited WHERE plan=?",arrayOf(id))
                            for(role in roles){val exists=db.rawQuery("SELECT 1 FROM components WHERE plan=? AND role=? LIMIT 1",arrayOf(id,role)).use{it.moveToFirst()}
                                if(!exists){val next=db.rawQuery("SELECT root FROM components WHERE plan=? AND role IS NULL ORDER BY root LIMIT 1",arrayOf(id)).use{if(it.moveToFirst())it.getString(0) else null}
                                    require(next!=null){"No fresh independent Artwork group is available for $role"}
                                    db.execSQL("UPDATE components SET role=? WHERE plan=? AND root=?",arrayOf(role,id,next))
                                }
                            }
                            // Role assignment is on an actual connected work
                            // component. Existing sealed/development groups
                            // remain independent as new Library items appear.
                            db.execSQL("UPDATE components SET role=CASE WHEN substr(root,1,1) IN ('0','1') THEN 'development' WHEN substr(root,1,1) IN ('2','3') THEN 'sealed' ELSE 'construction' END WHERE plan=? AND role IS NULL",arrayOf(id))
                            phase=5;db.execSQL("UPDATE plans SET phase=5 WHERE id=?",arrayOf(id))
                        }
                    }
                    Plan(id,evidence.revision,relations,phase,state.third)
                }
            }}finally{registry.endTransaction()}
        }
    }
    private fun populationStatus(frontiers:JSONObject):String{
        val deferred=frontiers.getJSONObject("construction").getJSONObject("admission").getJSONObject("artworkPartition").optLong("deferredCount")
        val witness=frontiers.getJSONObject("construction").getJSONObject("admission").getJSONObject("artworkPartition")
        val outside=witness.optLong("excludedCount")
        val changes=if(witness.has("freshConstructionCount"))"${witness.getLong("freshConstructionCount")} new or changed originals · " else ""
        return "Independent Artwork populations ready · "+changes+(if(deferred>0)"$deferred awaiting actual source grouping · " else "")+(if(outside>0)"$outside outside selected folder · " else "")+"preparing Artwork engine setup"
    }
    private fun audit(c:Context,client:NexusCorpusClient,store:NexusCorpusStore,frontiers:JSONObject,signal:CancellationSignal){
        NexusCorpusPartition.audit(c,client,store,JSONObject().put("artwork",frontiers.getJSONObject("construction")),JSONArray(),signal,
            JSONObject().put("development",JSONObject().put("artwork",frontiers.getJSONObject("development")))
                .put("sealed",JSONObject().put("artwork",frontiers.getJSONObject("sealed"))))
    }
    private fun retained(c:Context,parent:JSONObject,prior:NexusArtworkTrainingSetup.Prior?,selection:JSONObject):JSONObject?{
        val sets=NexusNativePreparation.records(c).filter{it.optString("artworkPartitionParent")==parent.getString("id")&&it.optString("state")=="prepared"}
            .groupBy{it.getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition").getString("plan")}
        val rows=sets.values.firstOrNull{rows->rows.size==3&&rows.map{row->row.getString("artworkPartitionRole")}.toSet()==roles.toSet()&&rows.all{row->
            val proof=row.getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition")
            val ppin=proof.optJSONObject("incrementalParent")
            proof.optJSONObject("sourceSelection")?.let{p.same(it,selection)}==true&&
                (if(prior==null)ppin==null else ppin!=null&&p.same(ppin,prior.proof))
        }}?:return null
        return JSONObject().also{frontiers->for(row in rows){NexusNativePreparation.requireLiveConnection(c,row,true);frontiers.put(row.getString("artworkPartitionRole"),row.getJSONObject("frontier"))}}
    }
    /** A bounded activation advances actual metadata, no image pixels are
     * read again and no learning starts. Evaluation remains independently
     * audited by the already existing native acquisition gate. */
    @Synchronized fun advance(c:Context,parentJob:JSONObject,signal:CancellationSignal,profile:String="E01"):Progress{
        require(NexusArtworkLearning.enabled(c,profile)&&parentJob.getString("state")=="prepared"&&!parentJob.has("artworkPartitionRole"))
        val scope=NexusNativePreparation.requireLiveConnection(c,parentJob,true)
        val latest=NexusLibraryInventory.preparedObservation(c,scope.id)
        if(latest==null||latest.key!=parentJob.getString("inventoryKey")||latest.id!=parentJob.optString("reviewedInventoryId"))
            return Progress("Library observation advanced; preparing its current Artwork population",true)
        val full=parentJob.getJSONObject("frontier");val inventory=full.getJSONObject("inventory").getString("inventoryId");val snapshot=full.getString("snapshotId")
        val selection=NexusArtworkTrainingFolder.selection(c,profile,scope.account)
        val prior=NexusArtworkTrainingSetup.prior(c,scope.account,NexusLibraryPreparedTraining.capture(scope,latest).capturePin,signal,profile)
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStore(c,File(c.filesDir,"asterion-native-acquisition.sqlite"),2L*1024*1024*1024).use{store->
            val parent=store.requireObservedAdmission(client,inventory,snapshot)
            // A new unrelated Library relation revision is not a reason to
            // create three more snapshot indexes. Re-audit the immutable
            // retained populations against current actual relationships.
            // A real overlap or stale source still fails the existing audit.
            retained(c,parentJob,prior,selection)?.let{frontiers->
                audit(c,client,store,frontiers,signal)
                return Progress(populationStatus(frontiers),true)
            }
            val plan=build(c,store,inventory,snapshot,parent,prior,selection,signal)
            if(plan.phase<0)return Progress("Comparing new originals with the previously learned Library")
            if(plan.phase<5)return Progress("Grouping verified Artwork originals for independent learning and evaluation")
            current(c,plan);val targets=JSONObject()
            try{for(role in roles){signal.throwIfCanceled()
                val pin=NexusAcquisition.retainEmbeddedVerifiedSnapshot(client,store,inventory,plan.requests.getString(role),null)
                targets.put(role,pin.getString("id"))}}
            catch(e:IOException){if(e.message?.startsWith("E_PARTNER_PENDING:")==true)return Progress("Retaining independent Artwork populations");throw e}
            val admission=Database(c).use{helper->val db=helper.readableDatabase
                store.admitArtworkPartitions(client,inventory,snapshot,plan.id,targets,prior?.proof,selection,{asset->
                    db.rawQuery("SELECT CASE WHEN a.grouped=0 THEN 'deferred' ELSE c.role END,a.fresh FROM assets a LEFT JOIN components c ON c.plan=a.plan AND c.root=a.root WHERE a.plan=? AND a.id=?",arrayOf(plan.id,asset.getString("assetId"))).use{
                        require(it.moveToFirst());val role=it.getString(0)
                        if(prior!=null&&role=="construction")if(it.getInt(1)==1)"construction-new" else "construction-replay" else role
                    }
                },64,8,signal)}
            if(!admission.getBoolean("complete"))return Progress("Admitting independent Artwork populations")
            current(c,plan);val frontiers=JSONObject()
            for(role in roles)frontiers.put(role,JSONObject(full.toString()).put("snapshotRequestId",plan.requests.getString(role))
                .put("snapshotId",targets.getString(role)).put("admission",admission.getJSONObject("roles").getJSONObject(role)).put("complete",true).put("stage","selection-admitted"))
            // Use the existing complete independent work/derivative audit,
            // not the splitter's assignment alone, as the final evidence gate.
            audit(c,client,store,frontiers,signal)
            current(c,plan);signal.throwIfCanceled();require(NexusArtworkLearning.enabled(c,profile))
            Database(c).use{helper->val db=helper.writableDatabase;transaction(db){
                val conflict=db.rawQuery("SELECT 1 FROM history h JOIN nodes n ON n.id=h.node JOIN components c ON c.plan=n.plan AND c.root=n.component_root WHERE n.plan=? AND h.role<>c.role LIMIT 1",arrayOf(plan.id)).use{it.moveToFirst()}
                require(!conflict){"Artwork group assignment changed after independent observation"}
                db.execSQL("INSERT OR IGNORE INTO history(node,role) SELECT n.id,c.role FROM nodes n JOIN components c ON c.plan=n.plan AND c.root=n.component_root WHERE n.plan=?",arrayOf(plan.id))
                // Save the already audited construction census for the next
                // actual numerical successor. No second old-bank traversal
                // when this exact admission becomes the learned predecessor.
                val admitted=frontiers.getJSONObject("construction").getJSONObject("admission")
                val digest=admitted.getString("digest");val expected=admitted.getLong("count")
                val actual=db.rawQuery("SELECT COUNT(*) FROM assets a JOIN components c ON c.plan=a.plan AND c.root=a.root WHERE a.plan=? AND a.grouped=1 AND c.role='construction' AND length(a.direction)=64",arrayOf(plan.id)).use{require(it.moveToFirst());it.getLong(0)}
                require(actual==expected){"Incremental Artwork retained construction census changed"}
                db.execSQL("INSERT OR IGNORE INTO prior_seen(plan,sha,direction) SELECT ?,n.value,a.direction FROM assets a JOIN nodes n ON n.plan=a.plan AND n.id=a.node JOIN components c ON c.plan=a.plan AND c.root=a.root WHERE a.plan=? AND a.grouped=1 AND c.role='construction'",arrayOf(digest,plan.id))
                db.execSQL("INSERT OR REPLACE INTO prior_progress(plan,next_ordinal) VALUES(?,?)",arrayOf(digest,expected))
            }}
            NexusNativePreparation.retainArtworkPartitions(c,parentJob,plan.id,frontiers)
            return Progress(populationStatus(frontiers),true)
        }}
    }
}

class NexusArtworkPartitionWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val id=inputData.getString("parent")?:return Result.failure()
        val profile=inputData.getString("profile")?:"E01"
        val deadline=SystemClock.elapsedRealtime()+7*60*1000L
        return try{
            while(!isStopped&&NexusArtworkLearning.enabled(c,profile)&&SystemClock.elapsedRealtime()<deadline){
                signal.throwIfCanceled()
                val parent=NexusNativePreparation.read(c,id)?:return Result.failure()
                val progress=NexusArtworkPartitions.advance(c,parent,signal,profile)
                NexusArtworkLearning.update(c,progress.status,profile)
                if(progress.complete){NexusArtworkLearning.kick(c,profile);return Result.success()}
                Thread.sleep(1000)
            }
            if(isStopped||!NexusArtworkLearning.enabled(c,profile))Result.success()else Result.retry()
        }catch(e:Exception){
            if(isStopped||signal.isCanceled||!NexusArtworkLearning.enabled(c,profile))Result.success()
            else{NexusArtworkLearning.update(c,"Artwork partition waiting: "+(e.message?:"source unavailable"),profile);Result.retry()}
        }
    }
}
