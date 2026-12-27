package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NexusCorpusStore
import org.json.JSONObject
import org.json.JSONArray

/** Independent host exclusion audit of the actual native admitted evidence.
 * Only immutable identity/group/derivative edges enter the scratch store.
 * Evaluation populations and their truth never enter the constructor's
 * native corpus configuration. No evaluation or training is executed here. */
internal object NexusCorpusPartition {
    private val P=NexusCorpusProtocol
    private class AuditDb(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-partition-audit-v2.sqlite",null,2){
        override fun onConfigure(db:SQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
        override fun onCreate(db:SQLiteDatabase){
            // Preserve the v1 audit shape for historical receipts.
            db.execSQL("CREATE TABLE audits(id TEXT PRIMARY KEY,complete INTEGER NOT NULL DEFAULT 0,admission INTEGER NOT NULL DEFAULT 0,ordinal INTEGER NOT NULL DEFAULT 0,updated INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE nodes(audit TEXT NOT NULL REFERENCES audits(id) ON DELETE CASCADE,kind TEXT NOT NULL,value TEXT NOT NULL,processed INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(audit,kind,value))")
            db.execSQL("CREATE INDEX node_frontier ON nodes(audit,processed,kind,value)")
            install(db)
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            check(old==1&&new==2);install(db)
        }
        private fun install(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE partition_runs(id TEXT PRIMARY KEY,manifest TEXT NOT NULL,complete INTEGER NOT NULL DEFAULT 0,admission INTEGER NOT NULL DEFAULT 0,ordinal INTEGER NOT NULL DEFAULT 0,updated INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE partition_nodes(audit TEXT NOT NULL REFERENCES partition_runs(id) ON DELETE CASCADE,role TEXT NOT NULL,kind TEXT NOT NULL,value TEXT NOT NULL,processed INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(audit,role,kind,value))")
            db.execSQL("CREATE INDEX partition_frontier ON partition_nodes(audit,processed,role,kind,value)")
            db.execSQL("CREATE INDEX partition_intersection ON partition_nodes(audit,kind,value,role)")
        }
    }
    data class Stamp(val evidence:String,val relations:String,val receipt:JSONObject,
                     internal val admissions:List<Admission>)
    internal data class Admission(val role:String,val name:String,val inventory:String,val snapshot:String,
                                  val revision:String,val digest:String,val count:Long){
        fun json()=JSONObject().put("role",role).put("name",name).put("inventory",inventory)
            .put("snapshot",snapshot).put("revision",revision).put("digest",digest).put("count",count)

        fun requireCurrent(actual:JSONObject){
            // Per-original population digests do not cover the snapshot-level
            // revision. Sealed/development never enter the constructor's native
            // opening, so this host audit must independently bind that revision.
            P.require(actual.opt("complete")==true&&actual.getString("inventoryId")==inventory&&
                actual.getString("snapshotId")==snapshot&&revision.isNotBlank()&&actual.getString("revision")==revision&&
                actual.getString("digest")==digest&&actual.getLong("count")==count&&count>0L&&
                (actual.optJSONObject("artworkPartition")?.let{it.getBoolean("complete")&&it.getString("role")==role}!=false),
                "STALE","Independent partition source admission changed")
        }
    }

    /** Read only the already verified admissions, never an evaluator asset,
     * page of originals, label or protected truth payload. */
    internal fun checkEvaluationAdmissions(stamp:Stamp,check:()->Unit,
                                           read:(String,String)->JSONObject){
        check()
        for(admission in stamp.admissions){
            if(admission.role !in setOf("development","sealed"))continue
            check()
            admission.requireCurrent(read(admission.inventory,admission.snapshot))
        }
        check()
    }
    private fun protectedKeys(a:JSONArray):Set<String>{
        val values=HashSet<String>()
        for(i in 0 until a.length()){
            val key=a.opt(i)
            P.require(key is String&&key.isNotBlank(),"SCHEMA","Protected groups must be explicit nonempty identifiers")
            values.add(key as String)
        }
        return values
    }
    private fun relationRevision(db:SQLiteDatabase):String=NexusRelationRevision.stamp(db)
    fun assertCurrent(c:Context,stamp:Stamp){
        P.require(NexusCorpusEvidence.revision(c)==stamp.evidence,"STALE","Owner source assertions changed after partition audit")
        NexusRegistry(c).corpusReadDatabase().use{registry->
            if(android.os.Build.VERSION.SDK_INT>=35)registry.beginTransactionReadOnly()
            else registry.beginTransactionNonExclusive()
            try{
                P.require(relationRevision(registry)==stamp.relations,"STALE","Source derivative graph changed after partition audit")
            }finally{registry.endTransaction()}
        }
    }
    private fun transaction(db:SQLiteDatabase,action:()->Unit){
        db.beginTransactionNonExclusive()
        try{action();db.setTransactionSuccessful()}finally{db.endTransaction()}
    }
    internal fun neighbors(registry:SQLiteDatabase,shas:List<String>,receive:(String)->Unit){
        if(shas.isEmpty())return
        val marks=shas.joinToString(","){"?"}
        fun edges(table:String){
            registry.rawQuery("SELECT source_sha FROM "+table+" WHERE output_sha IN ("+marks+") UNION SELECT output_sha FROM "+table+" WHERE source_sha IN ("+marks+")",(shas+shas).toTypedArray()).use{
                while(it.moveToNext())receive(it.getString(0))
            }
        }
        edges("content_relations")
        if(NexusCorpusEvidence.pdfReceiptsAvailable(registry))edges("pdf_source_receipts")
    }
    private fun admissions(role:String,frontiers:JSONObject,check:()->Unit,
                           read:(String,String)->JSONObject):List<Admission>{
        return frontiers.keys().asSequence().sorted().map{name->
            check()
            val f=frontiers.getJSONObject(name)
            val inventory=f.getJSONObject("inventory").getString("inventoryId")
            val snapshot=f.getString("snapshotId")
            val retained=f.getJSONObject("admission")
            Admission(role,name,inventory,snapshot,retained.getString("revision"),retained.getString("digest"),
                retained.getLong("count")).also{expected->
                expected.requireCurrent(read(inventory,snapshot))
            }
        }.toList()
    }

    /** Preview the exact durable admissions. This is not the independent
     * source-work/duplicate/derivative audit and never opens originals. */
    internal fun reviewAdmissions(frontiers:JSONObject,evaluation:JSONObject,requireIndependent:Boolean,
                                  check:()->Unit,read:(String,String)->JSONObject):List<Admission>{
        check()
        P.require(evaluation.length()==0&&!requireIndependent||
            evaluation.keys().asSequence().toSet()==setOf("development","sealed"),
            "INCOMPLETE","Both independent evaluation populations must be admitted")
        val admitted=admissions("construction",frontiers,check,read)+
            admissions("development",evaluation.optJSONObject("development")?:JSONObject(),check,read)+
            admissions("sealed",evaluation.optJSONObject("sealed")?:JSONObject(),check,read)
        val completePartitions=admitted.any{it.role=="development"}&&admitted.any{it.role=="sealed"}
        P.require(evaluation.length()==0||completePartitions,"INCOMPLETE","Both independent evaluation populations must be admitted")
        P.require(admitted.any{it.role=="construction"},"INCOMPLETE","No construction evidence")
        // A whole identical admission can never belong to two partitions.
        admitted.groupBy{Triple(it.inventory,it.snapshot,it.digest)}.values.forEach{rows->
            P.require(rows.map{it.role}.distinct().size==1,"PERMISSION","One native selection occurs in multiple partitions")
        }
        check()
        return admitted
    }

    /** A subject localizer is fitted against a separate frozen codec.
     * Independently protect the exact reference, fit, calibration and sealed
     * originals from each other using the same durable source-relation
     * frontier as the ordinary image admission. Only identities enter this
     * audit; neither evaluation pixels nor labels enter the optimizer. */
    @Synchronized fun auditLocalizer(c:Context,partitions:List<Set<String>>,signal:CancellationSignal):JSONObject =
        auditLocalizerRoles(c,listOf("reference","fit","calibration","sealed"),partitions,signal)
    @Synchronized fun auditLocalizerConstruction(c:Context,reference:Set<String>,fit:Set<String>,signal:CancellationSignal):JSONObject =
        auditLocalizerRoles(c,listOf("reference","fit"),listOf(reference,fit),signal)
    private val transferRoles=listOf("reference","fit","development-reference","development-probe","sealed-reference","sealed-probe")
    @Synchronized fun auditLocalizerTransfer(c:Context,partitions:List<Set<String>>,signal:CancellationSignal):JSONObject =
        auditLocalizerRoles(c,transferRoles,partitions,signal)
    @Synchronized fun auditLocalizerTransferReferences(c:Context,qualification:List<Set<String>>,references:List<Set<String>>,signal:CancellationSignal):JSONObject =
        auditLocalizerRoles(c,transferRoles+references.indices.map{"query-$it"},qualification+references,signal)
    private fun auditLocalizerRoles(c:Context,roles:List<String>,partitions:List<Set<String>>,signal:CancellationSignal):JSONObject{
        require(partitions.size==roles.size&&partitions.all{it.isNotEmpty()&&it.all(P.sha::matches)}&&
            partitions.sumOf{it.size.toLong()}==partitions.flatten().distinct().size.toLong())
        signal.throwIfCanceled()
        return NexusRegistry(c).corpusReadDatabase().use{registry->
            if(android.os.Build.VERSION.SDK_INT>=35)registry.beginTransactionReadOnly()
            else registry.beginTransactionNonExclusive()
            try{NexusCorpusEvidence.Reader(c).use{evidence->
                val relationStamp=relationRevision(registry)
                val manifest=JSONObject().put("schema","nexus.artwork-localizer-source-partitions/1")
                    .put("partitions",JSONArray(roles.zip(partitions).map{(role,roots)->JSONObject()
                        .put("role",role).put("originals",JSONArray(roots.sorted()))}))
                    .put("evidenceRevision",evidence.revision).put("relations",relationStamp)
                val id=P.digest(manifest)
                AuditDb(c).use{helper->
                    val db=helper.writableDatabase
                    var checks=0
                    fun protect(role:String,kind:String,value:String){
                        signal.throwIfCanceled()
                        if(kind=="sha")require(P.sha.matches(value))
                        if(++checks%256==0&&NexusPhoneBudget.spendable(c.noBackupFilesDir)<=0)
                            throw NexusResidentBudget.MemoryPressure()
                        val conflicts=db.rawQuery("SELECT 1 FROM partition_nodes WHERE audit=? AND kind=? AND value=? AND role<>? LIMIT 1",
                            arrayOf(id,kind,value,role)).use{it.moveToFirst()}
                        P.require(!conflicts,"PERMISSION","Localizer source partitions overlap through actual group or derivative evidence")
                        db.execSQL("INSERT OR IGNORE INTO partition_nodes(audit,role,kind,value) VALUES(?,?,?,?)",arrayOf(id,role,kind,value))
                    }
                    transaction(db){
                        db.execSQL("INSERT OR IGNORE INTO partition_runs(id,manifest,updated) VALUES(?,?,?)",
                            arrayOf(id,P.canonical(manifest),System.currentTimeMillis()))
                        val done=db.rawQuery("SELECT complete FROM partition_runs WHERE id=?",arrayOf(id)).use{it.moveToFirst();it.getInt(0)!=0}
                        if(!done)for((role,roots) in roles.zip(partitions)){
                            for(sha in roots){
                                // A hash alone cannot establish independence
                                // from other registered originals of the same work.
                                val keys=linkedSetOf<String>()
                                evidence.keysForShas(listOf(sha)){keys.add(it)}
                                P.require(keys.isNotEmpty(),"INCOMPLETE","Localizer original has no verified independent source grouping")
                                protect(role,"sha",sha);keys.forEach{protect(role,"key",it)}
                            }
                        }
                    }
                    val done=db.rawQuery("SELECT complete FROM partition_runs WHERE id=?",arrayOf(id)).use{it.moveToFirst();it.getInt(0)!=0}
                    if(!done){
                        while(true){
                            signal.throwIfCanceled()
                            val nodes=db.rawQuery("SELECT role,kind,value FROM partition_nodes WHERE audit=? AND processed=0 ORDER BY role,kind,value LIMIT 64",arrayOf(id)).use{rows->
                                buildList{while(rows.moveToNext())add(Triple(rows.getString(0),rows.getString(1),rows.getString(2)))}
                            }
                            if(nodes.isEmpty())break
                            transaction(db){
                                for((role,items) in nodes.groupBy{it.first}){
                                    val keys=items.filter{it.second=="key"}.map{it.third}
                                    val shas=items.filter{it.second=="sha"}.map{it.third}
                                    evidence.shasForKeys(keys){protect(role,"sha",it)}
                                    evidence.keysForShas(shas){protect(role,"key",it)}
                                    neighbors(registry,shas){protect(role,"sha",it)}
                                }
                                for(node in nodes)db.execSQL("UPDATE partition_nodes SET processed=1 WHERE audit=? AND role=? AND kind=? AND value=?",
                                    arrayOf(id,node.first,node.second,node.third))
                            }
                        }
                        signal.throwIfCanceled()
                        transaction(db){
                            db.execSQL("UPDATE partition_runs SET complete=1,updated=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))
                            db.execSQL("DELETE FROM partition_nodes WHERE audit=?",arrayOf(id))
                        }
                    }
                }
                manifest.put("auditSha256",id).put("complete",true).put("labelsExposed",false)
            }}finally{registry.endTransaction()}
        }
    }

    @Synchronized fun audit(c:Context,client:NexusCorpusClient,store:NexusCorpusStore,frontiers:JSONObject,
                            protected:JSONArray,signal:CancellationSignal,evaluation:JSONObject=JSONObject()):Stamp{
        signal.throwIfCanceled()
        val excluded=protectedKeys(protected)
        val admitted=reviewAdmissions(frontiers,evaluation,false,signal::throwIfCanceled){inventory,snapshot->
            store.requireObservedAdmission(client,inventory,snapshot)
        }
        val completePartitions=admitted.any{it.role=="development"}&&admitted.any{it.role=="sealed"}
        val stamp=NexusRegistry(c).corpusReadDatabase().use{registry->
            if(android.os.Build.VERSION.SDK_INT>=35)registry.beginTransactionReadOnly()
            else registry.beginTransactionNonExclusive()
            try{
                NexusCorpusEvidence.Reader(c).use{evidence->
                    val relationStamp=relationRevision(registry)
                    val manifest=JSONObject().put("schema","nexus-independent-partitions/3")
                        .put("admissions",JSONArray(admitted.map{it.json()}))
                        .put("protected",JSONArray(excluded.sorted())).put("evidenceRevision",evidence.revision)
                        .put("relations",relationStamp)
                    val id=P.digest(manifest)
                    AuditDb(c).use{helper->
                        val db=helper.writableDatabase
                        var checks=0
                        fun protect(role:String,kind:String,value:String){
                            signal.throwIfCanceled()
                            if(kind=="sha")P.require(P.sha.matches(value),"INTEGRITY","Invalid content relation identity")
                            if(++checks%256==0)P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Independent evidence audit storage unavailable")
                            val existing=db.rawQuery("SELECT role FROM partition_nodes WHERE audit=? AND kind=? AND value=?",arrayOf(id,kind,value)).use{r->
                                buildList{while(r.moveToNext())add(r.getString(0))}
                            }
                            P.require(existing.none{NexusPartitionPolicy.conflicts(role,it)},"PERMISSION",
                                "Construction/development/sealed evidence overlaps through a protected identity, source work, duplicate or derivative")
                            db.execSQL("INSERT OR IGNORE INTO partition_nodes(audit,role,kind,value) VALUES(?,?,?,?)",arrayOf(id,role,kind,value))
                        }
                        transaction(db){
                            db.execSQL("INSERT OR IGNORE INTO partition_runs(id,manifest,updated) VALUES(?,?,?)",
                                arrayOf(id,P.canonical(manifest),System.currentTimeMillis()))
                            val complete=db.rawQuery("SELECT complete FROM partition_runs WHERE id=?",arrayOf(id)).use{it.moveToFirst();it.getInt(0)!=0}
                            if(!complete)for(key in excluded){
                                protect("excluded","key",key)
                                if(P.sha.matches(key))protect("excluded","sha",key)
                            }
                        }
                        val progress=db.rawQuery("SELECT complete,admission,ordinal FROM partition_runs WHERE id=?",arrayOf(id)).use{
                            check(it.moveToFirst());Triple(it.getInt(0)!=0,it.getInt(1),it.getLong(2))
                        }
                        if(!progress.first){
                            // First persist every exact partition member. Only
                            // SHA, group and work identity are used, never
                            // semantic labels or protected truth payloads.
                            for(index in progress.second until admitted.size){
                                val a=admitted[index]
                                var first=if(index==progress.second)progress.third else 0L
                                while(first<a.count){
                                    signal.throwIfCanceled()
                                    val rows=store.selectedAssets(a.inventory,a.snapshot,first,minOf(64L,a.count-first).toInt())
                                    P.require(rows.length()>0&&rows.length().toLong()<=a.count-first,"INTEGRITY","Native selected evidence frontier has a hole")
                                    transaction(db){
                                        for(i in 0 until rows.length()){
                                            signal.throwIfCanceled()
                                            val asset=rows.getJSONObject(i)
                                            val groups=asset.optJSONArray("groups")
                                            val work=asset.optJSONObject("provenance")?.optString("sourceWork")
                                            P.require(groups!=null&&groups.length()>0&&!work.isNullOrBlank(),
                                                "INCOMPLETE","Actual source work and identity/session groups are required for an independent partition")
                                            for(j in 0 until checkNotNull(groups).length()){
                                                val group=groups.opt(j)
                                                P.require(group is String&&group.isNotBlank(),"SCHEMA","Invalid source group")
                                            }
                                            NexusCorpusEvidence.checkPinned(evidence,asset)
                                            protect(a.role,"sha",asset.getString("originalSha256"))
                                            for(key in NexusCorpusEvidence.groupingKeys(asset))protect(a.role,"key",key)
                                        }
                                        first=Math.addExact(first,rows.length().toLong())
                                        db.execSQL("UPDATE partition_runs SET admission=?,ordinal=?,updated=? WHERE id=?",
                                            arrayOf(index,first,System.currentTimeMillis(),id))
                                    }
                                }
                                db.execSQL("UPDATE partition_runs SET admission=?,ordinal=0,updated=? WHERE id=?",arrayOf(index+1,System.currentTimeMillis(),id))
                            }
                            // Every exact identity expands across the same
                            // immutable active evidence and relation graph.
                            // The role is part of every durable BFS node.
                            while(true){
                                signal.throwIfCanceled()
                                val nodes=db.rawQuery("SELECT role,kind,value FROM partition_nodes WHERE audit=? AND processed=0 ORDER BY role,kind,value LIMIT 64",arrayOf(id)).use{rows->
                                    buildList{while(rows.moveToNext())add(Triple(rows.getString(0),rows.getString(1),rows.getString(2)))}
                                }
                                if(nodes.isEmpty())break
                                transaction(db){
                                    for((role,items) in nodes.groupBy{it.first}){
                                        val keys=items.filter{it.second=="key"}.map{it.third}
                                        val shas=items.filter{it.second=="sha"}.map{it.third}
                                        evidence.shasForKeys(keys){protect(role,"sha",it)}
                                        evidence.keysForShas(shas){protect(role,"key",it)}
                                        neighbors(registry,shas){protect(role,"sha",it)}
                                    }
                                    for(node in nodes)db.execSQL("UPDATE partition_nodes SET processed=1 WHERE audit=? AND role=? AND kind=? AND value=?",arrayOf(id,node.first,node.second,node.third))
                                    db.execSQL("UPDATE partition_runs SET updated=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))
                                }
                            }
                            signal.throwIfCanceled()
                            transaction(db){
                                db.execSQL("UPDATE partition_runs SET complete=1,updated=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))
                                db.execSQL("DELETE FROM partition_nodes WHERE audit=?",arrayOf(id))
                            }
                        }
                    }
                    val counts=JSONObject()
                    for(role in listOf("construction","development","sealed"))
                        counts.put(role,admitted.filter{it.role==role}.fold(0L){n,a->Math.addExact(n,a.count)})
                    Stamp(evidence.revision,relationStamp,JSONObject().put("protocol","nexus-independent-partition-audit/2")
                        .put("auditId",id).put("sourceIdentityDisjoint",true).put("allThreePartitionsAdmitted",completePartitions)
                        .put("locationCounts",counts).put("evidenceRevision",evidence.revision)
                        .put("relationRevision",relationStamp).put("evaluationExecuted",false)
                        .put("sealedTruthProvidedToConstructor",false),admitted)
                }
            }finally{registry.endTransaction()}
        }
        assertCurrent(c,stamp)
        return stamp
    }
}
