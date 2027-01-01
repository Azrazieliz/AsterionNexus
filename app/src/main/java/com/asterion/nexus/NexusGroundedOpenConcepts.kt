package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Grounded external concepts are not predicted owner ratings, automatic
 * identity labels, or a parallel canonical catalog. An opaque identity is
 * keyed by the exact attested concept URI. Independent current source
 * assertions teach and test its representation on already owned originals.
 * Qualified named local observations go through ordinary E08 Review; the K07
 * family/alias/canonical identity still needs its own semantic authority.
 */
internal object NexusGroundedOpenConcepts {
    private val p=NexusCorpusProtocol
    private fun array(a:JSONArray)=List(a.length(),a::getJSONObject)
    private fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_named_source(
          concept TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL, source_receipts TEXT NOT NULL,
          PRIMARY KEY(concept,sha)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_named_concept(
          concept TEXT PRIMARY KEY, due INTEGER NOT NULL DEFAULT 0, attempt TEXT,
          retained TEXT, predecessor TEXT, state TEXT NOT NULL DEFAULT 'pending')""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_named_due ON nx_e08_named_concept(due,concept)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_named_cursor(id INTEGER PRIMARY KEY CHECK(id=1),after_id INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO nx_e08_named_cursor(id,after_id) VALUES(1,0)")
    }
    private fun exists(db:SQLiteDatabase)=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_named_concept'",null).use{it.moveToFirst()}
    private data class Authority(val identity:String,val trust:JSONObject)
    /** Reuse the already owner-approved independent E08 evaluator
     * authority, not a producer's general trust list. Do not request a
     * K07 writing key or let the external source enroll an evaluator. */
    private fun authority(c:Context,signal:CancellationSignal):Authority{
        signal.throwIfCanceled()
        val store=NexusIntegratedExecutables
        val trust=p.copy(store.evaluatorTrust(c,"E08")?:error("No independent E08 evaluator authority"))
        val pin=store.coreRecognitionPin(c)
        val producer=pin?.let{store.retained(c,it)}
        val keys=trust.getJSONObject("trustedKeys")
        val ownerKeys=producer?.admission?.trust?.getJSONObject("trustedKeys")?.optJSONArray(checkNotNull(pin).namespace)
            ?.let{a->(0 until a.length()).map{a.getString(it).lowercase()}.toSet()}.orEmpty()
        // The evaluator enrollment already excludes the E08 producer's
        // author/signing keys. No usable signed inference edition is a
        // legitimate first-use state, not grounds to require one.
        pin?.let{keys.remove(it.namespace)}
        keys.remove(store.identity(c,"E08"))
        for(issuer in keys.keys().asSequence().toList()){
            val rows=keys.getJSONArray(issuer);val external=(0 until rows.length()).map(rows::getString).filter{it.lowercase() !in ownerKeys}
            if(external.isEmpty())keys.remove(issuer)else keys.put(issuer,JSONArray(external))
        }
        // Unrelated evaluator enrollment never invalidates an existing
        // qualifying concept. Current source signatures recheck revocation
        // and actual approved key at every use.
        return Authority(p.digest("E08-independent-annotation-authority:"+store.identity(c,"E08")),trust)
    }
    private fun group(sha:String)=StandaloneRuntime.e08ReviewSourceFamily(sha)
    private fun rawProducer(head:JSONObject)=CoreOwnerArtworkAnalysis.Ref(
        p.digest("independent-named-raw:"+head.getString("checkpointSha256")+":"+head.getString("requestSha256")),1L)
    private fun rawCurrent(c:Context,head:JSONObject)=NexusE08RawApertures.namedHead(c)?.let{
        rawProducer(it)==rawProducer(head)}==true
    // Keep an annotating publisher in a fixed partition across revisions,
    // before ever observing its labels or model outcome. Same-key reuse
    // across publishers is additionally excluded by the native cohort gate.
    private fun held(publisher:String)=p.digest("e08-independent-annotation-partition:"+publisher).substring(0,8).toLong(16)%3L==0L
    private data class Member(val source:StandaloneRuntime.E08SemanticOriginal,val location:StandaloneRuntime.NexusRatingSource,
        val group:String,val publication:NexusDownloadV11Store.NamedRegionClaim,val proof:String,val raster:String,val revision:String,
        val rawWitness:Boolean=false){
        val claim get()=publication.claim
        val held get()=NexusGroundedOpenConcepts.held(publication.publisher)
        fun pin()=JSONObject().put("sha",source.sha).put("bytes",source.bytes).put("imageId",source.imageId)
            .put("sourceRevision",revision).put("group",group).put("proof",proof).put("raster",raster)
            .put("claimReceipt",claim.receipt).put("publisher",publication.publisher).put("publication",publication.publication)
            .put("lineage",publication.lineage.wire()).put("publicKey",claim.publicKey).put("positive",claim.positive)
            .put("partition",if(held)"held" else "study").put("bounds",claim.bounds).put("extent",claim.extent)
            .apply{if(rawWitness)put("witnessKind","verified-independent-raw-field") }
        fun page()=JSONObject().put("source",source.sha).put("qualificationGroup",group).put("extent",claim.extent)
            .put("partition",if(held)"held" else "study").put("independentAssertion",claim.assertion)
            .put("attestationSha256",claim.receipt).put("annotationPublicKey",claim.publicKey).put("publisher",publication.publisher)
    }
    private fun agreeing(candidates:List<NexusDownloadV11Store.NamedRegionClaim>):Boolean =
        candidates.firstOrNull()?.claim?.let{first->candidates.all{first.agreesWith(it.claim)}}==true

    private fun matchesPin(row:NexusDownloadV11Store.NamedRegionClaim,pin:JSONObject):Boolean =
        row.claim.receipt==pin.getString("claimReceipt")&&row.publisher==pin.getString("publisher")&&
            row.publication==pin.getString("publication")&&row.claim.publicKey==pin.getString("publicKey")&&
            p.same(row.lineage.wire(),pin.getJSONObject("lineage"))&&
            row.claim.positive==pin.getBoolean("positive")&&p.canonical(row.claim.bounds)==p.canonical(pin.getJSONArray("bounds"))&&
            p.canonical(row.claim.extent)==p.canonical(pin.getJSONArray("extent"))

    private fun memberCurrent(c:Context,db:SQLiteDatabase,m:Member,auth:Authority,ref:CoreOwnerArtworkAnalysis.Ref,head:JSONObject,signal:CancellationSignal):Boolean{
        return StandaloneRuntime.e08SemanticOriginalCurrent(m.source)&&m.location.matchesRevision(StandaloneRuntime.nexusRatingSource(m.source.imageId))&&
            group(m.source.sha)==m.group&&NexusDownloadV11Store(c).use{store->
                val current=store.namedRegionClaims(m.source.sha,m.source.bytes,auth.trust).filter{it.claim.key==m.claim.key}
                agreeing(current)&&current.any{row->matchesPin(row,m.pin())}
            }&&
            if(m.rawWitness)NexusE08RawApertures.cachedNamedRawWitness(c,head,m.source,m.claim.extent,signal)?.let{
                it.proof==m.proof&&it.raster==m.raster}==true
            else db.rawQuery("""SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=?
                AND edition=? AND authority=? AND proof=?""",arrayOf(m.source.imageId.toString(),m.revision,ref.edition,ref.authority.toString(),m.proof)).use{it.moveToFirst()}
    }
    /** Incremental current publication scan, no network search and no
     * automatic acquisition. Every selected annotation must still exist in
     * both current and verified historical publication data. */
    private fun discover(c:Context,db:SQLiteDatabase,auth:Authority,signal:CancellationSignal):Boolean{
        val after=db.rawQuery("SELECT after_id FROM nx_e08_named_cursor WHERE id=1",null).use{it.moveToFirst();it.getLong(0)}
        return NexusDownloadV11Store(c).use{store->
            val source=store.namedRegionOriginals(after,32)
            if(source.isEmpty()){
                if(after!=0L)db.execSQL("UPDATE nx_e08_named_cursor SET after_id=0 WHERE id=1")
                return@use false
            }
            var changed=false
            for(s in source){
                signal.throwIfCanceled()
                for((key,claims) in store.namedRegionClaims(s.sha,s.bytes,auth.trust).groupBy{it.claim.key}){
                    val fingerprint=p.digest(JSONObject().put("claims",JSONArray(claims.map{it.claim.receipt+":"+it.publication}.sorted())))
                    db.beginTransactionNonExclusive()
                    try{
                        val prior=db.rawQuery("SELECT source_receipts FROM nx_e08_named_source WHERE concept=? AND sha=?",arrayOf(key,s.sha)).use{r->
                            if(r.moveToFirst())r.getString(0)else null
                        }
                        val inserted=prior!=fingerprint
                        if(inserted){
                            db.execSQL("INSERT OR REPLACE INTO nx_e08_named_source(concept,sha,bytes,source_receipts) VALUES(?,?,?,?)",
                                arrayOf(key,s.sha,s.bytes,fingerprint))
                            db.execSQL("INSERT OR IGNORE INTO nx_e08_named_concept(concept) VALUES(?)",arrayOf(key))
                            db.execSQL("UPDATE nx_e08_named_concept SET due=0 WHERE concept=?",arrayOf(key))
                            changed=true
                        }
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                }
                db.execSQL("UPDATE nx_e08_named_cursor SET after_id=? WHERE id=1",arrayOf(s.id))
            }
            changed
        }
    }
    private fun cohort(c:Context,db:SQLiteDatabase,key:String,auth:Authority,ref:CoreOwnerArtworkAnalysis.Ref,head:JSONObject,
                       signal:CancellationSignal,incumbent:JSONObject?,preferRaw:Boolean):List<Member>{
        val retainedPins=incumbent?.getJSONArray("sourcePins")?.let(::array)?.associateBy{it.getString("sha")}.orEmpty()
        val members=mutableListOf<Member>()
        val definition=mutableSetOf<Triple<String,String,String>>()
        NexusDownloadV11Store(c).use{store->
            db.rawQuery("SELECT sha,bytes FROM nx_e08_named_source WHERE concept=? ORDER BY sha",arrayOf(key),signal).use{r->
                while(r.moveToNext()){
                    signal.throwIfCanceled()
                    val sha=r.getString(0);val bytes=r.getLong(1)
                    val candidates=store.namedRegionClaims(sha,bytes,auth.trust).filter{it.claim.key==key}
                    candidates.forEach{definition.add(Triple(it.claim.concept,it.claim.name,it.claim.definition))}
                    // Agreements count once; a conflicting definition,
                    // polarity or pixel region remains inconclusive. Preserve
                    // the exact already-qualified receipt and partition.
                    if(!agreeing(candidates))continue
                    val pin=retainedPins[sha]
                    val publication=if(pin!=null)candidates.singleOrNull{matchesPin(it,pin)}?:continue
                        else candidates.minWithOrNull(compareBy({it.claim.receipt},{it.publication}))?:continue
                    val source=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)?.takeIf{it.bytes==bytes}?:continue
                    val location=StandaloneRuntime.nexusRatingSource(source.imageId)?:continue
                    val revision=com.ailm.android.runtime.exactReviewSourceRevision(source.imageId,location)?:continue
                    val group=group(sha)
                    if(members.any{m->m.group==group||m.publication.publication==publication.publication||
                            !NexusDepictionIndependence.different(m.publication.lineage,publication.lineage)||
                            (m.held!=held(publication.publisher)&&m.claim.publicKey==publication.claim.publicKey)})continue
                    val member=if(preferRaw){
                        // This consumes an independently signed external
                        // annotation on an exact original with a directly
                        // measured, private native raw field. No existing
                        // semantic prediction, subject mask or owner-review
                        // is a prerequisite or a teaching label.
                        val witness=NexusE08RawApertures.namedRawWitness(c,head,source,publication.claim.extent,signal)?:continue
                        Member(source,location,group,publication,witness.proof,witness.raster,revision,true)
                    }else{
                        val observed=db.rawQuery("""SELECT proof,evidence FROM fusion_native_recognition_evidence
                            WHERE image_id=? AND source_revision=? AND edition=? AND authority=?""",
                            arrayOf(source.imageId.toString(),revision,ref.edition,ref.authority.toString()),signal).use{n->
                            if(!n.moveToFirst())null else (n.getString(0) to JSONObject(n.getString(1))).takeUnless{n.moveToNext()}
                        }?:continue
                        val (proof,evidence)=observed
                        if(p.digest(evidence)!=proof||evidence.optJSONObject("original")?.optString("sha256")!=sha||
                            evidence.getJSONObject("original").getLong("size")!=bytes)continue
                        val raster=com.ailm.android.runtime.CoreE08RasterWitness.key(evidence.optJSONObject("decodedRasterWitness"),sha)?:continue
                        Member(source,location,group,publication,proof,raster,revision)
                    }
                    if(members.any{it.raster==member.raster})continue
                    if(memberCurrent(c,db,member,auth,ref,head,signal))members.add(member)
                }
            }
        }
        // Same URI with incompatible names/definitions is not reconciled
        // by spelling similarity, numerical votes or a guessed taxonomy.
        if(definition.size!=1)return emptyList()
        return members
    }
    private fun sufficient(m:List<Member>):Boolean =
        listOf(false,true).all{held->listOf(false,true).all{positive->
            m.count{it.held==held&&it.claim.positive==positive}>=2
        }}&&m.filter{it.held}.map{it.claim.publicKey}.toSet().intersect(m.filterNot{it.held}.map{it.claim.publicKey}.toSet()).isEmpty()
    private fun verifyCurrent(c:Context,db:SQLiteDatabase,m:Member,auth:Authority,ref:CoreOwnerArtworkAnalysis.Ref,head:JSONObject,signal:CancellationSignal){
        signal.throwIfCanceled();require(memberCurrent(c,db,m,auth,ref,head,signal))
        if(m.rawWitness){
            require(rawCurrent(c,head))
            return
        }
        val evidence=db.rawQuery("SELECT evidence FROM fusion_native_recognition_evidence WHERE image_id=? AND edition=? AND authority=? AND proof=?",
            arrayOf(m.source.imageId.toString(),ref.edition,ref.authority.toString(),m.proof)).use{r->check(r.moveToFirst());JSONObject(r.getString(0))}
        val actual=NexusCoreRecognitionNative(c).verifyTaxonomyStudySource(ref,m.proof,evidence,signal){
            require(memberCurrent(c,db,m,auth,ref,head,signal))}
        require(actual.getString("raster")==m.raster)
    }
    private fun qualified(term:JSONObject)=NexusRawAttributeEvidence.qualified(term)&&array(term.getJSONArray("heldLabels")).all{
        it.getLong("groups")>=2L&&it.getDouble("localAgreement")>0.5
    }
    /** A failed, fully traversed ordinary concept can actively look for
     * independent regional source assertions. Consult existing registered
     * public sources through the protected, non-acquiring Download search
     * path. Only an independently signed annotation of already-owned exact
     * original bytes can enter the existing named-region evaluation queue.
     * The name is a discovery term, never a new K07 semantic binding. */
    @Synchronized fun runResearchSlice(c:Context,signal:CancellationSignal):Boolean{
        val auth=try{authority(c,signal)}catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();return false}
        if(auth.trust.getJSONObject("trustedKeys").length()==0)return false
        return LocalDatabase(c).use localScope@{local->
            val db=local.writableDatabase;install(db)
            if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_semantic_candidate'",null).use{it.moveToFirst()})
                return@localScope false
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_regional_research_agenda(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,
                epoch INTEGER NOT NULL,source TEXT NOT NULL DEFAULT '',after_work TEXT NOT NULL DEFAULT '',due INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(scope,basis,concept)) WITHOUT ROWID""")
            if(!db.rawQuery("PRAGMA table_info(nx_e08_regional_research_agenda)",null).use{r->
                var present=false;while(r.moveToNext())if(r.getString(r.getColumnIndexOrThrow("name"))=="after_member")present=true;present})
                db.execSQL("ALTER TABLE nx_e08_regional_research_agenda ADD COLUMN after_member TEXT NOT NULL DEFAULT ''")
            val target=db.rawQuery("""SELECT q.scope,q.basis,q.concept,q.epoch,q.diagnostics,COALESCE(a.epoch,-1),COALESCE(a.source,''),COALESCE(a.after_work,''),COALESCE(a.after_member,'')
                FROM nx_e08_semantic_candidate q JOIN nx_e08_semantic_work w USING(scope,basis,concept)
                LEFT JOIN nx_e08_regional_research_agenda a USING(scope,basis,concept)
                WHERE q.epoch=w.epoch AND w.attempted=w.epoch
                  AND NOT EXISTS(SELECT 1 FROM nx_e08_semantic_model m WHERE m.scope=q.scope AND m.basis=q.basis AND m.concept=q.concept)
                  AND (a.epoch IS NULL OR a.epoch<>q.epoch OR a.due<=?)
                ORDER BY COALESCE(a.due,0),q.concept LIMIT 1""",arrayOf(System.currentTimeMillis().toString())).use{r->
                if(!r.moveToFirst())null else Array<String>(9){i->r.getString(i)}
            }?:return@localScope false
            val scope=target[0];val basis=target[1];val concept=target[2];val epoch=target[3].toLong()
            val oldEpoch=target[5].toLong()
            var sourceId=target[6].takeIf{oldEpoch==epoch}.orEmpty()
            var after=target[7].takeIf{oldEpoch==epoch}.orEmpty()
            var afterMember=target[8].takeIf{oldEpoch==epoch}.orEmpty()
            // Legacy cursor was a whole work and source ID without module;
            // replay from the beginning once to recover skipped members.
            if(sourceId.isNotEmpty()&&!sourceId.contains(":")){sourceId="";after="";afterMember=""}
            fun save(delay:Long){
                db.execSQL("INSERT OR REPLACE INTO nx_e08_regional_research_agenda(scope,basis,concept,epoch,source,after_work,due,after_member) VALUES(?,?,?,?,?,?,?,?)",
                    arrayOf(scope,basis,concept,epoch,sourceId,after,System.currentTimeMillis()+delay,afterMember))
            }
            val diagnostic=JSONObject(target[4]);val fitted=diagnostic.optInt("androidFittedPageCount",0)
            if(diagnostic.optString("schema")!="asterion.e08-weak-semantic-fit/1"||fitted<=0||
                diagnostic.optJSONArray("models")?.length()!=0){save(24L*60*60*1000);return@localScope false}
            val term=NexusCoreRecognitionNative(c).ordinarySemanticTerm(concept,signal)
            if(term==null||term.scope!="subject"){save(24L*60*60*1000);return@localScope false}
            fun stillDue():Boolean=db.rawQuery("""SELECT 1 FROM nx_e08_semantic_work w WHERE scope=? AND basis=? AND concept=? AND epoch=? AND attempted=epoch
                AND NOT EXISTS(SELECT 1 FROM nx_e08_semantic_model m WHERE m.scope=w.scope AND m.basis=w.basis AND m.concept=w.concept)""",
                arrayOf(scope,basis,concept,epoch.toString())).use{it.moveToFirst()}
            fun normal(value:String)=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC).trim().lowercase(java.util.Locale.ROOT)
            fun sourceKey(source:NexusDownloadV11Contract.Source)=source.module+":"+source.id
            fun searchKey(source:NexusDownloadV11Contract.Source)="e08-regional-evidence:"+p.digest(term.taxonomy+":"+concept+":"+epoch+":"+
                if(source.module=="Artworks")source.id else sourceKey(source))
            val sources=NexusDownloadV11Store(c).use{it.sources().filter{s->s.module in setOf("Artworks","Cosplays","Books")&&s.enabled&&NexusDownloadV11SourceFrontier.registered(s)}
                .sortedBy(::sourceKey)}
            if(oldEpoch==epoch&&sourceId.isEmpty()&&after.isEmpty())NexusDownloadV11Store(c).use{store->
                for(source in sources){
                    val query=searchKey(source)
                    if(store.position(source.id,source.module,NexusDownloadV11Contract.Scope.SEARCH,query).complete)
                        store.resetPosition(source.id,source.module,NexusDownloadV11Contract.Scope.SEARCH,query)
                }
            }
            val selected=sources.firstOrNull{sourceKey(it)>=sourceId}
            if(selected==null){sourceId="";after="";afterMember="";save(7L*24*60*60*1000);return@localScope false}
            if(sourceKey(selected)!=sourceId){sourceId=sourceKey(selected);after="";afterMember=""}
            val key=searchKey(selected)
            try{
                signal.throwIfCanceled();if(!stillDue())return@localScope false
                val complete=if(after.isEmpty())NexusDownloadV11Runtime.regionalAnnotationSearch(c,selected,term.name,key){signal.isCanceled||!stillDue()}
                    else NexusDownloadV11Store(c).use{it.position(selected.id,selected.module,NexusDownloadV11Contract.Scope.SEARCH,key).complete}
                val page=NexusDownloadV11Store(c).use{it.regionalEvidencePage(selected.id,selected.module,key,after,afterMember,32)}
                var found=false
                NexusDownloadV11Store(c).use{store->
                    for(w in page){
                        signal.throwIfCanceled();if(!stillDue())return@localScope found
                        val retained=w.candidate?.let{store.retainRegionalResearch(it,key,auth.trust)}
                            .orEmpty().filter{normal(it.claim.name)==normal(term.name)}
                        for((label,claims) in retained.groupBy{it.claim.key}){
                            val claim=claims.first().claim
                            val current=store.namedRegionClaims(claim.sha,claim.bytes,auth.trust).filter{it.claim.key==label}
                            if(current.isEmpty())continue
                            val fingerprint=p.digest(JSONObject().put("claims",JSONArray(current.map{it.claim.receipt+":"+it.publication}.sorted())))
                            db.beginTransactionNonExclusive();try{
                                val old=db.rawQuery("SELECT source_receipts FROM nx_e08_named_source WHERE concept=? AND sha=?",arrayOf(label,claim.sha))
                                    .use{r->if(r.moveToFirst())r.getString(0)else null}
                                if(old!=fingerprint){
                                    db.execSQL("INSERT OR REPLACE INTO nx_e08_named_source VALUES(?,?,?,?)",arrayOf(label,claim.sha,claim.bytes,fingerprint))
                                    db.execSQL("INSERT OR IGNORE INTO nx_e08_named_concept(concept) VALUES(?)",arrayOf(label))
                                    db.execSQL("UPDATE nx_e08_named_concept SET due=0 WHERE concept=?",arrayOf(label))
                                    found=true
                                }
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                        }
                        // Source evidence is retained before checkpoint;
                        // process death only repeats an idempotent admission.
                        // Raw scan keys advance even if a concurrent catalogue
                        // revision removed its admissible hydrated candidate.
                        after=w.workId;afterMember=w.memberId;save(0L)
                    }
                }
                if(page.size<32){
                    after="";afterMember=""
                    if(complete){
                        val next=sources.firstOrNull{sourceKey(it)>sourceId}
                        sourceId=next?.let(::sourceKey).orEmpty()
                        save(if(next==null)7L*24*60*60*1000 else 0L)
                    }else save(60_000L)
                }else save(0L)
                found||page.isNotEmpty()||!complete
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(_:InterruptedException){signal.throwIfCanceled();save(60_000L);false}
            catch(_:Exception){signal.throwIfCanceled();save(15*60_000L);false}
        }
    }

    /** Actual current native evaluation follows evidence arrival. No further
     * training on the raw encoder, no owner preference, no canonical write. */
    @Synchronized fun runSlice(c:Context,signal:CancellationSignal):Boolean{
        val head=NexusE08RawApertures.namedHead(c)?:return false
        val auth=authority(c,signal)
        val ref=(NexusCoreRecognitionNative(c).selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:rawProducer(head)
        return LocalDatabase(c).use{local->
            val db=local.writableDatabase;install(db)
            val added=discover(c,db,auth,signal)
            val due=db.rawQuery("SELECT concept,attempt,retained FROM nx_e08_named_concept WHERE due<=? ORDER BY due,concept LIMIT 1",
                arrayOf(System.currentTimeMillis().toString())).use{r->
                if(r.moveToFirst())Triple(r.getString(0),if(r.isNull(1))null else r.getString(1),if(r.isNull(2))null else JSONObject(r.getString(2)))else null
            }?:return@use added
            val key=due.first
            fun finish(state:String,attempt:String?,retained:JSONObject?=null,wait:Long=24*60*60*1000L){
                db.execSQL("""UPDATE nx_e08_named_concept SET due=?,state=?,attempt=?,
                    predecessor=CASE WHEN ? IS NOT NULL THEN retained ELSE predecessor END,
                    retained=COALESCE(?,retained) WHERE concept=?""",
                    arrayOf<Any?>(System.currentTimeMillis()+wait,state,attempt,retained?.toString(),retained?.toString(),key))
            }
            try{
                val incumbent=due.third?.takeIf{current(c,db,key,it,head,auth,ref,signal)}
                val preferRaw=incumbent==null||incumbent.optString("producerKind")=="independent-raw-region"
                val producer=if(preferRaw)rawProducer(head)else ref
                val source=cohort(c,db,key,auth,ref,head,signal,incumbent,preferRaw)
                if(!sufficient(source)){finish("insufficient-independent-named-polarities",null);return@use added}
                val first=source.first().claim
                val pins=JSONArray(source.map{it.pin()})
                if(incumbent!=null){
                    val candidatePins=array(pins).map(p::digest).toSet()
                    if(array(incumbent.getJSONArray("sourcePins")).any{p.digest(it) !in candidatePins}){
                        finish("prior-qualified-cohort-preserved",null);return@use added
                    }
                }
                val attempt=p.digest(JSONObject().put("sourcePins",pins).put("authority",auth.identity).put("producer",producer.edition)
                    .put("producerAuthority",producer.authority).put("checkpoint",head.getString("checkpointSha256")))
                if(attempt==due.second){finish("identical-source-study-already-evaluated",attempt);return@use added}
                val result=NexusIntegratedExecutables.learningLease(c,"E08"){
                    NexusPhoneBudget.exclusive(c,signal){
                source.forEach{verifyCurrent(c,db,it,auth,ref,head,signal)}
                // Each exact original field is acquired/cached once at this
                // raw checkpoint, then streamed under actual native resource
                // grant. No duplicate acquisition of a retained original.
                // Do not nest the exact raw checkpoint's exclusive fit lock:
                // finish and verify each immutable field before paging.
                for(m in source){
                    require(memberCurrent(c,db,m,auth,ref,head,signal))
                    NexusE08RawApertures.namedField(c,head,m.source,m.claim.extent,signal)
                    require(NexusE08RawApertures.namedCachedField(c,head,m.source,m.claim.extent,signal)!=null){
                        "An exact independently measured field needs more private cache capacity"}
                }
                val pages=source.map{it.page()}
                val request=JSONObject().put("schema","asterion.e08-grounded-open-concept-fit/1").put("canonicalWrite",false)
                    .put("concept",first.concept).put("scope","subject").put("term",first.term)
                incumbent?.getJSONObject("nativeResult")?.let{previous->
                    val witness=previous.getJSONObject("heldGroupWitnesses").getJSONObject(first.term)
                    val held=witness.getJSONArray("positiveHeld").let{a->List(a.length(),a::getString)}+
                        witness.getJSONArray("negativeHeld").let{a->List(a.length(),a::getString)}
                    request.put("incumbent",JSONObject().put("spatialModel",previous.getJSONObject("spatialModel"))
                        .put("fitGroups",witness.getJSONArray("fit")).put("heldGroups",JSONArray(held)))
                }
                NexusCreatorTraining.rawRecognitionApertures(c,head,request,signal,pages){metadata->
                    val m=source.single{it.source.sha==metadata.getString("source")}
                    require(memberCurrent(c,db,m,auth,ref,head,signal))
                    p.copy(metadata).put("cachedField",checkNotNull(NexusE08RawApertures.namedCachedField(c,head,m.source,m.claim.extent,signal)))
                }
                    }
                }
                val latestAuthority=authority(c,signal)
                require(latestAuthority.identity==auth.identity&&
                    (if(preferRaw)rawCurrent(c,head)else NexusCoreRecognitionNative(c).selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref))&&
                    source.all{memberCurrent(c,db,it,latestAuthority,ref,head,signal)}&&result.getString("groundedConcept")==first.concept&&
                    result.getString("semanticAuthority")=="independent-source-attestations-not-K07"&&result.get("ownerReviewEstablished")==false)
                val attest=array(result.getJSONArray("sourceAttestations"))
                require(attest.size==source.size&&source.all{m->attest.count{row->
                    row.getString("source")==m.source.sha&&row.getString("qualificationGroup")==m.group&&
                        row.getString("attestationSha256")==m.claim.receipt&&row.getString("annotationPublicKey")==m.claim.publicKey&&
                        row.getString("publisher")==m.publication.publisher&&row.getBoolean("positive")==m.claim.positive&&
                        row.getString("partition")== (if(m.held)"held" else "study")&&
                        row.getJSONArray("originalBounds").toString()==m.claim.bounds.toString()
                }==1})
                val model=result.getJSONObject("spatialModel")
                val term=array(model.getJSONArray("terms")).singleOrNull{it.getString("term")==first.term}
                if(term==null||!qualified(term)){finish("native-independent-contrast-unqualified",attempt);return@use true}
                if(incumbent!=null){
                    val compared=result.getJSONObject("competitiveComparison")
                    if(compared.get("candidateSelected")!=true){
                        finish("competitive-incumbent-preserved",attempt);return@use true
                    }
                    val held=array(compared.getJSONArray("sameActualHeldRegions"))
                    require(held.size==source.count{it.held}&&held.all{r->r.get("nonRegressed")==true}&&
                        held.any{it.get("improved")==true}&&compared.get("priorHeldGroupsPreserved")==true&&
                        compared.get("priorFittedGroupsExcluded")==true&&compared.get("heldLabelsConsumedByFit")==false)
                }
                val record=JSONObject().put("schema","nexus.grounded-open-concept-study/1").put("concept",first.concept).put("name",first.name)
                    .put("definition",first.definition).put("term",first.term).put("authority",auth.identity).put("producer",producer.edition)
                    .put("producerAuthority",producer.authority).put("sourcePins",pins).put("sourceDigest",attempt)
                    .apply{if(preferRaw)put("producerKind","independent-raw-region")}
                    .put("evaluationTrustDigest",p.digest(auth.trust))
                    .put("nativeResultDigest",p.digest(result)).put("nativeResult",result).put("canonicalWrite",false)
                finish("qualified-independent-region-contrast",attempt,record)
                true
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();finish("source-or-native-resources-deferred",null,wait=30*60*1000L);added}
        }
    }
    private fun currentPin(c:Context,db:SQLiteDatabase,pin:JSONObject,auth:Authority,ref:CoreOwnerArtworkAnalysis.Ref,key:String,head:JSONObject,signal:CancellationSignal):Boolean{
        val source=StandaloneRuntime.E08SemanticOriginal(pin.getInt("imageId"),pin.getString("sha"),pin.getLong("bytes"))
        val location=StandaloneRuntime.nexusRatingSource(source.imageId)?:return false
        if(!StandaloneRuntime.e08SemanticOriginalCurrent(source)||group(source.sha)!=pin.getString("group")||
            com.ailm.android.runtime.exactReviewSourceRevision(source.imageId,location)!=pin.getString("sourceRevision"))return false
        val current=NexusDownloadV11Store(c).use{it.namedRegionClaims(source.sha,source.bytes,auth.trust).filter{m->m.claim.key==key}}
        if(!agreeing(current)||current.none{row->matchesPin(row,pin)})return false
        if(pin.optString("witnessKind")=="verified-independent-raw-field")
            return NexusE08RawApertures.cachedNamedRawWitness(c,head,source,pin.getJSONArray("extent"),signal)?.let{
                it.proof==pin.getString("proof")&&it.raster==pin.getString("raster")}==true
        return db.rawQuery("""SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND edition=? AND authority=? AND proof=?""",
            arrayOf(source.imageId.toString(),pin.getString("sourceRevision"),ref.edition,ref.authority.toString(),pin.getString("proof"))).use{it.moveToFirst()}
    }
    private fun current(c:Context,db:SQLiteDatabase,key:String,record:JSONObject,head:JSONObject,auth:Authority,ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):Boolean{
        val result=record.getJSONObject("nativeResult")
        // A newly arrived conflicting definition under the same external
        // identity may not silently coexist with the old named model.
        val consistent=NexusDownloadV11Store(c).use{store->
            db.rawQuery("SELECT sha,bytes FROM nx_e08_named_source WHERE concept=?",arrayOf(key)).use{r->
                var agreed=true
                while(r.moveToNext()&&agreed){
                    agreed=store.namedRegionClaims(r.getString(0),r.getLong(1),auth.trust).filter{it.claim.key==key}.all{m->
                        m.claim.concept==record.getString("concept")&&m.claim.name==record.getString("name")&&m.claim.definition==record.getString("definition")
                    }
                }
                agreed
            }
        }
        val producer=if(record.optString("producerKind")=="independent-raw-region")rawProducer(head)else ref
        return consistent&&record.getString("authority")==auth.identity&&record.getString("producer")==producer.edition&&record.getLong("producerAuthority")==producer.authority&&
            result.getString("rawCheckpointSha256")==head.getString("checkpointSha256")&&result.getString("rawRequestSha256")==head.getString("requestSha256")&&
            record.getString("nativeResultDigest")==p.digest(result)&&array(record.getJSONArray("sourcePins")).all{currentPin(c,db,it,auth,ref,key,head,signal)}
    }
    /** Normal E08 calls this only with a staged original. Separate named
     * observations retain exact local candidate bounds and real comparative
     * controls; they never become acceptedTags, ratings, or a teaching row. */
    fun query(c:Context,file:File,sha:String,bytes:Long,ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal,currentOriginal:()->Unit):JSONObject?{
        val head=NexusE08RawApertures.namedHead(c)?:return null
        return LocalDatabase(c).use query@{local->
            val db=local.readableDatabase;if(!exists(db)||!db.rawQuery("SELECT 1 FROM nx_e08_named_concept WHERE retained IS NOT NULL LIMIT 1",null).use{it.moveToFirst()})return@query null
            val auth=authority(c,signal)
            val out=JSONArray();var field:JSONObject?=null;var extent:JSONArray?=null
            val group=group(sha)
            val batch=linkedMapOf<String,Pair<String,JSONObject>>()
            var deferred=0L
            fun payload():JSONObject{
                val records=batch.values.map{it.second}
                val first=records.first().getJSONObject("nativeResult").getJSONObject("spatialModel")
                val model=p.copy(first).put("terms",JSONArray(records.map{r->r.getJSONObject("nativeResult").getJSONObject("spatialModel").getJSONArray("terms").getJSONObject(0)}))
                val witnesses=JSONObject()
                for((term,value) in batch)witnesses.put(term,value.second.getJSONObject("nativeResult").getJSONObject("heldGroupWitnesses").getJSONObject(term))
                val original=JSONObject().put("source",sha).put("qualificationGroup",group).put("partition","query")
                    .put("extent",checkNotNull(extent)).put("cachedField",checkNotNull(field))
                return JSONObject().put("schema","asterion.e08-raw-aperture-local-review/1").put("canonicalWrite",false)
                    .put("selectedTerms",JSONArray(batch.keys.toList())).put("spatialModel",model)
                    .put("heldGroupWitnesses",witnesses).put("originals",JSONArray().put(original))
            }
            fun flush(){
                if(batch.isEmpty())return
                val request=payload()
                currentOriginal()
                val actual=NexusCreatorTraining.rawRecognitionApertures(c,head,request,signal)
                currentOriginal()
                val latestAuthority=authority(c,signal)
                require(latestAuthority.identity==auth.identity&&batch.values.all{(key,record)->current(c,db,key,record,head,latestAuthority,ref,signal)}&&
                    actual.getString("edition")==request.getJSONObject("spatialModel").getString("edition")&&actual.get("localOnly")==true&&actual.get("canonicalWrite")==false)
                val regions=actual.getJSONArray("tentativeSpatialReview")
                require(regions.length()==1&&regions.getJSONObject(0).getString("source")==sha)
                for(region in array(regions.getJSONObject(0).getJSONArray("regions"))){
                    val term=region.getString("term");val record=checkNotNull(batch[term]).second
                    require(region.get("subjectIdentityEstablished")==false&&region.get("calibrated")==false)
                    val value=p.copy(region).put("concept",record.getString("concept")).put("name",record.getString("name"))
                        .put("definition",record.getString("definition")).put("groundedStudy",record.getString("nativeResultDigest"))
                        .put("sourcePayloadSha256",actual.getString("sourcePayloadSha256"))
                        .put("familyAttributionEstablished",false).put("canonicalWrite",false).put("ownerConfirmed",false)
                    if(p.utf8(out.toString()).size.toLong()+p.utf8(value.toString()).size>NexusJournalWire.request-8192L)deferred++
                    else out.put(value)
                }
                batch.clear()
            }
            // One exact acquired field and bounded native batches across
            // all live qualified concepts, not one original encode/graph
            // admission per concept. Defer only on real transport pressure.
            db.rawQuery("SELECT concept,retained FROM nx_e08_named_concept WHERE retained IS NOT NULL ORDER BY concept",null,signal).use{r->
                while(r.moveToNext()){
                    signal.throwIfCanceled();val key=r.getString(0);val record=JSONObject(r.getString(1))
                    if(!current(c,db,key,record,head,auth,ref,signal))continue
                    val pins=array(record.getJSONArray("sourcePins"))
                    if(pins.any{it.getString("sha")==sha||it.getString("group")==group})continue
                    val result=record.getJSONObject("nativeResult");val model=result.getJSONObject("spatialModel")
                    val term=record.getString("term")
                    if(array(model.getJSONArray("terms")).singleOrNull()?.let(::qualified)!=true)continue
                    if(field==null){
                        val (w,h)=NexusE08VisualSamples.extent(file,signal);extent=JSONArray(listOf(h,w))
                        field=NexusE08RawApertures.namedQueryField(c,head,file,sha,bytes,extent!!,signal,currentOriginal)?:return@query null
                    }
                    batch[term]=key to record
                    if(p.utf8(payload().toString()).size>NexusJournalWire.request-8192L){
                        batch.remove(term);flush();batch[term]=key to record
                        if(p.utf8(payload().toString()).size>NexusJournalWire.request-8192L){
                            batch.remove(term);deferred++
                        }
                    }
                }
            }
            flush()
            if(out.length()==0&&deferred==0L)null else JSONObject().put("schema","nexus.core-grounded-open-concept-evidence/1")
                .put("sourceSha256",sha).put("sourceBytes",bytes).put("regions",out).put("provisionalOnly",true)
                .put("transportDeferred",deferred).put("transportComplete",deferred==0L)
                .put("canonicalWrite",false).put("automaticFilingAuthority",false).put("learningEvidence",false)
        }
    }
}
