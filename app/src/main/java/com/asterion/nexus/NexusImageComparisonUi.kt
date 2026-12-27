package com.asterion.nexus

import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
private fun NexusComparisonRoster(spec:JSONObject?,visual:Boolean){
    val rows=spec?.optJSONArray("cases")?:return
    if(rows.length()==0)return
    val count=rows.length()
    val perPage=8
    var first by remember(count){mutableIntStateOf(0)}
    val end=minOf(count,first+perPage)
    Text("Cases "+(first+1)+"–"+end+" of "+count+" · "+spec.optInt("protectedCases")+" retained")
    if(first>0)TextButton(onClick={first-=perPage}){Text("Previous cases")}
    for(i in first until end){
        val row=rows.getJSONObject(i)
        val identity=row.getString(if(visual)"sha256" else "caseId")
        Text(row.getString("purpose")+" · "+row.getString("brief").take(76)+" · "+identity.take(12))
        if(visual)row.optJSONObject(NexusCanvasComparisonPlan.KEY)?.let{plan->
            Text(plan.getInt("width").toString()+" × "+plan.getInt("height")+" · up to "+
                plan.getLong("maxWindows")+" windows per render. PNG verified and discarded.")
        }
    }
    if(end<count)TextButton(onClick={first=end}){Text("More cases")}
    if(end+perPage<count)TextButton(onClick={first=(count-1)/perPage*perPage}){Text("Latest cases")}
}

@Composable
internal fun NexusImageComparisonUi(profile:String){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var spec by remember{mutableStateOf<JSONObject?>(null)}
    var brief by remember{mutableStateOf("")}
    var preserve by remember{mutableStateOf(true)}
    var diagnostic by remember{mutableStateOf(false)}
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
    var replay by remember(profile){mutableStateOf(false)}
    var notice by remember(profile){mutableStateOf("")}
    LaunchedEffect(profile){
        replay=withContext(Dispatchers.IO){NexusIntegratedExecutables.hasMonitor(c,profile)}
        edit{NexusIntegratedExecutables.imageReview(c,profile)}
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)edit{NexusImageComparison.reserve(c,profile,brief,preserve,uri,it,diagnostic)}
    }
    NexusArtComparisonUi(profile)
    TextButton(onClick={expanded=!expanded}){Text("Independent reference comparison"+if(spec?.optBoolean("automatic")==true)" · frozen" else "")}
    if(expanded){
        if(replay)NexusProductionHistoryUi(profile,active==null)
        if(replay)TextButton(enabled=active==null,onClick={
            val signal=CancellationSignal()
            active=signal
            scope.launch{
                try{notice=withContext(Dispatchers.IO){NexusIntegratedExecutables.monitor(c,profile,signal)}}
                catch(cancel:CancellationException){throw cancel}
                catch(problem:Exception){notice=problem.message?:"Replay interrupted"}
                finally{active=null}
            }
        }){Text("Replay accepted image comparison")}
        if(active!=null)TextButton(onClick={active?.cancel()}){Text("Cancel")}
        if(notice.isNotEmpty())Text(notice)
        Text("Before refinement reserve at least two preservation cases and two unfamiliar cases. Include each reference file in the approved held-out roster for this run. Use distinct works and instructions outside training.")
        NexusComparisonRoster(spec,true)
        if(spec?.optBoolean("automatic")!=true){
            OutlinedTextField(value=brief,onValueChange={brief=it},enabled=active==null,label={Text("Reserved instruction · up to 46 UTF-8 bytes")})
            Text(NexusSceneGoals.help)
            Row{
                Checkbox(diagnostic,{diagnostic=it},enabled=active==null)
                Text("Use only for component diagnosis")
            }
            if(diagnostic)Text("Reserve at least two distinct extra works. Compare all eight conditioning, flow and decoder combinations on two seeds after an unsuccessful trial. These cases cannot justify activation.")
            if(!diagnostic)TextButton(enabled=active==null,onClick={preserve=!preserve}){Text(if(preserve)"Preservation case · change" else "Unfamiliar case · change")}
            OutlinedButton(enabled=active==null&&brief.isNotBlank(),onClick={picker.launch(arrayOf("image/png"))}){Text("Reserve reference PNG")}
        }
        spec?.let{data->
            val frozen=data.optBoolean("automatic")
            NexusJointActivationUi(profile,data,active==null){change->edit{signal->change(signal)}}
            TextButton(enabled=active==null,onClick={edit{NexusImageComparison.configure(c,profile,data,false)}}){
                Text(if(frozen)"Unlock before training" else "Remove last new case")
            }
            Text("Two matched seeds per instruction. Original-size canvases measure fidelity and explicit scene constraints. These probes are retained as workload evidence. Replacing an operational revision also requires independent qualification covering affected capabilities, shared dependencies and resources.")
            val booked=remember(data){NexusCanvasComparisonPlan.total(data)}
            var accepted by remember(data){mutableStateOf(false)}
            if(booked.cases>0){
                fun mib(n:Long)=(n+1048575L)/1048576L
                Text("Original-size checks · "+booked.cases+" references, two seeds on both editions. Up to "+
                    booked.windows+" windows across those renders. One at a time, up to "+mib(booked.peak)+
                    " MiB temporary storage and "+mib(booked.band)+" MiB for the scanline band, including supported grid growth.")
                if(!frozen)Row{
                    Checkbox(accepted,{accepted=it},enabled=active==null)
                    Text("Allow these comparison renders. This does not start training or approve a release.")
                }
            }
            if(!frozen)Button(enabled=active==null&&(booked.cases==0||accepted),
                onClick={edit{NexusImageComparison.configure(c,profile,data,true,accepted)}}){
                Text("Freeze cases for comparison and qualified activation")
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
    var refreshReview by remember(pin.sha){mutableIntStateOf(0)}
    val epoch=NexusPhoneBudget.version(pin.profile)
    if(NexusIntegratedExecutables.scopedCapability(pin.profile)!=null)NexusPhoneReviewUi(pin){
        refreshReview++
        refresh()
    }
    var report by remember{mutableStateOf<JSONObject?>(null)}
    var diagnosis by remember(pin.sha){mutableStateOf<JSONObject?>(null)}
    var interventionSource by remember(pin.sha){mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    LaunchedEffect(pin.sha,refreshReview,epoch){
        try{
            report=withContext(Dispatchers.IO){NexusIntegratedExecutables.comparison(c,pin)}
            diagnosis=withContext(Dispatchers.IO){NexusIntegratedExecutables.diagnosis(c,pin)?.optJSONObject("verification")}
            interventionSource=withContext(Dispatchers.IO){NexusLearningDiagnosis.sourceAvailable(c,pin.profile)}
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){
            diagnosis=null;report=null;interventionSource=false
            message="The retained trial changed or is busy. Reopen Learning to refresh its independent record."
        }
    }
    fun run(compare:Boolean){
        val signal=CancellationSignal()
        active=signal
        scope.launch{
            try{
                withContext(Dispatchers.IO){
                    NexusIntegratedExecutables.learningLease(c,pin.profile){
                        if(compare&&pin.profile in setOf("E01","E02"))NexusImageComparison.evaluate(c,pin,signal)
                        else if(compare)NexusProductionComparison.evaluate(c,pin,signal)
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
    var adjudicate by remember(pin.sha){mutableStateOf(false)}
    var follow by remember(pin.sha){mutableStateOf(false)}
    Row{
        Checkbox(follow,{follow=it},enabled=active==null)
        Text("On a nonpromoting evaluator outcome, archive this trial and select a next experiment only if one controlled intervention is supported. New learning needs separate approval.")
    }
    Row {
        Checkbox(adjudicate,{adjudicate=it},enabled=active==null)
        Text("After certificate import, run the frozen comparison, activate only on qualification and replay for regression rollback.")
    }
    val qualificationPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){
            val signal=CancellationSignal();active=signal
            scope.launch{
                try{
                    val outcome=withContext(Dispatchers.IO){NexusCompetenceQualification.receive(c,pin,uri,signal)}
                    val qualification=outcome.qualification
                    outcome.diagnosis?.let{diagnosis=it}
                    val campaign=withContext(Dispatchers.IO){NexusImprovementCampaign.delivered(c,pin,signal)}
                    if(campaign!=null){
                        message=campaign
                        refresh()
                    }else if(qualification==null){
                        message=if(follow)withContext(Dispatchers.IO){
                            NexusLearningDiagnosis.followControlled(c,pin,checkNotNull(outcome.diagnosis),signal)
                        }else "Independent diagnosis retained. No release certificate issued."
                        refresh()
                    }else if(adjudicate){
                        message=withContext(Dispatchers.IO){NexusLearningExperiment.adjudicate(c,pin,signal)}
                        refresh()
                    }else message="Independent qualification verified for ${qualification.getJSONArray("scope").length()} capabilities. Compare the retained trial to apply the frozen activation decision."
                }catch(cancel:CancellationException){throw cancel}
                catch(problem:Exception){message=problem.message?:"Qualification could not be authenticated"}
                finally{active=null}
            }
        }
    }
    val diagnosisPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){
            val signal=CancellationSignal();active=signal
            scope.launch{
                try{
                    diagnosis=withContext(Dispatchers.IO){NexusLearningDiagnosis.importDiagnosis(c,pin,uri,signal)}
                    interventionSource=withContext(Dispatchers.IO){NexusLearningDiagnosis.sourceAvailable(c,pin.profile)}
                    val campaign=withContext(Dispatchers.IO){NexusImprovementCampaign.delivered(c,pin,signal)}
                    message=campaign?:"Independent diagnosis authenticated. Selecting an intervention prepares a separate next experiment."
                    if(campaign!=null)refresh()
                }catch(cancel:CancellationException){throw cancel}
                catch(problem:Exception){message=problem.message?:"Diagnosis could not be authenticated"}
                finally{active=null}
            }
        }
    }
    Text(report?.let{it.getString("state")+" · "+it.getString("reason")} ?: "Independent evaluation pending")
    NexusQualificationAuthorityUi(pin.profile)
    NexusIndependentImpactUi(pin.profile,pin.sha,active==null)
    diagnosis?.let{data->
        Text("Retained independent diagnosis · ${data.getJSONArray("findings").length()} findings · ${data.getJSONArray("unknowns").length()} unresolved explanations")
        Text("Authority and evidence are checked again before an intervention is selected. Fresh teaching approval and independent successor qualification are still required.",
            style=MaterialTheme.typography.bodySmall)
        if(!interventionSource)Text("A retained signed learning journal is needed for these interventions. Complete an approved recovery job first; imported embedded provenance does not recreate a historical journal.",style=MaterialTheme.typography.bodySmall)
        for(action in NexusLearningDiagnosis.actions(data)){
            val kind=action.getString("kind")
            val components=action.getJSONArray("components").let{a->(0 until a.length()).joinToString{a.getString(it)}}
            val description=when(kind){
                "selective-refinement"->"Select targeted refinement of $components"
                "component-expansion"->"Select the measured component expansion of $components"
                "collect-independent-evidence"->"Collect additional independent evidence"
                "repair-observation"->"Investigate the output observation"
                "matched-dependency-investigation"->"Compare the matched interpreter and producer combinations"
                else->"Conduct a controlled diagnostic experiment"
            }
            if(NexusLearningDiagnosis.executable(pin.profile,action))TextButton(enabled=active==null&&interventionSource,onClick={
                val signal=CancellationSignal();active=signal
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){NexusLearningDiagnosis.select(c,pin,action.getString("id"),signal)}
                        message="Trial retained. The next experiment is selected; approve its new teaching evidence to proceed."
                        refresh()
                    }catch(cancel:CancellationException){throw cancel}
                    catch(problem:Exception){message=problem.message?:"The diagnosed intervention could not be selected"}
                    finally{active=null}
                }
            }){Text(description)}else Text(description+" · investigation remains necessary",style=MaterialTheme.typography.bodySmall)
        }
    }
    Text("After activation, an authorized monitoring replay can restore the retained baseline if it measures regression.",style=MaterialTheme.typography.bodySmall)
    report?.let{data->
        if(data.has("interventionUnavailable"))Text("Component diagnosis incomplete · "+data.getString("interventionUnavailable"))
        data.optJSONObject("intervention")?.let{result->
            Text(result.getString("scope"))
            val effects=result.getJSONArray("effects")
            for(i in 0 until effects.length()){
                val e=effects.getJSONObject(i)
                Text(e.getString("component")+" · "+e.getInt("signReversals")+" interactions across works and measures")
                for(name in listOf("improved","worsened")){
                    val a=e.getJSONArray(name)
                    if(a.length()>0)Text(name+" consistently · "+(0 until a.length()).joinToString{a.getString(it)})
                }
                if(e.getBoolean("isolatedRegression"))Text("An isolated substitution increased error.")
            }
            if(!result.has("selectiveRetry"))Text("No unique component supported for a selective retry.")
            else TextButton(enabled=active==null,onClick={
                val signal=CancellationSignal()
                active=signal
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){
                            NexusIntegratedExecutables.retryFocus(c,pin,data,signal)
                        }
                        refresh()
                    }catch(cancel:CancellationException){throw cancel}
                    catch(e:Exception){message=e.message?:"Unable to select refinement"}
                    finally{active=null}
                }
            }){Text("Manual experiment: archive trial and focus next approved learning on "+result.getString("selectiveRetry"))}
        }
        if(data.has("retryComponent"))TextButton(enabled=active==null,onClick={
            val signal=CancellationSignal()
            active=signal
            scope.launch{
                try{
                    withContext(Dispatchers.IO){NexusIntegratedExecutables.retryFocus(c,pin,data,signal)}
                    refresh()
                }catch(e:CancellationException){throw e}
                catch(e:Exception){message=e.message?:"Retry unavailable"}
                finally{active=null}
            }
        }){Text("Manual experiment: archive trial and try "+data.getString("retryComponent")+" in the next approved job")}
        data.optJSONObject("assessment")?.let{
            if(it.has("novelWins"))Text("Unfamiliar wins "+it.getInt("novelWins")+" · critical defects "+it.getJSONArray("critical").length())
        }
        data.optJSONObject("qualification")?.getJSONObject("verification")?.let{q->
            Text("Independent qualification · "+q.getJSONArray("scope").length()+" capabilities · "+q.getString("activation").replace('_',' '))
        }
        if(data.has("independence"))Text(data.getString("independence"))
        val results=data.optJSONArray("measurements")
        var index by remember(pin.sha){mutableStateOf(0)}
        if(results!=null&&results.length()>0&&data.has("independence")){
            index.coerceIn(0,results.length()-1).let{i->
                val m=results.getJSONObject(i)
                TextButton(onClick={index=(i+1)%results.length()}){Text("Case ${i+1} of ${results.length()} · next")}
                Text(m.getString("purpose")+" · "+m.getString("case").take(12))
                val a=m.optJSONObject("before")
                val z=m.optJSONObject("after")
                if(a!=null&&z!=null){
                    Text(a.getString("scope"))
                    val before=a.getJSONObject("errors")
                    val after=z.getJSONObject("errors")
                    for(k in before.keys())Text(k+" · "+before.get(k)+" → "+after.get(k))
                }
            }
        }
    }
    report?.optJSONArray("measurements")?.let{cases->
        if(pin.profile in setOf("E01","E02")&&cases.length()>0){
            var show by remember(pin.sha){mutableStateOf(0)}
            val i=show.coerceIn(0,cases.length()-1)
            val row=cases.getJSONObject(i)
            val a=row.optJSONObject("before")?.optJSONObject("canvas")
            val z=row.optJSONObject("after")?.optJSONObject("canvas")
            TextButton(onClick={show=(i+1)%cases.length()}){Text("Render ${i+1} of ${cases.length()} · next")}
            if(a!=null&&z!=null){
                Text("Original-size errors · ${a.getInt("width")} × ${a.getInt("height")} · "+row.getString("purpose"))
                z.optJSONObject("scene")?.let{Text(NexusSceneGoals.summary(it))}
                for(k in NexusCanvasFidelity.dimensions)Text(k+" · "+a.getJSONObject("errors").getLong(k)+" → "+z.getJSONObject("errors").getLong(k))
            }else Text("Original-size measurement unavailable")
        }
    }
    if(message.isNotEmpty())Text(message)
    if(active==null){
        TextButton(onClick={qualificationPicker.launch(arrayOf("application/json","application/octet-stream","text/plain"))}){Text("Attach evaluator outcome or qualification")}
        TextButton(onClick={diagnosisPicker.launch(arrayOf("application/json","application/octet-stream","text/plain"))}){Text("Attach independent diagnosis")}
        TextButton(onClick={run(true)}){Text("Compare with frozen cases")}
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
    var restart by remember(profile){mutableStateOf("")}
    var expanded by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    LaunchedEffect(profile){
        restart=withContext(Dispatchers.IO){store.acquisition(c,profile)?.optString("optimizerOrigin").orEmpty()}
        val selection=withContext(Dispatchers.IO){
            Triple(store.hasRetainedState(c,profile)&&store.acquisition(c,profile)!=null,
                store.focus(c,profile),store.suggestedFocus(c,profile))
        }
        enabled=selection.first
        focus=selection.second
        suggestion=selection.third
    }
    if(!enabled)return
    if(restart.isNotEmpty()){
        Text(restart+" Use the same architecture and a fresh comparison suite.")
        return
    }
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
    var pair by remember{mutableStateOf(NexusWritingWindows.choices.first())}
    var context by remember{mutableStateOf(pair.first.toString())}
    var decoder by remember{mutableStateOf(pair.second.toString())}
    var expanded by remember{mutableStateOf(false)}
    var problem by remember{mutableStateOf("")}
    LaunchedEffect(Unit){
        pair=withContext(Dispatchers.IO){NexusIntegratedExecutables.writingWindow(c)}
        context=pair.first.toString();decoder=pair.second.toString()
    }
    TextButton(onClick={expanded=!expanded}){Text("Minimum request window · ${pair.first} in / ${pair.second} out")}
    if(expanded){
        Text("For a new learning job only. Existing windows never shrink. Larger attention windows cost more memory and time. The seven teaching stages keep their original sample lengths.")
        for((i,limits) in NexusWritingWindows.choices.withIndex()){
            TextButton(onClick={scope.launch{
                try{
                    withContext(Dispatchers.IO){NexusIntegratedExecutables.selectWritingExtent(c,i)}
                    pair=limits;context=limits.first.toString();decoder=limits.second.toString();expanded=false
                }catch(e:CancellationException){throw e}
                catch(e:Exception){problem=e.message?:"Cannot change the window during learning"}
            }}){Text("${limits.first} context tokens · ${limits.second} decoder positions")}
        }
        OutlinedTextField(value=context,onValueChange={context=it},label={Text("Custom context tokens")},singleLine=true)
        OutlinedTextField(value=decoder,onValueChange={decoder=it},label={Text("Custom decoder positions")},singleLine=true)
        TextButton(onClick={scope.launch{
            try{
                val next=(context.toIntOrNull()?:error("Enter the context token count")) to
                    (decoder.toIntOrNull()?:error("Enter the decoder position count"))
                require(NexusWritingWindows.valid(next)){"Use positive multiples of 128, at least 2944 context and 256 decoder positions."}
                withContext(Dispatchers.IO){NexusIntegratedExecutables.selectWritingWindow(c,next.first,next.second)}
                pair=next;problem="";expanded=false
            }catch(e:CancellationException){throw e}
            catch(e:Exception){problem=e.message?:"The requested window is unavailable"}
        }}){Text("Use custom window")}
        Text("Larger custom windows are admitted against actual native resource grants.")
        if(problem.isNotBlank())Text(problem)
    }
}

@Composable
internal fun NexusProbeUi(profile:String){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var spec by remember(profile){mutableStateOf<JSONObject?>(null)}
    var brief by remember(profile){mutableStateOf("")}
    var argument by remember(profile){mutableStateOf("")}
    var statement by remember(profile){mutableStateOf("")}
    var truth by remember(profile){mutableStateOf("")}
    var creator by remember(profile){mutableStateOf(NexusCreatorCaseDraft())}
    var monitor by remember(profile){mutableStateOf(false)}
    var allow by remember(profile){mutableStateOf(false)}
    LaunchedEffect(profile){monitor=withContext(Dispatchers.IO){NexusIntegratedExecutables.hasMonitor(c,profile)}}
    val purposes=listOf("preserve","novel","difficult")
    var purpose by remember(profile){mutableStateOf(0)}
    var pending by remember{mutableStateOf<CancellationSignal?>(null)}
    var message by remember{mutableStateOf("")}
    var expanded by remember{mutableStateOf(false)}
    val args=when(profile){
        "E03"->"Construction description" to "Relative width height depth"
        "E04"->"Frames per second" to "Total horizontal and vertical travel in frame units"
        "E05"->"Score" to ""
        "E06"->"Phone IDs separated by spaces, or leave empty" to "Optional singing notes as Hz/samples pairs"
        "E07"->"Plan" to "entailed, contradicted or unknown"
        "E08"->"" to "Foreground rectangle · left top right bottom, 0 to 1"
        "E09"->"" to ""
        else->return
    }
    DisposableEffect(Unit){onDispose{pending?.cancel()}}
    LaunchedEffect(profile){spec=withContext(Dispatchers.IO){NexusIntegratedExecutables.probeReview(c,profile)}}
    fun update(saved:()->Unit={},action:(CancellationSignal)->JSONObject){
        if(pending!=null)return
        val signal=CancellationSignal()
        pending=signal
        scope.launch{
            try{message="";spec=withContext(Dispatchers.IO){action(signal)};saved()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.message?:"Case incomplete"}
            finally{pending=null}
        }
    }
    fun reserve(uri:android.net.Uri?){
        val why=purposes[purpose]
        if(profile=="E09"){
            val draft=creator
            update(saved={
                if(creator==draft)creator=NexusCreatorCaseDraft()
                message="Comparison case saved. Independent review is separate."
            }){signal->
                val entry=draft.lower(why)
                NexusProductionComparison.reserve(c,profile,why,entry.brief,entry.kind,entry.expected,"",null,signal)
            }
            return
        }
        val inputs=listOf(brief,argument,truth,statement)
        update{NexusProductionComparison.reserve(c,profile,why,inputs[0],inputs[1],inputs[2],inputs[3],uri,it)}
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)reserve(uri)}
    val frozen=spec?.optBoolean("automatic")==true
    TextButton(onClick={expanded=!expanded}){Text("Compare learned revisions"+if(frozen)" · frozen" else "")}
    if(!expanded)return
    if(monitor)NexusProductionHistoryUi(profile,pending==null)
    if(monitor)TextButton(enabled=pending==null,onClick={
        val signal=CancellationSignal();pending=signal
        scope.launch{
            try{message=withContext(Dispatchers.IO){NexusIntegratedExecutables.monitor(c,profile,signal)}}
            catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.message?:"Replay unavailable"}
            finally{pending=null}
        }
    }){Text("Replay the active revision against its acceptance evidence")}
    Text("Use fresh development cases outside both training and independent review. For activation reserve two of each kind. "+
        when(profile){
            "E03"->"Check vertex neighborhoods for disconnected or branching sheets, binding and proportions. Hidden anatomy remains unverified."
            "E04"->"Short-range screen motion only. Contact mechanics unverified."
            "E05"->"New cases compare delivered stereo WAV against the whole recording, one section at a time. Choose a similar duration to the production window. Long arrangements need their separate review."
            "E06"->"Include speech and singing. New cases use the delivered stereo WAV and a complete PCM16 recording at the signed clock. Acoustic changes and note errors do not verify intelligibility or speaker identity."
            "E07"->"Include all three answers. Entailment only. Long-form writing unverified."
            "E08"->"Annotated foreground only. Canonical decisions unchanged."
            else->"Include at least one relationship between fields. These cases compare proposals, not how the resulting Knowledge works downstream."
        })
    NexusComparisonRoster(spec,false)
    if(!frozen&&profile=="E06"){
        TextButton(enabled=pending==null,onClick={
            val signal=CancellationSignal();pending=signal
            scope.launch{
                try{
                    val clock=withContext(Dispatchers.IO){
                        val voice=checkNotNull(NexusIntegratedExecutables.current(c,profile,signal)){"Learn a baseline first"}
                        NexusDevelopmentAudio.clock(c,voice.binding,signal)
                    }
                    message="Use a stereo 16-bit PCM WAV at "+clock+" Hz."
                }catch(e:CancellationException){throw e}
                catch(e:Exception){message=e.message?:"Voice recording format unavailable"}
                finally{pending=null}
            }
        }){Text("Show the current Voice recording format")}
    }
    if(!frozen){
        if(profile=="E09")NexusCreatorDevelopmentEditor(creator,pending==null){creator=it;message=""}
        else OutlinedTextField(brief,{brief=it},label={Text(if(profile=="E07")"Premise" else "Instruction")})
        if(args.first.isNotEmpty())OutlinedTextField(argument,{argument=it},label={Text(args.first)})
        if(profile=="E07")OutlinedTextField(statement,{statement=it},label={Text("Statement to assess")})
        if(args.second.isNotEmpty())OutlinedTextField(truth,{truth=it},label={Text(args.second)})
        TextButton(enabled=pending==null,onClick={purpose=(purpose+1)%3}){Text(purposes[purpose]+" · switch case type")}
        val hasRequest=if(profile=="E09")creator.brief.isNotBlank() else brief.isNotBlank()
        OutlinedButton(enabled=pending==null&&hasRequest,onClick={
            when(profile){
                "E05","E06"->picker.launch(arrayOf("audio/*"))
                "E08"->picker.launch(arrayOf("image/*"))
                else->reserve(null)
            }
        }){Text(when(profile){
            "E05"->"Reserve 16 kHz stereo PCM WAV"
            "E06"->"Reserve a matching stereo WAV"
            "E08"->"Reserve an opaque image"
            else->"Reserve case"
        })}
    }
    spec?.let{old->
        NexusJointActivationUi(profile,old,pending==null){change->update(action=change)}
        TextButton(enabled=pending==null,onClick={update{NexusProductionComparison.configure(c,profile,old,false)}}){
            Text(if(frozen)"Unlock before learning" else "Remove last case")
        }
        if(!frozen)Row{
            Checkbox(checked=allow,onCheckedChange={allow=it},enabled=pending==null)
            Text("Activate only after two unfamiliar wins, no measured regressions and independent qualification of the affected operations and dependencies.")
        }
        if(frozen&&profile=="E06")OutlinedButton(enabled=pending==null,onClick={
            update(saved={message="Retained Voice controller comparison prepared. The accepted edition remains in use unless the new candidate passes review."}){signal->
                NexusIntegratedLearning.refreshVoiceController(c,old,signal)
                checkNotNull(NexusIntegratedExecutables.probeReview(c,"E06"))
            }
        }){Text("Review upgraded Voice controller without retraining")}
        if(frozen&&profile=="E07")OutlinedButton(enabled=pending==null,onClick={
            update(saved={message="Retained Writer controller comparison prepared. Compare complete documents through independent review; the accepted edition remains in use."}){signal->
                NexusIntegratedLearning.refreshWriterController(c,old,signal)
                checkNotNull(NexusIntegratedExecutables.probeReview(c,"E07"))
            }
        }){Text("Review upgraded Writer controller without retraining")}
        if(!frozen)Button(enabled=pending==null,onClick={update{NexusProductionComparison.configure(c,profile,old,true,allow)}}){
            Text("Freeze and compare the next trial")
        }
    }
    if(message.isNotEmpty())Text(message)
}
