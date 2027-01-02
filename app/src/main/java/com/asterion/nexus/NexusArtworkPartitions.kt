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
    /** Reuse the exact already audited construction census. Do not select
     * historical hard views that were removed from the current Library. */
    fun <T> withConstructionCensus(c:Context,digest:String,count:Long,body:((String)->Boolean)->T):T?{
        require(p.sha.matches(digest)&&count>0L)
        return Database(c).use{h->val db=h.readableDatabase
            val complete=db.rawQuery("SELECT next_ordinal FROM prior_progress WHERE plan=?",arrayOf(digest)).use{it.moveToFirst()&&it.getLong(0)==count}
            if(!complete)null else body{sha->db.rawQuery("SELECT 1 FROM prior_seen WHERE plan=? AND sha=? LIMIT 1",arrayOf(digest,sha)).use{it.moveToFirst()}}
        }
    }
    /** Cross-profile visual initialization must not contaminate the ordinary
     * independent target comparison. The partition DB retains stable role
     * assignments across Artwork/Realistic plans, including related-work
     * closure. Audit the exact two completed plans against that history. */
    fun foundationPopulation(c:Context,donor:String,target:String,signal:CancellationSignal):Boolean{
        require(p.sha.matches(donor)&&p.sha.matches(target))
        signal.throwIfCanceled()
        return Database(c).use{helper->val db=helper.readableDatabase
            if(android.os.Build.VERSION.SDK_INT>=35)db.beginTransactionReadOnly()else db.beginTransactionNonExclusive()
            try{
                for(plan in setOf(donor,target)){
                    if(!db.rawQuery("SELECT 1 FROM plans WHERE id=? AND phase=5",arrayOf(plan)).use{it.moveToFirst()})return@use false
                    if(db.rawQuery("SELECT 1 FROM nodes n JOIN components c ON c.plan=n.plan AND c.root=n.component_root LEFT JOIN history h ON h.node=n.id WHERE n.plan=? AND (h.role IS NULL OR h.role<>c.role) AND EXISTS(SELECT 1 FROM assets a WHERE a.plan=n.plan AND a.root=n.component_root AND a.grouped=1) LIMIT 1",arrayOf(plan)).use{it.moveToFirst()})return@use false
                    for(role in if(plan==donor&&donor!=target)listOf("construction")else roles){
                        if(!db.rawQuery("SELECT 1 FROM components c JOIN assets a ON a.plan=c.plan AND a.root=c.root WHERE c.plan=? AND c.role=? AND a.grouped=1 LIMIT 1",arrayOf(plan,role)).use{it.moveToFirst()})return@use false
                    }
                    signal.throwIfCanceled()
                }
                !db.rawQuery("SELECT 1 FROM nodes d JOIN components dc ON dc.plan=d.plan AND dc.root=d.component_root JOIN nodes t ON t.id=d.id JOIN components tc ON tc.plan=t.plan AND tc.root=t.component_root WHERE d.plan=? AND t.plan=? AND dc.role='construction' AND tc.role IN ('development','sealed') LIMIT 1",arrayOf(donor,target)).use{it.moveToFirst()}
            }finally{db.endTransaction()}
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
        val rawWriting=selection.optString("kind")=="writing-curriculum"
        val neutralVisual=selection.optString("kind")=="visual-local-laboratory"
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
                            db.execSQL("INSERT INTO assets(plan,ordinal,id,node,grouped,fresh,direction) VALUES(?,?,?,?,?,?,?)",arrayOf(id,cursor+i,asset.getString("assetId"),sha,if(grouped)1 else if(included&&rawWriting)2 else 0,if(fresh)1 else 0,direction))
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
                        if(!rawWriting&&count<3){
                            if(selection.optString("kind")=="geometry-curriculum")throw GeometryInsufficientSources(
                                "Geometry needs three actually independent source-work groups; $count are currently available.")
                            if(selection.optString("kind") in setOf("animation-curriculum","animation-local-laboratory"))
                                throw AnimationInsufficientSources(count.toInt())
                            error("Artwork learning needs three actually independent source-work groups")
                        }
                        transaction(db){
                            db.execSQL("UPDATE components SET role=inherited WHERE plan=?",arrayOf(id))
                            if(rawWriting){
                                // An ungrouped book can teach language, but it
                                // cannot establish an independent held-out work.
                                // Existing development/sealed relationships win.
                                db.execSQL("UPDATE components SET role='construction' WHERE plan=? AND role IS NULL AND root IN(SELECT root FROM assets WHERE plan=? AND grouped=2)",arrayOf(id,id))
                            }
                            val qualifiedCount=if(rawWriting)db.rawQuery("SELECT COUNT(*) FROM components c WHERE c.plan=? AND NOT EXISTS(SELECT 1 FROM assets a WHERE a.plan=c.plan AND a.root=c.root AND a.grouped=2)",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}else count
                            // The finite public starting course needs two
                            // independent construction families for fitting
                            // and a distinct development/sealed family. The
                            // original SHA roster orders selection without
                            // observing any outcomes; inherited roles win.
                            val priority=if(neutralVisual)listOf("sealed","development","construction")else roles
                            if(!rawWriting||qualifiedCount>=3L)for(role in priority){val exists=db.rawQuery("SELECT 1 FROM components WHERE plan=? AND role=? LIMIT 1",arrayOf(id,role)).use{it.moveToFirst()}
                                if(!exists){val sql=if(neutralVisual)
                                    "SELECT c.root FROM components c JOIN assets a ON a.plan=c.plan AND a.root=c.root JOIN nodes n ON n.plan=a.plan AND n.id=a.node WHERE c.plan=? AND c.role IS NULL GROUP BY c.root ORDER BY MAX(n.value) DESC,c.root LIMIT 1"
                                    else "SELECT root FROM components WHERE plan=? AND role IS NULL ORDER BY root LIMIT 1"
                                    val next=db.rawQuery(sql,arrayOf(id)).use{if(it.moveToFirst())it.getString(0) else null}
                                    if(!rawWriting)require(next!=null){"No fresh independent Artwork group is available for $role"}
                                    if(next!=null)db.execSQL("UPDATE components SET role=? WHERE plan=? AND root=?",arrayOf(role,id,next))
                                }
                            }
                            // Role assignment is on an actual connected work
                            // component. Existing sealed/development groups
                            // remain independent as new Library items appear.
                            if(rawWriting||neutralVisual)db.execSQL("UPDATE components SET role='construction' WHERE plan=? AND role IS NULL",arrayOf(id))
                            else db.execSQL("UPDATE components SET role=CASE WHEN substr(root,1,1) IN ('0','1') THEN 'development' WHEN substr(root,1,1) IN ('2','3') THEN 'sealed' ELSE 'construction' END WHERE plan=? AND role IS NULL",arrayOf(id))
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
    data class GeometryProgress(val message:String,val bindings:Map<String,Map<String,JSONObject>>?=null)
    /** Exhausted observed geometry eligibility, distinct from media access,
     * device pressure, cancellation and source-custody failures. */
    class GeometryInsufficientSources(message:String):IllegalStateException(message)
    private val geometryRoles=listOf("geometry","reference-reconstruction","native-surface","solid-depth-construction",
        "reference-correspondence","native-conditioning","surface-codec","surface-flow")
    private val absentGeometryEvidence=listOf("original model has no active geometry window for", "original active model has no supported embedded base-color texture",
        "original UV observation missing", "original static world-surface label not established", "selected geometry span has no visible source-derived study support",
        "original renderer exposed no complete supported reference correspondence target", "original surface boundary topology unresolved",
        "original skin weights do not establish normalized support", "selected geometry normal unresolved",
        "original rig ", "actual original rig ancestor palette", "complete original rig surface target")
    /** Work grouping is shared across curriculum-specific original admissions. */
    @Synchronized fun advanceGeometry(c:Context,parentJob:JSONObject,seed:NexusIndependentGeometrySeed.Edition,signal:CancellationSignal,verifiedFocus:JSONObject?=null):GeometryProgress{
        require(parentJob.optBoolean("geometryOriginalPreparation")&&parentJob.getString("state")=="prepared"&&!parentJob.has("artworkPartitionRole"))
        NexusNativePreparation.requireLiveConnection(c,parentJob,true)
        val full=parentJob.getJSONObject("frontier");val inventory=full.getJSONObject("inventory").getString("inventoryId");val snapshot=full.getString("snapshotId")
        val selection=JSONObject().put("kind","geometry-curriculum").put("sourceRevision",seed.revision).put("eligibilityImplementation","local-bind-palette/2")
        val lab=parentJob.optJSONObject("geometryLabPopulation")
        require(verifiedFocus==null||lab!=null)
        val requestedRoles=NexusGeometryRoleAssignment.focusedCourseRoles(verifiedFocus)
        val courseRoles=geometryRoles.filter{requestedRoles==null||it in requestedRoles}
        require(courseRoles.isNotEmpty())
        val roleMask=courseRoles.fold(0){mask,role->mask or (1 shl geometryRoles.indexOf(role))}
        if(verifiedFocus!=null)selection.put("geometryFocusedSourceRoles",JSONArray(courseRoles.sorted()))
        val labRows=lab?.getJSONArray("items")
        val permitted=labRows?.let{a->(0 until a.length()).associate{a.getJSONObject(it).getString("sha256") to a.getJSONObject(it)}}
        if(permitted!=null)selection.put("labOriginals",JSONArray(permitted.keys.sorted())).put("lab",p.digest(checkNotNull(lab)))
        val recipes=seed.profile.getJSONObject("rolePreparations");require(recipes.keys().asSequence().toSet()==geometryRoles.toSet())
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            val parent=store.requireObservedAdmission(client,inventory,snapshot)
            val plan=build(c,store,inventory,snapshot,parent,null,selection,signal)
            if(plan.phase<5)return GeometryProgress("Grouping original models for independent learning and evaluation")
            current(c,plan)
            Database(c).use{helper->val db=helper.writableDatabase
                db.execSQL("CREATE TABLE IF NOT EXISTS geometry_role_receipts(pin TEXT NOT NULL,role TEXT NOT NULL,sha TEXT NOT NULL,eligible INTEGER NOT NULL,proof TEXT NOT NULL,PRIMARY KEY(pin,role,sha))")
                db.execSQL("CREATE TABLE IF NOT EXISTS geometry_role_census(plan TEXT NOT NULL,role TEXT NOT NULL,asset TEXT NOT NULL,eligible INTEGER NOT NULL,proof TEXT NOT NULL,PRIMARY KEY(plan,role,asset))")
                db.execSQL("CREATE TABLE IF NOT EXISTS geometry_role_balance(plan TEXT PRIMARY KEY)")
                db.execSQL("CREATE INDEX IF NOT EXISTS geometry_role_census_by_asset ON geometry_role_census(plan,asset,role)")
                db.execSQL("CREATE TABLE IF NOT EXISTS geometry_role_scan(plan TEXT PRIMARY KEY,next_ordinal INTEGER NOT NULL)")
                val nextOrdinal=db.rawQuery("SELECT next_ordinal FROM geometry_role_scan WHERE plan=?",arrayOf(plan.id))
                    .use{r->if(r.moveToFirst())r.getLong(0)else 0L}
                // Study all applicable mechanisms of one exact model
                // together. The former role-major traversal repeatedly
                // reopened, downloaded and imported the same original for
                // each role, and only discovered cross-role feasibility
                // after eight complete Library sweeps.
                val pending=db.rawQuery("SELECT a.ordinal,a.id FROM assets a WHERE a.plan=? AND a.grouped=1 AND a.ordinal>=? AND "+
                    "(SELECT COUNT(*) FROM geometry_role_census g WHERE g.plan=a.plan AND g.asset=a.id)<? ORDER BY a.ordinal LIMIT 4",
                    arrayOf(plan.id,nextOrdinal.toString(),courseRoles.size.toString())).use{r->buildList{while(r.moveToNext())add(r.getLong(0) to r.getString(1))}}
                if(pending.isNotEmpty()){
                    val options=p.copy(seed.admission.trust).put("compute",true).put("edit",false).put("revision",seed.revision)
                        .put("preservedBaselineSha256",seed.sha)
                    NexusNativeTaskOptions.applyOpeningGrant(options,seed.admission)
                    NexusResidentBudget.requireOpening(c,options)
                    data class Study(val role:String,val pin:String,val rows:JSONArray)
                    org.asterion.runtime.NativePackage.openEmbedded(seed.file,options.toString(),client).use{native->
                        signal.setOnCancelListener(native::cancel)
                        try{for((ordinal,id) in pending){
                            signal.throwIfCanceled();current(c,plan)
                            val asset=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0)
                            require(asset.getString("assetId")==id);val sha=asset.getString("originalSha256");require(p.sha.matches(sha))
                            val completed=db.rawQuery("SELECT role FROM geometry_role_census WHERE plan=? AND asset=?",arrayOf(plan.id,id))
                                .use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
                            val studies=mutableListOf<Study>()
                            fun retain(role:String,eligible:Int,proof:String){
                                signal.throwIfCanceled()
                                db.execSQL("INSERT OR IGNORE INTO geometry_role_census(plan,role,asset,eligible,proof) VALUES(?,?,?,?,?)",
                                    arrayOf(plan.id,role,id,eligible,proof))
                            }
                            for(curriculum in courseRoles.filterNot(completed::contains)){
                                val rows=recipes.getJSONArray(curriculum)
                                val sourceRecipe=JSONObject().put("source",seed.sha).put("role",rows)
                                val legacyPin=p.digest(sourceRecipe)
                                val pin=if(curriculum in setOf("geometry","reference-reconstruction"))
                                    p.digest(sourceRecipe.put("eligibilityImplementation","local-bind-palette/2"))else legacyPin
                                if(permitted!=null&&sha !in permitted){
                                    retain(curriculum,0,p.digest("not-selected-lab:"+sha));continue
                                }
                                fun retainedEligibility(key:String,positiveOnly:Boolean=false)=db.rawQuery(
                                    "SELECT eligible,proof FROM geometry_role_receipts WHERE pin=? AND role=? AND sha=?"+
                                        if(positiveOnly)" AND eligible=1"else "",arrayOf(key,curriculum,sha)).use{r->if(r.moveToFirst())r.getInt(0) to r.getString(1)else null}
                                val previous=retainedEligibility(pin)?:if(pin!=legacyPin)retainedEligibility(legacyPin,true)else null
                                if(previous!=null)retain(curriculum,previous.first,previous.second)
                                else studies.add(Study(curriculum,pin,rows))
                            }
                            // The verified original import and authority are
                            // shared, not the role observations. Each actual
                            // native operation/selection still has its own
                            // receipt, and commits immediately on completion.
                            if(studies.isNotEmpty())store.withOriginalPreparation(client,native,snapshot,id,"library_read",seed.revision,
                                seed.profile.getJSONObject("geometryTexturePolicy").getLong("maximumOriginalBytes"),signal){source->
                                for(study in studies){
                                    signal.throwIfCanceled()
                                    val receipts=JSONArray();var eligible=1
                                    try{for(i in 0 until study.rows.length()){
                                        val r=study.rows.getJSONObject(i);val s=JSONObject(r.getJSONObject("selection").toString()).put("geometryEligibilityOnly",true)
                                        val observed=source.prepare(r.getString("operation"),s)
                                        val obs=observed.getJSONObject("observation");require(obs.getJSONObject("fields").length()==0)
                                        require(obs.getJSONObject("source").optJSONObject("spatialObservation")!=null)
                                        receipts.put(p.digest(JSONObject().put("source",obs.getJSONObject("source").getJSONObject("spatialObservation")).put("original",sha).put("recipe",r)))
                                    }}catch(e:IOException){
                                        signal.throwIfCanceled()
                                        val message=generateSequence<Throwable>(e){it.cause}.mapNotNull{it.message}.joinToString(" | ")
                                        if(absentGeometryEvidence.none{message.contains("E_EVIDENCE: "+it)})throw e
                                        eligible=0;receipts.put(p.digest(JSONObject().put("original",sha).put("role",study.role).put("actualAbsence",message.take(2048))))
                                    }
                                    signal.throwIfCanceled();val proof=p.digest(receipts.toString())
                                    db.execSQL("INSERT OR IGNORE INTO geometry_role_receipts(pin,role,sha,eligible,proof) VALUES(?,?,?,?,?)",arrayOf(study.pin,study.role,sha,eligible,proof))
                                    retain(study.role,eligible,proof)
                                }
                                Unit
                            }
                            // Every role is committed independently before the
                            // cursor advances. A cancellation or failed study
                            // can leave a partly observed original, never a
                            // skipped one. Old role-major censuses are reused
                            // without repeatedly scanning their mature prefix.
                            transaction(db){
                                val actual=db.rawQuery("SELECT role FROM geometry_role_census WHERE plan=? AND asset=?",arrayOf(plan.id,id))
                                    .use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
                                require(actual==courseRoles.toSet())
                                db.execSQL("INSERT OR REPLACE INTO geometry_role_scan(plan,next_ordinal) VALUES(?,?)",arrayOf(plan.id,Math.addExact(ordinal,1L)))
                            }
                        }}finally{signal.setOnCancelListener(null)}
                    }
                    return GeometryProgress("Inspecting genuine geometry originals once across their supported roles")
                }
                val balanced=db.rawQuery("SELECT 1 FROM geometry_role_balance WHERE plan=?",arrayOf(plan.id)).use{it.moveToFirst()}
                if(!balanced){
                    val masks=linkedMapOf<String,Int>()
                    db.rawQuery("SELECT DISTINCT a.root,g.role FROM assets a JOIN geometry_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? AND a.grouped=1 AND g.eligible=1",arrayOf(plan.id)).use{r->while(r.moveToNext()){
                        signal.throwIfCanceled();val root=r.getString(0);val bit=geometryRoles.indexOf(r.getString(1));require(bit>=0);masks[root]=(masks[root]?:0) or (1 shl bit)
                    }}
                    val observedGroups=db.rawQuery("SELECT root,inherited FROM components WHERE plan=? ORDER BY root",arrayOf(plan.id)).use{r->buildList{while(r.moveToNext()){
                        signal.throwIfCanceled();val id=r.getString(0);add(NexusGeometryRoleAssignment.Group(id,masks[id]?:0,if(r.isNull(1))null else r.getString(1)))
                    }}}
                    val requested=linkedMapOf<String,MutableSet<String>>()
                    if(lab?.optInt("curriculumVersion",0)==NexusGeometryLabDataset.POPULATION_VERSION){
                        val sources=NexusNeutralGeometryDataset.sources(c)
                        val reservations=NexusNeutralGeometryDataset.reservations(sources)
                        for(source in sources){
                            signal.throwIfCanceled();val row=checkNotNull(permitted?.get(source.sha))
                            require(p.same(row.getJSONObject("descriptor"),source.wire())&&row.getString("family")==source.familyGroup()&&row.getString("work")==source.workGroup())
                            val root=db.rawQuery("SELECT a.root FROM assets a JOIN nodes n ON n.plan=a.plan AND n.id=a.node WHERE a.plan=? AND a.grouped=1 AND n.kind='sha' AND n.value=? LIMIT 1",
                                arrayOf(plan.id,source.sha)).use{r->if(r.moveToFirst())r.getString(0)else null}
                            if(root!=null)requested.getOrPut(root){linkedSetOf()}.add(reservations.getValue(source.sha))
                        }
                    }
                    val groups=NexusGeometryRoleAssignment.withReservations(observedGroups,requested)
                    val assignments=NexusGeometryRoleAssignment.solveSubset(groups,roleMask,signal::throwIfCanceled)?:run{
                        val missing=NexusGeometryRoleAssignment.shortfalls(groups).filter{roleMask and (1 shl it.role)!=0}
                        val detail=if(missing.isEmpty())"Every role has enough individual works, but their existing group assignments cannot jointly cover independent training and evaluation."
                        else missing.joinToString("; "){m->"${geometryRoles[m.role]} has ${m.independentGroups} independent eligible works (${m.unassignedGroups} unassigned, ${m.missingPartitions.size} unfilled roles)"}
                        throw GeometryInsufficientSources("Geometry learning sources: $detail. Existing original measurements are retained.")
                    }
                    transaction(db){for((root,role) in assignments)db.execSQL("UPDATE components SET role=? WHERE plan=? AND root=?",arrayOf(role,plan.id,root));db.execSQL("INSERT INTO geometry_role_balance(plan) VALUES(?)",arrayOf(plan.id))}
                }
                val bound=linkedMapOf<String,Map<String,JSONObject>>()
                for(curriculum in courseRoles){
                    signal.throwIfCanceled();current(c,plan)
                    val retainedRows=NexusNativePreparation.records(c).filter{row->row.optString("artworkPartitionParent")==parentJob.getString("id")&&row.optString("state")=="prepared"&&
                        row.optJSONObject("frontier")?.optJSONObject("admission")?.optJSONObject("artworkPartition")?.optJSONObject("sourceSelection")?.let{it.optString("kind")=="geometry-role"&&it.optString("curriculum")==curriculum&&it.optString("groupPlan")==plan.id&&it.optString("sourceRevision")==seed.revision}==true}
                    if(retainedRows.size==3&&retainedRows.map{it.getString("artworkPartitionRole")}.toSet()==roles.toSet()){
                        bound[curriculum]=retainedRows.associate{it.getString("artworkPartitionRole") to NexusArtworkTrainingSetup.binding(it)};continue
                    }
                    val hash=java.security.MessageDigest.getInstance("SHA-256");var count=0L
                    db.rawQuery("SELECT a.id,g.eligible,g.proof FROM assets a JOIN geometry_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? AND g.role=? ORDER BY a.ordinal",arrayOf(plan.id,curriculum)).use{r->while(r.moveToNext()){
                        signal.throwIfCanceled();hash.update(p.utf8(JSONObject().put("id",r.getString(0)).put("eligible",r.getInt(1)).put("proof",r.getString(2)).toString()+"\n"));if(r.getInt(1)==1)count++
                    }}
                    val census=p.hex(hash.digest())
                    val roleSelection=JSONObject().put("kind","geometry-role").put("curriculum",curriculum).put("census",census).put("groupPlan",plan.id).put("sourceRevision",seed.revision)
                    if(permitted!=null)roleSelection.put("labOriginals",JSONArray(permitted.keys.sorted())).put("lab",p.digest(checkNotNull(lab)))
                    for(role in roles){val n=db.rawQuery("SELECT COUNT(*) FROM assets a JOIN components c ON c.plan=a.plan AND c.root=a.root JOIN geometry_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? AND c.role=? AND g.role=? AND g.eligible=1",arrayOf(plan.id,role,curriculum)).use{r->r.moveToFirst();r.getLong(0)}
                        if(n<=0)throw GeometryInsufficientSources("Geometry $curriculum has $count suitable originals, but no independently grouped $role original. Retained originals and learned state are unchanged.")}
                    val rolePlan=p.digest(roleSelection);val targets=JSONObject();val requests=JSONObject()
                    try{for(role in roles){val id=UUID.nameUUIDFromBytes(p.utf8("E03/$rolePlan/$role")).toString();requests.put(role,id)
                        targets.put(role,NexusAcquisition.retainEmbeddedVerifiedSnapshot(client,store,inventory,id,null).getString("id"))}}
                    catch(e:IOException){if(e.message?.startsWith("E_PARTNER_PENDING:")==true)return GeometryProgress("Retaining original Geometry $curriculum populations");throw e}
                    val admission=store.admitArtworkPartitions(client,inventory,snapshot,rolePlan,targets,null,roleSelection,{asset->
                        db.rawQuery("SELECT a.grouped,c.role,g.eligible FROM assets a LEFT JOIN components c ON c.plan=a.plan AND c.root=a.root LEFT JOIN geometry_role_census g ON g.plan=a.plan AND g.asset=a.id AND g.role=? WHERE a.plan=? AND a.id=?",arrayOf(curriculum,plan.id,asset.getString("assetId"))).use{r->
                            require(r.moveToFirst());if(r.getInt(0)==0)"deferred" else{require(!r.isNull(2));if(r.getInt(2)==0)"excluded-role" else r.getString(1)}}
                    },64,8,signal)
                    if(!admission.getBoolean("complete"))return GeometryProgress("Admitting original Geometry $curriculum populations")
                    current(c,plan);val frontiers=JSONObject();for(role in roles)frontiers.put(role,JSONObject(full.toString()).put("snapshotRequestId",requests.getString(role)).put("snapshotId",targets.getString(role)).put("admission",admission.getJSONObject("roles").getJSONObject(role)).put("complete",true).put("stage","selection-admitted"))
                    audit(c,client,store,frontiers,signal);NexusNativePreparation.retainArtworkPartitions(c,parentJob,rolePlan,frontiers,geometry=true)
                    return GeometryProgress("Prepared separate Geometry $curriculum originals")
                }
                require(bound.keys==courseRoles.toSet());current(c,plan)
                transaction(db){db.execSQL("INSERT OR IGNORE INTO history(node,role) SELECT n.id,c.role FROM nodes n JOIN components c ON c.plan=n.plan AND c.root=n.component_root WHERE n.plan=? AND EXISTS(SELECT 1 FROM assets a WHERE a.plan=n.plan AND a.root=n.component_root AND a.grouped=1"+(if(verifiedFocus!=null)" AND EXISTS(SELECT 1 FROM geometry_role_census g WHERE g.plan=a.plan AND g.asset=a.id AND g.eligible=1)" else "")+")",arrayOf(plan.id))}
                return GeometryProgress("Independent Geometry curriculum populations retained",bound)
            }
        }}
    }

    data class AnimationProgress(val message:String,val bindings:Map<String,JSONObject>?=null)
    /** Video and GIF originals are grouped by actual source work and original
     * identity, just as image/geometry banks are. The three roles remain
     * separate through native observed admission; no training happens here. */
    /** An actual exhausted eligibility census, not a transport/resource
     * problem. The ordinary Train action may proceed with local exercises. */
    class AnimationInsufficientSources(val independentWorks:Int):IllegalStateException(
        "Animation has $independentWorks independent works with an observed multi-frame presentation clock; independent learning and evaluation populations are not established.")
    @Synchronized fun advanceAnimation(c:Context,parentJob:JSONObject,seed:NexusIndependentAnimationSeed.Edition,signal:CancellationSignal,prior:NexusArtworkTrainingSetup.Prior?=null):AnimationProgress{
        require(parentJob.optBoolean("animationOriginalPreparation")&&parentJob.getString("state")=="prepared"&&!parentJob.has("artworkPartitionRole"))
        NexusNativePreparation.requireLiveConnection(c,parentJob,true)
        val full=parentJob.getJSONObject("frontier");val inventory=full.getJSONObject("inventory").getString("inventoryId");val snapshot=full.getString("snapshotId")
        val lab=parentJob.optJSONObject("animationLabPopulation")
        val permitted=lab?.getJSONArray("items")?.let{items->(0 until items.length()).associate{items.getJSONObject(it).getString("sha256") to items.getJSONObject(it)}}
        val base=if(lab==null)NexusArtworkTrainingSetup.animationSelection(c)else JSONObject().put("kind","animation-local-laboratory")
            .put("lab",p.digest(lab)).put("labOriginals",JSONArray(checkNotNull(permitted).keys.sorted())).put("sourceRevision",seed.revision)
        val selection=NexusTrainingEvidencePriority.selection(c,base,prior)
        val travelCourse=prior!=null&&seed.enrollmentSuccessor?.optString("parentRevision")==prior.revision&&
            seed.profile.getJSONObject("animationProfile").optString("nativeSpatialTranslation")=="actual-authored-local-metric-translation/3"
        if(travelCourse)selection.put("spatialTravelCurriculum",true)
        if(seed.enrollmentSuccessor?.optString("parentRevision")!=prior?.revision&&NexusTrainingEvidencePriority.exact(selection.optString(NexusTrainingEvidencePriority.FIELD)))prior?.let{
            NexusAnimationReplayFocus.marker(c,it)?.let{focus->selection.put(NexusAnimationReplayFocus.FIELD,focus)}
        }
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            val parent=store.requireObservedAdmission(client,inventory,snapshot)
            // A new plan may recheck old unsupported GLBs without changing
            // any retained positive video/GLB evidence or other role history.
            val planSelection=p.copy(selection).put("eligibilityImplementation","dense-authored-glb/2")
            val plan=build(c,store,inventory,snapshot,parent,prior,planSelection,signal)
            if(plan.phase<0)return AnimationProgress("Comparing new videos and GIFs with the retained training population")
            if(plan.phase<5)return AnimationProgress("Grouping original moving images for independent learning and evaluation")
            current(c,plan)
            val roleSelection=Database(c).use roleScope@{helper->
                val db=helper.writableDatabase
                db.execSQL("CREATE TABLE IF NOT EXISTS animation_role_receipts(pin TEXT,sha TEXT,eligible INTEGER,proof TEXT,PRIMARY KEY(pin,sha))")
                db.execSQL("CREATE TABLE IF NOT EXISTS animation_role_census(plan TEXT,asset TEXT,eligible INTEGER,proof TEXT,PRIMARY KEY(plan,asset))")
                db.execSQL("CREATE TABLE IF NOT EXISTS animation_role_balance(plan TEXT PRIMARY KEY)")
                db.execSQL("CREATE TABLE IF NOT EXISTS animation_spatial_originals(plan TEXT NOT NULL,asset TEXT NOT NULL,PRIMARY KEY(plan,asset))")
                val sourcePolicy=JSONObject().put("source",seed.sha).put("policy",seed.profile.getJSONObject("animationSourcePolicy"))
                val legacyPin=p.digest(sourcePolicy)
                val expandedGlbPin=p.digest(sourcePolicy.put("eligibilityImplementation","dense-authored-glb/2"))
                val pending=db.rawQuery("SELECT a.ordinal,a.id FROM assets a LEFT JOIN animation_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? AND a.grouped=1 AND g.asset IS NULL ORDER BY a.ordinal LIMIT 8",arrayOf(plan.id)).use{r->buildList{while(r.moveToNext())add(r.getLong(0) to r.getString(1))}}
                if(pending.isNotEmpty()){
                    val options=p.copy(seed.admission.trust).put("compute",true).put("edit",false).put("revision",seed.revision)
                        .put("preservedBaselineSha256",seed.sha).put("mediaScratchBytes",minOf(seed.admission.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.filesDir)))
                    NexusNativeTaskOptions.applyOpeningGrant(options,seed.admission)
                    NexusResidentBudget.requireOpening(c,options)
                    org.asterion.runtime.NativePackage.openEmbedded(seed.file,options.toString(),client).use{native->
                        signal.setOnCancelListener(native::cancel)
                        try{for((ordinal,id)in pending){
                            signal.throwIfCanceled();val asset=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0)
                            require(asset.getString("assetId")==id);val sha=asset.getString("originalSha256");require(p.sha.matches(sha))
                            if(permitted!=null&&sha !in permitted){
                                db.execSQL("INSERT OR IGNORE INTO animation_role_census(plan,asset,eligible,proof) VALUES(?,?,?,?)",
                                    arrayOf(plan.id,id,0,p.digest("not-selected-lab:"+sha)));continue
                            }
                            val pin=if(asset.optString("mime")=="model/gltf-binary")expandedGlbPin else legacyPin
                            fun retainedEligibility(key:String,positiveOnly:Boolean=false)=db.rawQuery(
                                "SELECT eligible,proof FROM animation_role_receipts WHERE pin=? AND sha=?"+
                                    if(positiveOnly)" AND eligible=1"else "",arrayOf(key,sha)).use{r->if(r.moveToFirst())r.getInt(0) to r.getString(1)else null}
                            val priorReceipt=retainedEligibility(pin)?:if(pin!=legacyPin)retainedEligibility(legacyPin,true)else null
                            val result=priorReceipt?:run{
                                var eligible=0
                                val proof=try{
                                    val exact=store.prepare(client,native,snapshot,id,"library_read",seed.profile.getString("preparation"),seed.revision,
                                        JSONObject().put("animationEligibilityOnly",true),minOf(seed.profile.getJSONObject("animationSourcePolicy").getLong("maximumOriginalBytes"),
                                            seed.admission.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.filesDir)/3),signal)
                                    val observed=exact.getJSONObject("observation");require(observed.getJSONObject("fields").length()==0)
                                    val src=observed.getJSONObject("source");val evidence=src.getJSONObject("videoEligibility")
                                    require(src.getString("sha256")==sha&&src.getString("decodedSourceSha256")==sha&&p.sha.matches(evidence.getString("frameClockDigest")))
                                    eligible=if(evidence.getBoolean("eligible"))1 else 0
                                    if(eligible==1&&seed.profile.getJSONObject("animationSourcePolicy").optString("scope")=="actual-original-presentation-clock-and-raster")require(p.sha.matches(evidence.getString("sampleDigest")))
                                    p.digest(JSONObject().put("original",sha).put("actualPresentation",evidence))
                                }catch(e:IOException){
                                    val error=generateSequence<Throwable>(e){it.cause}.mapNotNull{it.message}.joinToString(" | ")
                                    // Only actual technical non-observability is an
                                    // eligibility result. Transient resources,
                                    // network, access or cancellation remain pending.
                                    if(!error.contains("E_CAPABILITY:")&&!error.contains("E_CLOCK:"))throw e
                                    p.digest(JSONObject().put("original",sha).put("actualTechnicalAbsence",error.take(2048)))
                                }
                                db.execSQL("INSERT OR IGNORE INTO animation_role_receipts(pin,sha,eligible,proof) VALUES(?,?,?,?)",arrayOf(pin,sha,eligible,proof))
                                eligible to proof
                            }
                            if(travelCourse&&result.first==1&&asset.optString("mime")=="model/gltf-binary")db.execSQL(
                                "INSERT OR IGNORE INTO animation_spatial_originals(plan,asset) VALUES(?,?)",arrayOf(plan.id,id))
                            db.execSQL("INSERT OR IGNORE INTO animation_role_census(plan,asset,eligible,proof) VALUES(?,?,?,?)",arrayOf(plan.id,id,result.first,result.second))
                        }}finally{signal.setOnCancelListener(null)}
                    }
                    return@roleScope null
                }
                if(!db.rawQuery("SELECT 1 FROM animation_role_balance WHERE plan=?",arrayOf(plan.id)).use{it.moveToFirst()}){
                    val eligible=db.rawQuery("SELECT DISTINCT a.root FROM assets a JOIN animation_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? AND g.eligible=1",arrayOf(plan.id)).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
                    val currentPublicLab=lab?.optInt("curriculumVersion",0)==NexusAnimationLabDataset.VERSION
                    val named=hashSetOf<String>()
                    if(currentPublicLab)for((sha,row) in checkNotNull(permitted)){
                        if(row.getString("source")=="authored-independent-exercise"||row.getString("source")=="independent-public-animation-original"&&row.optBoolean("authoredActionAvailable")){
                            db.rawQuery("SELECT a.root FROM assets a JOIN nodes n ON n.plan=a.plan AND n.id=a.node JOIN animation_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? AND a.grouped=1 AND n.kind='sha' AND n.value=? AND g.eligible=1 LIMIT 1",
                                arrayOf(plan.id,sha)).use{r->if(r.moveToFirst())named.add(r.getString(0))}
                        }
                    }
                    val observedGroups=db.rawQuery("SELECT root,inherited FROM components WHERE plan=? ORDER BY root",arrayOf(plan.id)).use{r->buildList{while(r.moveToNext()){
                        val id=r.getString(0);val mask=if(id !in eligible)0 else if(currentPublicLab)1 or (if(id in named)2 else 0) else NexusGeometryRoleAssignment.ALL
                        add(NexusGeometryRoleAssignment.Group(id,mask,if(r.isNull(1))null else r.getString(1)))
                    }}}
                    val requested=linkedMapOf<String,MutableSet<String>>()
                    if(currentPublicLab){
                        val sources=NexusNeutralAnimationDataset.sources(c);val reservations=NexusNeutralAnimationDataset.reservations(sources)
                        for(source in sources){
                            signal.throwIfCanceled();val row=checkNotNull(permitted?.get(source.model.sha))
                            require(p.same(row.getJSONObject("descriptor"),source.wire)&&row.getString("family")==source.familyGroup()&&row.getString("work")==source.workGroup())
                            val root=db.rawQuery("SELECT a.root FROM assets a JOIN nodes n ON n.plan=a.plan AND n.id=a.node WHERE a.plan=? AND a.grouped=1 AND n.kind='sha' AND n.value=? LIMIT 1",
                                arrayOf(plan.id,source.model.sha)).use{r->if(r.moveToFirst())r.getString(0)else null}
                            if(root!=null)requested.getOrPut(root){linkedSetOf()}.add(reservations.getValue(source.model.sha))
                        }
                    }
                    val groups=NexusGeometryRoleAssignment.withReservations(observedGroups,requested)
                    // Unnamed authored motion contributes actual numerical
                    // evidence, not an invented semantic instruction. Each
                    // arm must also retain a genuinely named independent
                    // target before comparing a generated rig action.
                    val assignment=NexusGeometryRoleAssignment.solveSubset(groups,if(currentPublicLab)3 else NexusGeometryRoleAssignment.ALL,signal::throwIfCanceled)
                        ?:throw AnimationInsufficientSources(eligible.size)
                    transaction(db){for((id,role)in assignment)db.execSQL("UPDATE components SET role=? WHERE plan=? AND root=?",arrayOf(role,plan.id,id));db.execSQL("INSERT INTO animation_role_balance(plan) VALUES(?)",arrayOf(plan.id))}
                }
                val digest=java.security.MessageDigest.getInstance("SHA-256")
                db.rawQuery("SELECT a.id,g.eligible,g.proof FROM assets a JOIN animation_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? ORDER BY a.ordinal",arrayOf(plan.id)).use{r->while(r.moveToNext()){
                    signal.throwIfCanceled();digest.update(p.utf8(JSONObject().put("id",r.getString(0)).put("eligible",r.getInt(1)).put("proof",r.getString(2)).toString()+"\n"))
                }}
                JSONObject(selection.toString()).put("census",p.hex(digest.digest())).also{out->
                    if(travelCourse){
                        val count=db.rawQuery("SELECT COUNT(*) FROM animation_spatial_originals h JOIN assets a ON a.plan=h.plan AND a.id=h.asset JOIN components c ON c.plan=a.plan AND c.root=a.root WHERE h.plan=? AND a.fresh=0 AND c.role='construction'",arrayOf(plan.id)).use{r->require(r.moveToFirst());r.getLong(0)}
                        out.put("spatialTravelReplayCount",count)
                    }
                }
            }?:return AnimationProgress("Verifying actual moving-image clocks and retaining eligibility incrementally")
            retained(c,parentJob,prior,roleSelection)?.let{
                val rows=NexusNativePreparation.records(c).filter{row->row.optString("artworkPartitionParent")==parentJob.getString("id")&&row.optString("state")=="prepared"&&
                    row.optJSONObject("frontier")?.optJSONObject("admission")?.optJSONObject("artworkPartition")?.let{q->q.optJSONObject("sourceSelection")?.let{r->p.same(r,roleSelection)}==true&&
                        (if(prior==null)q.optJSONObject("incrementalParent")==null else q.optJSONObject("incrementalParent")?.let{r->p.same(r,prior.proof)}==true)}==true}
                if(rows.size==3&&rows.map{row->row.getString("artworkPartitionRole")}.toSet()==roles.toSet())
                    return AnimationProgress("Independent video and GIF originals retained",rows.associate{row->row.getString("artworkPartitionRole") to NexusArtworkTrainingSetup.binding(row)})
            }
            val rolePlan=p.digest(JSONObject().put("group",plan.id).put("eligibility",roleSelection));val targets=JSONObject();val requests=JSONObject()
            try{for(role in roles){signal.throwIfCanceled();val request=UUID.nameUUIDFromBytes(p.utf8("E04/$rolePlan/$role")).toString();requests.put(role,request)
                val pin=NexusAcquisition.retainEmbeddedVerifiedSnapshot(client,store,inventory,request,null);targets.put(role,pin.getString("id"))}}
            catch(e:IOException){if(e.message?.startsWith("E_PARTNER_PENDING:")==true)return AnimationProgress("Retaining independent animation populations");throw e}
            val admission=Database(c).use{helper->val db=helper.readableDatabase
                val priority=prior?.takeIf{NexusTrainingEvidencePriority.supports(roleSelection.optString(NexusTrainingEvidencePriority.FIELD))}
                    ?.let{NexusTrainingEvidencePriority.Reader(c,it.job,roleSelection.optString(NexusTrainingEvidencePriority.FIELD),animationGroup=roleSelection.optJSONObject(NexusAnimationReplayFocus.FIELD)?.getString("group"))}
                priority.use{reader->store.admitArtworkPartitions(client,inventory,snapshot,rolePlan,targets,prior?.proof,roleSelection,{asset->
                    db.rawQuery("SELECT a.grouped,c.role,a.fresh,g.eligible FROM assets a LEFT JOIN components c ON c.plan=a.plan AND c.root=a.root LEFT JOIN animation_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? AND a.id=?",arrayOf(plan.id,asset.getString("assetId"))).use{r->
                        require(r.moveToFirst());if(r.getInt(0)==0)"deferred" else if(r.getInt(3)==0)"excluded-role" else{val role=r.getString(1)
                            if(prior!=null&&role=="construction")if(r.getInt(2)==1)"construction-new"else"construction-replay"else role}}
                },if(travelCourse)object:org.asterion.runtime.NexusCorpusStore.ArtworkPriority{
                    override fun score(verifiedAsset:JSONObject)=if(verifiedAsset.optString("mime")=="model/gltf-binary")2.0 else 0.0
                    override fun scores(verifiedAssets:MutableList<JSONObject>)=DoubleArray(verifiedAssets.size){score(verifiedAssets[it])}
                }else reader?.adapter(),64,8,signal)}}
            if(!admission.getBoolean("complete"))return AnimationProgress("Admitting the exact moving-image populations")
            current(c,plan);val frontiers=JSONObject();for(role in roles)frontiers.put(role,JSONObject(full.toString()).put("snapshotRequestId",requests.getString(role)).put("snapshotId",targets.getString(role)).put("admission",admission.getJSONObject("roles").getJSONObject(role)).put("complete",true).put("stage","selection-admitted"))
            audit(c,client,store,frontiers,signal);current(c,plan)
            Database(c).use{helper->val db=helper.writableDatabase;transaction(db){val conflict=db.rawQuery("SELECT 1 FROM history h JOIN nodes n ON n.id=h.node JOIN components c ON c.plan=n.plan AND c.root=n.component_root WHERE n.plan=? AND h.role<>c.role LIMIT 1",arrayOf(plan.id)).use{it.moveToFirst()};require(!conflict);db.execSQL("INSERT OR IGNORE INTO history(node,role) SELECT n.id,c.role FROM nodes n JOIN components c ON c.plan=n.plan AND c.root=n.component_root WHERE n.plan=?",arrayOf(plan.id))}}
            NexusNativePreparation.retainArtworkPartitions(c,parentJob,rolePlan,frontiers,animation=true)
            return AnimationProgress("Independent video and GIF originals retained")
        }}
    }

    data class VoiceBatch(val plan:String?,val entries:List<JSONObject>,val exhausted:Boolean,val message:String)
    private fun voiceHistory(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS voice_acoustic_history(account TEXT NOT NULL,sha TEXT NOT NULL,checkpoint TEXT NOT NULL,PRIMARY KEY(account,sha))")
        db.execSQL("CREATE TABLE IF NOT EXISTS voice_acoustic_heads(account TEXT NOT NULL,topology TEXT NOT NULL,job TEXT NOT NULL,request TEXT NOT NULL,checkpoint TEXT NOT NULL,PRIMARY KEY(account,topology))")
        // Preserve the compact lineage; it cannot supply incompatible
        // studio tensor shapes. The new representation is independently
        // cumulative with its own coverage.
        db.execSQL("CREATE TABLE IF NOT EXISTS voice_studio_acoustic_history(account TEXT NOT NULL,sha TEXT NOT NULL,checkpoint TEXT NOT NULL,PRIMARY KEY(account,sha))")
        db.execSQL("CREATE TABLE IF NOT EXISTS voice_studio_acoustic_heads(account TEXT NOT NULL,topology TEXT NOT NULL,job TEXT NOT NULL,request TEXT NOT NULL,checkpoint TEXT NOT NULL,PRIMARY KEY(account,topology))")
        db.execSQL("CREATE TABLE IF NOT EXISTS voice_studio_acoustic_attempts(account TEXT NOT NULL,sha TEXT NOT NULL,checkpoint TEXT NOT NULL,comparison TEXT NOT NULL,PRIMARY KEY(account,sha))")
        db.execSQL("CREATE TABLE IF NOT EXISTS voice_acoustic_short(account TEXT NOT NULL,sha TEXT NOT NULL,frames INTEGER NOT NULL,PRIMARY KEY(account,sha))")
        db.execSQL("CREATE INDEX IF NOT EXISTS voice_assets_node ON assets(plan,node,ordinal)")
    }
    /** Share the existing source-work grouping and its role history, not the
     * E05 model. Only actually verified construction originals can contribute
     * to the raw Voice component; a held-out source never becomes teaching. */
    @Synchronized fun voiceAcousticBatch(c:Context,parentJob:JSONObject,account:String,signal:CancellationSignal,
                                         studio:Boolean=false,onlyStudioShort:Boolean=false,pinned:VoiceBatch?=null,sealed:Boolean=false):VoiceBatch{
        require(!studio||!onlyStudioShort)
        require(!sealed||(studio&&!onlyStudioShort&&pinned==null))
        require(parentJob.optBoolean("soundOriginalPreparation")&&parentJob.getString("state")=="prepared"&&!parentJob.has("artworkPartitionRole"))
        require(!parentJob.has("neutralSoundPopulation")){"The public instrumental course cannot authorize voice conditioning"}
        NexusNativePreparation.requireLiveConnection(c,parentJob,true)
        val full=parentJob.getJSONObject("frontier");val inventory=full.getJSONObject("inventory").getString("inventoryId");val snapshot=full.getString("snapshotId")
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            val parent=store.requireObservedAdmission(client,inventory,snapshot)
            val plan=build(c,store,inventory,snapshot,parent,null,NexusArtworkTrainingSetup.soundSelection(),signal)
            if(plan.phase<5)return VoiceBatch(null,emptyList(),false,"Grouping verified audio originals by independent source work…")
            current(c,plan);pinned?.let{require(it.plan==plan.id&&it.entries.isNotEmpty())}
            val selected=Database(c).use{helper->val db=helper.writableDatabase;voiceHistory(db)
                // Retain role assignments before the first actual learning
                // request, including the independent non-training roles.
                transaction(db){
                    val conflict=db.rawQuery("SELECT 1 FROM history h JOIN nodes n ON n.id=h.node JOIN components v ON v.plan=n.plan AND v.root=n.component_root WHERE n.plan=? AND h.role<>v.role LIMIT 1",arrayOf(plan.id)).use{it.moveToFirst()}
                    require(!conflict);db.execSQL("INSERT OR IGNORE INTO history(node,role) SELECT n.id,v.role FROM nodes n JOIN components v ON v.plan=n.plan AND v.root=n.component_root WHERE n.plan=?",arrayOf(plan.id))
                }
                if(sealed)return@use db.rawQuery("""SELECT a.ordinal,a.id,n.value FROM assets a JOIN nodes n ON n.plan=a.plan AND n.id=a.node
                    JOIN components v ON v.plan=a.plan AND v.root=a.root
                    WHERE a.plan=? AND a.grouped=1 AND v.role='sealed' AND n.kind='sha'
                    AND NOT EXISTS(SELECT 1 FROM voice_acoustic_short q WHERE q.account=? AND q.sha=n.value AND q.frames<?)
                    ORDER BY a.ordinal LIMIT 1""",arrayOf(plan.id,account,NexusVoiceLibraryFoundation.STUDIO_FRAMES.toString())).use{r->
                    buildList{while(r.moveToNext())add(Triple(r.getLong(0),r.getString(1),r.getString(2)))}
                }
                if(pinned!=null){
                    // Coverage may have advanced immediately before a crash.
                    // Revalidate the exact historical batch against this current
                    // immutable construction partition, not a new selection.
                    return@use pinned.entries.map{entry->
                        val ordinal=entry.getLong("ordinal");val id=entry.getString("assetId");val sha=entry.getString("sha256")
                        require(db.rawQuery("""SELECT 1 FROM assets a JOIN nodes n ON n.plan=a.plan AND n.id=a.node
                            JOIN components v ON v.plan=a.plan AND v.root=a.root
                            WHERE a.plan=? AND a.ordinal=? AND a.id=? AND n.value=? AND a.grouped=1 AND v.role='construction' AND n.kind='sha'""",
                            arrayOf(plan.id,ordinal.toString(),id,sha)).use{it.moveToFirst()})
                        Triple(ordinal,id,sha)
                    }
                }
                val history=if(studio)"voice_studio_acoustic_history" else "voice_acoustic_history"
                val required=if(studio)NexusVoiceLibraryFoundation.STUDIO_FRAMES else NexusVoiceLibraryFoundation.COMPACT_FRAMES
                // New originals first. Previously compact-studied originals can
                // contribute once to this incompatible enlarged foundation;
                // ordinary subsequent visits do not replay them blindly.
                val order=if(studio)"CASE WHEN EXISTS(SELECT 1 FROM voice_acoustic_history old WHERE old.account=? AND old.sha=n.value) THEN 1 ELSE 0 END,a.ordinal" else "a.ordinal"
                val shortOnly=if(onlyStudioShort)"AND EXISTS(SELECT 1 FROM voice_acoustic_short q WHERE q.account=? AND q.sha=n.value AND q.frames<${NexusVoiceLibraryFoundation.STUDIO_FRAMES})" else ""
                val noDuplicate=if(!studio)"AND NOT EXISTS(SELECT 1 FROM voice_studio_acoustic_history h2 WHERE h2.account=? AND h2.sha=n.value)" else ""
                val args=mutableListOf(plan.id,account,account,required.toString())
                if(onlyStudioShort)args.add(account)
                if(!studio)args.add(account)
                val skipRejected=if(studio)"AND NOT EXISTS(SELECT 1 FROM voice_studio_acoustic_attempts rejected WHERE rejected.account=? AND rejected.sha=n.value)" else ""
                if(studio){args.add(account);args.add(account)}
                args.add(NexusCreatorCurriculum.STEPS.toString())
                db.rawQuery("""SELECT a.ordinal,a.id,n.value FROM assets a JOIN nodes n ON n.plan=a.plan AND n.id=a.node
                    JOIN components v ON v.plan=a.plan AND v.root=a.root
                    WHERE a.plan=? AND a.grouped=1 AND v.role='construction' AND n.kind='sha'
                    AND NOT EXISTS(SELECT 1 FROM $history h WHERE h.account=? AND h.sha=n.value)
                    AND NOT EXISTS(SELECT 1 FROM voice_acoustic_short q0 WHERE q0.account=? AND q0.sha=n.value AND q0.frames<?)
                    $shortOnly $noDuplicate $skipRejected
                    AND NOT EXISTS(SELECT 1 FROM assets b WHERE b.plan=a.plan AND b.node=a.node AND b.grouped=1 AND b.ordinal<a.ordinal)
                    ORDER BY $order LIMIT ?""",args.toTypedArray()).use{r->buildList{while(r.moveToNext())add(Triple(r.getLong(0),r.getString(1),r.getString(2)))}}
            }
            val entries=selected.map{(ordinal,id,sha)->
                signal.throwIfCanceled();val exact=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0)
                require(exact.getString("assetId")==id&&exact.getString("originalSha256")==sha)
                val promotion=store.reconcileObservedOriginal(inventory,id,snapshot)
                val observed=promotion.getJSONObject("observed")
                JSONObject().put("ordinal",ordinal).put("assetId",id).put("sha256",sha)
                    .put("bytes",exact.getLong("originalBytes")).put("sourceRevision",observed.getString("sourceRevision"))
            }
            if(pinned!=null)require(entries.size==pinned.entries.size&&entries.zip(pinned.entries).all{(actual,previous)->p.same(actual,previous)})
            current(c,plan);NexusNativePreparation.requireLiveConnection(c,parentJob,true)
            return VoiceBatch(plan.id,entries,entries.isEmpty(),if(entries.isEmpty())"No new construction audio originals remain." else "Verified construction audio selected for native acoustic learning.")
        }}
    }
    @Synchronized fun writingBatch(c:Context,parentJob:JSONObject,account:String,signal:CancellationSignal):VoiceBatch{
        require(parentJob.optBoolean("writingOriginalPreparation")&&parentJob.getString("state")=="prepared"&&!parentJob.has("artworkPartitionRole"))
        NexusNativePreparation.requireLiveConnection(c,parentJob,true)
        val full=parentJob.getJSONObject("frontier");val inventory=full.getJSONObject("inventory").getString("inventoryId");val snapshot=full.getString("snapshotId")
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            val parent=store.requireObservedAdmission(client,inventory,snapshot)
            val plan=build(c,store,inventory,snapshot,parent,null,JSONObject().put("kind","writing-curriculum").put("unresolvedWorkPolicy","construction-only; no independent quality claim").put("originalMimes",JSONArray(NexusNativePreparation.writingMimes)),signal)
            if(plan.phase<5)return VoiceBatch(null,emptyList(),false,"Grouping written originals by independent source work…")
            current(c,plan)
            val selected=Database(c).use{helper->val db=helper.writableDatabase;writingHistory(db)
                // Retain role assignments before the first actual learning
                // request, including the independent non-training roles.
                transaction(db){
                    val conflict=db.rawQuery("SELECT 1 FROM history h JOIN nodes n ON n.id=h.node JOIN components v ON v.plan=n.plan AND v.root=n.component_root WHERE n.plan=? AND h.role<>v.role LIMIT 1",arrayOf(plan.id)).use{it.moveToFirst()}
                    require(!conflict);db.execSQL("INSERT OR IGNORE INTO history(node,role) SELECT n.id,v.role FROM nodes n JOIN components v ON v.plan=n.plan AND v.root=n.component_root WHERE n.plan=?",arrayOf(plan.id))
                }
                db.rawQuery("SELECT a.ordinal,a.id,n.value FROM assets a JOIN nodes n ON n.plan=a.plan AND n.id=a.node JOIN components v ON v.plan=a.plan AND v.root=a.root WHERE a.plan=? AND a.grouped>0 AND v.role='construction' AND n.kind='sha' AND NOT EXISTS(SELECT 1 FROM writing_library_progress h WHERE h.account=? AND h.sha=n.value AND h.complete=1) AND NOT EXISTS(SELECT 1 FROM assets b WHERE b.plan=a.plan AND b.node=a.node AND b.grouped>0 AND b.ordinal<a.ordinal) ORDER BY a.ordinal LIMIT 1",arrayOf(plan.id,account)).use{r->buildList{while(r.moveToNext())add(Triple(r.getLong(0),r.getString(1),r.getString(2)))}}
            }
            val entries=selected.map{(ordinal,id,sha)->
                signal.throwIfCanceled();val exact=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0)
                require(exact.getString("assetId")==id&&exact.getString("originalSha256")==sha)
                val promotion=store.reconcileObservedOriginal(inventory,id,snapshot)
                val observed=promotion.getJSONObject("observed")
                JSONObject().put("ordinal",ordinal).put("assetId",id).put("sha256",sha)
                    .put("bytes",exact.getLong("originalBytes")).put("sourceRevision",observed.getString("sourceRevision")).put("mime",promotion.getJSONObject("verifiedAsset").getString("mime"))
            }
            current(c,plan);NexusNativePreparation.requireLiveConnection(c,parentJob,true)
            return VoiceBatch(plan.id,entries,entries.isEmpty(),if(entries.isEmpty())"No new construction written originals remain." else "Verified written work selected for native language learning.")
        }}
    }
    private fun writingHistory(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS writing_library_progress(account TEXT NOT NULL,sha TEXT NOT NULL,projection TEXT NOT NULL,next_byte INTEGER NOT NULL,complete INTEGER NOT NULL,checkpoint TEXT NOT NULL,PRIMARY KEY(account,sha))")
        db.execSQL("CREATE TABLE IF NOT EXISTS writing_library_head(account TEXT PRIMARY KEY,job TEXT NOT NULL,request TEXT NOT NULL,checkpoint TEXT NOT NULL)")
    }
    data class WritingCursor(val projection:String,val offset:Long,val complete:Boolean,val checkpoint:String)
    @Synchronized fun writingCursor(c:Context,account:String,sha:String):WritingCursor?=Database(c).use{helper->
        val db=helper.writableDatabase;writingHistory(db);db.rawQuery("SELECT projection,next_byte,complete,checkpoint FROM writing_library_progress WHERE account=? AND sha=?",arrayOf(account,sha)).use{r->
            if(r.moveToFirst())WritingCursor(r.getString(0),r.getLong(1),r.getInt(2)!=0,r.getString(3))else null}
    }
    private fun writingHead(db:SQLiteDatabase,account:String):JSONObject?=db.rawQuery("SELECT job,request,checkpoint FROM writing_library_head WHERE account=?",arrayOf(account)).use{r->
        if(r.moveToFirst())JSONObject().put("job",r.getString(0)).put("requestSha256",r.getString(1)).put("checkpointSha256",r.getString(2))else null}
    @Synchronized fun writingHead(c:Context,account:String):JSONObject?=Database(c).use{helper->val db=helper.writableDatabase;writingHistory(db);writingHead(db,account)}
    @Synchronized fun hasWritingFoundation(c:Context):Boolean=Database(c).use{helper->val db=helper.writableDatabase;writingHistory(db);db.rawQuery("SELECT 1 FROM writing_library_head LIMIT 1",null).use{it.moveToFirst()}}
    @Synchronized fun writingComplete(c:Context,account:String,sha:String,projection:String,from:Long,next:Long,complete:Boolean,terminal:JSONObject){
        require(p.sha.matches(sha)&&p.sha.matches(projection)&&next>from&&from>=0)
        val head=JSONObject().put("job",terminal.getString("job")).put("requestSha256",terminal.getString("requestSha256")).put("checkpointSha256",terminal.getString("checkpointSha256"))
        Database(c).use{helper->val db=helper.writableDatabase;writingHistory(db);transaction(db){
            val previous=writingHead(db,account);val parent=terminal.optJSONObject("parent")
            val cursor=db.rawQuery("SELECT projection,next_byte,checkpoint FROM writing_library_progress WHERE account=? AND sha=?",arrayOf(account,sha)).use{r->if(r.moveToFirst())Triple(r.getString(0),r.getLong(1),r.getString(2))else null}
            if(previous!=null&&p.same(previous,head)){require(cursor==Triple(projection,next,head.getString("checkpointSha256")))}
            else{
                require((previous==null&&parent==null)||(previous!=null&&parent!=null&&p.same(previous,parent)))
                require(if(cursor==null)from==0L else cursor.first==projection&&cursor.second==from)
                db.execSQL("INSERT OR REPLACE INTO writing_library_head(account,job,request,checkpoint) VALUES(?,?,?,?)",arrayOf(account,head.getString("job"),head.getString("requestSha256"),head.getString("checkpointSha256")))
                db.execSQL("INSERT OR REPLACE INTO writing_library_progress(account,sha,projection,next_byte,complete,checkpoint) VALUES(?,?,?,?,?,?)",arrayOf(account,sha,projection,next,if(complete)1 else 0,head.getString("checkpointSha256")))
            }
        }}
    }
    private fun voiceHead(db:SQLiteDatabase,account:String,topology:String):JSONObject?=
        db.rawQuery("SELECT job,request,checkpoint FROM voice_acoustic_heads WHERE account=? AND topology=?",arrayOf(account,topology)).use{r->
            if(r.moveToFirst())JSONObject().put("job",r.getString(0)).put("requestSha256",r.getString(1)).put("checkpointSha256",r.getString(2))else null
        }
    private fun latestVoiceHead(db:SQLiteDatabase,account:String,studio:Boolean=false):NexusVoiceIntake.Parent?{
        val heads=if(studio)"voice_studio_acoustic_heads" else "voice_acoustic_heads"
        return db.rawQuery("SELECT job,request,checkpoint FROM $heads WHERE account=? ORDER BY rowid DESC LIMIT 1",arrayOf(account)).use{r->
            if(r.moveToFirst())NexusVoiceIntake.Parent(r.getString(0),r.getString(1),r.getString(2))else null}
    }
    @Synchronized fun latestVoiceAcousticParent(c:Context,account:String,studio:Boolean=false):NexusVoiceIntake.Parent?=
        Database(c).use{helper->val db=helper.writableDatabase;voiceHistory(db);latestVoiceHead(db,account,studio)}
    @Synchronized fun voiceAcousticShort(c:Context,account:String,sha:String,frames:Long){
        require(p.sha.matches(sha)&&frames in 0L until NexusVoiceLibraryFoundation.STUDIO_FRAMES)
        Database(c).use{helper->val db=helper.writableDatabase;voiceHistory(db);transaction(db){
            val prior=db.rawQuery("SELECT frames FROM voice_acoustic_short WHERE account=? AND sha=?",arrayOf(account,sha)).use{r->if(r.moveToFirst())r.getLong(0)else null}
            require(prior==null||prior==frames){"The actual acoustic projection clock changed."}
            db.execSQL("INSERT OR IGNORE INTO voice_acoustic_short(account,sha,frames) VALUES(?,?,?)",arrayOf(account,sha,frames))
        }}
    }
    @Synchronized fun voiceAcousticHead(c:Context,account:String,topology:String):JSONObject?{
        require(p.sha.matches(topology))
        return Database(c).use{helper->val db=helper.writableDatabase;voiceHistory(db);voiceHead(db,account,topology)}
    }
    /** A measured rejected candidate is attempted, not learned coverage.
     * Do not replay those same originals automatically or replace the
     * independent component head with a measured regression. */
    @Synchronized fun voiceAcousticRejected(c:Context,account:String,entries:List<JSONObject>,terminal:JSONObject,comparison:JSONObject){
        val checkpoint=terminal.getString("checkpointSha256")
        require(p.sha.matches(checkpoint)&&comparison.getBoolean("improved")==false)
        Database(c).use{helper->val db=helper.writableDatabase;voiceHistory(db);transaction(db){
            for(row in entries){
                val sha=row.getString("sha256");require(p.sha.matches(sha))
                db.execSQL("INSERT OR REPLACE INTO voice_studio_acoustic_attempts(account,sha,checkpoint,comparison) VALUES(?,?,?,?)",arrayOf(account,sha,checkpoint,comparison.toString()))
            }
        }}
    }
    @Synchronized fun voiceAcousticComplete(c:Context,account:String,entries:List<JSONObject>,terminal:JSONObject,studio:Boolean=false){
        val topology=terminal.getString("topology");val checkpoint=terminal.getString("checkpointSha256");val job=terminal.getString("job");val request=terminal.getString("requestSha256")
        require(listOf(topology,checkpoint,request).all(p.sha::matches)&&p.uuid.matches(job)&&entries.isNotEmpty())
        val history=if(studio)"voice_studio_acoustic_history" else "voice_acoustic_history"
        val heads=if(studio)"voice_studio_acoustic_heads" else "voice_acoustic_heads"
        Database(c).use{helper->val db=helper.writableDatabase;voiceHistory(db);transaction(db){
            val previous=latestVoiceHead(db,account,studio)?.wire();val parent=terminal.optJSONObject("parent")
            val next=JSONObject().put("job",job).put("requestSha256",request).put("checkpointSha256",checkpoint)
            if(previous==null||!p.same(previous,next)){
                require((previous==null&&parent==null)||(previous!=null&&parent!=null&&p.same(previous,parent))){"The cumulative acoustic component head changed. Retained the previous learning state."}
                db.execSQL("INSERT OR REPLACE INTO $heads(account,topology,job,request,checkpoint) VALUES(?,?,?,?,?)",arrayOf(account,topology,job,request,checkpoint))
            }
            for(row in entries){
                val sha=row.getString("sha256");require(p.sha.matches(sha))
                db.execSQL("INSERT OR IGNORE INTO $history(account,sha,checkpoint) VALUES(?,?,?)",arrayOf(account,sha,checkpoint))
            }
        }}
    }

    data class SoundProgress(val message:String,val bindings:Map<String,JSONObject>?=null)
    /** Audio originals are grouped by actual source work and original
     * identity, just as image/geometry banks are. The three roles remain
     * separate through native observed admission; no training happens here. */
    @Synchronized fun advanceSound(c:Context,parentJob:JSONObject,seed:NexusIndependentSoundSeed.Edition,signal:CancellationSignal,prior:NexusArtworkTrainingSetup.Prior?=null):SoundProgress{
        require(parentJob.optBoolean("soundOriginalPreparation")&&parentJob.getString("state")=="prepared"&&!parentJob.has("artworkPartitionRole"))
        NexusNativePreparation.requireLiveConnection(c,parentJob,true)
        val full=parentJob.getJSONObject("frontier");val inventory=full.getJSONObject("inventory").getString("inventoryId");val snapshot=full.getString("snapshotId")
        val neutral=parentJob.optJSONObject("neutralSoundPopulation")
        if(neutral!=null)require(prior==null&&NexusNeutralSoundDataset.matches(c,neutral))
        val selection=if(neutral==null)NexusTrainingEvidencePriority.selection(c,NexusArtworkTrainingSetup.soundSelection(),prior)else NexusNeutralSoundDataset.selection(neutral)
        if(NexusTrainingEvidencePriority.exact(selection.optString(NexusTrainingEvidencePriority.FIELD)))prior?.let{
            if(!NexusArtworkTrainingSetup.soundCurriculumNeedsUpgrade(c,it))
                NexusTrainingEvidencePriority.soundFocus(c,it.job)?.let{focus->selection.put(NexusSoundReplayFocus.FIELD,focus)}
        }
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            val parent=store.requireObservedAdmission(client,inventory,snapshot);val plan=build(c,store,inventory,snapshot,parent,prior,selection,signal)
            if(plan.phase<0)return SoundProgress("Comparing new audio originals with the retained training population")
            if(plan.phase<5)return SoundProgress("Grouping original audio recordings for independent learning and evaluation")
            current(c,plan)
            val roleSelection=Database(c).use roleScope@{helper->
                val db=helper.writableDatabase
                db.execSQL("CREATE TABLE IF NOT EXISTS sound_role_receipts(pin TEXT,sha TEXT,eligible INTEGER,proof TEXT,PRIMARY KEY(pin,sha))")
                db.execSQL("CREATE TABLE IF NOT EXISTS sound_role_census(plan TEXT,asset TEXT,eligible INTEGER,proof TEXT,PRIMARY KEY(plan,asset))")
                db.execSQL("CREATE TABLE IF NOT EXISTS sound_role_balance(plan TEXT PRIMARY KEY)")
                val pin=p.digest(JSONObject().put("source",seed.sha).put("policy",seed.profile.getJSONObject("soundSourcePolicy")))
                val pending=db.rawQuery("SELECT a.ordinal,a.id FROM assets a LEFT JOIN sound_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? AND a.grouped=1 AND g.asset IS NULL ORDER BY a.ordinal LIMIT 8",arrayOf(plan.id)).use{r->buildList{while(r.moveToNext())add(r.getLong(0) to r.getString(1))}}
                if(pending.isNotEmpty()){
                    val options=p.copy(seed.admission.trust).put("compute",true).put("edit",false).put("revision",seed.revision)
                        .put("preservedBaselineSha256",seed.sha).put("mediaScratchBytes",minOf(seed.admission.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.filesDir)))
                    NexusNativeTaskOptions.applyOpeningGrant(options,seed.admission)
                    NexusResidentBudget.requireOpening(c,options)
                    org.asterion.runtime.NativePackage.openEmbedded(seed.file,options.toString(),client).use{native->
                        signal.setOnCancelListener(native::cancel)
                        try{for((ordinal,id)in pending){
                            signal.throwIfCanceled();val asset=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0)
                            require(asset.getString("assetId")==id);val sha=asset.getString("originalSha256");require(p.sha.matches(sha))
                            val priorReceipt=db.rawQuery("SELECT eligible,proof FROM sound_role_receipts WHERE pin=? AND sha=?",arrayOf(pin,sha)).use{r->if(r.moveToFirst())r.getInt(0) to r.getString(1)else null}
                            val result=priorReceipt?:run{
                                var eligible=0
                                val proof=try{
                                    val exact=store.prepare(client,native,snapshot,id,"library_read",seed.profile.getString("preparation"),seed.revision,
                                        JSONObject().put("soundEligibilityOnly",true),minOf(seed.profile.getJSONObject("soundSourcePolicy").getLong("maximumOriginalBytes"),
                                            seed.admission.maximumScratchStorageBytes,NexusPhoneBudget.spendable(c.filesDir)/3),signal)
                                    val observed=exact.getJSONObject("observation");require(observed.getJSONObject("fields").length()==0)
                                    val src=observed.getJSONObject("source");val evidence=src.getJSONObject("audioEligibility")
                                    require(src.getString("sha256")==sha&&src.getString("decodedSourceSha256")==sha&&p.sha.matches(evidence.getString("packetClockDigest")))
                                    eligible=if(evidence.getBoolean("eligible"))1 else 0
                                    if(eligible==1&&seed.profile.getJSONObject("soundSourcePolicy").optString("scope")=="actual-original-audio-packet-clock-and-samples")require(p.sha.matches(evidence.getString("sampleDigest")))
                                    p.digest(JSONObject().put("original",sha).put("actualPresentation",evidence))
                                }catch(e:IOException){
                                    val error=generateSequence<Throwable>(e){it.cause}.mapNotNull{it.message}.joinToString(" | ")
                                    // Only actual technical non-observability is an
                                    // eligibility result. Transient resources,
                                    // network, access or cancellation remain pending.
                                    if(!error.contains("E_CAPABILITY:")&&!error.contains("E_CLOCK:"))throw e
                                    p.digest(JSONObject().put("original",sha).put("actualTechnicalAbsence",error.take(2048)))
                                }
                                db.execSQL("INSERT OR IGNORE INTO sound_role_receipts(pin,sha,eligible,proof) VALUES(?,?,?,?)",arrayOf(pin,sha,eligible,proof))
                                eligible to proof
                            }
                            db.execSQL("INSERT OR IGNORE INTO sound_role_census(plan,asset,eligible,proof) VALUES(?,?,?,?)",arrayOf(plan.id,id,result.first,result.second))
                        }}finally{signal.setOnCancelListener(null)}
                    }
                    return@roleScope null
                }
                if(!db.rawQuery("SELECT 1 FROM sound_role_balance WHERE plan=?",arrayOf(plan.id)).use{it.moveToFirst()}){
                    val eligible=db.rawQuery("SELECT DISTINCT a.root FROM assets a JOIN sound_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? AND g.eligible=1",arrayOf(plan.id)).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
                    val groups=db.rawQuery("SELECT root,inherited FROM components WHERE plan=? ORDER BY root",arrayOf(plan.id)).use{r->buildList{while(r.moveToNext()){
                        val id=r.getString(0);add(NexusGeometryRoleAssignment.Group(id,if(id in eligible)NexusGeometryRoleAssignment.ALL else 0,if(r.isNull(1))null else r.getString(1)))
                    }}}
                    val assignment=NexusGeometryRoleAssignment.solve(groups,signal::throwIfCanceled)
                        ?:error("Sound has ${eligible.size} independent works with an observed nonempty decoded audio packet clock; independent learning and evaluation populations are not established.")
                    transaction(db){for((id,role)in assignment)db.execSQL("UPDATE components SET role=? WHERE plan=? AND root=?",arrayOf(role,plan.id,id));db.execSQL("INSERT INTO sound_role_balance(plan) VALUES(?)",arrayOf(plan.id))}
                }
                val digest=java.security.MessageDigest.getInstance("SHA-256")
                db.rawQuery("SELECT a.id,g.eligible,g.proof FROM assets a JOIN sound_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? ORDER BY a.ordinal",arrayOf(plan.id)).use{r->while(r.moveToNext()){
                    signal.throwIfCanceled();digest.update(p.utf8(JSONObject().put("id",r.getString(0)).put("eligible",r.getInt(1)).put("proof",r.getString(2)).toString()+"\n"))
                }}
                JSONObject(selection.toString()).put("census",p.hex(digest.digest()))
            }?:return SoundProgress("Verifying actual decoded audio clocks and retaining eligibility incrementally")
            retained(c,parentJob,prior,roleSelection)?.let{
                val rows=NexusNativePreparation.records(c).filter{row->row.optString("artworkPartitionParent")==parentJob.getString("id")&&row.optString("state")=="prepared"&&
                    row.optJSONObject("frontier")?.optJSONObject("admission")?.optJSONObject("artworkPartition")?.let{q->q.optJSONObject("sourceSelection")?.let{r->p.same(r,roleSelection)}==true&&
                        (if(prior==null)q.optJSONObject("incrementalParent")==null else q.optJSONObject("incrementalParent")?.let{r->p.same(r,prior.proof)}==true)}==true}
                if(rows.size==3&&rows.map{row->row.getString("artworkPartitionRole")}.toSet()==roles.toSet())
                    return SoundProgress("Independent audio originals retained",rows.associate{row->row.getString("artworkPartitionRole") to NexusArtworkTrainingSetup.binding(row)})
            }
            val rolePlan=p.digest(JSONObject().put("group",plan.id).put("eligibility",roleSelection));val targets=JSONObject();val requests=JSONObject()
            try{for(role in roles){signal.throwIfCanceled();val request=UUID.nameUUIDFromBytes(p.utf8("E05/$rolePlan/$role")).toString();requests.put(role,request)
                val pin=NexusAcquisition.retainEmbeddedVerifiedSnapshot(client,store,inventory,request,null);targets.put(role,pin.getString("id"))}}
            catch(e:IOException){if(e.message?.startsWith("E_PARTNER_PENDING:")==true)return SoundProgress("Retaining independent sound populations");throw e}
            val admission=Database(c).use{helper->val db=helper.readableDatabase
                val priority=prior?.takeIf{NexusTrainingEvidencePriority.supports(roleSelection.optString(NexusTrainingEvidencePriority.FIELD))}
                    ?.let{NexusTrainingEvidencePriority.Reader(c,it.job,roleSelection.optString(NexusTrainingEvidencePriority.FIELD),roleSelection.optJSONObject(NexusSoundReplayFocus.FIELD)?.getString("group"))}
                priority.use{reader->store.admitArtworkPartitions(client,inventory,snapshot,rolePlan,targets,prior?.proof,roleSelection,{asset->
                    db.rawQuery("SELECT a.grouped,c.role,a.fresh,g.eligible FROM assets a LEFT JOIN components c ON c.plan=a.plan AND c.root=a.root LEFT JOIN sound_role_census g ON g.plan=a.plan AND g.asset=a.id WHERE a.plan=? AND a.id=?",arrayOf(plan.id,asset.getString("assetId"))).use{r->
                        require(r.moveToFirst());if(r.getInt(0)==0)"deferred" else if(r.getInt(3)==0)"excluded-role" else{val role=r.getString(1)
                            if(prior!=null&&role=="construction")if(r.getInt(2)==1)"construction-new"else"construction-replay"else role}}
                },reader?.adapter(),64,8,signal)}}
            if(!admission.getBoolean("complete"))return SoundProgress("Admitting the exact audio populations")
            current(c,plan);val frontiers=JSONObject();for(role in roles)frontiers.put(role,JSONObject(full.toString()).put("snapshotRequestId",requests.getString(role)).put("snapshotId",targets.getString(role)).put("admission",admission.getJSONObject("roles").getJSONObject(role)).put("complete",true).put("stage","selection-admitted"))
            audit(c,client,store,frontiers,signal);current(c,plan)
            Database(c).use{helper->val db=helper.writableDatabase;transaction(db){val conflict=db.rawQuery("SELECT 1 FROM history h JOIN nodes n ON n.id=h.node JOIN components c ON c.plan=n.plan AND c.root=n.component_root WHERE n.plan=? AND h.role<>c.role LIMIT 1",arrayOf(plan.id)).use{it.moveToFirst()};require(!conflict);db.execSQL("INSERT OR IGNORE INTO history(node,role) SELECT n.id,c.role FROM nodes n JOIN components c ON c.plan=n.plan AND c.root=n.component_root WHERE n.plan=?",arrayOf(plan.id))}}
            NexusNativePreparation.retainArtworkPartitions(c,parentJob,rolePlan,frontiers,sound=true)
            return SoundProgress("Independent audio originals retained")
        }}
    }

    data class NeutralVisualProgress(val message:String,val bindings:Map<String,JSONObject>?=null)
    /** Public source groups are independently retained before any optimizer.
     * The exact source-only selection filters every other registry original;
     * general source-relation and duplicate checks remain mandatory. */
    @Synchronized fun advanceNeutralVisual(c:Context,parentJob:JSONObject,signal:CancellationSignal):NeutralVisualProgress{
        val population=parentJob.getJSONObject("neutralVisualPopulation")
        require(parentJob.getString("state")=="prepared"&&!parentJob.has("artworkPartitionRole")&&NexusNeutralVisualDataset.matches(c,population))
        val scope=NexusNativePreparation.requireLiveConnection(c,parentJob,true);require(scope.kind=="registry-all")
        val full=parentJob.getJSONObject("frontier");val inventory=full.getJSONObject("inventory").getString("inventoryId");val snapshot=full.getString("snapshotId")
        val selection=NexusNeutralVisualDataset.selection(population)
        fun bindings(planId:String)=NexusNativePreparation.records(c).filter{row->row.optString("artworkPartitionParent")==parentJob.getString("id")&&
            row.optString("state")=="prepared"&&row.optJSONObject("frontier")?.optJSONObject("admission")?.optJSONObject("artworkPartition")?.optString("plan")==planId}
            .associate{row->row.getString("artworkPartitionRole") to NexusArtworkTrainingSetup.binding(row)}.also{require(it.keys==roles.toSet())}
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            val parent=store.requireObservedAdmission(client,inventory,snapshot)
            retained(c,parentJob,null,selection)?.let{frontiers->audit(c,client,store,frontiers,signal)
                return NeutralVisualProgress("Public independent visual sources retained",bindings(frontiers.getJSONObject("construction").getJSONObject("admission").getJSONObject("artworkPartition").getString("plan")))}
            val plan=build(c,store,inventory,snapshot,parent,null,selection,signal)
            if(plan.phase<5)return NeutralVisualProgress("Grouping independently authored public visual originals")
            current(c,plan);val targets=JSONObject()
            try{for(role in roles){signal.throwIfCanceled();targets.put(role,NexusAcquisition.retainEmbeddedVerifiedSnapshot(client,store,inventory,plan.requests.getString(role),null).getString("id"))}}
            catch(e:IOException){if(e.message?.startsWith("E_PARTNER_PENDING:")==true)return NeutralVisualProgress("Retaining independent public visual partitions");throw e}
            val admission=Database(c).use{helper->val db=helper.readableDatabase
                store.admitArtworkPartitions(client,inventory,snapshot,plan.id,targets,null,selection,{asset->
                    db.rawQuery("SELECT CASE WHEN a.grouped=0 THEN 'deferred' ELSE c.role END FROM assets a LEFT JOIN components c ON c.plan=a.plan AND c.root=a.root WHERE a.plan=? AND a.id=?",arrayOf(plan.id,asset.getString("assetId"))).use{q->require(q.moveToFirst());q.getString(0)}
                },null,64,8,signal)}
            if(!admission.getBoolean("complete"))return NeutralVisualProgress("Admitting the exact public visual populations")
            current(c,plan);val frontiers=JSONObject()
            for(role in roles){val selected=admission.getJSONObject("roles").getJSONObject(role)
                require(selected.getLong("count")>0){"No independent public $role original is available; no visual learning granted."}
                frontiers.put(role,JSONObject(full.toString()).put("snapshotRequestId",plan.requests.getString(role)).put("snapshotId",targets.getString(role))
                    .put("admission",selected).put("complete",true).put("stage","selection-admitted"))}
            audit(c,client,store,frontiers,signal);current(c,plan)
            Database(c).use{helper->val db=helper.writableDatabase;transaction(db){
                val conflict=db.rawQuery("SELECT 1 FROM history h JOIN nodes n ON n.id=h.node JOIN components c ON c.plan=n.plan AND c.root=n.component_root WHERE n.plan=? AND h.role<>c.role LIMIT 1",arrayOf(plan.id)).use{it.moveToFirst()}
                require(!conflict);db.execSQL("INSERT OR IGNORE INTO history(node,role) SELECT n.id,c.role FROM nodes n JOIN components c ON c.plan=n.plan AND c.root=n.component_root WHERE n.plan=?",arrayOf(plan.id))
            }}
            NexusNativePreparation.retainArtworkPartitions(c,parentJob,plan.id,frontiers,visualLab=true)
            return NeutralVisualProgress("Independent public visual partitions ready",bindings(plan.id))
        }}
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
        val prior=NexusArtworkTrainingSetup.artworkCourseParent(c,scope.account,NexusLibraryPreparedTraining.capture(scope,latest).capturePin,signal,profile)
        val selection=NexusTrainingEvidencePriority.selection(c,NexusArtworkTrainingFolder.selection(c,profile,scope.account),prior)
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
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
                val priority=prior?.takeIf{NexusTrainingEvidencePriority.supports(selection.optString(NexusTrainingEvidencePriority.FIELD))}
                    ?.let{NexusTrainingEvidencePriority.Reader(c,it.job,selection.optString(NexusTrainingEvidencePriority.FIELD))}
                priority.use{reader->store.admitArtworkPartitions(client,inventory,snapshot,plan.id,targets,prior?.proof,selection,{asset->
                    db.rawQuery("SELECT CASE WHEN a.grouped=0 THEN 'deferred' ELSE c.role END,a.fresh FROM assets a LEFT JOIN components c ON c.plan=a.plan AND c.root=a.root WHERE a.plan=? AND a.id=?",arrayOf(plan.id,asset.getString("assetId"))).use{
                        require(it.moveToFirst());val role=it.getString(0)
                        if(prior!=null&&role=="construction")if(it.getInt(1)==1)"construction-new" else "construction-replay" else role
                    }
                },reader?.adapter(),64,8,signal)}}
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
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,"artwork-census-$id",profile))}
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
            if(isStopped||!NexusArtworkLearning.enabled(c,profile))Result.success()
            else if(signal.isCanceled&&learning.reason()!=null)Result.retry()
            else{NexusArtworkLearning.update(c,"Artwork partition waiting: "+(e.message?:"source unavailable"),profile);Result.retry()}
        }
        finally{learning.close()}
    }
}
