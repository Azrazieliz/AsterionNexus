package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** A pending instruction has no access to evidence. One new signed acquisition
 * binds the instruction, its exact originals and its existing device limits.
 * On resume only the signed copy is consulted. */
internal object NexusLearningExperiment {
    const val MODE="paired-step/1"
    private const val COMPONENT="component-step/1"
    private const val FIELD="optimizerInvestigation"
    private const val WORK="maximumSliceWork"
    private const val BASE=16_000_000_000L
    private val pending=MutableStateFlow<Map<String,Long>>(emptyMap())
    private val paired=MutableStateFlow<Map<String,String>>(emptyMap())
    private val matrices=MutableStateFlow<Map<String,String>>(emptyMap())
    private val settingsKeys=listOf(WORK,FIELD,NexusMatrixDeviceCheck.FIELD)
    @Composable fun choices(profile:String){
        val checks by matrices.collectAsState()
        val budgets by pending.collectAsState()
        val investigations by paired.collectAsState()
        var units by remember(profile){mutableStateOf("16")}
        val increment=units.toLongOrNull()?.takeIf{it in 17L..(NexusCreatorSpans.STORAGE_LIMIT/1_000_000_000L)}
        val active=budgets[profile]
        Text("The next new job normally allows 16 billion work units per slice, including reading and verifying state. Larger limits can take longer and use more battery. Each additional GiB of approved storage supports up to 68.7 billion extra work units.")
        OutlinedTextField(units,{units=it.take(7);work(profile,null)},label={Text("Billions of work units per slice")})
        if(active!=null){
            Text("Approved for the next new job, including each checkpoint verification and source export. The same limit applies on resume.")
            TextButton(onClick={work(profile,null)}){Text("Use default limit")}
        }else Button(enabled=increment!=null,onClick={work(profile,requireNotNull(increment)*1_000_000_000L)}){
            Text("Authorize larger work limit once")
        }
        Text("Check phone GPU results on the next new learning job")
        Switch(checked=profile in checks,onCheckedChange={matrix(profile,if(it)NexusMatrixDeviceCheck.GPU else null)})
        if(profile in checks){
            Text("Try the licensed NPU first, then GPU if needed")
            Switch(checked=checks[profile]==NexusMatrixDeviceCheck.BOTH,onCheckedChange={
                matrix(profile,if(it)NexusMatrixDeviceCheck.BOTH else NexusMatrixDeviceCheck.GPU)
            })
            Text("Each slice can check one linear and one batched matrix against the CPU, bit for bit. Only exact device results with a driver receipt can be used. Low headroom or an unavailable backend leaves the CPU in charge. Extra checks consume the approved budget and may take longer. Gradients and updates stay on CPU.")
        }
        Text("Compare optimizer steps on the next new acquisition")
        Switch(checked=profile in investigations,onCheckedChange={arm(profile,it)})
        if(profile in investigations){
            Text("Also compare slowing one tensor. Rotate through the tensors with gradients, keeping clipping and every other rate unchanged. This costs up to one more update and two more observations per slice.")
            Switch(checked=investigations[profile]==COMPONENT,onCheckedChange={arm(profile,true,it)})
        }
    }
    @Synchronized fun work(profile:String,units:Long?){
        require(profile in NexusIntegratedExecutables.profiles)
        pending.value=if(units==null)pending.value-profile else pending.value+(profile to units)
    }
    @Synchronized fun arm(profile:String,on:Boolean,component:Boolean=false){
        require(profile in NexusIntegratedExecutables.profiles)
        paired.value=if(on)paired.value+(profile to if(component)COMPONENT else MODE) else paired.value-profile
    }
    @Synchronized fun matrix(profile:String,mode:String?){
        require(profile in NexusIntegratedExecutables.profiles)
        require(mode==null||mode==NexusMatrixDeviceCheck.GPU||mode==NexusMatrixDeviceCheck.BOTH)
        matrices.value=if(mode==null)matrices.value-profile else matrices.value+(profile to mode)
    }
    @Synchronized fun campaignSettings(profile:String)=settings(profile).also{matrix(profile,null)}
    @Synchronized fun settings(profile:String)=JSONObject().apply{
        matrices.value[profile]?.let{put(NexusMatrixDeviceCheck.FIELD,it)}
        paired.value[profile]?.let{put(FIELD,it)}
        pending.value[profile]?.let{put(WORK,it)}
    }
    @Synchronized fun bind(request:JSONObject,signed:JSONObject?,campaign:JSONObject?=null){
        val auth=request.getJSONObject("authority")
        require(settingsKeys.none{auth.has(it)})
        val profile=request.getString("profile")
        val existing=signed?.getJSONObject("authority")
        if(existing!=null){
            validate(existing)
            for(key in settingsKeys)if(existing.has(key))auth.put(key,existing.get(key))
            NexusMatrixDeviceCheck.bindPlan(request,signed)
            return
        }
        val granted=campaign?:settings(profile)
        for(key in settingsKeys)if(granted.has(key))auth.put(key,granted.get(key))
        NexusMatrixDeviceCheck.bindPlan(request,null)
        matrix(profile,null)
        validate(auth)
        work(profile,null)
        arm(profile,false)
    }
    fun validate(auth:JSONObject){
        NexusMatrixDeviceCheck.mode(auth)
        if(auth.has(FIELD))require(auth.get(FIELD)==MODE||auth.get(FIELD)==COMPONENT)
        if(auth.has(WORK)){
            val maximum=if(auth.has("maximumStorageBytes"))NexusCreatorSpans.scopeMaximum(auth) else NexusCreatorSpans.LEGACY_BYTES
            val ceiling=minOf(NexusCreatorSpans.STORAGE_LIMIT,BASE+64L*maximum)
            require(NexusCorpusProtocol.integer(auth,WORK,BASE,NexusCreatorSpans.STORAGE_LIMIT)<=ceiling){
                "The work limit exceeds the approved storage envelope. Choose at most ${ceiling/1_000_000_000L} billion units."
            }
        }
    }
    fun record(request:JSONObject,step:Int,receipt:JSONObject):JSONObject?{
        val auth=request.getJSONObject("authority")
        if(auth.has(WORK))require(receipt.getLong(WORK)==auth.getLong(WORK)&&receipt.getLong("work") in 0L..auth.getLong(WORK))
        else require(!receipt.has(WORK))
        if(!auth.has(FIELD)){
            require(!receipt.has("optimizerObservation"))
            return null
        }
        val observation=receipt.getJSONObject("optimizerObservation")
        require(observation.get("independentQualification")==false)
        if(observation.getString("outcome")!="no-active-stage"){
            require(observation.getString("schema")=="asterion.matched-optimizer-observation/1"&&
                observation.getInt("step") in 1..step&&observation.get("causalClaim")==false)
            val chosen=observation.getDouble("selectedFactor")
            val control=observation.getJSONArray("noUpdate")
            val declared=observation.getJSONArray("declared")
            val reduced=observation.optJSONArray("halfRate")
            fun margin(v:Double)=1e-7*(1.0+kotlin.math.abs(v))
            val fit=control.getDouble(0)
            val prefer=reduced!=null && reduced.getDouble(0)+margin(fit)<minOf(fit,declared.getDouble(0))&&
                (if(observation.isNull("guard"))control.isNull(1)&&declared.isNull(1)&&reduced.isNull(1)
                else reduced.getDouble(1)<=minOf(control.getDouble(1),declared.getDouble(1))+margin(control.getDouble(1)))
            val isolated=if(auth.getString(FIELD)==COMPONENT){
                val probe=observation.getJSONObject("component")
                val cadence=request.getJSONObject("proposal").getJSONObject("acquisition").getLong("checkpoint_every")
                require(cadence>0&&probe.getLong("rotation")==(observation.getLong("step")-1)/cadence&&
                    probe.getString("protocol")==COMPONENT&&probe.getDouble("factor")==0.5&&
                    probe.getString("clipping")=="whole-gradient")
                val arm=probe.optJSONArray("arm")
                val selected=if(arm==null){
                    require(probe.isNull("parameter")&&probe.isNull("arm"))
                    false
                }else{
                    val half=requireNotNull(reduced)
                    val key=probe.getString("parameter")
                    require(receipt.getJSONObject("checkpoint").getJSONObject("parameters").has(key)&&
                        arm.length()==2&&arm.getDouble(0).isFinite())
                    val guardOk=if(observation.isNull("guard")){
                        require(arm.isNull(1))
                        true
                    }else arm.getDouble(1)<=minOf(control.getDouble(1),declared.getDouble(1),half.getDouble(1))+margin(control.getDouble(1))
                    guardOk&&arm.getDouble(0)+margin(fit)<minOf(fit,declared.getDouble(0),half.getDouble(0))
                }
                require(probe.get("selected")==selected)
                selected
            }else{
                require(!observation.has("component"))
                false
            }
            require(chosen==(if(prefer&&!isolated)0.5 else 1.0))
        }
        return observation
    }
    /** A campaign reuses only a finalized comparison of this exact certificate.
     * If process death followed the signed verdict but preceded the identity
     * write, decide rechecks its evidence before finishing that same write. */
    fun compare(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                certificate:String?=null,progress:NexusCampaignMeasures?=null):JSONObject{
        val store=NexusIntegratedExecutables
        return store.learningLease(c,pin.profile){
            NexusPhoneBudget.exclusive(c,signal){
                val proof=checkNotNull(store.qualification(c,pin))
                if(certificate!=null){
                    require(proof.getJSONObject("verification").getString("certificateDigest")==certificate)
                    require(store.candidates(c,pin.profile).single().binding==pin)
                    val report=store.comparison(c,pin)
                    if(report!=null&&report.getString("candidate")==pin.sha&&
                        report.optJSONObject("qualification")?.getJSONObject("verification")?.getString("certificateDigest")==certificate&&
                        report.getString("state") in setOf("beneficial","inconclusive","regression")){
                        if(report.getString("state")=="beneficial"){
                            NexusPairedDecision.verify(report)
                            store.decide(c,pin,report,signal)
                        }
                        return@exclusive report
                    }
                }
                if(pin.profile in setOf("E01","E02")) NexusImageComparison.evaluate(c,pin,signal,certificate,progress)
                else NexusProductionComparison.evaluate(c,pin,signal,certificate,progress)
            }
        }
    }
    fun adjudicate(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):String{
        val store=NexusIntegratedExecutables
        val report=compare(c,pin,signal)
        if(report.getString("state")!="beneficial")return report.getString("reason")
        signal.throwIfCanceled()
        return store.monitor(c,pin.profile,signal,pin.sha)
    }
}

@Composable
internal fun NexusLearningExperimentUi(profile:String){
    val c=LocalContext.current.applicationContext
    var history by remember(profile){mutableStateOf("")}
    DisposableEffect(profile){onDispose{NexusLearningExperiment.arm(profile,false);NexusLearningExperiment.work(profile,null);NexusLearningExperiment.matrix(profile,null)}}
    LaunchedEffect(profile,NexusPhoneBudget.version(profile)){
        history=withContext(Dispatchers.IO){
            val learned=NexusIntegratedExecutables.acquisition(c,profile)
            val summary=learned?.optJSONObject("optimizerExperiments")
            val transfer=learned?.optJSONObject("responseSummary")
            listOfNotNull(summary?.let{"Last acquisition · ${it.getInt("observed")} paired experiments · ${it.getInt("reduced")} whole updates slowed · ${it.getInt("guarded")} cross-role checks"+
                (if(it.optInt("isolatedTrials")>0)"\nSingle tensor · ${it.getInt("isolatedChosen")} selected from ${it.getInt("isolatedTrials")} comparisons · latest ${it.getString("latestParameter")}" else "")},
                learned?.optJSONObject("matrixDeviceSummary")?.let(NexusMatrixDeviceCheck::describe),
                transfer?.let{"${it.getString("graph")} · ${it.getLong("visits")} response matches against ${it.getString("operator")} · total weighted loss ${it.getDouble("sumWeightedLoss")}. Independent preservation remains unverified."}
            ).joinToString("\n")
        }
    }
    NexusLearningExperiment.choices(profile)
    Text("Once per signed slice, compare no change, the declared rate and a half step on teaching data. Check another shared role when available. Extra computation uses the same limits and may exhaust them. Resuming keeps the signed choice. Independent evaluation is still required.")
    if(history.isNotBlank())Text(history)
    NexusImprovementCampaignUi(profile)
}
