package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject

/** A pending instruction has no access to evidence. One new signed acquisition
 * binds the instruction, its exact originals and its existing device limits.
 * On resume only the signed copy is consulted. */
internal object NexusLearningExperiment {
    const val MODE="paired-step/1"
    private const val FIELD="optimizerInvestigation"
    private val pending=mutableSetOf<String>()
    @Synchronized fun arm(profile:String,on:Boolean){
        require(profile in NexusIntegratedExecutables.profiles)
        if(on)pending.add(profile) else pending.remove(profile)
    }
    @Synchronized fun bind(request:JSONObject,signed:JSONObject?){
        val auth=request.getJSONObject("authority")
        require(!auth.has(FIELD))
        val enabled=if(signed!=null)signed.getJSONObject("authority").optString(FIELD)==MODE
            else pending.remove(request.getString("profile"))
        if(enabled)auth.put(FIELD,MODE)
    }
    fun validate(auth:JSONObject){
        if(auth.has(FIELD))require(auth.get(FIELD)==MODE)
    }
    fun record(request:JSONObject,step:Int,receipt:JSONObject):JSONObject?{
        if(!request.getJSONObject("authority").has(FIELD)){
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
            require(chosen==(if(prefer)0.5 else 1.0))
        }
        return observation
    }
    /** Called only by the explicit combined evaluator action. A missing or
     * unrelated certificate cannot authorize either publication or rollback. */
    fun adjudicate(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):String{
        val store=NexusIntegratedExecutables
        val report=store.learningLease(c,pin.profile){
            NexusPhoneBudget.ready(c,signal)
            require(store.qualification(c,pin)!=null)
            if(pin.profile in setOf("E01","E02")) NexusImageComparison.evaluate(c,pin,signal)
            else NexusProductionComparison.evaluate(c,pin,signal)
        }
        if(report.getString("state")!="beneficial")return report.getString("reason")
        signal.throwIfCanceled()
        return store.monitor(c,pin.profile,signal,pin.sha)
    }
}

@Composable
internal fun NexusLearningExperimentUi(profile:String){
    val c=LocalContext.current.applicationContext
    var armed by remember(profile){mutableStateOf(false)}
    var history by remember(profile){mutableStateOf("")}
    DisposableEffect(profile){onDispose{NexusLearningExperiment.arm(profile,false)}}
    LaunchedEffect(profile){
        history=withContext(Dispatchers.IO){
            val summary=NexusIntegratedExecutables.acquisition(c,profile)?.optJSONObject("optimizerExperiments")
            if(summary==null)"" else "Last acquisition · ${summary.getInt("observed")} paired experiments · ${summary.getInt("reduced")} smaller updates · ${summary.getInt("guarded")} cross-role checks"
        }
    }
    Text("Compare optimizer steps on the next new acquisition")
    Switch(checked=armed,onCheckedChange={armed=it;NexusLearningExperiment.arm(profile,it)})
    Text("Once per signed slice, compare no change, the declared rate and a half step on teaching data. Check another shared role when available. Extra computation uses the same limits and may exhaust them. Resuming keeps the signed choice. Independent evaluation is still required.")
    if(history.isNotBlank())Text(history)
}
