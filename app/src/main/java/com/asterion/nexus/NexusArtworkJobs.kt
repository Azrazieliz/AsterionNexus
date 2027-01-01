package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Artwork is a resumable native production, not a screen coroutine. Its
 * immutable request binds the exact producer, every selected Knowledge and
 * actual controls. Closing the studio cannot lose a lengthy raster run. */
internal object NexusArtworkJobs {
    private val p=NexusCorpusProtocol
    private const val schema="nexus.artwork-job/1"
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-artwork-jobs").also{
        check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun file(c:Context,id:String):AtomicFile{
        require(p.sha.matches(id));return AtomicFile(File(root(c),"$id.json"))
    }
    @Synchronized fun read(c:Context,id:String):JSONObject?{
        val f=file(c,id)
        if(!f.baseFile.exists()&&!File(f.baseFile.path+".bak").exists())return null
        return JSONObject(f.readFully().toString(Charsets.UTF_8)).also{
            require(it.getString("schema")==schema&&it.getString("id")==id&&p.digest(it.getJSONObject("request"))==id)
        }
    }
    @Synchronized private fun write(c:Context,row:JSONObject){
        val f=file(c,row.getString("id"));val bytes=p.utf8(row.toString());val out=f.startWrite()
        try{out.write(bytes);f.finishWrite(out)}catch(e:Throwable){f.failWrite(out);throw e}
    }
    private fun name(id:String,generation:Long)="e01-artwork-$id-$generation"
    private fun schedule(c:Context,row:JSONObject){
        val id=row.getString("id");val generation=row.getLong("generation")
        val request=OneTimeWorkRequestBuilder<NexusArtworkWorker>()
            .setInputData(workDataOf("id" to id,"generation" to generation))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(id,generation),ExistingWorkPolicy.KEEP,request)
    }
    fun latest(c:Context,project:String?,profile:String="E01"):JSONObject?=root(c).listFiles().orEmpty()
        .filter{it.name.endsWith(".json")}.mapNotNull{runCatching{read(c,it.name.removeSuffix(".json"))}.getOrNull()}
        .filter{it.getJSONObject("request").let{q->q.optString("project")==project.orEmpty()&&q.optString("profile","E01")==profile&&!q.has("privateReviewJob")&&!q.has("originalInitiative")}}
        .maxByOrNull{it.optLong("updated")}
    fun forOriginal(c:Context,project:String?,profile:String,initiative:String,repairOf:String?=null):JSONObject?{
        require(p.uuid.matches(initiative))
        return root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")}.asSequence()
            .mapNotNull{runCatching{read(c,it.name.removeSuffix(".json"))}.getOrNull()}
            .filter{it.getJSONObject("request").let{q->q.optString("project")==project.orEmpty()&&q.optString("profile","E01")==profile&&
                q.optString("originalInitiative")==initiative&&q.optString("originalRepairOf")==repairOf.orEmpty()}}.singleOrNull()
    }
    data class Variation(val producer:NexusPrivateReviewSource.Binding,val knowledge:List<JSONObject>,val plan:NexusArtworkPlan,
                         val grid:NexusCanvasCapacity.Grid,val width:Int,val height:Int,val seed:String,val localizerDigest:String?=null,val subordinateStylePin:JSONObject?=null,val direction:String?=null,
                         val originals:List<E04Original> = emptyList(),val referenceLayout:Boolean=false)
    /** Recover the exact authored run rather than guess which selections or
     * noise produced its PNG. A variation may retain the historical signed
     * edition even when a new edition is active; current authority is checked. */
    fun variation(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):Variation{
        val expected=NexusResultReference.save(c,saved)
        val row=root(c).listFiles().orEmpty().asSequence().filter{it.name.endsWith(".json")}.mapNotNull{f->
            signal.throwIfCanceled();runCatching{read(c,f.name.removeSuffix(".json"))}.getOrNull()
        }.firstOrNull{it.optString("result")==expected}?:error("This original has no retained controlled variation request")
        require(result(c,row)==saved)
        val request=row.getJSONObject("request")
        val producer=NexusPrivateReviewSource.parse(c,android.net.Uri.parse(request.getString("producer")))
        val retained=NexusIntegratedExecutables.retained(c,producer);require(!retained.candidate&&retained.binding==producer)
        NexusMeasuredProduction.current(c,producer,null)
        val inputs=request.getJSONArray("knowledge")
        val knowledge=(0 until inputs.length()).map{i->
            signal.throwIfCanceled();val input=inputs.getJSONObject(i)
            val source=NexusPrivateReviewSource.parse(c,android.net.Uri.parse(input.getString("uri")))
            val row=NexusKnowledgeFiles.metadata(c,source)
            require(row.getString("manifestChunk")==input.getString("manifest"));NexusKnowledgeFiles.requireStudySelection(c,row);row
        }
        val grid=NexusCanvasCapacity.Grid(producer.revision,request.getInt("gridWidth"),request.getInt("gridHeight"),request.getString("head"),request.optBoolean("packedTexture"))
        return Variation(producer,knowledge,plan(request.getJSONObject("plan")),grid,request.getInt("width"),request.getInt("height"),request.getString("seed"),
            request.optString("subjectLocalizerDigest").takeIf(p.sha::matches),request.optJSONObject("subordinateStylePin"),request.optString("authoredDirection").takeIf{it.isNotBlank()},
            request.optJSONArray("ownerReferences")?.let{a->List(a.length()){E04Original.read(a.getJSONObject(it))}}?:emptyList(),request.optBoolean("ownerReferenceLayout"))
    }
    @Synchronized fun enqueue(c:Context,pin:NexusPrivateReviewSource.Binding,selected:List<JSONObject>,w:Int,h:Int,seed:String,
                              project:String?,plan:NexusArtworkPlan,signal:CancellationSignal,variation:Variation?=null,privateReview:NexusArtworkPrivateReview.Opening?=null,
                              originalInitiative:String?=null,originalBrief:String?=null,originalRepairOf:String?=null,requiredArtworkHead:String?=null,authoredDirection:String?=null,
                              originals:List<E04Original> = emptyList(),referenceLayout:Boolean=false,unconditionedCreation:Boolean=false):String{
        require(pin.profile in setOf("E01","E02")&&(if(privateReview==null)pin.kind=="integrated" else pin.kind=="candidate"&&privateReview.pin==pin&&variation==null))
        require((originalInitiative==null)==(originalBrief==null))
        require(originalInitiative==null||authoredDirection==null)
        require(!unconditionedCreation||originalInitiative==null&&authoredDirection==null&&originals.isEmpty()&&variation==null&&privateReview==null)
        require(originals.distinctBy{it.sha}.size==originals.size&&(!referenceLayout||originals.isNotEmpty()))
        require(originals.isEmpty()||plan.renderingProtocol=="coverage-native/2")
        for(original in originals){signal.throwIfCanceled();require(E04Original.reopenExact(c,original.sha,original.bytes,signal)==original)}
        if(originalInitiative!=null)require(p.uuid.matches(originalInitiative)&&!originalBrief.isNullOrBlank()&&privateReview==null&&variation==null)
        if(requiredArtworkHead!=null)require(originalInitiative!=null&&requiredArtworkHead.isNotBlank())
        originalRepairOf?.let{parentId->
            require(p.sha.matches(parentId)&&originalInitiative!=null)
            val parent=checkNotNull(read(c,parentId));val q=parent.getJSONObject("request")
            require((q.optJSONArray("ownerReferences")?.let{p.canonical(it)}?:"[]")==p.canonical(JSONArray(originals.map{it.json()}))&&q.optBoolean("ownerReferenceLayout")==referenceLayout){"The retained repair has different selected references"}
            require(parent.getString("state")=="blocked"&&parent.has("technicalFailure")&&q.optString("originalInitiative")==originalInitiative&&
                q.optString("project")==project.orEmpty()&&q.getString("producer")==NexusPrivateReviewSource.uri(c,pin).toString())
            val before=NexusSceneGoals.parse(q.getString("originalBrief"));val after=NexusSceneGoals.parse(checkNotNull(originalBrief))
            require(p.canonical(before.getJSONArray("parts"))==p.canonical(after.getJSONArray("parts"))&&
                p.canonical(before.getJSONArray("links"))==p.canonical(after.getJSONArray("links")))
        }
        privateReview?.let{NexusArtworkPrivateReview.requireSame(c,it,signal)}
        NexusCanvasCapacity.pixels(w,h)
        if(selected.count{it.optString("profile")=="K03"}>1){
            NexusArtworkKnowledge.validateThemeCombination(c,selected,seed,plan,signal,pin.profile)
        }else if(unconditionedCreation)NexusArtworkKnowledge.validateThemeControls(c,selected,plan,signal)
        val knowledge=JSONArray(selected.map{row->
            val exact=NexusKnowledgeFiles.requireStudySelection(c,row)
            JSONObject().put("uri",NexusPrivateReviewSource.uri(c,exact).toString()).put("manifest",row.getString("manifestChunk"))
        })
        if(variation!=null)require(variation.producer==pin&&variation.seed==seed)
        var hasTextureCodec=false
        var hasSharedLattice=false
        var hasAnalyticFoundation=false
        val grid=NexusCanvasCapacity.inspect(c,pin,signal,artwork=true,preferredArtworkHead=variation?.grid?.artworkHead?:requiredArtworkHead,
            artworkTarget=if(plan.frameFit=="aspect-native/1")w to h else null,
            onTextureAvailability={hasTextureCodec=it},onLatticeAvailability={hasSharedLattice=it},onAnalyticAvailability={hasAnalyticFoundation=it},privateReview=privateReview,onArtworkSteps=if(plan.steps==null)null else {_,maximum->
                require(checkNotNull(plan.steps)<=maximum){"The selected acquired Artwork edition supports at most $maximum integration steps."}
            })
        if(variation!=null)require(grid==variation.grid){"The original acquired Artwork head is not currently available"}
        if(requiredArtworkHead!=null)require(grid.artworkHead==requiredArtworkHead){"The specialist's learned control head changed"}
        // Request identity excludes mutable progress and must survive restart.
        // A controlled variation pins its original ranking hypothesis too.
        val studiedPlan=if(variation==null)plan.copy(textureCodecAlternative=plan.textureCodecAlternative&&hasTextureCodec,sharedFoundationLattice=plan.sharedFoundationLattice&&hasSharedLattice,analyticFoundation=plan.analyticFoundation&&hasAnalyticFoundation&&(originalInitiative==null||pin.profile!="E02"),preference=if(plan.observeLatentPreference)NexusArtworkPreference.snapshot(c,pin.revision,grid.artworkHead)else NexusArtworkPreference.snapshot(c))else plan.copy(preference=variation.plan.preference)
        val requestedPlan=if(originalInitiative!=null)studiedPlan.copy(preference=null,observeLatentPreference=false)
            else if(privateReview==null)studiedPlan else studiedPlan.copy(outputFormat=NexusArtworkPlan.Format.PNG)
        val request=JSONObject().put("producer",NexusPrivateReviewSource.uri(c,pin).toString()).also{if(pin.profile!="E01")it.put("profile",pin.profile)}
            .put("knowledge",knowledge).put("width",w).put("height",h).put("seed",seed).put("project",project.orEmpty())
            .put("plan",requestedPlan.continuousWire()).put("head",checkNotNull(grid.artworkHead)).put("gridWidth",grid.w).put("gridHeight",grid.h)
            .also{if(grid.packedTexture)it.put("packedTexture",true)}
        authoredDirection?.takeIf{it.isNotBlank()}?.let{request.put("authoredDirection",it)}
        if(unconditionedCreation)request.put("creationInput","independent/1")
        if(originals.isNotEmpty())request.put("ownerReferences",JSONArray(originals.map{it.json()})).put("ownerReferenceLayout",referenceLayout)
        originalInitiative?.let{request.put("originalInitiative",it).put("originalBrief",checkNotNull(originalBrief))
            .put("originalSelection",NexusArtworkOriginalSelection.PROTOCOL)}
        originalRepairOf?.let{request.put("originalRepairOf",it)}
        privateReview?.let{request.put("privateReviewJob",it.job).put("privateReviewGrant",it.targetGrantPin)}
        // Pin only a previously retained exact specialist. Old jobs and
        // controlled variations cannot silently acquire a later sidecar.
        if(privateReview==null&&selected.count{it.optString("profile")=="K01"}>=2&&requestedPlan.scopedAppearanceContext){
            val localizer=if(variation!=null)variation.localizerDigest else try{
                NexusArtworkSubjectLocalization.forCharacters(c,pin,selected.filter{it.optString("profile")=="K01"}.map{NexusCharacterReceipt.identity(it)?:it.getString("title")}.toSet())
            }catch(error:Exception){signal.throwIfCanceled();null}
            localizer?.let{request.put("subjectLocalizerDigest",it)}
        }
        if(privateReview==null&&requestedPlan.coarseMatchedStyleDetail){
            val frozen=when{
                originalRepairOf!=null->checkNotNull(read(c,originalRepairOf)).getJSONObject("request").optJSONObject("subordinateStylePin")
                variation!=null->variation.subordinateStylePin?.takeIf{old->
                    selected.singleOrNull{it.optString("profile")=="K04"}?.getString("sha256")==old.getJSONObject("authority").getString("sha256")&&
                    selected.singleOrNull{it.optString("profile")=="K01"}?.getString("sha256")==old.getJSONObject("subject").getString("sha256")
                }
                else->NexusProjectStyleDetail.pinForJob(c,selected,requestedPlan)
            }
            frozen?.let{request.put("subordinateStylePin",it)}
        }
        val id=p.digest(request);val old=read(c,id)
        if(old!=null&&old.getString("state") in setOf("queued","running","complete"))return id
        val next=JSONObject().put("schema",schema).put("id",id).put("request",request)
            .put("generation",Math.addExact(old?.optLong("generation")?:0L,1L)).put("state","queued")
            .put("message","Artwork queued").put("updated",System.currentTimeMillis())
        old?.optString("result")?.takeIf{it.isNotBlank()}?.let{next.put("result",it)}
        old?.optString("privateWork")?.takeIf{it.isNotBlank()}?.let{next.put("privateWork",it)}
        write(c,next);schedule(c,next);return id
    }
    @Synchronized fun pause(c:Context,id:String){
        val row=read(c,id)?:return
        if(row.optString("state") !in setOf("queued","running"))return
        val previous=row.getLong("generation")
        row.put("state","paused").put("generation",Math.addExact(previous,1L))
            .put("message","Paused · progress retained").put("updated",System.currentTimeMillis())
        write(c,row);WorkManager.getInstance(c).cancelUniqueWork(name(id,previous))
    }
    @Synchronized fun resume(c:Context,id:String){
        val row=read(c,id)?:return
        require(row.optString("state") in setOf("paused","blocked"))
        row.put("state","queued").put("generation",Math.addExact(row.getLong("generation"),1L))
            .put("message","Resuming artwork").put("updated",System.currentTimeMillis())
        write(c,row);schedule(c,row)
    }
    @Synchronized fun current(c:Context,id:String,generation:Long):JSONObject?=read(c,id)?.takeIf{
        it.getLong("generation")==generation&&it.getString("state") in setOf("queued","running")
    }
    @Synchronized fun update(c:Context,id:String,generation:Long,state:String,message:String,token:String?=null,privateWork:String?=null):Boolean{
        val row=current(c,id,generation)?:return false
        row.put("state",state).put("message",message.take(300)).put("updated",System.currentTimeMillis())
        token?.let{require(!row.getJSONObject("request").has("privateReviewJob"));row.put("result",it)}
        privateWork?.let{require(row.getJSONObject("request").has("privateReviewJob")&&p.sha.matches(it));row.put("privateWork",it)}
        write(c,row);return true
    }
    @Synchronized fun technicalFailure(c:Context,id:String,generation:Long,evidence:JSONObject){
        val row=current(c,id,generation)?:return
        val request=row.getJSONObject("request")
        require(request.has("originalInitiative")&&evidence.getString("schema")=="nexus.original-artwork-defect/1"&&
            p.sha.matches(evidence.getString("rgbaSha256"))&&p.sha.matches(evidence.getString("canvasWork")))
        val producer=NexusPrivateReviewSource.parse(c,android.net.Uri.parse(request.getString("producer")))
        require(evidence.getString("producer")==producer.sha&&evidence.getString("revision")==producer.revision)
        val defects=plan(request.getJSONObject("plan")).defects(evidence.getJSONObject("observed"))
        require(defects.isNotEmpty()&&p.canonical(JSONArray(defects))==p.canonical(evidence.getJSONArray("defects")))
        row.put("technicalFailure",p.copy(evidence));write(c,row)
    }
    /** A repair can be published only after the actual retained full raster
     * resolves the native-observed blocking defect. Artistic success is
     * deliberately not inferred from that technical recovery. */
    @Synchronized fun verifyOriginalRepair(c:Context,id:String,generation:Long,saved:NexusIntegratedResults.Saved,signal:CancellationSignal){
        val row=current(c,id,generation)?:throw android.os.OperationCanceledException()
        val q=row.getJSONObject("request")
        val parentId=q.optString("originalRepairOf").takeIf{it.isNotBlank()}?:return
        val parent=checkNotNull(read(c,parentId))
        val before=parent.getJSONObject("technicalFailure")
        val exact=NexusArtworkLibrary.review(c,saved,signal).native
        val actual=exact.getJSONObject("review")
        val plan=plan(q.getJSONObject("plan"))
        val earlier=plan.defects(before.getJSONObject("observed"))
        require(earlier.isNotEmpty()&&plan.defects(actual).isEmpty()){"The actual retained candidate did not resolve the measured construction failure."}
        require(exact.getString("originalInitiative")==q.getString("originalInitiative")&&exact.getString("executable")==before.getString("producer"))
        val comparison=if(q.optString("originalSelection")==NexusArtworkOriginalSelection.PROTOCOL){
            val prior=parent.getJSONObject("request")
            require(q.getInt("width")==prior.getInt("width")&&q.getInt("height")==prior.getInt("height")&&
                p.canonical(q.getJSONArray("knowledge"))==p.canonical(prior.getJSONArray("knowledge"))&&p.same(q.getJSONObject("plan"),prior.getJSONObject("plan")))
            NexusSceneGoals.changes(before.getJSONObject("observed"),actual).also{changes->
                require(changes.getJSONArray("losses").length()==0){"The correction resolves a defect but regresses another actually observed construction property."}
            }
        }else null
        row.put("technicalRepair",JSONObject().put("parentJob",parentId).put("prior",before.getString("rgbaSha256"))
            .put("resolvedDefects",JSONArray(earlier)).put("candidate",saved.sha)
            .put("candidateRaster",exact.getJSONObject("artworkFullRaster").getString("rgbaSha256"))
            .also{receipt->comparison?.let{receipt.put("sceneNonRegression",it)}}.put("independentQualityAccepted",false))
        write(c,row)
    }
    fun result(c:Context,row:JSONObject):NexusIntegratedResults.Saved?{
        val token=row.optString("result").takeIf{it.isNotBlank()}?:return null
        val saved=NexusResultReference.reopen(c,row.getJSONObject("request").optString("profile","E01"),token)
        val request=row.getJSONObject("request")
        val pin=NexusPrivateReviewSource.parse(c,android.net.Uri.parse(request.getString("producer")))
        require(saved.producer==pin.sha&&saved.revision==pin.revision&&saved.namespace==pin.namespace&&saved.project.orEmpty()==request.optString("project"))
        return saved
    }
    fun privateOpening(c:Context,q:JSONObject,signal:CancellationSignal):NexusArtworkPrivateReview.Opening?{
        val job=q.optString("privateReviewJob").takeIf{it.isNotBlank()}?:return null
        val opening=NexusArtworkPrivateReview.open(c,job,signal)
        require(opening.pin==NexusPrivateReviewSource.parse(c,android.net.Uri.parse(q.getString("producer")))&&opening.targetGrantPin==q.getString("privateReviewGrant"))
        return opening
    }
    fun privateResult(c:Context,row:JSONObject,signal:CancellationSignal):NexusArtworkPrivateReview.Result?{
        val work=row.optString("privateWork").takeIf{it.isNotBlank()}?:return null
        val q=row.getJSONObject("request");val opening=checkNotNull(privateOpening(c,q,signal))
        return NexusArtworkPrivateReview.result(c,opening,work,signal)
    }
    fun recover(c:Context){
        root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")}.forEach{f->
            runCatching{val row=read(c,f.name.removeSuffix(".json"))?:return@runCatching
                if(row.getString("state") in setOf("queued","running"))schedule(c,row)}
        }
    }
    fun plan(raw:JSONObject):NexusArtworkPlan{
        require(raw.getString("schema")=="nexus.artwork-five-phases/1")
        val score=raw.optJSONObject("themeScores")?:JSONObject()
        return NexusArtworkPlan(1,if(raw.isNull("steps"))null else raw.getInt("steps"),
            raw.opt("themeVersion") as? String,score.keys().asSequence().associateWith{score.getDouble(it)},raw.optJSONObject("preference"),raw.optString("renderingProtocol","legacy/1"),NexusArtworkPlan.Format.fromWire(raw.optString("outputFormat","png")),raw.optString("frameFit","stretch/legacy"),raw.optString("subjectReconciliation")=="localized-native/1",raw.optString("preferenceObservation")=="native-encoder/1",raw.optString("globalContextFusion")=="same-state-local-global/1",raw.optString("overlapEvidence")=="actual-window/1",raw.optString("textureCodecAlternative")=="same-original-acquired/1",raw.optString("sharedFoundationLattice")=="shared-heun/1",raw.optString("analyticFoundation")=="acquired-analytic/1",raw.optJSONArray("activeSpecialists")?.let{list->
                (0 until list.length()).map{list.getString(it)}.also{require(it.distinct().size==it.size)}.toSet()},raw.optString("localReferenceAssessment")=="independent-local-appearance/1",raw.optString("jointFineEvidence")==NexusArtworkPhysicalReference.PARTITION,raw.optString("physicalFoundation")==NexusArtworkPhysicalReference.FOUNDATION,raw.optString("physicalSurfaceVisibility")==NexusArtworkPhysicalReference.VISIBILITY,raw.optString("sceneRegistration")==NexusArtworkGlobalField.REGISTRATION,raw.optString("originalReferenceProjection")==NexusArtworkIdentityReference.ORIGINAL_PROJECTION,raw.optString("coarseMatchedStyleDetail")=="asterion.k04-coarse-matched-detail/1",raw.optString("localReferenceGeometry")=="asterion.artwork-k01-local-affine-recovery/1",raw.optString("themeRelativeLight")==NexusArtworkGlobalField.LIGHT_FIELD,raw.optString("lateGlobalRefinement")=="asterion.artwork-late-global-field/1",raw.optString("transparentPointLight")==NexusArtworkPhysicalReference.POINT_VISIBILITY,raw.optString("transparentAreaLight")==NexusArtworkPhysicalReference.AREA_VISIBILITY,raw.optString("localPerspectiveGeometry")=="asterion.artwork-k01-local-perspective-recovery/1",raw.optString("localOverlapSupport")==NexusArtworkIdentityReference.OVERLAP,raw.optString("sceneAxisLayout")==NexusArtworkGlobalField.AXIS_LAYOUT,raw.optString("physicalPackedResidual")==NexusArtworkPhysicalReference.PACKED_RESIDUAL,raw.optString("physicalPlanarRefraction")==NexusArtworkPhysicalReference.PLANAR_REFRACTION,raw.optString("physicalCharacterInstances")==NexusArtworkPhysicalReference.CHARACTER_INSTANCES,raw.optString("physicalParentContext")==NexusArtworkPhysicalReference.PARENT_CONTEXT,raw.optString("trainedTextureInput")==NexusArtworkPhysicalReference.TRAINED_TEXTURE,raw.optString("physicalSubjectGeometry")==NexusArtworkPhysicalReference.SUBJECT_GEOMETRY,raw.optString("globalBandVelocity")==NexusArtworkGlobalField.BAND,raw.optString("relationalContext")==NexusArtworkGlobalField.RELATIONAL_CONTEXT,raw.optString("scopedAppearanceContext")==NexusArtworkGlobalField.SCOPED_CONTEXT,raw.optString("anisotropicSurface")==NexusArtworkPhysicalReference.ANISOTROPIC_SURFACE,raw.optString("thinFilm")==NexusArtworkPhysicalReference.THIN_FILM,raw.optString("foundationSubjectContext")==NexusArtworkGlobalField.FOUNDATION_SUBJECT_CONTEXT,raw.optString("foundationGlobalBand")==NexusArtworkLattice.GLOBAL_BAND,raw.optString("latentDetailDecode")==LATENT_DETAIL,raw.optString("independentDetailFlow")==INDEPENDENT_DETAIL_FLOW,raw.optString("sharedIndependentDetail")==SHARED_INDEPENDENT_DETAIL,raw.optString("parentSharedDetail")==NexusArtworkParentDetail.SCHEMA,raw.optString("hybridSubjectContext")==NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT,raw.optString("localizerAreaProjection")==NexusArtworkGlobalField.LOCALIZER_AREA_PROJECTION,raw.optString("sharedStructuralRefinement")==NexusArtworkStructuralLattice.SCHEMA,raw.optString("completeDirection")==NexusArtworkDirection.SCHEMA,raw.optString("regionalFineEvidence")==NexusArtworkRegionalTexture.SCHEMA,
            identityGlobalComposition=raw.optString("identityGlobalComposition")==NexusArtworkGlobalField.IDENTITY_COMPOSITION,
            physicalGlobalComposition=raw.optString("physicalGlobalComposition")==NexusArtworkGlobalField.PHYSICAL_COMPOSITION,
            historicalCandidateCount=if(!raw.has("creationProtocol")&&raw.has("candidates"))raw.getInt("candidates")else null,
            themeSelections=raw.optJSONObject("themeSelections")?.let{choices->choices.keys().asSequence().associateWith{
                NexusArtworkPlan.ThemeSelection.fromWire(choices.getJSONObject(it))
            }}?:emptyMap())
    }
}
class NexusArtworkWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    private fun foreground(id:String):ForegroundInfo{
        val manager=applicationContext.getSystemService(NotificationManager::class.java)
        val channel="nexus-artwork-production"
        manager.createNotificationChannel(NotificationChannel(channel,"Artwork creation",NotificationManager.IMPORTANCE_LOW))
        val notification=Notification.Builder(applicationContext,channel).setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("Asterion Artwork").setContentText("Creating your illustration").setOngoing(true).build()
        return ForegroundInfo(maxOf(1,id.take(7).toInt(16)),notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
    override fun doWork():Result{
        val c=applicationContext
        val id=inputData.getString("id")?:return Result.failure()
        val generation=inputData.getLong("generation",-1)
        val initial=NexusArtworkJobs.current(c,id,generation)?:return Result.success()
        initial.getJSONObject("request").optString("originalInitiative").takeIf{it.isNotBlank()}?.let{initiative->
            if(NexusOriginalInitiative.abandonedVisualJob(c,initiative)){
                NexusArtworkJobs.update(c,id,generation,"paused","Original initiative no longer active; exact native request retained")
                return Result.success()
            }
        }
        val initiative=initial.getJSONObject("request").optString("originalInitiative").takeIf{it.isNotBlank()}
        val power=initiative?.let{NexusOriginalInitiative.powerWatch(c,signal,it)}
        return try{
            setForegroundAsync(foreground(id)).get()
            if(!NexusArtworkJobs.update(c,id,generation,"running","Opening Artwork"))return Result.success()
            val q=initial.getJSONObject("request")
            initiative?.let{NexusOriginalInitiative.checkVisualJob(c,it,id,q.getString("producer"),signal)}
            val privateReview=NexusArtworkJobs.privateOpening(c,q,signal)
            if(privateReview!=null){
                // A sealed private review never enters Library publication.
                NexusArtworkJobs.privateResult(c,initial,signal)?.let{complete->
                    NexusArtworkJobs.update(c,id,generation,"complete","Private full-resolution review retained · not published",privateWork=complete.work)
                    return Result.success()
                }
            }
            // Output publication is a separate durable frontier. A paused or
            // interrupted format/export/Library transfer must not rerun five
            // expensive phases once the exact native master was retained.
            NexusArtworkJobs.result(c,initial)?.let{complete->
                val plan=NexusArtworkJobs.plan(q.getJSONObject("plan"))
                initiative?.let{NexusOriginalInitiative.checkInitiative(c,it,signal)}
                if(q.has("originalRepairOf"))NexusArtworkJobs.verifyOriginalRepair(c,id,generation,complete,signal)
                val delivery=NexusArtworkLibrary.publish(c,complete,signal)
                NexusArtworkJobs.update(c,id,generation,"complete",if(delivery.cloudQueued)"${plan.outputFormat.title} saved · TeraBox sync queued" else "${plan.outputFormat.title} saved to Library",initial.getString("result"))
                return Result.success()
            }
            val pin=NexusPrivateReviewSource.parse(c,android.net.Uri.parse(q.getString("producer")))
            if(privateReview==null){
                val retained=NexusIntegratedExecutables.retained(c,pin)
                require(!retained.candidate&&retained.binding==pin){"The exact selected Artwork edition is unavailable"}
                NexusMeasuredProduction.current(c,pin,null)
            }else require(privateReview.pin==pin)
            val refs=q.getJSONArray("knowledge")
            val knowledge=(0 until refs.length()).map{i->
                signal.throwIfCanceled()
                val ref=refs.getJSONObject(i)
                val source=NexusPrivateReviewSource.parse(c,android.net.Uri.parse(ref.getString("uri")))
                val row=NexusKnowledgeFiles.metadata(c,source)
                require(row.getString("manifestChunk")==ref.getString("manifest")&&NexusKnowledgeFiles.binding(row)==source)
                NexusKnowledgeFiles.file(c,source)
                row
            }
            val plan=NexusArtworkJobs.plan(q.getJSONObject("plan"))
            val width=q.getInt("width");val height=q.getInt("height")
            val grid=NexusCanvasCapacity.Grid(pin.revision,q.getInt("gridWidth"),q.getInt("gridHeight"),q.getString("head"),q.optBoolean("packedTexture"))
            val frame=NexusCanvasCapacity.Plan(grid,width,height,false,plan)
            val project=q.optString("project").takeIf{it.isNotBlank()}
            var saved:NexusIntegratedResults.Saved?=null
            var privateSaved:NexusArtworkPrivateReview.Result?=null
            var last=0L
            val production=if(q.has("originalInitiative"))NexusBackgroundLearningDemand.observe(c,signal)
                else if(privateReview==null)NexusBackgroundLearningDemand.production(c)else null
            production.use{NexusIntegratedExecutables.learningLease(c,pin.profile){
                NexusProgressiveCanvas.run(c,pin,q.optString("originalBrief").takeIf{it.isNotBlank()} ?: q.optString("authoredDirection").takeIf{it.isNotBlank()} ?: if(q.optString("creationInput")=="independent/1")"" else if(pin.profile=="E02")"Original realistic photograph" else "Original anime illustration",width,height,q.getString("seed"),knowledge,null,null,signal,
                    approved=frame,project=if(privateReview==null)project else null,artwork=plan,
                    subjectLocalizerDigest=q.optString("subjectLocalizerDigest").takeIf(NexusCorpusProtocol.sha::matches),subordinateStylePin=q.optJSONObject("subordinateStylePin"),
                    originalInitiative=initiative,originalSelection=q.optString("originalSelection").takeIf{it.isNotBlank()},onTechnicalFailure=initiative?.let{{evidence:JSONObject->NexusArtworkJobs.technicalFailure(c,id,generation,evidence)}},
                    onSaved=if(privateReview==null)({saved=it})else null,privateReview=privateReview,
                    onPrivateSaved=if(privateReview!=null)({privateSaved=it})else null,
                    ownerReferences=q.optJSONArray("ownerReferences")?.let{a->List(a.length()){E04Original.read(a.getJSONObject(it))}}?:emptyList(),
                    ownerReferenceLayout=q.optBoolean("ownerReferenceLayout")){message->
                    signal.throwIfCanceled()
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(now-last>1000L){
                        check(NexusArtworkJobs.update(c,id,generation,"running",message)){"Artwork paused"}
                        last=now
                    }
                }
            }}
            signal.throwIfCanceled()
            if(privateReview!=null){
                val complete=checkNotNull(privateSaved)
                NexusArtworkJobs.update(c,id,generation,"complete","Private full-resolution review retained · not published",privateWork=complete.work)
                return Result.success()
            }
            val complete=checkNotNull(saved)
            val token=NexusResultReference.save(c,complete)
            check(NexusArtworkJobs.update(c,id,generation,"running","Native artwork complete · saving to Library",token)){"Artwork paused"}
            initiative?.let{NexusOriginalInitiative.checkInitiative(c,it,signal)}
            if(q.has("originalRepairOf"))NexusArtworkJobs.verifyOriginalRepair(c,id,generation,complete,signal)
            val delivery=NexusArtworkLibrary.publish(c,complete,signal)
            val referenceNote=if((q.optJSONArray("ownerReferences")?.length()?:0)>0){
                val evidence=runCatching{NexusArtworkLibrary.comparisonSource(c,complete,signal).native.optJSONObject("artworkOwnerReferenceUse")}.getOrNull()
                if(evidence?.optBoolean("materialPhaseAdmitted")==false)" · reference appearance refinement withheld to preserve construction"
                else if(evidence?.optLong("changedLatentCodes")==0L)" · references observed; no supported appearance change" else ""
            }else ""
            val message=if(delivery.cloudQueued)"${plan.outputFormat.title} saved · TeraBox sync queued" else "${plan.outputFormat.title} saved to Library"
            NexusArtworkJobs.update(c,id,generation,"complete",message+referenceNote,token)
            Result.success()
        }catch(e:Exception){
            if(isStopped||NexusArtworkJobs.current(c,id,generation)==null)Result.success()
            else if(signal.isCanceled||NexusResidentBudget.retryablePressure(e)){
                NexusArtworkJobs.update(c,id,generation,"queued",(e.message?:"Temporary production interruption")+
                    " · Retrying the same retained request")
                Result.retry()
            }else{NexusArtworkJobs.update(c,id,generation,"blocked",e.message?:"Artwork could not finish");Result.failure()}
        }catch(failure:LinkageError){
            NexusArtworkJobs.update(c,id,generation,"blocked","Native Artwork runtime unavailable");Result.failure()
        }finally{power?.close()}
    }
}
