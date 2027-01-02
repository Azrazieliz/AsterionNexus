package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile

/** Only after independently observed local gains, replay an actual retained
 * five-phase creation with the same authored Knowledge, seed and plan. Reuse
 * the incumbent's signed output and source-derived reference evaluator. */
internal object NexusArtworkMatchedFullReview {
    private val p=NexusCorpusProtocol
    private fun root(c:Context,id:String)=File(c.noBackupFilesDir.canonicalFile,"nexus-artwork-packed-heldout/$id").also{require(p.sha.matches(id));check(it.canonicalFile==it&&it.isDirectory)}
    private fun unavailable(reason:String)=JSONObject().put("schema",NexusArtworkMatchedComposition.SCHEMA).put("state","inconclusive").put("reason",reason).put("activationAuthorized",false)
    private fun signedRecord(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):JSONObject{
        val actual=NexusArtworkLibrary.review(c,saved,signal).native
        val work=actual.getString("canvasWork");require(p.sha.matches(work))
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-canvas/$work").also{require(it.isDirectory&&it.canonicalFile==it)}
        val seal=checkNotNull(NexusPhoneReview.load(AtomicFile(File(dir,"canvas-publication.signed"))))
        val signed=seal.getJSONObject("record")
        require(seal.getString("schema")=="nexus.canvas-publication/1"&&seal.getString("work")==work&&signed.getString("encodedSha256")==saved.sha&&
            signed.getString("executable")==saved.producer&&signed.getString("revision")==saved.revision&&p.same(actual,signed))
        return signed
    }
    private data class Case(val saved:NexusIntegratedResults.Saved,val variation:NexusArtworkJobs.Variation,val record:JSONObject)
    private fun case(c:Context,id:String,incumbent:NexusPrivateReviewSource.Binding,signal:CancellationSignal):Case?{
        val file=AtomicFile(File(root(c,id),"full-case.signed"))
        NexusPhoneReview.load(file)?.let{previous->
            require(previous.getString("schema")==NexusArtworkMatchedComposition.SCHEMA&&previous.getString("incumbent")==incumbent.sha)
            val saved=NexusResultReference.reopen(c,incumbent.profile,previous.getString("reference"))
            val record=signedRecord(c,saved,signal)
            require(saved.sha==previous.getString("artwork")&&p.digest(record)==previous.getString("record"))
            return Case(saved,NexusArtworkJobs.variation(c,saved,signal),record)
        }
        var cursor:NexusResultIndex.Cursor?=null
        do{
            signal.throwIfCanceled()
            val page=NexusResultIndex.page(c,NexusResultIndex.Filter(profile=incumbent.profile,mediaOnly=true,mime="image/png"),cursor,16)
            for(item in page.items){
                val saved=item.media?:continue
                if(saved.producer!=incumbent.sha||saved.revision!=incumbent.revision||saved.namespace!=incumbent.namespace)continue
                val matched=try{
                    val variation=NexusArtworkJobs.variation(c,saved,signal)
                    require(variation.producer==incumbent&&variation.plan.renderingProtocol=="coverage-native/2"&&variation.plan.textureCodecAlternative)
                    val record=signedRecord(c,saved,signal)
                    require(record.getJSONArray("artworkPhases").length()==5&&p.same(record.getJSONObject("artworkPlan"),variation.plan.wire()))
                    // Prefer actual authored scene and/or independent Character
                    // references, rather than a generic unstructured canvas.
                    require(record.optJSONArray("artworkIdentityReferenceSources")?.length()?.let{it>0}==true||
                        record.optJSONObject("artworkPhysicalAuthority")!=null||
                        record.getJSONObject("review").getJSONObject("errors").length()>0)
                    Case(saved,variation,record)
                }catch(e:android.os.OperationCanceledException){throw e}
                catch(_:Exception){signal.throwIfCanceled();null}
                if(matched!=null){
                    NexusPhoneReview.save(file,JSONObject().put("schema",NexusArtworkMatchedComposition.SCHEMA).put("incumbent",incumbent.sha)
                        .put("reference",NexusResultReference.save(c,saved)).put("artwork",saved.sha).put("record",p.digest(matched.record)))
                    return matched
                }
            }
            cursor=page.next
        }while(cursor!=null)
        return null
    }
    private fun retainedPlans(c:Context,record:JSONObject,baseline:JSONArray,signal:CancellationSignal):List<JSONObject>{
        val work=record.getString("canvasWork");require(p.sha.matches(work))
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-canvas/$work");require(dir.isDirectory&&dir.canonicalFile==dir)
        val digests=(0 until baseline.length()).map{baseline.getJSONObject(it).getString("planDigest")}.toSet()
        require(digests.size==baseline.length())
        val result=linkedMapOf<String,JSONObject>()
        for(file in dir.listFiles().orEmpty()){
            signal.throwIfCanceled()
            if(!file.name.matches(Regex("artwork-k01-reference-[0-9a-f]{64}\\.signed")))continue
            val signed=NexusPhoneReview.load(AtomicFile(file))?:continue
            if(signed.optString("work")!=work||signed.optString("revision")!=record.getString("revision")||signed.optString("head")!=record.getString("artworkHead")||
                signed.optString("schema")!=NexusArtworkIdentityReference.FEEDBACK_PLAN)continue
            val plans=signed.getJSONArray("plans")
            for(i in 0 until plans.length()){
                val plan=plans.getJSONObject(i);val digest=plan.getString("digest")
                if(digest !in digests)continue
                require(plan.getString("parentRasterSha256")==signed.getString("parentRasterSha256")&&NexusArtworkIdentityReference.hasAssessment(plan))
                result[digest]?.let{require(p.same(it,plan))}
                result[digest]=plan
            }
        }
        require(result.keys==digests){"The incumbent's exact independent Character reference plan is unavailable"}
        return (0 until baseline.length()).map{result.getValue(baseline.getJSONObject(it).getString("planDigest"))}
    }
    /** A single incumbent evaluator reuses its signed original reference
     * plans. Candidate-specific latent bases are not compared as if equal. */
    private fun observeFixed(c:Context,id:String,incumbent:NexusPrivateReviewSource.Binding,baseline:JSONObject,candidate:NexusArtworkPrivateReview.Result,signal:CancellationSignal):JSONObject{
        val a=baseline.getJSONObject("artworkFullRaster").getString("rgbaSha256")
        val z=candidate.receipt.getJSONObject("artworkFullRaster").getString("rgbaSha256")
        val oldIdentity=baseline.optJSONArray("artworkFinalK01ObservedAppearance")
        val oldPhysical=baseline.optJSONObject("artworkFinalPhysicalObservedAppearance")
        val expectedIdentity=baseline.getJSONObject("artworkConstruction").optJSONArray("characters")?.length()?.let{it>0}==true
        val expectedPhysical=baseline.optJSONObject("artworkPhysicalAuthority")!=null
        val cache=AtomicFile(File(root(c,id),"fixed-evaluator-"+p.digest("$a/$z/${incumbent.sha}")+".signed"))
        NexusPhoneReview.load(cache)?.let{row->
            require(row.getString("evaluator")==incumbent.sha&&row.getString("before")==a&&row.getString("after")==z)
            return row
        }
        val proof=JSONObject().put("evaluator",incumbent.sha).put("revision",incumbent.revision).put("before",a).put("after",z)
            .put("identityExpected",expectedIdentity).put("physicalExpected",expectedPhysical).put("k01OriginalReferenceReencoded",false)
        if(a==z){
            // Exact output identity means the existing source observation is
            // also an observation of this identical output, no decoder call.
            if(oldIdentity!=null)proof.put("identity",0)
            if(oldPhysical!=null)proof.put("physical",0)
            NexusPhoneReview.save(cache,proof);return proof
        }
        if(oldIdentity==null&&oldPhysical==null){NexusPhoneReview.save(cache,proof);return proof}
        val w=baseline.getInt("width");val h=baseline.getInt("height")
        val bytes=Math.multiplyExact(NexusCanvasCapacity.pixels(w,h),4L)
        require(bytes<=NexusPhoneBudget.spendable(c.cacheDir))
        val raw=File.createTempFile("matched-artwork-",".rgba",c.cacheDir).canonicalFile
        try{
            raw.outputStream().use{output->
                DataInputStream(candidate.output.inputStream().buffered(65536)).use{input->
                    val digest=NexusCanvasPngProof.decode(input,w,h,{b,offset,n->output.write(b,offset,n)},signal::throwIfCanceled)
                    require(digest==z&&input.read()==-1);output.fd.sync()
                }
            }
            require(raw.length()==bytes)
            val construction=baseline.getJSONObject("artworkConstruction")
            val all=NexusArtworkIdentityReference.subjects(construction)
            val rules=baseline.getJSONArray("rules");val regional=JSONArray((0 until rules.length()).map(rules::getJSONObject).filter{it.getString("profile") in setOf("K02","K04")})
            val work=baseline.getString("canvasWork");val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-canvas/$work")
            val head=baseline.getString("artworkHead")
            NexusVisualKnowledge.read(c,incumbent,signal){native->
                fun request(mode:String)=JSONObject().put("method","nativeCanvas").put("mode",mode).put("expected",incumbent.revision).put("artworkStudio",true)
                    .put("artworkHead",head).put("maximumWireBytes",4L*1024*1024).put("artworkConstruction",construction).put("knowledge",regional)
                if(oldIdentity!=null&&all!=null){
                    require((0 until oldIdentity.length()).all{oldIdentity.getJSONObject(it).getString("rasterSha256")==a})
                    val sources=baseline.getJSONArray("artworkIdentityReferenceSources")
                    val plans=retainedPlans(c,baseline,oldIdentity,signal)
                    val observations=JSONArray()
                    RandomAccessFile(raw,"r").use{file->for(plan in plans){
                        signal.throwIfCanceled();val subject=all.single{it.id==plan.getString("identity")}
                        val source=(0 until sources.length()).map(sources::getJSONObject).single{it.getString("identity")==subject.id}
                        NexusArtworkIdentityReference.verifyPlan(plan,source,subject,plan.getString("parentRasterSha256"),incumbent.revision,head)
                        val crop=NexusArtworkIdentityReference.parent(file,w,h,subject,all,source.getInt("side"),z,signal::throwIfCanceled)?:continue
                        val q=request("artworkIdentityReferenceObservation").put("referenceProtocol",NexusArtworkIdentityReference.FEEDBACK_PLAN)
                            .put("identity",subject.id).put("knowledgePin",source.getJSONObject("knowledgePin")).put("bounds",JSONArray(subject.box)).put("candidate",crop).put("plan",plan)
                        val actual=NexusArtworkIdentityReference.verifyAssessment(plan,crop,JSONObject(native.request(q.toString())))
                        observations.put(actual)
                    }}
                    if((0 until observations.length()).map{observations.getJSONObject(it).getString("identity")}.toSet()==all.map{it.id}.toSet())
                        NexusArtworkIdentityReference.compareFeedback(observations,oldIdentity)?.let{proof.put("identity",it)}
                    proof.put("identityObservations",observations)
                }
                if(oldPhysical!=null){
                    val authority=baseline.getJSONObject("artworkPhysicalAuthority")
                    val sha=authority.getString("physicalSourceSha256");require(p.sha.matches(sha)&&oldPhysical.getString("candidateRasterSha256")==a)
                    val signed=checkNotNull(NexusPhoneReview.load(AtomicFile(File(dir,"artwork-physical-$sha.signed"))))
                    require(signed.getString("work")==work&&signed.getString("revision")==incumbent.revision&&signed.getString("head")==head&&p.same(signed.getJSONObject("authority"),authority))
                    val view=p.copy(NexusArtworkPhysicalReference.verify(JSONObject().put("authority",authority),signed.getJSONObject("projection"),incumbent.revision,head,w,h))
                        .put("parentRasterSha256",checkNotNull(NexusArtworkMatchedComposition.physicalParent(baseline)){"The exact source-bound physical parent is unavailable"})
                    require(view.getString("physicalReceiptSha256")==oldPhysical.getString("physicalReceiptSha256"))
                    val projection=NexusArtworkGlobalField.project(raw,w,h,view.getInt("width"),view.getInt("height"),z,signal::throwIfCanceled)
                    val q=request("artworkPhysicalAppearanceObservation").put("canvas",JSONArray(listOf(w,h))).put("physicalReference",view).put("candidateProjection",projection)
                    val actual=NexusArtworkPhysicalReference.verifyFeedback(view,projection,JSONObject(native.request(q.toString())),authority,incumbent.revision,head)
                    NexusArtworkPhysicalReference.compareFeedback(actual,oldPhysical)?.let{proof.put("physical",it)}
                    proof.put("physicalObservation",actual).put("physicalSourceRenderRepeated",false).put("physicalSourceEncoderReopened",true)
                }
            }
            NexusPhoneReview.save(cache,proof);return proof
        }finally{raw.delete()}
    }
    fun run(c:Context,id:String,opening:NexusArtworkPrivateReview.Opening,incumbent:NexusPrivateReviewSource.Binding,signal:CancellationSignal,progress:(String)->Unit):JSONObject{
        val selected=case(c,id,incumbent,signal)?:return unavailable("No retained approved full Artwork with exact authored conditions is available.")
        val variation=selected.variation;val before=selected.record
        var texture=false;var lattice=false;var analytic=false
        val grid=NexusCanvasCapacity.inspect(c,opening.pin,signal,artwork=true,preferredArtworkHead=variation.grid.artworkHead,
            artworkTarget=if(variation.plan.frameFit=="aspect-native/1")variation.width to variation.height else null,
            onTextureAvailability={texture=it},onLatticeAvailability={lattice=it},onAnalyticAvailability={analytic=it},privateReview=opening)
        if(grid.copy(revision=variation.grid.revision)!=variation.grid||variation.plan.textureCodecAlternative&&!texture||
            variation.plan.sharedFoundationLattice&&!lattice||variation.plan.analyticFoundation&&!analytic)return unavailable("Candidate cannot reopen the exact previous native five-phase conditions.")
        val frame=NexusCanvasCapacity.Plan(grid,variation.width,variation.height,false,variation.plan)
        var candidate:NexusArtworkPrivateReview.Result?=null
        val coherence=NexusArtworkMatchedComposition.coherence(before)
        // Old private replays retain their original file and work identity.
        val transfer=NexusCanvasProjection.transfer(before)
        val resultFile=AtomicFile(File(root(c,id),when{
            transfer==NexusCanvasProjection.LINEAR->"full-result-linear-transfer.signed"
            coherence==NexusArtworkCoherence.SCHEMA->"full-result-observed-coherence.signed"
            else->"full-result.signed"
        }))
        NexusPhoneReview.load(resultFile)?.let{row->
            require(row.getString("candidate")==opening.pin.sha&&row.getString("baseline")==selected.saved.sha)
            candidate=NexusArtworkPrivateReview.result(c,opening,row.getString("work"),signal)
        }
        if(candidate==null){
            progress("Replaying one exact retained full-resolution Artwork in private")
            NexusProgressiveCanvas.run(c,opening.pin,before.getString("brief"),variation.width,variation.height,variation.seed,variation.knowledge,
                null,null,signal,approved=frame,artwork=variation.plan,privateReview=opening,onPrivateSaved={candidate=it},
                subordinateStylePin=variation.subordinateStylePin,matchedCoherenceProtocol=coherence,matchedProjectionTransfer=transfer,progress=progress)
            val actual=checkNotNull(candidate)
            NexusPhoneReview.save(resultFile,JSONObject().put("candidate",opening.pin.sha).put("baseline",selected.saved.sha).put("work",actual.work))
        }
        val actual=checkNotNull(candidate)
        if(!NexusArtworkMatchedComposition.exact(before,actual.receipt))return unavailable("The actual replay changed its authored conditioning; no comparison is claimed.")
        val fixed=try{observeFixed(c,id,incumbent,before,actual,signal)}catch(e:android.os.OperationCanceledException){throw e}
        catch(e:Exception){signal.throwIfCanceled();JSONObject().put("identityExpected",before.getJSONObject("artworkConstruction").optJSONArray("characters")?.length()?.let{it>0}==true)
            .put("physicalExpected",before.optJSONObject("artworkPhysicalAuthority")!=null).put("unavailable",e.message?:"independent evaluator unavailable")}
        // The user may activate another edition during a long private
        // review. Never let a comparison against an old incumbent make a
        // claim about the currently selected producer.
        if(NexusOrdinaryVisualEdition.open(c,incumbent.profile,signal)!=incumbent)return unavailable("The operational Artwork edition changed during this private review.")
        NexusArtworkPrivateReview.requireSame(c,opening,signal)
        val result=NexusArtworkMatchedComposition.assess(before,actual.receipt,variation.plan,fixed.optInt("identity",Int.MIN_VALUE).takeIf{it in -1..1},
            fixed.optInt("physical",Int.MIN_VALUE).takeIf{it in -1..1},fixed.getBoolean("identityExpected"),fixed.getBoolean("physicalExpected"))
        return result.put("state","complete").put("baselineArtwork",selected.saved.sha).put("candidateArtwork",actual.receipt.getString("encodedSha256"))
            .put("candidateWork",actual.work).put("incumbentRasterRenderedAgain",false).put("fixedEvaluator",fixed).put("heldoutArtisticTruthEstablished",false)
    }
}
