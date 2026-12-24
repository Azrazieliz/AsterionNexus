package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONObject

/** The normal Cloud Library can reopen an independently authorized native
 * run or review a separately saved prepared setup. A browser grant alone
 * neither enrols new material nor starts work.
 * A previously started job may also reopen its own still-admitted capture,
 * but neither a fresh start nor another job can borrow that historical scope. */
internal object NexusLibraryNativeTraining {
    private val P=NexusCorpusProtocol
    private val resumable=setOf("paused","blocked","waiting")
    data class Job(val id:String,val generation:Long,val pin:String,val name:String,val derivative:String,val start:Boolean)
    data class Review(val requestedAccount:String,val source:NexusCorpusConsent.Scope,
                      val catalogue:NexusLibraryInventory.PreparedObservation,val job:Job,val originals:Long,
                      val retained:Boolean=false)

    enum class Missing { ACCOUNT, CATALOGUE, REVIEWABLE_GRANT, RETAINED_REVIEW }
    enum class Blocker { ORIGINAL_CONNECTION, TEACHING_APPROVAL, ORIGINAL_CATALOGUE, INDEPENDENT_REVIEW, DOCUMENT_ACCESS }
    data class SavedRun(val requested:String,val source:NexusCorpusConsent.Scope,val job:Job,val blocker:Blocker)
    /** Read-only address of work already started from this Cloud Library.
     * Retaining it is not permission to start, resume or use a candidate. */
    data class StartedRun(val requested:String,val source:NexusCorpusConsent.Scope,val id:String,
                          val pin:String,val title:String,val state:String)
    data class Preparation(val requested:String,val source:NexusCorpusConsent.Scope,val target:NexusRetainedLibraryQuery.Source){
        val label get()=when(target.state){
            "READY"->"Recover training catalogue"
            "PENDING","SCANNING"->"Continue catalogue"
            "FAILED"->"Retry catalogue"
            else->"Prepare catalogue"
        }
    }
    data class Listing(val choices:List<Review>,val missing:Missing?,val preparation:Preparation?=null,
                       val saved:List<SavedRun> = emptyList(),
                       val prepared:List<NexusLibraryPreparedTraining.Choice> = emptyList(),val preparedNeedsReview:Boolean=false,
                       val started:List<StartedRun> = emptyList()){
        init { require((choices.isEmpty()&&prepared.isEmpty()&&started.isEmpty())==(missing!=null)&&
            (preparation==null||missing !in setOf(Missing.ACCOUNT,Missing.REVIEWABLE_GRANT))&&
            (missing!=Missing.RETAINED_REVIEW||saved.isNotEmpty())&&
            choices.none{choice->saved.any{it.job.id==choice.job.id}}&&
            started.none{run->prepared.any{it.id==run.id}||choices.any{it.job.id==run.id}||saved.any{it.job.id==run.id}}) }
    }
    internal fun canPrepare(source:NexusCorpusConsent.Scope,target:NexusRetainedLibraryQuery.Source):Boolean=
        source.inherited&&source.kind=="terabox"&&source.root=="/"&&P.uuid.matches(source.account)&&
        target.collection==source.id&&target.kind==source.kind&&target.root==source.root&&
        target.connectionEpoch==source.connectionEpoch&&
        (target.state in setOf("NOT_CAPTURED","PENDING","SCANNING","FAILED")||
            target.state=="READY"&&target.inventory.isNotBlank()&&target.capture.isBlank())

    private fun preparationTarget(c:Context,source:NexusCorpusConsent.Scope):NexusRetainedLibraryQuery.Source?=
        NexusCorpusInventory.retainedQuerySources(c,NexusPartnerBridge.embeddedOwner(c),only=source.id).singleOrNull()

    private fun preparation(requested:String,source:NexusCorpusConsent.Scope,target:NexusRetainedLibraryQuery.Source?):Preparation?=
        target?.takeIf{exactSource(requested,listOf(source))==source&&canPrepare(source,it)}
            ?.let{Preparation(requested,source,it)}

    /** Owner explicitly chose to prepare this account's metadata. Do not
     * fetch original bytes, create a teaching grant or schedule an optimizer. */
    fun prepare(c:Context,shown:Preparation):String{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        fun checkSource(){
            if(Thread.currentThread().isInterrupted)throw OperationCanceledException()
            require(exactSource(shown.requested,NexusCorpusConsent.scopes(c,owner))==shown.source){
                "The reviewed TeraBox connection changed"
            }
        }
        checkSource()
        require(preparation(shown.requested,shown.source,preparationTarget(c,shown.source))==shown){"The reviewed Library inventory changed"}
        checkSource()
        val message=if(shown.target.state=="READY")
            NexusLibraryInventory.recoverTrainingCatalogue(c,shown.target)
        else NexusLibraryInventory.observeForSearch(c,shown.target,maintainCatalogue=false)
        checkSource()
        return message
    }

    fun exactSource(requested:String,available:List<NexusCorpusConsent.Scope>):NexusCorpusConsent.Scope?{
        val sources=available.filter{it.kind=="terabox"&&it.inherited&&it.root=="/"&&P.uuid.matches(it.account)}
        return if(requested.isBlank())sources.singleOrNull() else sources.singleOrNull{it.account==requested}
    }

    /** The same cloud population may supply several approved recipes.
     * Count it once; never describe overlapping snapshots as whole coverage. */
    fun populationCount(construction:JSONObject,inventory:String):Long{
        require(construction.length()>0){"No admitted cloud construction population"}
        data class Pin(val snapshot:String,val revision:String,val digest:String,val count:Long)
        val pins=construction.keys().asSequence().map{name->
            val row=construction.getJSONObject(name)
            val admission=row.getJSONObject("admission")
            require(row.getJSONObject("inventory").getString("inventoryId")==inventory&&
                row.get("complete")==true&&row.get("intelligenceExecuted")==false)
            Pin(row.getString("snapshotId"),admission.getString("revision"),admission.getString("digest"),admission.getLong("count"))
        }.toSet()
        val pin=pins.singleOrNull()
        require(pin!=null&&pin.snapshot.isNotBlank()&&pin.revision.isNotBlank()&&P.sha.matches(pin.digest)&&pin.count>0L){
            "Cloud construction banks must use a single exact verified population"
        }
        return pin.count
    }

    fun requireIndependentInventories(construction:String,development:JSONObject,sealed:JSONObject,constructionFrontiers:JSONObject?=null){
        fun rows(role:JSONObject)=role.keys().asSequence().map{role.getJSONObject(it)}.toList()
        fun ids(role:JSONObject)=rows(role).map{it.getJSONObject("inventory").getString("inventoryId")}.toSet()
        val dev=ids(development);val held=ids(sealed)
        if(dev.isNotEmpty()&&held.isNotEmpty()&&construction !in dev&&construction !in held&&dev.intersect(held).isEmpty())return
        // The native store can now retain three exact disjoint selections of
        // one frozen E01 Library source. Reusing the account alone is not
        // proof of independence: every signed role must carry the same parent
        // partition witness. The normal complete identity/derivative audit
        // still checks all actual members before any optimizer is opened.
        require(constructionFrontiers!=null&&dev==setOf(construction)&&held==setOf(construction)){
            "Independent development and sealed admissions require exact separate source populations"}
        var plan:String?=null;var parent:String?=null;var population:Long?=null;var deferred:Long?=null;var sum=0L
        var incremental:JSONObject?=null;var freshCount:Long?=null;var observedIncremental:Boolean?=null
        var selectedFolder:JSONObject?=null;var excluded:Long?=null;var observedSelection:Boolean?=null
        val snapshots=mutableSetOf<String>()
        for((role,frontiers) in listOf("construction" to checkNotNull(constructionFrontiers),"development" to development,"sealed" to sealed)){
            val selected=rows(frontiers).map{it.getJSONObject("admission")}
                .distinctBy{listOf(it.getString("snapshotId"),it.getString("digest"))}.singleOrNull()?:error("One exact E01 partition role required")
            val witness=selected.getJSONObject("artworkPartition")
            require(witness.getBoolean("complete")&&witness.getString("role")==role&&selected.getBoolean("complete")&&snapshots.add(selected.getString("snapshotId")))
            val id=witness.getString("plan");val source=witness.getString("parentDigest");val count=witness.getLong("population")
            val pending=if(witness.has("deferredCount"))P.integer(witness,"deferredCount",0,count)else 0L
            val folder=witness.optJSONObject("sourceSelection");val outside=witness.optLong("excludedCount",0)
            require(outside in 0..count&&(observedSelection==null||observedSelection==(folder!=null))&&(excluded==null||excluded==outside))
            if(folder!=null){require(selectedFolder==null||P.same(checkNotNull(selectedFolder),folder));selectedFolder=folder}
            observedSelection=folder!=null;excluded=outside
            require(P.sha.matches(id)&&P.sha.matches(source)&&count>0L&&(plan==null||plan==id)&&(parent==null||parent==source)&&
                (population==null||population==count)&&(deferred==null||deferred==pending)&&selected.getLong("count")>0)
            val previous=witness.optJSONObject("incrementalParent");val fresh=if(previous!=null)P.integer(witness,"freshConstructionCount",0,count)else null
            require(observedIncremental==null||observedIncremental==(previous!=null))
            if(previous!=null){require((incremental==null||P.same(checkNotNull(incremental),previous))&&(freshCount==null||freshCount==fresh))
                if(role=="construction")require(checkNotNull(fresh)<=selected.getLong("count"));incremental=previous;freshCount=fresh}
            observedIncremental=previous!=null
            plan=id;parent=source;population=count;deferred=pending;sum=Math.addExact(sum,selected.getLong("count"))
        }
        require(Math.addExact(Math.addExact(sum,checkNotNull(deferred)),checkNotNull(excluded))==population){"Artwork partition does not account for its exact frozen population"}
    }

    internal fun requireReviewedIdentity(review:Review,source:NexusCorpusConsent.Scope?,
        catalogue:NexusLibraryInventory.PreparedObservation?,row:JSONObject){
        require(source==review.source&&catalogue==review.catalogue){
            "The Cloud Library account or catalogue changed. Open Train again."
        }
        require(job(row)==review.job){"The reviewed native job changed. Open Train again."}
    }

    internal fun job(row:JSONObject):Job?{
        if(row.optBoolean("unreadable")||row.optString("kind") !in setOf("acquisition","creator")||
            row.optString("state") !in resumable)return null
        val mode=row.optString("mode")
        if(mode!="advance"&&mode!="start")return null
        // The worker writes this boolean before dispatching its idempotent native
        // start. A missing or malformed journal marker is not authority to start.
        if(mode=="start"&&row.opt("startAttempted") !is Boolean)return null
        val id=row.getString("id")
        val generation=row.getLong("generation")
        val grant=row.getString("grantPin")
        require(P.sha.matches(id)&&P.sha.matches(grant)&&generation>0L)
        val name=P.text(row,"targetNamespace",256)
        val derivative=P.text(row,"targetDerivative",16)
        require(derivative.matches(Regex("[EK][0-9]{2}"))&&derivative!="K07")
        val identity=JSONObject()
        // Host status reports change independently, but these exact opening,
        // queue intent and scope fields must still match after confirmation.
        for(key in listOf("id","kind","family","namespace","revision","job","workingName","workingSourcePin",
            "grantPin","grantUri","creatorGrantPin","creatorGrantUri","keyUri","creatorKeyUri","reviewerUri",
            "dependencies","materialization","targetNamespace","targetDerivative","generation","mode","state","startAttempted"))
            identity.put(key,row.opt(key)?:JSONObject.NULL)
        return Job(id,generation,P.digest(identity),name,derivative,mode=="start")
    }

    private fun cancelled(signal:CancellationSignal){
        signal.throwIfCanceled()
        if(Thread.currentThread().isInterrupted)throw OperationCanceledException()
    }

    private fun catalogue(c:Context,source:NexusCorpusConsent.Scope):NexusLibraryInventory.PreparedObservation?{
        val result=NexusLibraryInventory.preparedObservation(c,source.id)
        return result?.takeIf{it.capture!=null}
    }

    /** Historical review is stricter than ordinary latest-catalogue enrolment:
     * legacy records without the pre-start capture witness are not recoverable
     * from this shortcut. Files and native preparation still recheck every
     * admitted bank and all source/evaluation rights at dispatch. */
    internal fun recoveredObservation(source:NexusCorpusConsent.Scope,id:String,record:JSONObject,
                                     observed:NexusCorpusInventory.RetainedObservation?):NexusLibraryInventory.PreparedObservation{
        require(observed!=null&&observed.state=="READY"&&observed.id==id&&observed.key==record.optString("inventoryKey")&&
            record.optString("collection")==source.id&&record.optString("connectionEpoch")==source.connectionEpoch&&
            record.optString("reviewedInventoryId")==id)
        val cap=observed.capture
        val reviewed=record.optJSONObject("reviewedCatalogue")
        require(cap!=null&&reviewed!=null&&P.same(cap.json(),reviewed)){"The original reviewed cloud capture is unavailable"}
        return NexusLibraryInventory.PreparedObservation(id,observed.key,emptyList(),cap)
    }

    private fun retainedCatalogue(c:Context,job:Job,grant:NexusNativeAcquisition.Grant,source:NexusCorpusConsent.Scope,
                                  signal:CancellationSignal):NexusLibraryInventory.PreparedObservation?{
        if(job.start)return null
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val exact=grant.bindings.keys().asSequence().map{name->
            cancelled(signal)
            val binding=grant.bindings.getJSONObject(name)
            val record=checkNotNull(NexusNativePreparation.read(c,binding.getString("jobId")))
            require(record.optString("collection")==source.id&&record.has("reviewedCatalogue"))
            val observed=NexusCorpusInventory.findObservationByKey(c,owner,source.id,record.getString("inventoryKey"),includeCapture=true)
            recoveredObservation(source,binding.getString("inventoryId"),record,observed)
        }.toSet()
        return exact.singleOrNull()
    }

    private fun validate(c:Context,row:JSONObject,requested:String,source:NexusCorpusConsent.Scope,
                         latest:NexusLibraryInventory.PreparedObservation?,signal:CancellationSignal):Review{
        cancelled(signal)
        val job=checkNotNull(job(row)){"The selected retained training is not paused or waiting"}
        val opening=NexusNativeAcquisitionJobs.opening(c,row,signal)
        val grant=opening.grant
        require(grant.namespace==row.getString("namespace")&&grant.revision==row.getString("revision")&&
            grant.job==row.getString("job")&&grant.request.getString("namespace")==job.name&&
            grant.request.getString("derivative")==job.derivative){
            "The reviewed native job and its target no longer have the same authority"
        }
        val current=latest?.takeIf{shown->grant.bindings.length()>0&&grant.bindings.keys().asSequence().all{
            grant.bindings.getJSONObject(it).getString("inventoryId")==shown.id
        }}
        val catalogue=current?:checkNotNull(retainedCatalogue(c,job,grant,source,signal)){
            "This training's previously reviewed cloud snapshot cannot be reopened"
        }
        val count=NexusNativeAcquisition.libraryFrontiers(c,grant,source,catalogue,signal)
        cancelled(signal)
        return Review(requested,source,catalogue,job,count,current==null)
    }

    private fun latest(c:Context,source:NexusCorpusConsent.Scope,signal:CancellationSignal)=
        try{catalogue(c,source)}catch(e:OperationCanceledException){throw e}
        catch(_:Exception){cancelled(signal);null}

    /** Stable source identity is used to locate old progress, not to
     * restore its live source connection or teaching authorization. */
    internal fun sameSavedSource(source:NexusCorpusConsent.Scope,job:Job,rows:List<Pair<String,JSONObject>>):Boolean=
        !job.start&&rows.isNotEmpty()&&rows.all{(inventory,row)->
            row.optString("collection")==source.id&&row.optString("reviewedInventoryId")==inventory&&
                row.optJSONObject("reviewedCatalogue")!=null
        }

    private fun savedRun(c:Context,row:JSONObject,requested:String,source:NexusCorpusConsent.Scope,
                         signal:CancellationSignal):SavedRun?{
        cancelled(signal)
        val job=job(row)?.takeUnless{it.start}?:return null
        val grant=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
        if(grant.namespace!=row.getString("namespace")||grant.revision!=row.getString("revision")||
            grant.job!=row.getString("job")||grant.request.getString("namespace")!=job.name||
            grant.request.getString("derivative")!=job.derivative)return null
        val originals=ArrayList<Pair<String,JSONObject>>()
        for(name in grant.bindings.keys()){
            cancelled(signal)
            val binding=grant.bindings.getJSONObject(name)
            val record=NexusNativePreparation.read(c,binding.getString("jobId"))?:return null
            originals.add(binding.getString("inventoryId") to record)
        }
        if(!sameSavedSource(source,job,originals))return null
        fun issue(block:()->Unit):Boolean=try{block();false}
            catch(e:OperationCanceledException){throw e}
            catch(_:Exception){cancelled(signal);true}
        val blocker=when{
            originals.any{(_,record)->record.optString("connectionEpoch")!=source.connectionEpoch}->Blocker.ORIGINAL_CONNECTION
            issue{NexusNativeAcquisition.requireLiveGrant(grant)}->Blocker.TEACHING_APPROVAL
            issue{require(retainedCatalogue(c,job,grant,source,signal)!=null);NexusNativeAcquisition.frontiers(c,grant)}->Blocker.ORIGINAL_CATALOGUE
            issue{NexusNativeAcquisition.requireLibraryEvaluation(c,grant,originals.first().first,signal)}->Blocker.INDEPENDENT_REVIEW
            issue{NexusNativeAcquisitionJobs.opening(c,row,signal)}->Blocker.DOCUMENT_ACCESS
            else->return null
        }
        cancelled(signal)
        return SavedRun(requested,source,job,blocker)
    }

    internal fun requireSavedIdentity(shown:SavedRun,current:SavedRun?,source:NexusCorpusConsent.Scope?,row:JSONObject){
        require(current==shown&&source==shown.source&&job(row)==shown.job){
            "The exact saved training changed. Reopen Train."
        }
    }

    /** Before opening read-only progress, recheck the selected account and
     * captured job generation. Do not select another run if it changed. */
    fun requireSavedCurrent(c:Context,shown:SavedRun,signal:CancellationSignal):String{
        cancelled(signal)
        val owner=NexusPartnerBridge.embeddedOwner(c)
        require(exactSource(shown.requested,NexusCorpusConsent.scopes(c,owner))==shown.source)
        val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,shown.job.id))
        val current=savedRun(c,row,shown.requested,shown.source,signal)
        requireSavedIdentity(shown,current,exactSource(shown.requested,NexusCorpusConsent.scopes(c,owner)),
            checkNotNull(NexusNativeAcquisitionJobs.read(c,shown.job.id)))
        cancelled(signal)
        return shown.job.id
    }

    internal fun startedRun(row:JSONObject,requested:String,source:NexusCorpusConsent.Scope):StartedRun?{
        val state=row.optString("state")
        if(row.optBoolean("unreadable")||row.optString("kind")!="acquisition"||
            row.optString("mode") !in setOf("start","advance")||state !in setOf("queued","running","boundary")||
            exactSource(requested,listOf(source))!=source)return null
        val binding=row.optJSONObject("preparedLibrary")?:return null
        if(binding.keys().asSequence().toSet()!=setOf("account","capturePin")||
            binding.opt("account")!=source.account||!P.sha.matches(binding.optString("capturePin")))return null
        val id=row.getString("id")
        val family=row.getString("family")
        val derivative=row.getString("targetDerivative")
        val title=NexusInitialBaselines.profiles[derivative]?.takeUnless{derivative=="K07"}?:return null
        require(P.sha.matches(family)&&id==P.digest(family+":acquisition")&&
            P.sha.matches(row.getString("grantPin"))&&P.sha.matches(row.getString("revision"))&&row.getLong("generation")>0L)
        if(state=="boundary"){
            // A host boundary label alone cannot describe a real saved result.
            val receipt=row.optJSONObject("receipt")?:return null
            val phase=receipt.optString("phase")
            if(receipt.opt("protocol")!="asterion.native-corpus-acquisition/1"||
                receipt.opt("job")!=row.opt("job")||receipt.opt("sourceNamespace")!=row.opt("namespace")||
                receipt.opt("sourceRevision")!=row.opt("revision")||receipt.opt("targetNamespace")!=row.opt("targetNamespace")||
                receipt.opt("derivative")!=derivative||phase !in setOf("complete","cancelled","rejected")||
                receipt.opt("accepted")!=false||receipt.opt("candidateReady")!=(phase=="complete"))return null
        }
        // Progress changes within a generation must not relabel or replace the
        // selected job; a new generation or changed opening requires a fresh list.
        val identity=JSONObject()
        for(key in listOf("id","family","kind","generation","job","namespace","revision","workingName",
            "workingSourcePin","grantPin","grantUri","keyUri","dependencies","targetNamespace","targetDerivative","preparedLibrary"))
            identity.put(key,row.opt(key)?:JSONObject.NULL)
        return StartedRun(requested,source,id,P.digest(identity),title,state)
    }

    internal fun requireStartedIdentity(shown:StartedRun,current:StartedRun?,source:NexusCorpusConsent.Scope?){
        require(source==shown.source&&current!=null&&current.id==shown.id&&current.pin==shown.pin){
            "The exact saved training changed. Reopen Train."
        }
    }

    /** Focus the existing job page, not a native execution, output claim or
     * an admission of another catalogue. Actual candidate review stays there. */
    fun requireStartedCurrent(c:Context,shown:StartedRun,signal:CancellationSignal):String{
        cancelled(signal)
        val owner=NexusPartnerBridge.embeddedOwner(c)
        fun source()=exactSource(shown.requested,NexusCorpusConsent.scopes(c,owner))
        require(source()==shown.source)
        val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,shown.id))
        val current=startedRun(row,shown.requested,shown.source)
        requireStartedIdentity(shown,current,source())
        cancelled(signal)
        return shown.id
    }

    fun available(c:Context,requested:String,signal:CancellationSignal,profile:String?=null):Listing{
        require(profile==null||NexusExecutableTraining.supports(profile))
        cancelled(signal)
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val source=exactSource(requested,NexusCorpusConsent.scopes(c,owner))?:return Listing(emptyList(),Missing.ACCOUNT)
        val currentCatalogue=latest(c,source,signal)
        val choices=ArrayList<Review>()
        val broken=ArrayList<SavedRun>()
        val started=ArrayList<StartedRun>()
        for(row in NexusNativeAcquisitionJobs.displayRecords(c)){
            cancelled(signal)
            // Exclude other derivatives before opening any retained approvals.
            if(!NexusExecutableTraining.matches(profile,row.optString("targetDerivative")))continue
            try{
                val existing=startedRun(row,requested,source)
                if(existing!=null)started.add(existing)
                else if(job(row)!=null)choices.add(validate(c,row,requested,source,currentCatalogue,signal))
            }catch(e:OperationCanceledException){throw e}
             catch(_:Exception){
                 cancelled(signal)
                 try{savedRun(c,row,requested,source,signal)?.let(broken::add)}
                 catch(e:OperationCanceledException){throw e}
                 catch(_:Exception){cancelled(signal)}
             }
        }
        val prepared=currentCatalogue?.let{NexusLibraryPreparedTraining.choices(c,source,it,signal,profile)}
            ?:NexusLibraryPreparedTraining.Available()
        val listing=reviewListing(requested,source,currentCatalogue,choices,broken,prepared,started){
            preparationTarget(c,source)
        }
        require(exactSource(requested,NexusCorpusConsent.scopes(c,owner))==source&&latest(c,source,signal)==currentCatalogue){
            "Cloud Library changed. Review the current source again."
        }
        cancelled(signal)
        return listing
    }

    /** Preparing current Library metadata and inspecting a prior job are
     * independent. Neither action can retarget that job to a new capture. */
    internal fun reviewListing(requested:String,source:NexusCorpusConsent.Scope,
        currentCatalogue:NexusLibraryInventory.PreparedObservation?,choices:List<Review>,
        saved:List<SavedRun>,prepared:NexusLibraryPreparedTraining.Available,
        started:List<StartedRun> = emptyList(),target:()->NexusRetainedLibraryQuery.Source?):Listing{
        val missing=when{
            choices.isNotEmpty()||prepared.ready.isNotEmpty()||started.isNotEmpty()->null
            saved.isNotEmpty()->Missing.RETAINED_REVIEW
            currentCatalogue==null->Missing.CATALOGUE
            else->Missing.REVIEWABLE_GRANT
        }
        val preparation=if(currentCatalogue==null)preparation(requested,source,target())else null
        return Listing(choices,missing,preparation,saved,prepared.ready,prepared.needsReview,started)
    }

    fun requireCurrent(c:Context,row:JSONObject,review:Review,signal:CancellationSignal){
        cancelled(signal)
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val source=exactSource(review.requestedAccount,NexusCorpusConsent.scopes(c,owner))
        require(source==review.source){"The reviewed TeraBox connection changed"}
        // Reopening never upgrades an old job to a different catalogue. If
        // the current view changes mid-confirmation, require a fresh review.
        val current=latest(c,review.source,signal)
        val verified=validate(c,row,review.requestedAccount,review.source,current,signal)
        requireReviewedIdentity(review,source,verified.catalogue,row)
        require(verified==review){
            "The reviewed native job changed. Open Train again."
        }
        require(exactSource(review.requestedAccount,NexusCorpusConsent.scopes(c,owner))==source&&
            latest(c,review.source,signal)==current&&(!review.retained||
                NexusCorpusInventory.findObservationByKey(c,owner,review.source.id,review.catalogue.key,includeCapture=true)?.let{
                    it.state=="READY"&&it.id==review.catalogue.id&&it.capture==review.catalogue.capture
                }==true)){
                "The Cloud Library changed during review"
        }
        cancelled(signal)
    }
}
