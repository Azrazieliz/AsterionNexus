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
    private class AuditDb(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-partition-audit-v2.sqlite",null,3){
        override fun onConfigure(db:SQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
        override fun onCreate(db:SQLiteDatabase){
            // Preserve the v1 audit shape for historical receipts.
            db.execSQL("CREATE TABLE audits(id TEXT PRIMARY KEY,complete INTEGER NOT NULL DEFAULT 0,admission INTEGER NOT NULL DEFAULT 0,ordinal INTEGER NOT NULL DEFAULT 0,updated INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE nodes(audit TEXT NOT NULL REFERENCES audits(id) ON DELETE CASCADE,kind TEXT NOT NULL,value TEXT NOT NULL,processed INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(audit,kind,value))")
            db.execSQL("CREATE INDEX node_frontier ON nodes(audit,processed,kind,value)")
            install(db);installLocalizerClosure(db)
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            require(old in 1..2&&new==3)
            if(old==1)install(db)
            installLocalizerClosure(db)
        }
        private fun installLocalizerClosure(db:SQLiteDatabase){
            // Exact graph revision + actual original roots, independent of
            // the role assigned by a particular Create or evaluation. No
            // source images, feature tensors or semantic label targets.
            db.execSQL("CREATE TABLE localizer_closure_runs(id TEXT PRIMARY KEY, graph TEXT NOT NULL, roots TEXT NOT NULL, observed TEXT NOT NULL, complete INTEGER NOT NULL DEFAULT 0, updated INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX localizer_closure_graph ON localizer_closure_runs(graph,updated)")
            db.execSQL("CREATE TABLE localizer_closure_nodes(run TEXT NOT NULL REFERENCES localizer_closure_runs(id) ON DELETE CASCADE,kind TEXT NOT NULL,value TEXT NOT NULL,processed INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(run,kind,value)) WITHOUT ROWID")
            db.execSQL("CREATE INDEX localizer_closure_frontier ON localizer_closure_nodes(run,processed,kind,value)")
            db.execSQL("CREATE TABLE localizer_disjoint_pairs(left_run TEXT NOT NULL REFERENCES localizer_closure_runs(id) ON DELETE CASCADE,right_run TEXT NOT NULL REFERENCES localizer_closure_runs(id) ON DELETE CASCADE,PRIMARY KEY(left_run,right_run)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE partition_observed_proofs(audit TEXT PRIMARY KEY REFERENCES partition_runs(id) ON DELETE CASCADE,observed TEXT NOT NULL,filter BLOB,digest TEXT,node_count INTEGER NOT NULL DEFAULT 0)")
            // One compact fingerprint per actual original across all
            // Executables. A proof timestamp refresh is not a new group edge.
            db.execSQL("CREATE TABLE observed_group_fingerprints(sha TEXT PRIMARY KEY,epoch TEXT NOT NULL,checked INTEGER NOT NULL,changed INTEGER NOT NULL,digest TEXT NOT NULL) WITHOUT ROWID")
        }
        private fun install(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE partition_runs(id TEXT PRIMARY KEY,manifest TEXT NOT NULL,complete INTEGER NOT NULL DEFAULT 0,admission INTEGER NOT NULL DEFAULT 0,ordinal INTEGER NOT NULL DEFAULT 0,updated INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE partition_nodes(audit TEXT NOT NULL REFERENCES partition_runs(id) ON DELETE CASCADE,role TEXT NOT NULL,kind TEXT NOT NULL,value TEXT NOT NULL,processed INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(audit,role,kind,value))")
            db.execSQL("CREATE INDEX partition_frontier ON partition_nodes(audit,processed,role,kind,value)")
            db.execSQL("CREATE INDEX partition_intersection ON partition_nodes(audit,kind,value,role)")
        }
    }
    data class Stamp(val evidence:String,val relations:String,val receipt:JSONObject,
                     internal val admissions:List<Admission>,@Volatile internal var observedSourceRevision:String?=null)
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
    fun assertCurrent(c:Context,stamp:Stamp,signal:CancellationSignal=CancellationSignal()){
        signal.throwIfCanceled()
        P.require(NexusCorpusEvidence.revision(c)==stamp.evidence,"STALE","Owner source assertions changed after partition audit")
        NexusRegistry(c).corpusReadDatabase().use{registry->
            if(android.os.Build.VERSION.SDK_INT>=35)registry.beginTransactionReadOnly()
            else registry.beginTransactionNonExclusive()
            try{
                P.require(relationRevision(registry)==stamp.relations,"STALE","Source derivative graph changed after partition audit")
                stamp.observedSourceRevision?.let{previous->
                    val actual=NexusCorpusProofRevision.stamp(registry)
                    if(actual!=previous){
                        val id=stamp.receipt.getString("auditId")
                        val valid=AuditDb(c).use{helper->partitionObservedCurrent(helper.writableDatabase,registry,id,actual,signal)}
                        P.require(valid,"STALE","Observed original source grouping may touch the independent training or evaluation partition")
                        stamp.observedSourceRevision=actual
                    }
                }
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
                val observed=NexusCorpusProofRevision.stamp(registry)
                P.require(evidence.observedSourceRevision()==observed,"STALE","Observed original source groups changed during audit opening")
                // An older untracked registry can still receive an exact
                // one-use audit, but cannot reuse historical closure proof.
                val observedPin=if(NexusCorpusProofRevision.tracked(observed))observed else "$observed:"+java.util.UUID.randomUUID()
                val manifest=JSONObject().put("schema","nexus.artwork-localizer-source-partitions/1")
                    .put("partitions",JSONArray(roles.zip(partitions).map{(role,roots)->JSONObject()
                        .put("role",role).put("originals",JSONArray(roots.sorted()))}))
                    .put("evidenceRevision",evidence.revision).put("relations",relationStamp).put("observedSourceRevision",observedPin)
                val id=P.digest(manifest)
                AuditDb(c).use{helper->
                    val db=helper.writableDatabase
                    val graph=P.digest(JSONObject().put("schema","nexus.localizer-original-relation-graph/1")
                        .put("evidenceRevision",evidence.revision).put("relations",relationStamp))
                    val ids=partitions.map{roots->P.digest(JSONObject().put("graph",graph).put("originals",JSONArray(roots.sorted())))}
                    transaction(db){
                        db.execSQL("INSERT OR IGNORE INTO partition_runs(id,manifest,updated) VALUES(?,?,?)",
                            arrayOf(id,P.canonical(manifest),System.currentTimeMillis()))
                    }
                    val done=db.rawQuery("SELECT complete FROM partition_runs WHERE id=?",arrayOf(id)).use{it.moveToFirst();it.getInt(0)!=0}
                    if(!done){
                        // Once the owner evidence/derivative graph moves, old
                        // closure proofs cannot support a new independence claim.
                        // Retire only advisory index rows, never Library data.
                        transaction(db){db.execSQL("DELETE FROM localizer_closure_runs WHERE graph<>?",arrayOf(graph))}
                        for((index,roots) in partitions.withIndex()){
                            localizerClosure(c,db,registry,evidence,graph,observedPin,ids[index],roots,ids.toSet(),signal)
                        }
                        // Each reusable role closure is exact and fully
                        // exhausted. Pairwise intersection is the same proof
                        // as simultaneous role propagation, without traversing
                        // six already-qualified groups every time K01 changes.
                        for(i in ids.indices)for(j in i+1 until ids.size){
                            signal.throwIfCanceled()
                            val left=minOf(ids[i],ids[j]);val right=maxOf(ids[i],ids[j])
                            // A complete disjoint pair under this exact graph
                            // revision remains proven when new reference roles
                            // arrive; only the additional intersections need work.
                            val proven=db.rawQuery("SELECT 1 FROM localizer_disjoint_pairs WHERE left_run=? AND right_run=?",
                                arrayOf(left,right)).use{it.moveToFirst()}
                            if(!proven){
                                val conflict=db.rawQuery("SELECT 1 FROM localizer_closure_nodes a JOIN localizer_closure_nodes b ON b.kind=a.kind AND b.value=a.value WHERE a.run=? AND b.run=? LIMIT 1",
                                    arrayOf(left,right)).use{it.moveToFirst()}
                                P.require(!conflict,"PERMISSION","Localizer source partitions overlap through actual group or derivative evidence")
                                db.execSQL("INSERT OR IGNORE INTO localizer_disjoint_pairs(left_run,right_run) VALUES(?,?)",arrayOf(left,right))
                            }
                        }
                        signal.throwIfCanceled()
                        transaction(db){
                            db.execSQL("UPDATE partition_runs SET complete=1,updated=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))
                            // Drop any interrupted legacy per-audit scratch;
                            // exact reusable closure rows have their own scope.
                            db.execSQL("DELETE FROM partition_nodes WHERE audit=?",arrayOf(id))
                        }
                    }
                }
                P.require(evidence.observedSourceRevision()==observed&&NexusCorpusProofRevision.stamp(registry)==observed,
                    "STALE","Observed original source groups changed during localizer audit")
                manifest.put("auditSha256",id).put("complete",true).put("labelsExposed",false)
            }}finally{registry.endTransaction()}
        }
    }

    /** Build the full actual source-relationship closure once for an exact
     * root roster and immutable graph revision. Cancellation preserves the
     * frontier, and no "complete" flag can appear before it is exhausted.
     * Reserve only advisory storage, evicting older unneeded cache closures
     * under real device pressure rather than restricting the Library. */
    private fun localizerClosure(c:Context,db:SQLiteDatabase,registry:SQLiteDatabase,evidence:NexusCorpusEvidence.Reader,
                                 graph:String,observed:String,id:String,roots:Set<String>,needed:Set<String>,signal:CancellationSignal){
        val canonical=P.canonical(JSONArray(roots.sorted()))
        val prior=db.rawQuery("SELECT graph,roots,complete,observed FROM localizer_closure_runs WHERE id=?",arrayOf(id)).use{r->
            if(!r.moveToFirst())null else{
                require(r.getString(0)==graph&&r.getString(1)==canonical)
                (r.getInt(2)!=0) to r.getString(3)
            }
        }
        if(prior!=null){
            val compatible=prior.second==observed||(prior.first&&localizerObservedUnchanged(db,registry,id,prior.second,observed,signal))
            if(prior.first&&compatible){
                db.execSQL("UPDATE localizer_closure_runs SET observed=?,updated=? WHERE id=?",arrayOf(observed,System.currentTimeMillis(),id))
                return
            }
            if(!compatible){
                // Cascade also retires pairwise disjoint proofs. A changed
                // source cannot inherit a previously completed comparison.
                db.execSQL("DELETE FROM localizer_closure_runs WHERE id=?",arrayOf(id))
            }
        }
        var checks=0
        fun protect(kind:String,value:String){
            signal.throwIfCanceled()
            if(kind=="sha")require(P.sha.matches(value))
            if(++checks%256==0&&NexusPhoneBudget.spendable(c.noBackupFilesDir)<=0){
                val old=db.rawQuery("SELECT id FROM localizer_closure_runs WHERE graph=? ORDER BY updated",arrayOf(graph)).use{r->
                    var candidate:String?=null
                    while(r.moveToNext()){val key=r.getString(0);if(key !in needed){candidate=key;break}}
                    candidate
                }
                if(old!=null)db.execSQL("DELETE FROM localizer_closure_runs WHERE id=?",arrayOf(old))
                P.require(old!=null||NexusPhoneBudget.spendable(c.noBackupFilesDir)>0,"RESOURCE","Independent localizer closure storage unavailable")
            }
            db.execSQL("INSERT OR IGNORE INTO localizer_closure_nodes(run,kind,value) VALUES(?,?,?)",arrayOf(id,kind,value))
        }
        transaction(db){
            db.execSQL("INSERT OR IGNORE INTO localizer_closure_runs(id,graph,roots,observed,updated) VALUES(?,?,?,?,?)",
                arrayOf(id,graph,canonical,observed,System.currentTimeMillis()))
            for(sha in roots){
                val keys=linkedSetOf<String>();evidence.keysForShas(listOf(sha)){keys.add(it)}
                P.require(keys.isNotEmpty(),"INCOMPLETE","Localizer original has no verified independent source grouping")
                protect("sha",sha);keys.forEach{protect("key",it)}
            }
        }
        while(true){
            signal.throwIfCanceled()
            val frontier=db.rawQuery("SELECT kind,value FROM localizer_closure_nodes WHERE run=? AND processed=0 ORDER BY kind,value LIMIT 64",arrayOf(id)).use{rows->
                buildList{while(rows.moveToNext())add(rows.getString(0) to rows.getString(1))}
            }
            if(frontier.isEmpty())break
            transaction(db){
                val keys=frontier.filter{it.first=="key"}.map{it.second}
                val shas=frontier.filter{it.first=="sha"}.map{it.second}
                evidence.shasForKeys(keys){protect("sha",it)}
                evidence.keysForShas(shas,observedGroups={sha,groups->rememberObservedGroup(db,observed,sha,groups)}){protect("key",it)}
                neighbors(registry,shas){protect("sha",it)}
                for((kind,value) in frontier)db.execSQL("UPDATE localizer_closure_nodes SET processed=1 WHERE run=? AND kind=? AND value=?",arrayOf(id,kind,value))
            }
        }
        signal.throwIfCanceled()
        transaction(db){db.execSQL("UPDATE localizer_closure_runs SET complete=1,updated=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))}
    }

    /** The registry's durable proof frontier lists exact changed original
     * SHA roots, including remote membership/proof changes. An unrelated
     * new artwork or verified location must not force a full reference
     * closure traversal. A changed existing member OR a newly observed
     * source group touching this closure invalidates it. Owner assertions
     * and derivative links are separately bound by the base graph digest. */
    private fun localizerObservedUnchanged(db:SQLiteDatabase,registry:SQLiteDatabase,id:String,
                                           old:String,current:String,signal:CancellationSignal):Boolean{
        return observedRootsUnchanged(db,registry,old,current,signal,exactMembership=true){kind,value->
            db.rawQuery("SELECT 1 FROM localizer_closure_nodes WHERE run=? AND kind=? AND value=? LIMIT 1",
                arrayOf(id,kind,value)).use{it.moveToFirst()}
        }
    }
    private fun observedGroupDigest(keys:Set<String>)=P.digest(JSONArray(keys.sorted()).toString())
    /** We already obtained these exact provider grouping keys during graph
     * traversal. Store their digest, not a source image or semantic label.
     * Same-proof timestamp refreshes must not invalidate an active course. */
    private fun rememberObservedGroup(db:SQLiteDatabase,stamp:String,sha:String,keys:Set<String>){
        if(!NexusCorpusProofRevision.tracked(stamp))return
        val epoch=stamp.substringBefore(':');val revision=stamp.substringAfter(':').toLongOrNull()?:return
        val digest=observedGroupDigest(keys)
        db.execSQL("INSERT INTO observed_group_fingerprints(sha,epoch,checked,changed,digest) VALUES(?,?,?,?,?) "+
            "ON CONFLICT(sha) DO UPDATE SET epoch=excluded.epoch,checked=excluded.checked,changed=CASE WHEN epoch=excluded.epoch AND digest=excluded.digest THEN changed ELSE excluded.changed END,digest=excluded.digest "+
            "WHERE epoch<>excluded.epoch OR checked<=excluded.checked",arrayOf(sha,epoch,revision,revision,digest))
    }
    private fun sameObservedMembership(db:SQLiteDatabase,old:String,current:String,sha:String,keys:Set<String>):Boolean{
        val epoch=current.substringBefore(':');val revision=current.substringAfter(':').toLongOrNull()?:return false
        val previous=old.substringAfter(':').toLongOrNull()?:return false
        val prior=db.rawQuery("SELECT epoch,checked,changed,digest FROM observed_group_fingerprints WHERE sha=?",arrayOf(sha)).use{r->
            if(!r.moveToFirst())false else r.getString(0)==epoch&&r.getLong(1) in previous..revision&&r.getLong(2)<=previous&&r.getString(3)==observedGroupDigest(keys)
        }
        rememberObservedGroup(db,current,sha,keys)
        return prior
    }
    private fun observedRootsUnchanged(db:SQLiteDatabase,registry:SQLiteDatabase,old:String,current:String,signal:CancellationSignal,
                                       exactMembership:Boolean=false,contains:(String,String)->Boolean):Boolean{
        if(!NexusCorpusProofRevision.tracked(old)||!NexusCorpusProofRevision.tracked(current)||
            old.substringBefore(':')!=current.substringBefore(':'))return false
        val after=old.substringAfter(':').toLongOrNull()?:return false
        val through=current.substringAfter(':').toLongOrNull()?:return false
        if(through<after)return false
        var last=""
        while(true){
            signal.throwIfCanceled()
            val changes=NexusCorpusProofRevision.changed(registry,"registry-all","",after,through,last,128).use{r->
                buildList{while(r.moveToNext())add(r.getString(0))}
            }
            if(changes.isEmpty())return true
            for(sha in changes){
                signal.throwIfCanceled()
                if(!P.sha.matches(sha))return false
                val observed=NexusArtworkObservedEvidence.get(registry,sha)
                val keys=observed?.let(NexusCorpusEvidence::groupingKeys).orEmpty()
                if(contains("sha",sha)){
                    // Only exact closure membership proves the original
                    // was actually observed at the prior audit. A compact
                    // filter hit may be a false positive, so it always
                    // re-audits; a global fingerprint must never turn that
                    // approximate hit into permission to acquire.
                    if(!exactMembership||!sameObservedMembership(db,old,current,sha,keys))return false
                }else if(keys.any{contains("key",it)})return false
            }
            last=changes.last()
        }
    }

    /** Reuse the previously exhausted ordinary partition graph only when
     * the durable changed-original frontier cannot intersect it. The
     * compact membership filter is conservative: uncertainty triggers the
     * real audit, never permission to acquire protected evaluation sources. */
    private fun partitionObservedCurrent(db:SQLiteDatabase,registry:SQLiteDatabase,id:String,current:String,signal:CancellationSignal):Boolean{
        val proof=db.rawQuery("SELECT p.observed,p.filter,p.digest,r.complete FROM partition_observed_proofs p JOIN partition_runs r ON r.id=p.audit WHERE p.audit=?",
            arrayOf(id)).use{r->
            if(!r.moveToFirst()||r.getInt(3)==0)null else Triple(r.getString(0),if(r.isNull(1))null else r.getBlob(1),if(r.isNull(2))null else r.getString(2))
        }?:return false
        if(proof.first==current)return true
        val bytes=proof.second?:return false
        if(bytes.isEmpty())return false
        val filter=NexusPartitionMembership(bytes)
        if(proof.third!=filter.digest()||!observedRootsUnchanged(db,registry,proof.first,current,signal,contains=filter::mayContain))return false
        db.execSQL("UPDATE partition_observed_proofs SET observed=? WHERE audit=? AND observed=?",arrayOf(current,id,proof.first))
        return db.rawQuery("SELECT observed FROM partition_observed_proofs WHERE audit=?",arrayOf(id)).use{r->r.moveToFirst()&&r.getString(0)==current}
    }
    private fun capturePartitionMembership(c:Context,db:SQLiteDatabase,id:String,signal:CancellationSignal):Pair<Long,NexusPartitionMembership?>{
        val count=db.rawQuery("SELECT COUNT(*) FROM partition_nodes WHERE audit=?",arrayOf(id)).use{r->require(r.moveToFirst());r.getLong(0)}
        // CursorWindow is a real platform transport budget. Keep this
        // advisory proof compact; lower capacity means more conservative
        // invalidations, not a smaller source population or false negatives.
        val memory=runCatching{NexusResidentBudget.capacity(c)}.getOrDefault(0L)
        val filter=NexusPartitionMembership.sized(count,minOf(memory/256,1L shl 20))
        if(filter!=null)db.rawQuery("SELECT kind,value FROM partition_nodes WHERE audit=?",arrayOf(id)).use{r->
            var measured=0L
            while(r.moveToNext()){
                signal.throwIfCanceled();filter.add(r.getString(0),r.getString(1));measured++
            }
            require(measured==count)
        }
        return count to filter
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
                    val observed=NexusCorpusProofRevision.stamp(registry)
                    P.require(evidence.observedSourceRevision()==observed,"STALE","Observed original source groups changed during partition opening")
                    val observedPin=if(NexusCorpusProofRevision.tracked(observed))observed else "$observed:"+java.util.UUID.randomUUID()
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
                            val previousObserved=db.rawQuery("SELECT observed FROM partition_observed_proofs WHERE audit=?",arrayOf(id)).use{r->
                                if(r.moveToFirst())r.getString(0)else null
                            }
                            val reusable=if(complete)partitionObservedCurrent(db,registry,id,observedPin,signal) else previousObserved==observedPin
                            if(!reusable){
                                // Previously completed audits did not retain
                                // an observed proof frontier, and an interrupted
                                // audit must not resume through changed edges.
                                db.execSQL("DELETE FROM partition_nodes WHERE audit=?",arrayOf(id))
                                db.execSQL("UPDATE partition_runs SET complete=0,admission=0,ordinal=0,updated=? WHERE id=?",
                                    arrayOf(System.currentTimeMillis(),id))
                                db.execSQL("INSERT OR REPLACE INTO partition_observed_proofs(audit,observed) VALUES(?,?)",arrayOf(id,observedPin))
                            }
                            if(!complete||!reusable)for(key in excluded){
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
                            val (nodeCount,filter)=capturePartitionMembership(c,db,id,signal)
                            transaction(db){
                                db.execSQL("INSERT OR REPLACE INTO partition_observed_proofs(audit,observed,filter,digest,node_count) VALUES(?,?,?,?,?)",
                                    arrayOf(id,observedPin,filter?.bytes,filter?.digest(),nodeCount))
                                db.execSQL("UPDATE partition_runs SET complete=1,updated=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))
                                db.execSQL("DELETE FROM partition_nodes WHERE audit=?",arrayOf(id))
                            }
                        }
                    }
                    P.require(evidence.observedSourceRevision()==observed&&NexusCorpusProofRevision.stamp(registry)==observed,
                        "STALE","Observed original source groups changed during partition audit")
                    val counts=JSONObject()
                    for(role in listOf("construction","development","sealed"))
                        counts.put(role,admitted.filter{it.role==role}.fold(0L){n,a->Math.addExact(n,a.count)})
                    Stamp(evidence.revision,relationStamp,JSONObject().put("protocol","nexus-independent-partition-audit/2")
                        .put("auditId",id).put("sourceIdentityDisjoint",true).put("allThreePartitionsAdmitted",completePartitions)
                        .put("locationCounts",counts).put("evidenceRevision",evidence.revision)
                        .put("relationRevision",relationStamp).put("observedSourceRevision",observedPin).put("evaluationExecuted",false)
                        .put("sealedTruthProvidedToConstructor",false),admitted,observed.takeIf{NexusCorpusProofRevision.tracked(it)})
                }
            }finally{registry.endTransaction()}
        }
        assertCurrent(c,stamp,signal)
        return stamp
    }
}
