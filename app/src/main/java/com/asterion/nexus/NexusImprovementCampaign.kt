package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A bounded continuation of the existing learning / review transactions.
 * No document paths, reference labels, evaluator keys or training examples live
 * here. The operator signs control state; it is never evidence of competence.
 * Only intake can start an acquisition. An additional opt-in can reopen an
 * already signed construction intake while charging, under its unchanged grants.
 * Creator intake can additionally preapprove one fresh job, conditional on
 * the exact monitored parent. Only the evaluator can release qualification.
 */
internal object NexusImprovementCampaign {
    internal const val MAX_TRIALS=NexusCreatorRoundLimit.LEGACY_MAX
    private val store=NexusIntegratedExecutables
    private val p=NexusCorpusProtocol
    private class Busy:IllegalStateException("An improvement action is running. Stop it or wait for the next checkpoint.")
    private class Gate{
        val busy=AtomicBoolean(false)
        val dirty=AtomicBoolean(false)
        @Volatile var display:Status?=null
    }
    private val guards=store.profiles.associateWith{Gate()}

    private fun directory(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-improvement").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun file(c:Context,profile:String):AtomicFile {
        require(profile in store.profiles)
        return AtomicFile(File(directory(c),"$profile.signed").also{require(it.canonicalFile==it)})
    }
    // Never block a learning or memory lease on another owner. Readers use
    // this same short transaction; AtomicFile is not a concurrent reader.
    private fun <T> transaction(c:Context,profile:String,operation:(AtomicFile,JSONObject?)->T):T {
        val guard=guards.getValue(profile)
        // Only a short UI read can hold this monitor. Never wait here
        // for an acquisition, comparison, or another lease holder.
        synchronized(guard){if(!guard.busy.compareAndSet(false,true))throw Busy()}
        try{
            val f=file(c,profile)
            val lock=File(directory(c),"$profile.lock")
            require(lock.canonicalFile==lock)
            return RandomAccessFile(lock,"rw").use{channel->
                (channel.channel.tryLock()?:throw Busy()).use{
                    val state=NexusPhoneReview.load(f)
                    if(state!=null){
                        NexusCampaignTiming.orchestrationWindow(state)
                        require(state.getString("profile")==profile&&p.uuid.matches(state.getString("id")))
                    }
                    guard.display=snapshot(state)
                    operation(f,state)
                }
            }
        }finally{
            val update=guard.dirty.getAndSet(false)
            guard.busy.set(false)
            if(update)NexusPhoneBudget.changed(profile)
        }
    }
    private fun save(f:AtomicFile,s:JSONObject,phase:String,message:String):String{
        s.put("phase",phase).put("message",message.take(500))
        NexusPhoneReview.save(f,s)
        require(p.same(s,checkNotNull(NexusPhoneReview.load(f)))){"Campaign checkpoint was not saved"}
        val guard=guards.getValue(s.getString("profile"))
        guard.display=snapshot(s)
        guard.dirty.set(true)
        return s.getString("message")
    }
    private fun live(s:JSONObject){
        require(System.currentTimeMillis() in NexusCampaignTiming.orchestrationWindow(s)){
            "This campaign expired. Close it before approving another one."
        }
    }
    private fun current(s:JSONObject?)=s?.takeUnless{it.getString("phase") in setOf("closed","finished")}
    private fun source(c:Context,profile:String):JSONObject {
        val active=checkNotNull(store.editions(c,profile).firstOrNull()){"Learn an operational baseline first."}
        val journal=checkNotNull(store.operationalJournal(c,profile)){"Recover the private learning origin first."}
        require(!journal.optBoolean("weightsOnly")&&journal.getBoolean("complete"))
        val pin=store.retainedBinding(c,profile,active.sha)
        val basis=JSONObject().put("identity",store.identity(c,profile)).put("namespace",pin.namespace)
            .put("baseline",pin.sha).put("revision",pin.revision)
            .put("parent",journal.getString("checkpointSha256")).put("request",journal.getString("requestSha256"))
            .put("trust",p.digest(store.retained(c,pin).admission.trust))
            .put("focus",store.focus(c,profile)?:"").put("expansion",store.expansion(c,profile)?.let{p.digest(it)}?:"")
            .put("intervention",store.retryBasis(c,profile)?.let{p.digest(it)}?:"")
        if(profile=="E07"){
            basis.put("window",store.writingExtent(c))
            val extent=store.writingWindow(c)
            if(extent !in NexusWritingWindows.choices)basis.put("windowDimensions",org.json.JSONArray().put(extent.first).put(extent.second))
        }
        else if(NexusJointActivation.direct(profile,journal))basis.put("interpreter","")
        else basis.put("interpreter",checkNotNull(store.operationalJournal(c,"E07")){
            "Recover this historical edition’s embedded Writing interpreter first."
        }.getString("checkpointSha256"))
        return basis
    }
    private fun suite(c:Context,profile:String):String {
        val spec=if(profile in setOf("E01","E02"))store.imageReview(c,profile)else store.probeReview(c,profile)
        return spec?.takeIf{it.optBoolean("automatic")}?.let{p.digest(it)}?:""
    }
    private fun origin(c:Context,s:JSONObject){
        val profile=s.getString("profile")
        NexusCreatorSuccession.requireParent(c,s)
        require(p.same(source(c,profile),s.getJSONObject("origin"))){
            "The baseline, intervention, request window or interpreter changed. The campaign was not transferred."
        }
    }

    internal enum class BackgroundStop(val explanation:String,val suspendBackground:Boolean){
        MEMORY("Waiting for more free memory. The same checkpoint will be retried while charging.",false),
        HEAT("Waiting for the phone to cool. The last signed checkpoint was kept.",false),
        POWER("Waiting for charging power. The last signed checkpoint was kept.",false),
        UNAVAILABLE("The native runtime could not open. Background continuation is paused; your signed work was retained.",true),
        REVIEW("Background continuation paused at a signed boundary. Open the campaign and continue from signed records to see what it needs.",true)
    }
    internal fun backgroundStop(cause:Throwable):BackgroundStop?{
        var cursor:Throwable?=cause
        repeat(12){
            val item=cursor?:return BackgroundStop.REVIEW
            if(item is Busy)return null
            when(NexusResidentBudget.refusal(item)){
                NexusResidentBudget.Refusal.MEMORY->return BackgroundStop.MEMORY
                NexusResidentBudget.Refusal.HEAT->return BackgroundStop.HEAT
                NexusResidentBudget.Refusal.POWER->return BackgroundStop.POWER
                NexusResidentBudget.Refusal.CANCELLED,NexusResidentBudget.Refusal.BUSY->return null
                NexusResidentBudget.Refusal.UNAVAILABLE->return BackgroundStop.UNAVAILABLE
                NexusResidentBudget.Refusal.REVIEW->return BackgroundStop.REVIEW
                null->Unit
            }
            cursor=item.cause
        }
        return BackgroundStop.REVIEW
    }
    /** Presentation only. Do not let a failed verifier, expired job or
     * retired worker locator alter the frozen authority of another run. */
    fun backgroundStatus(c:Context,profile:String,id:String,reason:BackgroundStop?):Boolean=
        transaction(c,profile){f,row->
            val s=current(row)?:return@transaction false
            if(s.getString("id")!=id||!s.optBoolean("background"))return@transaction false
            val previous=s.optString("backgroundStop")
            val next=reason?.name.orEmpty()
            val keep=reason?.suspendBackground!=true
            if(previous!=next||!keep){
                if(reason==null)s.remove("backgroundStop")else s.put("backgroundStop",next)
                if(!keep)s.put("background",false)
                save(f,s,s.getString("phase"),s.getString("message"))
            }
            keep
        }

    data class Status(val id:String,val active:Boolean,val phase:String,val message:String,val background:Boolean,val backgroundNote:String?)
    private fun snapshot(s:JSONObject?)=s?.let{row->
        val active=current(row)!=null
        val reason=BackgroundStop.entries.firstOrNull{it.name==row.optString("backgroundStop")}
        Status(row.getString("id"),active,row.getString("phase"),row.getString("message"),row.optBoolean("background"),
            if(active)reason?.explanation else null)
    }
    fun status(c:Context,profile:String):Status?{
        val guard=guards.getValue(profile)
        return synchronized(guard){
            // A reactive screen refresh must not fail the next learning
            // checkpoint. Cached status is never consulted for authority.
            if(guard.busy.get())guard.display else transaction(c,profile){_,s->snapshot(s)}
        }
    }
    fun begin(c:Context,profile:String,follow:Boolean,settings:JSONObject,signal:CancellationSignal,
              background:Boolean=false,preparationLimit:Long?=null,maximumTrials:Int?=if(follow)2 else 1,
              continueRetained:Boolean=false,measurements:NexusCampaignReceipt.Grant,advanceCreator:Boolean=false):String {
        require(!advanceCreator||profile=="E09"&&follow)
        require(measurements==NexusCampaignReceipt.offer(c)){"The phone's recovery allowance changed. Reopen this campaign."}
        require(!continueRetained||background&&profile in NexusRetainedTrainingIntake.supported)
        if(maximumTrials==null)require(advanceCreator&&profile=="E09"&&follow)
        else require(if(follow)maximumTrials in 2..MAX_TRIALS else maximumTrials==1)
        preparationLimit?.let{NexusCreatorSpans.range(it)}
        var nextId=""
        val result=store.learningLease(c,profile){
            transaction(c,profile){file,old->
                require(current(old)==null){"Close the active campaign first."}
                require(store.candidates(c,profile).isEmpty()){"Review the pending trial first."}
                val baseline=checkNotNull(store.current(c,profile,signal)){"Learn an operational baseline first."}
                require(NexusLearningDiagnosis.sourceAvailable(c,profile)){"Recover the private learning journal first."}
                NexusLearningDiagnosis.requireSelection(c,profile,signal)
                val origin=source(c,profile)
                require(origin.getString("baseline")==baseline.binding.sha&&
                    store.acquisition(c,profile)?.optString("checkpointSha256")==origin.getString("parent"))
                val state=NexusCampaignTiming.newState(System.currentTimeMillis())
                    .put("profile",profile).put("id",UUID.randomUUID().toString())
                    .put("origin",origin).put("settings",p.copy(settings))
                    .put("background",background)
                measurements.bind(state)
                if(advanceCreator)state.put(NexusCreatorSuccession.FIELD,NexusCreatorSuccession.POLICY)
                NexusCreatorRoundLimit.bindNew(state,follow,maximumTrials,advanceCreator)
                if(continueRetained)state.put("continueRetained",true)
                if(preparationLimit!=null)state.put("preparationPeakBytes",preparationLimit)
                nextId=state.getString("id")
                signal.throwIfCanceled()
                save(file,state,"ready","Baseline "+baseline.binding.revision.take(12)+
                    " pinned. Freeze any workload cases, then approve fresh teaching originals.")
            }
        }
        if(background)NexusImprovementWorker.schedule(c,profile,nextId)
        return result
    }
    private fun <T> joinBoundary(signal:CancellationSignal,action:()->T):T{
        val deadline=android.os.SystemClock.elapsedRealtime()+5000L
        while(true){
            signal.throwIfCanceled()
            try{return action()}
            catch(e:IllegalStateException){
                if(e !is Busy&&e.message!="This intelligence is already learning")throw e
                if(android.os.SystemClock.elapsedRealtime()>=deadline)throw e
                Thread.sleep(75)
            }
        }
    }
    fun close(c:Context,profile:String,id:String,signal:CancellationSignal):String {
        NexusImprovementWorker.stopAndAwait(c,id)
        return joinBoundary(signal){
            store.learningLease(c,profile){
                transaction(c,profile){file,row->
                    val s=checkNotNull(current(row))
                    require(s.getString("id")==id)
                    signal.throwIfCanceled()
                    val retired=s.optString("job").takeIf{it.isNotEmpty()&&s.has("visualLocator")}
                    NexusCreatorAdvance.releaseWorkload(c,s,signal)
                    val future=withdraw(s)
                    val status=save(file,s,"closed","Campaign closed. Signed checkpoints, trials and existing routes were kept.")
                    NexusCreatorAdvance.retire(file,future)
                    if(retired!=null)opening(c,retired).delete()
                    status
                }
            }
        }
    }

    fun setBackground(c:Context,profile:String,id:String,allowed:Boolean,signal:CancellationSignal):String {
        // Work cancellation signals the active native slice; only after it
        // relinquishes the campaign lease can a signed opt-out take effect.
        if(!allowed)NexusImprovementWorker.stopAndAwait(c,id)
        val updated=joinBoundary(signal){
            transaction(c,profile){file,row->
                val s=checkNotNull(current(row))
                require(s.getString("id")==id)
                if(allowed)live(s)
                signal.throwIfCanceled()
                s.remove("backgroundStop")
                save(file,s.put("background",allowed),s.getString("phase"),s.getString("message"))
            }
        }
        if(allowed)NexusImprovementWorker.schedule(c,profile,id)
        return updated
    }

    /** A stale worker locator never authorizes another campaign. Use the
     * signed state, not the UI's cached snapshot, for boot re-enrollment. */
    fun backgroundId(c:Context,profile:String):String?=transaction(c,profile){_,row->
        val s=current(row)?:return@transaction null
        if(!s.optBoolean("background"))return@transaction null
        s.getString("id").takeIf{System.currentTimeMillis() in NexusCampaignTiming.orchestrationWindow(s)}
    }
    fun ownsBackground(c:Context,profile:String,id:String):Boolean=backgroundId(c,profile)==id

    internal fun trialsRemaining(row:JSONObject)=NexusCreatorRoundLimit.remaining(row)

    /** No display cache, claim or withdrawal: a busy or active campaign
     * must not turn a foreground-only personal lesson into a campaign. */
    internal fun personalCreatorAvailable(c:Context)=try {
        transaction(c,"E09"){_,row->current(row)==null}
    } catch (_:Busy) {
        throw NexusCreatorLessonSet.Problem("Creator is saving another operation. Check again when it finishes.")
    }

    internal fun admitPersonalCreator(c:Context,record:NexusCreatorPersonalVault.Record,
                                      request:JSONObject,signal:CancellationSignal,expected:NexusCreatorAdvance.Private) {
        transaction(c,"E09"){_,row->
            signal.throwIfCanceled()
            if(current(row)!=null)throw NexusCreatorLessonSet.Problem(
                "A Creator campaign is active. Finish it before running a personal motion lesson.")
            NexusCreatorAdvance.confirm(expected,creatorPurpose(c,row))
            val auth=request.getJSONObject("authority")
            val roots=auth.getJSONArray("originals")
            val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            require(request.get("profile")=="E09" && request.get("job")==record.job &&
                source.get("approvalBinding")==record.binding && auth.get("partition")=="construction" &&
                auth.get("learningAllowed")==true && auth.get("sealedTruth")==false &&
                List(roots.length()){roots.getString(it)}==record.roots.sorted() &&
                NexusCreatorSpans.approvedMaximum(request)==record.recipe.maximum)
            require(store.creatorPersonalOrigin(c)==record.recipe.origin)
            NexusCreatorPersonalPermit.requireOwner(c,record)
            signal.throwIfCanceled()
        }
    }

    private fun creatorPurpose(c:Context,row:JSONObject?):NexusCreatorAdvance.Purpose {
        val active=current(row)
        if(active!=null)try { live(active) } catch(_:IllegalArgumentException){
            throw NexusCreatorLessonSet.Problem("The Creator campaign expired. Close it before choosing new lessons.")
        }
        return NexusCreatorAdvance.purpose(row,if(active==null)"" else suite(c,"E09"))
    }

    /** A signed idle read is distinct from a busy/error result. Do not
     * use cached status to infer that ordinary learning is allowed. */
    fun creatorOffer(c:Context):NexusCreatorAdvance.Purpose {
        val guard=guards.getValue("E09")
        val row=try {
            synchronized(guard){
                if(guard.busy.get())throw Busy()
                transaction(c,"E09"){_,state->state}
            }
        }catch(_:Busy){
            throw NexusCreatorLessonSet.Problem("Creator is saving another operation. Check again after it finishes.")
        }
        return creatorPurpose(c,row)
    }

    internal fun checkCreatorPurpose(c:Context,expected:NexusCreatorAdvance.Purpose,pin:NexusCreatorIntake.Pin?=null) {
        NexusCreatorAdvance.confirm(expected,creatorOffer(c),pin)
    }

    /** The independent trial is untouched: save the successor's signed
     * source pointer and case set first, then commit its digest in this
     * campaign. An orphaned file alone never authorizes learning. */
    fun approveCreator(c:Context,offer:NexusCreatorAdvance.Offer,intake:NexusCreatorForeground.Review,
                       cases:List<NexusCreatorAdvance.Case>,signal:CancellationSignal):String=
        store.learningLease(c,"E09"){
            NexusPhoneBudget.exclusive(c,signal){
                transaction(c,"E09"){file,row->
                    val s=checkNotNull(current(row))
                    live(s);origin(c,s)
                    NexusCreatorAdvance.confirm(offer,creatorPurpose(c,row))
                    val voucher=NexusCreatorAdvance.prepare(c,s,offer,intake,cases,signal)
                    try {
                        signal.throwIfCanceled()
                        live(s)
                        NexusCreatorAdvance.confirm(offer,creatorPurpose(c,row))
                        save(file,s.put(NexusCreatorAdvance.PENDING,voucher),"review",
                            "One fresh Creator job is approved only if this exact trial passes independent review, activation and matched monitoring. End this campaign to withdraw it.")
                    } catch(failure:Throwable){
                        // A failed readback need not mean the atomic write
                        // failed. Retire only a positively unreferenced grant.
                        runCatching {
                            val saved=checkNotNull(NexusPhoneReview.load(file))
                            if(!saved.has(NexusCreatorAdvance.PENDING))NexusCreatorAdvance.retire(file,voucher)
                        }
                        throw failure
                    }
                }
            }
        }

    private fun charge(c:Context){
        if(c.getSystemService(android.os.BatteryManager::class.java)?.isCharging!=true)
            throw NexusPhoneBudget.NotReady(NexusPhoneBudget.Readiness.POWER)
    }

    internal fun checkCreatorStart(c:Context,source:NexusCreatorForeground,voucher:JSONObject,signal:CancellationSignal){
        signal.throwIfCanceled()
        charge(c)
        transaction(c,"E09"){_,row->
            val s=checkNotNull(current(row))
            live(s);origin(c,s)
            NexusCreatorAdvance.requireSuccessor(s,voucher)
            require(p.same(s.getJSONObject(NexusCreatorAdvance.START),voucher)&&
                p.digest(source.continuation())==voucher.getString("locator")&&
                suite(c,"E09")==voucher.getString("comparison"))
        }
        signal.throwIfCanceled()
    }

    /** Called under the original learning lease, after explicit source approval
     * and before signing. An old journal cannot take a new campaign's grant. */
    fun claim(c:Context,q:JSONObject,signed:JSONObject?,signal:CancellationSignal,creatorStart:JSONObject?=null,
              creator:NexusCreatorForeground?=null,backgroundCampaign:String?=null,localCreator:NexusLocalCreatorGenesis?=null):JSONObject?{
        val profile=q.getString("profile")
        return transaction(c,profile){f,row->
            signal.throwIfCanceled()
            if(localCreator!=null){
                require(profile=="E09"&&creator==null&&creatorStart==null&&backgroundCampaign==null&&
                    localCreator.job==q.getString("job")&&current(row)==null){"Finish the active Creator campaign before new local learning."}
                localCreator.recheck(c,signal)
                return@transaction null
            }
            if(profile=="E09"){
                val intake=checkNotNull(creator)
                require(intake.personal==null && intake.job==q.getString("job"))
                val purpose=intake.purpose
                if(purpose!=null){
                    require(creatorStart==null && backgroundCampaign==null && purpose !is NexusCreatorAdvance.Offer)
                    // This must precede the idle early return: withdrawing a
                    // campaign cannot reclassify the reviewed job as private.
                    NexusCreatorAdvance.confirm(purpose,creatorPurpose(c,row))
                }else{
                    val active=checkNotNull(current(row))
                    require((creatorStart!=null) != (backgroundCampaign!=null))
                    if(backgroundCampaign!=null)require(active.getString("id")==backgroundCampaign &&
                        active.get("background")==true && active.getString("phase")=="learning")
                }
            }else require(creator==null && creatorStart==null)
            val s=current(row)?:return@transaction null
            live(s)
            val job=q.getString("job")
            val auth=q.getJSONObject("authority")
            val approval=q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                .getString("approvalBinding")
            val maximum=NexusCreatorSpans.approvedMaximum(q)
            require(s.has(NexusCreatorAdvance.START)==(creatorStart!=null)){"Resume or withdraw the approved Creator follow-up first."}
            if(creatorStart!=null){
                NexusCreatorAdvance.requireSuccessor(s,creatorStart)
                require(p.same(s.getJSONObject(NexusCreatorAdvance.START),creatorStart)&&
                    job==creatorStart.getString("job")&&approval==creatorStart.getString("binding")&&
                    maximum==creatorStart.getLong("maximum")&&suite(c,profile)==creatorStart.getString("comparison"))
            }
            origin(c,s)
            val originals=auth.getJSONArray("originals")
            if(s.getString("phase")=="ready"){
                require(signed==null){"This campaign requires a new job, not an earlier approved journal."}
                require(auth.get("learningAllowed")==true&&auth.get("sealedTruth")==false&&
                    auth.getString("partition")=="construction"&&p.uuid.matches(job)&&p.sha.matches(approval))
                val excluded=mutableSetOf<String>()
                fun exclude(a:org.json.JSONArray){for(i in 0 until a.length())excluded.add(a.getString(i))}
                exclude(NexusCreatorTraining.architectureSource(c,profile).getJSONObject("authority").getJSONArray("originals"))
                store.operationalJournal(c,profile)?.optJSONArray("acquiredRoots")?.let(::exclude)
                s.optJSONArray("used")?.let(::exclude)
                store.interventionSelection(c,profile)?.let{basis->
                    val trial=store.retainedBinding(c,profile,basis.getString("trial"))
                    val journal=store.evidence(c,trial).getJSONObject("journal")
                    exclude(NexusCreatorTraining.campaignOriginals(c,profile,journal))
                }
                require(originals.length()>0&&(0 until originals.length()).none{originals.getString(it) in excluded}){
                    "Use fresh teaching originals outside the earlier experiment."
                }
                if(creator!=null)NexusCreatorAdvance.protectClaim(s,creator.approval,excluded)
                // One-use matrix, optimizer and larger-work grants cannot spill
                // into a second acquisition, even inside one campaign.
                val comparison=suite(c,profile)
                (creator?.purpose as? NexusCreatorAdvance.Trial)?.let{require(it.comparison==comparison)}
                if(s.has(NexusCreatorSuccession.FIELD)){
                    val work=store.probeReview(c,profile)
                    require(work!=null&&work.optBoolean("activate")&&work.has(NexusCreatorReview.FIELD)&&
                        work.getString("baseline")==s.getJSONObject("origin").getString("baseline")&&p.digest(work)==comparison){
                        "Freeze a fresh Creator workload with activation and the exact Illustration controls before learning."
                    }
                }
                val planned=s.optJSONArray("previousTrials")
                if(comparison.isNotEmpty()&&planned!=null)require((0 until planned.length()).none{
                    planned.getJSONObject(it).optString("comparison")==comparison
                }){"Freeze a new prospective workload for this follow-up. An earlier comparison cannot certify another intervention."}
                if(s.getInt("round")>1&&creatorStart==null)s.put("settings",NexusLearningExperiment.campaignSettings(profile))
                s.put("job",job).put("approval",approval).put("storage",maximum).put("originals",originals)
                    .put("comparison",comparison)
                signal.throwIfCanceled()
                save(f,s,"claimed","Approved originals pinned. Reopen this same job after an interruption.")
            }else{
                require(s.getString("phase") in setOf("claimed","learning")&&s.getString("job")==job&&
                    s.getString("approval")==approval&&s.getLong("storage")==maximum&&
                    p.canonical(s.getJSONArray("originals"))==p.canonical(originals)&&suite(c,profile)==s.getString("comparison")){
                    "Resume the exact campaign job and its frozen comparison, or close the campaign."
                }
            }
            s.getJSONObject("settings")
        }
    }

    /** Immediately before the first numerical step. Both the parent and
     * comparison have now been independently witnessed by the training journal.
     * The grant permits only the remaining, fixed curriculum in the foreground. */
    fun authorize(c:Context,q:JSONObject,sha:String,parent:String?,comparison:String,signal:CancellationSignal):LongRange=
        transaction(c,q.getString("profile")){f,row->
            val s=checkNotNull(current(row))
            live(s);origin(c,s)
            val profile=q.getString("profile")
            val origin=s.getJSONObject("origin")
            val auth=q.getJSONObject("authority")
            val settings=s.getJSONObject("settings")
            for(key in listOf("optimizerInvestigation","maximumSliceWork",NexusMatrixDeviceCheck.FIELD,NexusTrainingAcceleration.FIELD))require(auth.opt(key)==settings.opt(key))
            require(s.getString("phase") in setOf("claimed","learning")&&s.getString("job")==q.getString("job")&&
                s.getString("approval")==q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").getString("approvalBinding")&&
                auth.optString("refinementFocus")==origin.getString("focus")&&s.getLong("storage")==NexusCreatorSpans.maximum(q)&&
                parent==origin.getString("parent")&&comparison==s.getString("comparison")&&comparison==suite(c,profile)&&
                p.sha.matches(sha)&&(!s.has("request")||s.getString("request")==sha)){
                "The signed learning request or its predecessor does not match the campaign."
            }
            signal.throwIfCanceled()
            s.optJSONObject(NexusCreatorAdvance.START)?.let{require(it.getString("request")==sha)}
            if(!s.has("request"))save(f,s.put("request",sha),"learning",
                "Learning under the approved limits. Resume with the same files or continue the retained checkpoint.")
            // The caller still checks its signed intake and time-bounded
            // construction permit before reading, dispatching and committing
            // each slice. This window only describes the campaign scheduler.
            NexusCampaignTiming.orchestrationWindow(s)
        }

    private fun opening(c:Context,job:String):AtomicFile{
        require(p.uuid.matches(job))
        return AtomicFile(File(directory(c),"visual-"+job+".signed").also{require(it.canonicalFile==it)})
    }
    /** Held by the learning owner only after the exact sample request,
     * its separate construction permit and campaign authorization are signed. */
    private fun mayReopen(state:JSONObject,profile:String):Boolean=
        profile in NexusRetainedTrainingIntake.supported&&(state.optBoolean("continueRetained")||
            (profile in setOf("E01","E02")&&state.optBoolean("continueVisual")))

    internal fun retainTrainingSource(c:Context,source:NexusForegroundIntake,request:String,signal:CancellationSignal)=
        retainTrainingSource(c,source.continuation(),request,signal)

    internal fun retainTrainingSource(c:Context,source:JSONObject,request:String,signal:CancellationSignal){
        val profile=source.getString("profile")
        val job=source.getString("job")
        transaction(c,profile){file,row->
            val s=current(row)?:return@transaction
            if(!mayReopen(s,profile))return@transaction
            live(s)
            require(s.getString("phase")=="learning"&&s.getString("job")==job&&
                s.getString("approval")==source.getString("binding")&&s.getString("request")==request&&
                s.getLong("storage")==source.getLong("maximum"))
            val pinned=p.copy(source).put("campaign",s.getString("id")).put("request",request)
            val digest=p.digest(pinned)
            val locator=opening(c,job)
            signal.throwIfCanceled()
            val old=NexusPhoneReview.load(locator)
            if(old==null)NexusPhoneReview.save(locator,pinned)else require(p.same(old,pinned))
            require(p.same(checkNotNull(NexusPhoneReview.load(locator)),pinned))
            if(!s.has("visualLocator")){
                val future=s.optJSONObject(NexusCreatorAdvance.START)
                if(future!=null){
                    charge(c)
                    NexusCreatorAdvance.requireSuccessor(s,future)
                    require(p.digest(source)==future.getString("locator"))
                    s.remove(NexusCreatorAdvance.START)
                    s.put("advancedBy",future.getString("grant"))
                }
                signal.throwIfCanceled()
                save(file,s.put("visualLocator",digest),"learning",
                    "The approved construction job can resume one signed slice at a time while charging.")
                NexusCreatorAdvance.retire(file,future)
            }else require(s.getString("visualLocator")==digest)
        }
    }

    internal fun matchesRetainedRun(state:JSONObject,id:String,profile:String,job:String,request:String,
                                  binding:String,storage:Long,digest:String):Boolean=
        mayReopen(state,profile)&&state.optString("profile")==profile&&state.optString("id")==id&&
        state.optString("phase")=="learning"&&state.optBoolean("background")&&
        state.optString("job")==job&&state.optString("request")==request&&state.optString("approval")==binding&&
        state.optLong("storage")==storage&&state.optString("visualLocator")==digest

    internal fun checkTrainingWorker(c:Context,source:NexusForegroundIntake,id:String,request:String,signal:CancellationSignal)=
        checkTrainingWorker(c,source.continuation(),id,request,signal)

    internal fun checkTrainingWorker(c:Context,source:JSONObject,id:String,request:String,signal:CancellationSignal){
        signal.throwIfCanceled()
        if(c.getSystemService(android.os.BatteryManager::class.java)?.isCharging!=true)
            throw NexusPhoneBudget.NotReady(NexusPhoneBudget.Readiness.POWER)
        val profile=source.getString("profile")
        transaction(c,profile){_,row->
            val s=checkNotNull(current(row))
            live(s)
            val locator=p.digest(p.copy(source).put("campaign",id).put("request",request))
            require(matchesRetainedRun(s,id,profile,source.getString("job"),request,source.getString("binding"),
                source.getLong("maximum"),locator)){
                "Charging learning permission changed. The last committed checkpoint was kept."
            }
        }
        signal.throwIfCanceled()
    }

    private fun reopenTraining(c:Context,profile:String,id:String,s:JSONObject,signal:CancellationSignal):JSONObject{
        require(mayReopen(s,profile)&&s.optBoolean("background"))
        val pinned=checkNotNull(NexusPhoneReview.load(opening(c,s.getString("job"))))
        require(p.digest(pinned)==s.getString("visualLocator")&&pinned.getString("campaign")==id&&
            pinned.getString("request")==s.getString("request")&&pinned.getString("profile")==profile&&
            pinned.getString("job")==s.getString("job")&&pinned.getString("binding")==s.getString("approval"))
        pinned.remove("campaign");pinned.remove("request")
        checkTrainingWorker(c,pinned,id,s.getString("request"),signal)
        return pinned
    }

    /** The real completed native slice, not a worker timer, updates the
     * visible campaign. This monotonic record is not an activation witness. */
    internal fun checkpointProgress(c:Context,profile:String,learned:JSONObject,signal:CancellationSignal){
        transaction(c,profile){file,row->
            val state=current(row)?:return@transaction
            if(state.getString("phase")!="learning"||state.optString("job")!=learned.optString("job"))return@transaction
            require(state.getString("request")==learned.getString("requestSha256")&&
                state.getString("approval")==learned.getString("approvalBinding")&&
                state.getLong("storage")==learned.getLong("maximumStorageBytes")&&
                state.getString("comparison")==learned.getString("comparison")&&
                state.getJSONObject("origin").getString("parent")==learned.getString("parentCheckpoint"))
            val steps=learned.getInt("steps");val done=learned.getInt("step")
            val digest=learned.getString("checkpointSha256")
            require(done in 1..steps&&p.sha.matches(digest)&&learned.getBoolean("complete")== (done==steps))
            state.optJSONObject("lastSlice")?.let{prior->
                require(prior.getInt("steps")==steps&&done>=prior.getInt("step"))
                if(done==prior.getInt("step")){
                    require(digest==prior.getString("checkpoint"))
                    return@transaction
                }
            }
            signal.throwIfCanceled()
            state.put("lastSlice",JSONObject().put("step",done).put("steps",steps).put("checkpoint",digest))
            save(file,state,"learning",if(done==steps)"All $steps learning steps are signed. Preparing the exact checkpoint for review."
                else "Signed learning progress: $done of $steps. Resume the same approved originals.")
        }
    }

    private fun matches(s:JSONObject,learned:JSONObject)=s.has("request")&&
        s.getString("job")==learned.optString("job")&&s.getString("profile")==learned.optString("profile")&&
        s.getString("request")==learned.optString("requestSha256")&&s.getString("approval")==learned.optString("approvalBinding")&&
        s.getLong("storage")==learned.optLong("maximumStorageBytes")&&s.getString("comparison")==learned.optString("comparison")&&
        s.getJSONObject("origin").getString("parent")==learned.optString("parentCheckpoint")&&learned.optBoolean("complete")

    /** Automatic preparation must honor the same signed limit from every
     * entry point, including completed acquisition and opening the workspace. */
    fun preparation(c:Context,profile:String,learned:JSONObject,signal:CancellationSignal,
                    allowCampaignBudget:Boolean):NexusEditionEstimate.Suggestion?{
        val grant=transaction(c,profile){_,row->
            val s=current(row)?:return@transaction null
            if(!matches(s,learned)||!s.has("preparationPeakBytes"))return@transaction null
            live(s);origin(c,s)
            NexusCreatorSpans.range(s.getLong("preparationPeakBytes")) to
                s.getJSONObject("origin").optString("interpreter").takeIf{it.isNotEmpty()}
        }?:return null
        require(allowCampaignBudget){"Campaign preparation is waiting for its authorized foreground or charging worker."}
        val measured=NexusEditionEstimate.inspect(c,profile,learned.getString("checkpointSha256"),signal)
        require(measured.limits.peak<=grant.first){
            "The signed checkpoint needs more space than this campaign approved. Review edition preparation limits."
        }
        require(measured.basis.resolver==grant.second){
            "The pinned Writing interpreter changed. No estimate or approval was transferred."
        }
        return measured
    }

    // Campaigns compare just once under the verified release outcome, rather
    // than spending the same development budget before and after qualification.
    fun defersComparison(c:Context,profile:String,learned:JSONObject):Boolean=transaction(c,profile){f,row->
        val s=current(row)?:return@transaction false
        if(!matches(s,learned))return@transaction false
        val candidate=store.candidates(c,profile).single().binding
        trial(c,s,candidate)
        require(s.getString("checkpoint")==learned.getString("checkpointSha256"))
        if(s.getString("phase")=="learning"){
            save(f,s,"review","Trial "+candidate.revision.take(12)+" retained. Approve an independent review in Results.")
        }
        true
    }

    private fun withdraw(s:JSONObject):JSONObject? {
        require(!s.has(NexusCreatorAdvance.PENDING)||!s.has(NexusCreatorAdvance.START))
        return (s.remove(NexusCreatorAdvance.PENDING)?:s.remove(NexusCreatorAdvance.START)) as? JSONObject
    }
    private fun complete(f:AtomicFile,s:JSONObject,text:String):String{
        val future=withdraw(s)
        val message=save(f,s,"finished",text)
        NexusCreatorAdvance.retire(f,future)
        return message
    }
    private fun trial(c:Context,s:JSONObject,pin:NexusPrivateReviewSource.Binding){
        val row=store.evidence(c,pin)
        val journal=row.getJSONObject("journal")
        val owner=s.getJSONObject("origin")
        require(pin.kind=="integrated"&&pin.namespace==owner.getString("namespace")&&pin.profile==s.getString("profile")&&
            row.getString("baselineSha256")==owner.getString("baseline")&&matches(s,journal)&&
            (!s.has("trial")||pin.sha==s.getString("trial"))&&
            (!s.has("checkpoint")||journal.getString("checkpointSha256")==s.getString("checkpoint"))){
            "The reviewed trial is not the signed campaign successor."
        }
        if(pin.profile=="E07")require(!journal.has("resolverCheckpoint"))
        else if(owner.getString("interpreter").isEmpty())require(NexusJointActivation.direct(pin.profile,journal))
        else require(journal.getString("resolverCheckpoint")==owner.getString("interpreter"))
        s.put("trial",pin.sha).put("checkpoint",journal.getString("checkpointSha256"))
    }

    /** One successor per independently supported comparison, within the
     * signed round allowance. The identity transaction already
     * archives the old trial and fixes the expansion/focus together. A crash
     * between that write and ours must not select the same experiment twice. */
    private fun select(c:Context,f:AtomicFile,s:JSONObject,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):String{
        val profile=pin.profile
        require(trialsRemaining(s)>0)
        val expected=s.getString("diagnosis")
        val action=s.getString("action")
        fun applied():Boolean{
            val basis=store.interventionSelection(c,profile)?:return false
            return basis.getString("trial")==pin.sha&&basis.getString("action")==action&&
                basis.getString("diagnosisDigest")==expected&&basis.getString("baseline")==s.getJSONObject("origin").getString("baseline")
        }
        if(!applied()){
            origin(c,s)
            NexusPhoneBudget.ready(c,signal)
            NexusLearningDiagnosis.select(c,pin,action,signal,expected)
        }
        require(applied())
        val old=s.getJSONObject("origin")
        val next=source(c,profile)
        for(field in listOf("baseline","parent","identity","namespace","request","trust","interpreter"))
            require(next.opt(field)==old.opt(field))
        val prior=JSONObject()
        for(field in listOf("job","request","checkpoint","comparison","approval","trial","diagnosis","action")){
            prior.put(field,s.get(field))
            s.remove(field)
        }
        val history=s.optJSONArray("previousTrials")?:org.json.JSONArray().apply{s.optJSONObject("prior")?.let{put(it)}}
        require(history.length()==s.getInt("round")-1)
        history.put(prior)
        val occupied=linkedSetOf<String>()
        for(source in listOfNotNull(s.optJSONArray("used"),s.getJSONArray("originals"))){
            for(i in 0 until source.length())occupied.add(source.getString(i))
        }
        val nextRound=s.getInt("round")+1
        s.put("prior",prior).put("previousTrials",history).put("used",org.json.JSONArray(occupied.toList()))
            .put("origin",next).put("round",nextRound)
        s.remove("originals");s.remove("storage")
        val retired=s.remove("visualLocator")!=null
        s.remove("lastSlice")
        val future=withdraw(s)
        s.remove("advancedBy")?.let{prior.put("advancedBy",it)}
        val message=save(f,s,"ready","Controlled intervention selected from the unchanged parent. Freeze a fresh workload and approve new originals for trial $nextRound.")
        NexusCreatorAdvance.retire(f,future)
        if(retired)opening(c,prior.getString("job")).delete()
        return message
    }

    private fun follow(c:Context,f:AtomicFile,s:JSONObject,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):String{
        val diagnosis=checkNotNull(NexusLearningDiagnosis.replay(c,pin,signal))
        require(diagnosis.getString("candidateSha256")==pin.sha&&
            diagnosis.getString("baselineSha256")==s.getJSONObject("origin").getString("baseline"))
        s.put("diagnosis",diagnosis.getString("diagnosisDigest"))
        val action=NexusLearningDiagnosis.actions(diagnosis).filter{
            it.optJSONObject("basis")?.optString("kind")=="prospectively-controlled-intervention-benefit"
        }.singleOrNull()?.takeIf{NexusLearningDiagnosis.executable(pin.profile,it)}
        if(trialsRemaining(s)==0||action==null)
            return complete(f,s,"Independent diagnosis retained. No authorized, uniquely supported next intervention. Current edition kept.")
        require(action.getBoolean("candidateOnly")&&action.getBoolean("qualificationRequired")&&
            action.getBoolean("requiresFreshEvidence")&&!action.getBoolean("causalClaim"))
        save(f,s.put("action",action.getString("id")),"selecting","Applying the independently supported intervention.")
        return select(c,f,s,pin,signal)
    }

    private fun monitor(c:Context,f:AtomicFile,s:JSONObject,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):String{
        val profile=pin.profile
        val token=p.digest(s.getString("id")+"/"+pin.sha+"/"+s.getString("certificate"))
        fun finish(result:String):String{
            if(!NexusCreatorSuccession.enabled(s))return complete(f,s,result)
            // This lease also covers a restart after the identity was
            // committed but before the new campaign origin was published.
            return store.learningLease(c,profile){
                val replay=store.creatorCampaignReplay(c,token,pin.sha,s.getString("certificate"))
                    ?:return@learningLease complete(f,s,"No further Creator trial. Full proposal coverage and preserved matched controls are required. "+result)
                signal.throwIfCanceled()
                live(s)
                val report=checkNotNull(store.comparison(c,pin))
                NexusPairedDecision.verify(report)
                require(store.preparationHead(c,profile)==pin&&store.candidates(c,profile).isEmpty()&&
                    store.acquisition(c,profile)?.getString("checkpointSha256")==s.getString("checkpoint")&&
                    NexusLearningDiagnosis.sourceAvailable(c,profile))
                val next=NexusCreatorSuccession.next(s,source(c,profile),report,replay).put("phase","ready")
                NexusCreatorSuccession.requireParent(c,next)
                val expired=NexusCreatorAdvance.expiredUnclaimed(next)
                if(expired!=null)next.remove(NexusCreatorAdvance.START)
                signal.throwIfCanceled()
                live(next)
                val continuation=when{
                    expired!=null->"The reserved lesson approval expired. Freeze a new workload and approve fresh lessons."
                    next.has(NexusCreatorAdvance.START)->"The approved lessons will start while charging. Another independent review is required."
                    else->"Freeze a new workload and approve fresh lessons. Production permissions are unchanged."
                }
                val message=save(f,next,"ready","Creator trial "+s.getInt("round")+" passed matched monitoring. "+
                    "Trial "+next.getInt("round")+" uses the accepted checkpoint. "+continuation)
                NexusCreatorAdvance.retire(f,expired)
                if(s.has("visualLocator"))opening(c,s.getString("job")).delete()
                message
            }
        }
        store.campaignReplay(c,profile,token)?.let{return finish(it)}
        val accepted=checkNotNull(store.comparison(c,pin))
        NexusPairedDecision.verify(accepted)
        require(accepted.getString("state")=="beneficial"&&accepted.getString("candidate")==pin.sha&&
            accepted.getString("baseline")==s.getJSONObject("origin").getString("baseline")&&
            accepted.getJSONObject("qualification").getJSONObject("verification").getString("certificateDigest")==s.getString("certificate"))
        if(s.getString("phase")!="monitoring")save(f,s,"monitoring","Accepted. Replaying the frozen workload to detect regression.")
        val result=NexusPhoneBudget.exclusive(c,signal){store.monitor(c,profile,signal,pin.sha,token,s)}
        return finish(result)
    }

    /** Called after release of evaluator leases. A scoped certificate never
     * becomes whole-edition authority; its owner route choice stays in the
     * evaluator session. Delivery itself never grants permission to train. */
    fun delivered(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                  backgroundId:String?=null):String?=
        transaction(c,pin.profile){file,row->
            val s=current(row)?:return@transaction null
            if(backgroundId!=null&&(s.getString("id")!=backgroundId||!s.optBoolean("background")))return@transaction null
            val phase=s.getString("phase")
            if(phase in setOf("ready","claimed")||s.has("trial")&&s.getString("trial")!=pin.sha)return@transaction null
            live(s);signal.throwIfCanceled()
            trial(c,s,pin)
            if(phase=="selecting")return@transaction NexusPhoneBudget.exclusive(c,signal){
                select(c,file,s,pin,signal)
            }
            if(phase=="monitoring"||phase=="comparing"&&store.editions(c,pin.profile).firstOrNull()?.sha==pin.sha)
                return@transaction monitor(c,file,s,pin,signal)
            // A verified Creator outcome may have reached the candidate
            // before its signed local delivery step. Join that exact step
            // before promotion can make the original baseline inaccessible.
            if(pin.profile=="E09")NexusPhoneReview.rejoinRetainedCreatorDelivery(c,pin,signal)
            val qualification=store.qualification(c,pin)
            if(qualification==null){
                require(phase!="comparing"){"The bound qualification was removed."}
                origin(c,s)
                if(store.diagnosis(c,pin)==null){
                    val waiting="Approve a sealed review in Results. No independent outcome has been released."+
                        if(s.has(NexusCreatorAdvance.PENDING))" One conditional follow-up is saved. End this campaign to withdraw it." else ""
                    return@transaction if(s.getString("message")==waiting)waiting else save(file,s,"review",waiting)
                }
                return@transaction NexusPhoneBudget.exclusive(c,signal){follow(c,file,s,pin,signal)}
            }
            val verified=NexusPhoneBudget.exclusive(c,signal){
                NexusCompetenceQualification.verify(c,pin,qualification.getJSONObject("certificate"),signal)
            }
            require(p.same(verified,qualification.getJSONObject("verification"))&&
                verified.getString("baselineSha256")==s.getJSONObject("origin").getString("baseline")&&
                verified.getString("candidateSha256")==pin.sha)
            val certificate=verified.getString("certificateDigest")
            require(!s.has("certificate")||s.getString("certificate")==certificate)
            s.put("certificate",certificate)
            if(verified.getString("activation")!="whole_revision")return@transaction complete(file,s,
                "Scoped qualification retained. Only the separately authorized capability route can change.")
            origin(c,s)
            if(s.getString("comparison").isEmpty())return@transaction complete(file,s,
                "Qualification retained. No prospective workload was approved for whole-edition replacement.")
            require(suite(c,pin.profile)==s.getString("comparison"))
            save(file,s,"comparing","Comparing the independently qualified trial under the frozen workload.")
            val progress=NexusCampaignMeasures(c,pin,verified,s,signal)
            val report=NexusLearningExperiment.compare(c,pin,signal,certificate,progress)
            if(report.getString("state") in setOf("failed","incomplete"))
                return@transaction save(file,s,"comparing","Comparison paused: "+report.getString("reason"))
            if(report.getString("state")!="beneficial")return@transaction complete(file,s,report.getString("reason"))
            monitor(c,file,s,pin,signal)
        }

    /** A completed journal is recovered before considering a new slice.
     * The ordinary handoff cannot perform learning. An opted-in charging worker
     * reopens exactly the signed intake only with all current original grants. */
    fun resume(c:Context,profile:String,id:String,signal:CancellationSignal,background:Boolean=false):String {
        val s=transaction(c,profile){_,row->
            checkNotNull(current(row)).also{
                require(it.getString("id")==id&&(!background||it.optBoolean("background")))
                live(it)
            }
        }
        val phase=s.getString("phase")
        if(s.has(NexusCreatorAdvance.START)){
            require(profile=="E09")
            if(NexusCreatorAdvance.expiredUnclaimed(s)!=null)return store.learningLease(c,profile){
                transaction(c,profile){file,row->
                    val saved=checkNotNull(current(row))
                    require(p.same(saved,s))
                    live(saved);origin(c,saved)
                    val expired=checkNotNull(NexusCreatorAdvance.expiredUnclaimed(saved))
                    // An interrupted start can have frozen the prospective
                    // comparison without yet claiming a job. Restore only
                    // its exact protected prefix; never replace other work.
                    store.expireCreatorReservation(c,saved,signal)
                    signal.throwIfCanceled()
                    saved.remove(NexusCreatorAdvance.START)
                    val message=save(file,saved,"ready","The reserved Creator lessons expired before enrollment. "+
                        "The accepted checkpoint is still available. Freeze a new workload and approve fresh lessons.")
                    NexusCreatorAdvance.retire(file,expired)
                    message
                }
            }
            if(!background)return "This specific Creator follow-up needs charging and enabled background continuation."
            val voucher=s.getJSONObject(NexusCreatorAdvance.START)
            store.learningLease(c,profile){
                NexusPhoneBudget.exclusive(c,signal){
                    val intake=transaction(c,profile){_,row->
                        require(p.same(s,checkNotNull(current(row))))
                        live(s);origin(c,s);charge(c)
                        NexusCreatorAdvance.open(c,s,signal)
                    }
                    // Release the campaign transaction before entering the
                    // existing claim, request and locator transactions.
                    NexusCreatorTraining.stageCreator(c,intake,voucher,signal)
                    transaction(c,profile){_,row->
                        val enrolled=checkNotNull(current(row))
                        require(enrolled.getString("id")==id&&!enrolled.has(NexusCreatorAdvance.START)&&
                            enrolled.getString("advancedBy")==voucher.getString("grant")&&
                            enrolled.has("visualLocator")&&enrolled.getString("request")==voucher.getString("request"))
                    }
                }
            }
            return resume(c,profile,id,signal,background=true)
        }
        if(phase in setOf("ready","claimed"))return s.getString("message")
        var terminal=false
        if(phase=="learning"&&store.candidates(c,profile).isEmpty()){
            store.learningLease(c,profile){
                transaction(c,profile){_,row->
                    require(p.same(s,checkNotNull(current(row))))
                    live(s)
                }
                origin(c,s)
                var checkpoint=store.acquisition(c,profile)
                if(checkpoint==null||!matches(s,checkpoint)){
                    // Reconstruct only a terminal receipt from the original signed
                    // journal. No further source access or optimizer updates.
                    val recovered=NexusPhoneBudget.exclusive(c,signal){
                        NexusCreatorTraining.campaignReceipt(c,profile,s.getString("job"),s.getJSONObject("origin").getString("parent"),signal)
                    }
                    if(recovered!=null){
                        require(matches(s,recovered))
                        store.learning(c,profile,s.getString("job"),"learned","Recovered signed $profile completion",recovered)
                        checkpoint=recovered
                    }
                }
                val ready=checkpoint
                if(ready!=null&&matches(s,ready)){
                    terminal=true
                    if(s.has("visualLocator"))opening(c,s.getString("job")).delete()
                    NexusIntegratedLearning.reconcile(c,profile,signal,expectedCheckpoint=ready.getString("checkpointSha256"))
                }
            }
            if(!terminal&&background&&mayReopen(s,profile)&&s.has("visualLocator")){
                val locator=reopenTraining(c,profile,id,s,signal)
                val request=s.getString("request")
                val progress=if(profile=="E07"){
                    val writing=NexusCreatorWriting.restore(c,locator,signal)
                    NexusCreatorWriting.run(c,writing,signal,backgroundCampaign=id,backgroundRequest=request){}
                }else{
                    val intake=NexusRetainedTrainingIntake.restore(c,locator,signal)
                    NexusCreatorTraining.runFull(c,intake,signal,backgroundCampaign=id,backgroundRequest=request){}
                }
                return if(progress.optBoolean("complete"))resume(c,profile,id,signal,background=true)
                    else "One approved learning slice was retained. The next charging window can resume this exact job."
            }
        }
        val pin=if(s.has("trial"))store.retainedBinding(c,profile,s.getString("trial"))
            else store.candidates(c,profile).singleOrNull()?.binding
                ?:return "Resume the same approved originals if learning is incomplete. Otherwise check the edition allowance."
        if(phase in setOf("learning","review"))transaction(c,profile){file,row->
            val currentState=checkNotNull(current(row))
            require(currentState.getString("id")==id&&currentState.getString("phase") in setOf("learning","review")&&
                (!background||currentState.optBoolean("background")))
            live(currentState)
            trial(c,currentState,pin)
            // Recover an interrupted post-install handoff before an
            // independently authorized route can retire the candidate.
            if(currentState.getString("phase")=="learning")
                save(file,currentState,"review","Trial retained. Resume its independent review in Results.")
            if(!background&&NexusPhoneReview.resumable(c,pin)){
                signal.throwIfCanceled()
                NexusPhoneReview.run(c,pin,null,signal,false){}
            }
        }
        return delivered(c,pin,signal,if(background)id else null)?:"No pending work for this campaign."
    }
}

@Composable
internal fun NexusImprovementCampaignUi(profile:String){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var state by remember(profile){mutableStateOf<NexusImprovementCampaign.Status?>(null)}
    var offer by remember(profile){mutableStateOf<NexusCampaignReceipt.Grant?>(null)}
    var follow by remember(profile){mutableStateOf(false)}
    var trials by remember(profile){mutableStateOf("2")}
    var advanceCreator by remember(profile){mutableStateOf(false)}
    var background by remember(profile){mutableStateOf(false)}
    var continueRetained by remember(profile){mutableStateOf(false)}
    var prepMiB by remember(profile){mutableStateOf("")}
    var expanded by remember(profile){mutableStateOf(false)}
    var operation by remember(profile){mutableStateOf<CancellationSignal?>(null)}
    var message by remember(profile){mutableStateOf("")}
    val campaign=NexusImprovementCampaign
    DisposableEffect(profile){onDispose{operation?.cancel()}}
    LaunchedEffect(profile,NexusPhoneBudget.version(profile),operation){
        if(operation==null)try{
            state=withContext(Dispatchers.IO){campaign.status(c,profile)}
            if(state?.active!=true)offer=withContext(Dispatchers.IO){NexusCampaignReceipt.offer(c)}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){message="Campaign state busy or unavailable. Reopen this training screen."}
    }
    fun run(action:(CancellationSignal)->String){
        val signal=CancellationSignal()
        operation=signal
        scope.launch{
            try{message=withContext(Dispatchers.IO){action(signal)}}
            catch(e:CancellationException){throw e}
            catch(e:Exception){message=if(signal.isCanceled)"Stopped at a durable boundary." else e.message?:"Campaign paused"}
            finally{operation=null}
        }
    }
    val current=state
    TextButton(onClick={expanded=!expanded}){
        Text("Improvement campaign"+(if(current?.active==true)" · "+current.phase else ""))
    }
    if(!expanded&&current?.active!=true)return
    if(current!=null){
        Text(current.message)
        current.backgroundNote?.let{Text(it)}
    }
    if(operation!=null)TextButton(onClick={operation?.cancel()}){Text("Stop at boundary")}
    else if(current?.active==true){
        if(current.phase !in setOf("ready","claimed"))OutlinedButton(onClick={run{campaign.resume(c,profile,current.id,it)}}){
            Text("Continue from signed records")
        }
        TextButton(onClick={run{campaign.setBackground(c,profile,current.id,!current.background,it)}}){
            Text(if(current.background)"Pause background continuation" else "Continue approved steps while charging")
        }
        TextButton(onClick={run{campaign.close(c,profile,current.id,it)}}){Text("End campaign and keep results")}
    }else{
        Text("Continue approved improvement work until the campaign finishes or you stop it. Each set of teaching material and its independent review keeps its own approval and limits. You can stop at a saved checkpoint.")
        Text("Approve teaching material and independent review separately. A verified whole-edition certificate triggers the frozen comparison, activation only on authorized gains, then one regression replay with rollback. Scoped review keeps its own route choice.")
        val recovery=offer
        if(recovery!=null)Text("Allow up to "+((recovery.maximum+1048575L)/1048576L)+" MiB for private comparison recovery on this phone. Only observed results are stored, one at a time. This does not reserve memory or storage.")
        Switch(checked=follow,onCheckedChange={follow=it;if(!it)advanceCreator=false})
        Text("Select a follow-up only if the independent diagnosis uniquely supports one controlled intervention. Require new teaching originals and a fresh review each round. Matrix checks, work increases and optimizer grants apply to one learning job only.")
        if(follow&&profile=="E09"){
            Text("Continue from an accepted File Creator")
            Switch(checked=advanceCreator,onCheckedChange={advanceCreator=it})
            Text("Continue from an accepted Creator result until you end the campaign. Each new round still needs fresh approved lessons, an independent review and a replay of the original controls. A partial review, changed control, regression or missing permission cannot start it.")
        }
        val continueReviewed=follow&&profile=="E09"&&advanceCreator
        if(follow&&!continueReviewed)OutlinedTextField(trials,{trials=it.take(2)},label={Text("Maximum trials including the first")},singleLine=true,
            supportingText={Text("Choose 2–${NexusImprovementCampaign.MAX_TRIALS}. This never approves another teaching dataset or independent review.")})
        Switch(checked=background,onCheckedChange={background=it;if(!it)continueRetained=false})
        Text("Continue signed preparation, comparison and monitoring while charging. Nexus will never choose originals or act as your independent reviewer.")
        if(background&&profile in NexusRetainedTrainingIntake.supported){
            Switch(checked=continueRetained,onCheckedChange={continueRetained=it})
            Text("Resume approved learning while charging. Nexus rechecks the same original read access, exact bytes, permit, comparison and budget before each further slice. Opt out or end the campaign to stop it.")
            if(advanceCreator&&continueRetained)Text("While a Creator trial awaits review, you can separately approve one set of next lessons and new cases under Creator. Otherwise only an already started signed job can continue.")
        }
        OutlinedTextField(prepMiB,{prepMiB=it.take(10)},label={Text("Optional edition preparation limit (MiB)")},
            supportingText={Text("Authorize this campaign to estimate and prepare one candidate at a time within this storage limit. Learned bytes, the current edition and Writing are checked again before use. Leave blank for standard preparation.")})
        val prepLimit=NexusCreatorSpans.fromMiB(prepMiB)
        val trialLimit=if(continueReviewed)null else if(follow)trials.toIntOrNull()?.takeIf{it in 2..NexusImprovementCampaign.MAX_TRIALS}else 1
        Button(enabled=(prepMiB.isBlank()||prepLimit!=null)&&(continueReviewed||trialLimit!=null)&&recovery!=null,onClick={
            val options=NexusLearningExperiment.campaignSettings(profile)
            val retry=follow
            val unattended=background
            val resumeApproved=unattended&&continueRetained
            val succession=advanceCreator&&retry&&profile=="E09"
            run{campaign.begin(c,profile,retry,options,it,unattended,prepLimit,trialLimit,resumeApproved,checkNotNull(recovery),succession)}
        }){Text("Approve optional improvement")}
    }
    if(message.isNotEmpty()&&message!=current?.message)Text(message)
}
