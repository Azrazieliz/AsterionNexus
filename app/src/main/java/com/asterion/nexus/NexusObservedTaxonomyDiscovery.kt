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

/**
 * E08's present traversal has a closed signed term roster. Missing values and
 * calibration failures are not proof of a new term. The ordinary owner-corrected
 * local-tag path does, however, provide exact labels and scopes outside K07.
 * Retain independently sourced proposal studies, never new canonical identities.
 */
internal object NexusObservedTaxonomyDiscovery {
    private val p=NexusCorpusProtocol
    private fun install(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nexus_observed_taxonomy_need'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_observed_taxonomy_need(
                term TEXT PRIMARY KEY,due INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'pending',detail TEXT NOT NULL DEFAULT '',study TEXT,epoch INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_observed_taxonomy_due ON nexus_observed_taxonomy_need(due,term)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_observed_taxonomy_reviews ON fusion_e08_concept_review(term,edition,authority,scope,source_sha)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_observed_taxonomy_receipts ON fusion_native_recognition_evidence(proof,edition,authority)")
            // Only explicit native-editor tags, not an automatic import or
            // a generic unidentified character, seed this demand.
            db.execSQL("""INSERT OR IGNORE INTO nexus_observed_taxonomy_need(term)
                SELECT tag_id FROM fusion_tags WHERE metadata_json LIKE '%"native_editor"%'""")
            for(event in listOf("INSERT","UPDATE","DELETE")){
                val side=if(event=="DELETE")"OLD" else "NEW"
                for((table,column) in listOf("fusion_tags" to "tag_id","fusion_e08_concept_review" to "term")){
                    db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_observed_taxonomy_${table}_$event AFTER $event ON $table
                        BEGIN INSERT INTO nexus_observed_taxonomy_need(term)
                          SELECT $side.$column WHERE EXISTS(SELECT 1 FROM fusion_tags WHERE tag_id=$side.$column AND metadata_json LIKE '%"native_editor"%')
                            AND NOT EXISTS(SELECT 1 FROM nexus_observed_taxonomy_need WHERE term=$side.$column);
                        UPDATE nexus_observed_taxonomy_need SET due=0,state='pending',epoch=epoch+1 WHERE term=$side.$column;
                        END""")
                }
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private data class Tag(val id:String,val name:String,val metadata:JSONObject,val updated:Long){
        val family get()=id.takeWhile(Char::isLetter)
    }
    private fun tag(db:SQLiteDatabase,id:String):Tag?=db.rawQuery(
        "SELECT canonical_name,metadata_json,updated_at_ms FROM fusion_tags WHERE tag_id=?",arrayOf(id)).use{
        if(!it.moveToFirst())null else Tag(id,it.getString(0),JSONObject(it.getString(1)),it.getLong(2))
    }?.takeIf{it.metadata.optString("source")=="native_editor"&&it.metadata.optBoolean("user_approved")&&it.name.isNotBlank()}
    private fun currentLabel(db:SQLiteDatabase,t:Tag):Boolean=tag(db,t.id)?.let{
        it.name==t.name&&it.updated==t.updated&&p.same(it.metadata,t.metadata)
    }==true
    private data class Source(val image:StandaloneRuntime.E08SemanticOriginal,val location:StandaloneRuntime.NexusRatingSource,
                              val group:String,val lineage:NexusDepictionIndependence.Lineage?,val witness:JSONObject)
    private fun current(c:Context,db:SQLiteDatabase,t:Tag,ref:CoreOwnerArtworkAnalysis.Ref,scope:String,s:Source):Boolean{
        if(!currentLabel(db,t)||!StandaloneRuntime.e08SemanticOriginalCurrent(s.image)||
            !s.location.matchesRevision(StandaloneRuntime.nexusRatingSource(s.image.imageId)))return false
        if((NexusCoreRecognitionNative(c).selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref!=ref)return false
        if(StandaloneRuntime.e08ReviewSourceFamily(s.image.sha)!=s.group||
            NexusDownloadV11Store(c).use{it.publicDepictionLineage(s.image.sha,s.image.bytes)}!=s.lineage)return false
        return db.rawQuery("""SELECT 1 FROM fusion_e08_concept_review r WHERE r.edition=? AND r.authority=? AND r.source_sha=? AND r.term=? AND r.scope=? AND r.positive=1 AND r.proof=?
            AND NOT EXISTS(SELECT 1 FROM fusion_e08_concept_review z WHERE z.source_sha=r.source_sha AND z.term=r.term AND z.scope=r.scope AND z.positive=0)
            AND EXISTS(SELECT 1 FROM fusion_native_recognition_evidence n WHERE n.edition=r.edition AND n.authority=r.authority AND n.proof=r.proof)""",
            arrayOf(ref.edition,ref.authority.toString(),s.image.sha,t.id,scope,s.witness.getString("proof"))).use{it.moveToFirst()}
    }
    private fun cohort(c:Context,db:SQLiteDatabase,t:Tag,family:NexusCreatorTaxonomyDraft.Family,ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):List<Source>{
        val seen=hashSetOf<String>();val rasters=hashSetOf<String>();val locations=hashSetOf<String>()
        val sources=mutableListOf<Source>()
        // Limit live retained images to the two actual witnesses needed for
        // a draft; this is not a learning population or canonical validation.
        db.rawQuery("""SELECT r.source_sha,r.proof,n.evidence
            FROM fusion_e08_concept_review r JOIN fusion_native_recognition_evidence n
              ON n.proof=r.proof AND n.edition=r.edition AND n.authority=r.authority
            WHERE r.term=? AND r.edition=? AND r.authority=? AND r.scope=? AND r.positive=1
            AND NOT EXISTS(SELECT 1 FROM fusion_e08_concept_review z WHERE z.source_sha=r.source_sha AND z.term=r.term
                AND z.scope=r.scope AND z.positive=0)
            ORDER BY r.source_sha""",arrayOf(t.id,ref.edition,ref.authority.toString(),family.scope),signal).use{rows->
            while(rows.moveToNext()&&sources.size<2){
                signal.throwIfCanceled()
                val sha=rows.getString(0);if(!p.sha.matches(sha)||!seen.add(sha))continue
                val source=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)?:continue
                val location=StandaloneRuntime.nexusRatingSource(source.imageId)?:continue
                val place=(location.account.orEmpty()+":"+location.remoteId).takeIf{location.remoteId!=null}?:location.uri
                if(place in locations)continue
                val group=StandaloneRuntime.e08ReviewSourceFamily(sha)
                val lineage=NexusDownloadV11Store(c).use{it.publicDepictionLineage(sha,source.bytes)}
                if(sources.any{!NexusObservedTaxonomyWitness.separate(it.group,it.lineage,group,lineage)})continue
                val evidence=JSONObject(rows.getString(2));val proof=rows.getString(1)
                if(!p.sha.matches(proof)||evidence.optJSONObject("original")?.optString("sha256")!=sha||
                    evidence.getJSONObject("original").getLong("size")!=source.bytes)continue
                val witness=try{
                    NexusCoreRecognitionNative(c).verifyTaxonomyFamilyStudySource(ref,proof,evidence,family.code,family.scope,signal){
                        require(currentLabel(db,t)&&StandaloneRuntime.e08SemanticOriginalCurrent(source)&&
                            location.matchesRevision(StandaloneRuntime.nexusRatingSource(source.imageId)))
                    }
                }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();continue}
                val raster=witness.getString("raster");if(!rasters.add(raster))continue
                locations.add(place)
                // Retain genuine current local contrast evidence for
                // this exact original and same signed family only. It is
                // supporting context for E09's proposal, never a native
                // label of the local term or an independent acceptance.
                evidence.optJSONObject("provisionalLocalAttributes")?.takeIf{study->
                    study.optString("sourceSha256")==sha&&study.optLong("sourceBytes")==source.bytes&&
                    study.opt("learningEvidence")==false&&
                    try{NexusE08RawApertures.currentProvisional(c,study,signal)}
                    catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
                }?.let{study->
                    val regions=study.getJSONArray("regions")
                    val same=(0 until regions.length()).map(regions::getJSONObject).filter{it.optString("family")==family.code}
                    if(same.isNotEmpty())witness.put("provisionalSameFamilyLocalContrasts",p.copy(study).put("regions",JSONArray(same)))
                }
                try{NexusE08RawApertures.unlabeledContext(c,db,sha,family.code,signal,t.name)?.let{witness.put("unlabeledRecurrenceContext",it)}}
                catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled()}
                try{NexusOrdinaryE08Motifs.taxonomyContext(db,ref,sha,t.name,signal)?.let{witness.put("ordinarySourceTopicContext",it)}}
                catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled()}
                try{NexusOrdinaryE08Motifs.openFamilyContext(c,db,ref,sha,family.code,signal)?.let{witness.put("ordinaryUnresolvedFamilyContext",it)}}
                catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled()}
                witness.put("reviewSourceGroup",group).put("attributedDepictionLineage",lineage?.wire()?:JSONObject.NULL)
                    .put("independentAuthorshipEstablished",false).put("label",t.name).put("legacyTerm",t.id).put("family",family.code).put("scope",family.scope)
                    .put("ownerCorrected",true).put("independentlyAccepted",false)
                    .put("localDefinitionDigest",p.digest(JSONObject().put("id",t.id).put("name",t.name).put("metadata",t.metadata).put("updated",t.updated)))
                val member=Source(source,location,group,lineage,witness)
                if(current(c,db,t,ref,family.scope,member))sources.add(member)
            }
        }
        return sources
    }
    private fun finish(db:SQLiteDatabase,id:String,epoch:Long,state:String,detail:String,study:JSONObject?=null,wait:Long=24*60*60*1000L){
        db.execSQL("UPDATE nexus_observed_taxonomy_need SET state=?,detail=?,study=COALESCE(?,study),due=? WHERE term=? AND epoch=?",
            arrayOf(state,detail.take(350),study?.toString(),System.currentTimeMillis()+wait,id,epoch))
    }
    @Synchronized fun runSlice(c:Context,signal:CancellationSignal):Boolean=LocalDatabase(c).use{local->
        val db=local.writableDatabase;install(db)
        val demand=db.rawQuery("SELECT term,epoch FROM nexus_observed_taxonomy_need WHERE due<=? ORDER BY due,term LIMIT 1",
            arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getString(0) to it.getLong(1) else null}?:return@use false
        val (id,epoch)=demand
        try{
            val definition=tag(db,id)?:run{finish(db,id,epoch,"not-authorized-local-label","No explicit owner-created local term");return@use false}
            val family=NexusCreatorTaxonomyDraft.families(c,signal).singleOrNull{it.code==definition.family}
                ?:run{finish(db,id,epoch,"unresolved-family","No unique active signed K07 family with the exact declared code");return@use false}
            val matches=NexusCreatorTaxonomyDraft.exactMatches(c,family,definition.name,signal)
            if(matches.length()>0){
                finish(db,id,epoch,when{
                    matches.length()>1->"ambiguous-exact-label"
                    matches.getJSONObject(0).optString("lifecycle")=="retired"->"retired-exact-label"
                    else->"existing-exact-label"
                },
                    "Signed family lookup; no identity or alias change authorized",
                    JSONObject().put("family",family.wire()).put("matches",matches).put("canonicalWrite",false))
                return@use true
            }
            val ref=(NexusCoreRecognitionNative(c).selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref
                ?:run{finish(db,id,epoch,"pending-e08","Native Analysis unavailable");return@use false}
            val witnesses=cohort(c,db,definition,family,ref,signal)
            if(witnesses.size<2){finish(db,id,epoch,"pending-originals","Two source-separated exact native owner-corrected originals not established");return@use false}
            fun checkCurrent(){
                signal.throwIfCanceled()
                require(witnesses.all{current(c,db,definition,ref,family.scope,it)}&&
                    NexusObservedTaxonomyWitness.separate(witnesses[0].group,witnesses[0].lineage,witnesses[1].group,witnesses[1].lineage)&&
                    witnesses.all{member->member.witness.optJSONObject("provisionalSameFamilyLocalContrasts")?.let{study->
                        // This filtered view still has the exact source pin
                        // and model qualification; no term is promoted.
                        NexusE08RawApertures.currentProvisional(c,study,signal)
                    }!=false&&member.witness.optJSONObject("unlabeledRecurrenceContext")?.let{study->
                        NexusE08RawApertures.unlabeledContext(c,db,member.image.sha,family.code,signal,definition.name)?.let{p.same(it,study)}==true
                    }!=false&&member.witness.optJSONObject("ordinarySourceTopicContext")?.let{study->
                        NexusOrdinaryE08Motifs.taxonomyContext(db,ref,member.image.sha,definition.name,signal)?.let{p.same(it,study)}==true
                    }!=false&&member.witness.optJSONObject("ordinaryUnresolvedFamilyContext")?.let{study->
                        NexusOrdinaryE08Motifs.openFamilyContext(c,db,ref,member.image.sha,family.code,signal)?.let{p.same(it,study)}==true
                    }!=false}&&NexusCreatorTaxonomyDraft.families(c,signal).any{it==family}){"Source correction or signed family changed"}
            }
            checkCurrent()
            val sourceRows=witnesses.map{it.witness}
            val producer=NexusApprovedCreateEdition.open(c,"E09",null,signal)
            val key=p.digest(JSONObject().put("family",family.wire()).put("label",definition.name)
                .put("producer",producer.sha).put("producerRevision",producer.revision).put("sources",JSONArray(sourceRows)))
            val previous=db.rawQuery("SELECT study FROM nexus_observed_taxonomy_need WHERE term=?",arrayOf(id)).use{
                if(it.moveToFirst()&&!it.isNull(0))JSONObject(it.getString(0))else null
            }
            if(previous?.optString("sourceDigest")==key&&previous.optString("state")=="native-proposal-only"){
                finish(db,id,epoch,"draft-retained","Existing exact proposal is still source-current",previous);return@use true
            }
            val draft=NexusIntegratedExecutables.learningLease(c,"E09"){
                NexusPhoneBudget.exclusive(c,signal){NexusCreatorTaxonomyDraft.createObserved(c,family,definition.name,sourceRows,signal)}
            }
            checkCurrent()
            require(draft.producerRevision==producer.revision&&draft.producerSha==producer.sha){"Creator selection changed during taxonomy study"}
            val proposals=JSONArray(draft.suggestions.map{s->JSONObject().put("name",s.name).put("definition",s.definition)
                .put("aliases",JSONArray(s.aliases)).put("broader",JSONArray(s.broader)).put("familyMatches",s.familyMatches)
                .put("scopeMatches",s.scopeMatches).put("exactMatches",s.exactMatches).put("unresolvedBroader",JSONArray(s.unresolvedBroader))
                .put("readable",s.readable).put("nativeProposalDigest",s.digest)})
            val study=JSONObject().put("schema","nexus.observed-taxonomy-proposal-study/1").put("state","native-proposal-only")
                .put("sourceDigest",key).put("family",family.wire()).put("sourceLabel",definition.name).put("sourceLegacyTerm",id)
                .put("sources",JSONArray(sourceRows)).put("producerRevision",draft.producerRevision).put("producerSha256",draft.producerSha).put("decoderDigest",draft.decoderDigest)
                .put("proposals",proposals).put("complete",draft.complete).put("unresolved",draft.unresolved)
                .put("proposalOnly",true).put("canonicalWrite",false).put("qualityAccepted",false).put("ownerAccepted",false)
            finish(db,id,epoch,"draft-retained","Actual native draft with retained family context; visual concept validation and canonical authority remain unresolved",study)
            true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(failure:Exception){signal.throwIfCanceled();finish(db,id,epoch,"pending",failure.message.orEmpty(),wait=30*60*1000L);false}
    }
}
