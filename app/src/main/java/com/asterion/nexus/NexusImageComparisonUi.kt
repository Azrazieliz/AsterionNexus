package com.asterion.nexus

import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun NexusImageComparisonUi(profile:String){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var spec by remember{mutableStateOf<JSONObject?>(null)}
    var brief by remember{mutableStateOf("")}
    var preserve by remember{mutableStateOf(true)}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    var expanded by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    fun edit(block:(CancellationSignal)->JSONObject?){
        val signal=CancellationSignal()
        active=signal
        scope.launch{
            try{error="";spec=withContext(Dispatchers.IO){block(signal)}}
            catch(cancel:CancellationException){throw cancel}
            catch(problem:Exception){error=problem.message?:"Unable to save comparison"}
            finally{active=null}
        }
    }
    LaunchedEffect(profile){edit{NexusIntegratedExecutables.imageReview(c,profile)}}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)edit{NexusImageComparison.reserve(c,profile,brief,preserve,uri,it)}
    }
    TextButton(onClick={expanded=!expanded}){Text("Independent reference comparison"+if(spec?.optBoolean("automatic")==true)" · frozen" else "")}
    if(expanded){
        Text("Before refinement reserve at least two preservation cases and two unfamiliar cases. Include each reference file in the approved held-out roster for this run. Use distinct works and instructions outside training.")
        val list=spec?.getJSONArray("cases")
        if(list!=null)for(i in 0 until list.length()){
            val row=list.getJSONObject(i)
            Text(row.getString("purpose")+" · "+row.getString("brief")+" · "+row.getString("sha256").take(12))
        }
        if(spec?.optBoolean("automatic")!=true){
            OutlinedTextField(value=brief,onValueChange={brief=it},enabled=active==null,label={Text("Reserved instruction · up to 46 UTF-8 bytes")})
            TextButton(enabled=active==null,onClick={preserve=!preserve}){Text(if(preserve)"Preservation case · change" else "Unfamiliar case · change")}
            OutlinedButton(enabled=active==null&&brief.isNotBlank(),onClick={picker.launch(arrayOf("image/png"))}){Text("Reserve reference PNG")}
        }
        spec?.let{data->
            val frozen=data.optBoolean("automatic")
            TextButton(enabled=active==null,onClick={edit{NexusImageComparison.configure(c,profile,data,false)}}){
                Text(if(frozen)"Unlock before training" else "Remove last new case")
            }
            Text("Two matched seeds per instruction. Activation requires no regression in any measured 32 × 32 colour, alpha, edge or peak error, and a mean gain of one channel level on at least two unfamiliar works. Semantic quality remains unevaluated.")
            if(!frozen)Button(enabled=active==null,onClick={edit{NexusImageComparison.configure(c,profile,data,true)}}){
                Text("Freeze cases and enable automatic activation for fidelity")
            }
        }
        if(error.isNotBlank())Text(error)
    }
}

@Composable
internal fun NexusTrialDecision(candidate:NexusIntegratedExecutables.Revision,refresh:suspend ()->Unit){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val pin=candidate.binding
    var report by remember{mutableStateOf<JSONObject?>(null)}
    var message by remember{mutableStateOf("")}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    LaunchedEffect(pin.sha){report=withContext(Dispatchers.IO){NexusIntegratedExecutables.comparison(c,pin)}}
    fun run(compare:Boolean){
        val signal=CancellationSignal()
        active=signal
        scope.launch{
            try{
                withContext(Dispatchers.IO){
                    NexusIntegratedExecutables.learningLease(c,pin.profile){
                        if(compare)NexusImageComparison.evaluate(c,pin,signal)
                        else NexusIntegratedExecutables.retainWithoutActivation(c,pin)
                    }
                }
                report=withContext(Dispatchers.IO){NexusIntegratedExecutables.comparison(c,pin)}
                refresh()
            }catch(cancel:CancellationException){throw cancel}
            catch(problem:Exception){message=problem.message?:"Decision unavailable"}
            finally{active=null}
        }
    }
    Text(report?.let{it.getString("state")+" · "+it.getString("reason")} ?: "Independent evaluation pending")
    if(message.isNotEmpty())Text(message)
    if(active==null){
        if(pin.profile in listOf("E01","E02"))TextButton(onClick={run(true)}){Text("Compare with frozen cases")}
        TextButton(onClick={run(false)}){Text("Keep trial inactive and return learning to the baseline")}
    }else TextButton(onClick={active?.cancel()}){Text("Cancel comparison")}
}

@Composable
internal fun NexusComponentFocus(profile:String){
    val roles=if(profile=="E07")NexusGenesisWriting.focuses else NexusFullAcquisition.route(profile)?.roles?:return
    val store=NexusIntegratedExecutables
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var enabled by remember{mutableStateOf(false)}
    var focus by remember{mutableStateOf<String?>(null)}
    var suggestion by remember{mutableStateOf("")}
    var expanded by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    LaunchedEffect(profile){
        val selection=withContext(Dispatchers.IO){
            Triple(store.hasRetainedState(c,profile)&&store.acquisition(c,profile)!=null,
                store.focus(c,profile),store.suggestedFocus(c,profile))
        }
        enabled=selection.first
        focus=selection.second
        suggestion=selection.third
    }
    if(!enabled)return
    TextButton(onClick={expanded=!expanded}){Text("Refine · "+(focus?:"all components"))}
    if(expanded){
        Text("Choose the capability to correct with the next approved examples. Only tensors exclusive to the selected component can change. Resumed jobs keep their original selection.")
        if(suggestion.isNotBlank())Text("Suggested after a measured regression · $suggestion")
        for(role in listOf<String?>(null)+roles){
            TextButton(onClick={
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){store.selectFocus(c,profile,role)}
                        focus=role
                        expanded=false
                    }catch(cancel:CancellationException){throw cancel}
                    catch(problem:Exception){message=problem.message?:"Unable to select focus"}
                }
            }){Text(role?.replace('-',' ')?:"All components")}
        }
        if(message.isNotEmpty())Text(message)
    }
}

@Composable
internal fun NexusWritingCapacity(){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var choice by remember{mutableStateOf(0)}
    var expanded by remember{mutableStateOf(false)}
    var problem by remember{mutableStateOf("")}
    LaunchedEffect(Unit){choice=withContext(Dispatchers.IO){NexusIntegratedExecutables.writingExtent(c)}}
    val pair=NexusWritingWindows.choices[choice]
    TextButton(onClick={expanded=!expanded}){Text("Minimum request window · ${pair.first} in / ${pair.second} out")}
    if(expanded){
        Text("For a new learning job only. Existing windows never shrink. Larger attention windows cost more memory and time. The seven teaching stages keep their original sample lengths.")
        for((i,limits) in NexusWritingWindows.choices.withIndex()){
            TextButton(onClick={scope.launch{
                try{
                    withContext(Dispatchers.IO){NexusIntegratedExecutables.selectWritingExtent(c,i)}
                    choice=i;expanded=false
                }catch(e:CancellationException){throw e}
                catch(e:Exception){problem=e.message?:"Cannot change the window during learning"}
            }}){Text("${limits.first} context tokens · ${limits.second} decoder positions")}
        }
        if(problem.isNotBlank())Text(problem)
    }
}
