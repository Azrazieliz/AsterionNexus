package com.asterion.nexus

import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

class NexusArrangementActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))
        require(pin.kind=="integrated"&&pin.profile in setOf("E05","E06"))
        if(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)){
            if(intent.hasExtra(NexusMeasuredProduction.EXTRA)||intent.hasExtra(NexusControlAssetWork.EXTRA)){finish();return}
            val project=intent.getStringExtra("project").orEmpty()
            setContent{NexusSkin{if(pin.profile=="E06")SignedVoice(pin,project) else SignedSound(pin,project)}}
        }else setContent{NexusSkin{if(pin.profile=="E06")NexusVoicePhraseEditor(this@NexusArrangementActivity,pin) else Arrange(pin)}}
    }
    @Composable private fun SignedSound(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        var reload by remember(pin,project){mutableIntStateOf(0)}
        var options by remember(pin,project){mutableStateOf<NexusSignedTaskReader.Choices<NexusSignedSound.Task>?>(null)}
        var chosen by remember(pin,project,reload){mutableStateOf<NexusSignedSound.Task?>(null)}
        var saved by remember(pin,project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        var status by remember(pin,project){mutableStateOf("")}
        var active by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
        DisposableEffect(pin,project){onDispose{active?.cancel()}}
        LaunchedEffect(pin,project,reload){
            val scan=CancellationSignal()
            options=null
            try{options=runInterruptible(Dispatchers.IO){NexusSignedSound.choices(applicationContext,project,scan)}}
            catch(stop:CancellationException){throw stop}
            catch(_:Exception){status="Could not read the approved sound tasks."}
            catch(_:LinkageError){status="The admitted native runtime is not available."}
            finally{scan.cancel()}
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Workspace")}
            Text("Create sound",style=MaterialTheme.typography.headlineSmall)
            val listing=options
            if(listing==null&&status.isBlank())Text("Checking signed Knowledge…")
            else if(listing!=null && listing.tasks.isEmpty())Text("No signed E05 sound task was found. Use an instruction and exact clock, plus an ordered score for multiple sections.")
            if((listing?.unavailable?:0)>0)Text("Some retained files could not be used. No sound or score was substituted.")
            for(task in listing?.tasks.orEmpty()){
                val title=task.title+" · "+task.bpm+" BPM · "+task.score.size+" section(s) · "+task.bars+" bar(s) each · "+task.pin.revision.take(10)
                OutlinedButton(enabled=active==null,onClick={chosen=task;saved=null;status=""}){
                    Text(if(chosen==task)"Selected: "+title else title)
                }
            }
            Button(enabled=chosen!=null && active==null,onClick={
                val selected=chosen?:return@Button
                if(active!=null)return@Button
                val signal=CancellationSignal();active=signal;saved=null;status="Rendering sound…"
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){NexusSignedSound.run(applicationContext,pin,project,selected,signal)}
                        signal.throwIfCanceled();saved=result;status="WAV saved."
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed audio windows are retained." else e.message?:"Could not create this WAV."}
                    catch(_:LinkageError){status="The admitted native runtime is not available."}
                    finally{if(active===signal)active=null}
                }
            }){Text("Run")}
            if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
            if(status.isNotBlank())Text(status)
            saved?.let{result->Button(onClick={startActivity(NexusExecutableResultsActivity.focus(
                this@NexusArrangementActivity,NexusResultIndex.media(result)))}){Text("Listen to saved WAV")}}
            TextButton(enabled=active==null,onClick={status="";reload++}){Text("Refresh Knowledge")}
            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusArrangementActivity,pin.profile,project))}){Text("Saved sounds")}
        }
    }

    @Composable private fun SignedVoice(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        var reload by remember(pin,project){mutableIntStateOf(0)}
        var options by remember(pin,project){mutableStateOf<NexusSignedTaskReader.Choices<NexusSignedVoice.Task>?>(null)}
        var chosen by remember(pin,project,reload){mutableStateOf<NexusSignedVoice.Task?>(null)}
        var saved by remember(pin,project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        var status by remember(pin,project){mutableStateOf("")}
        var active by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
        DisposableEffect(pin,project){onDispose{active?.cancel()}}
        LaunchedEffect(pin,project,reload){
            val scan=CancellationSignal()
            options=null
            try{options=runInterruptible(Dispatchers.IO){NexusSignedVoice.choices(applicationContext,pin,project,scan)}}
            catch(stop:CancellationException){throw stop}
            catch(_:Exception){status="Could not read the approved Voice tasks or current Voice edition."}
            catch(_:LinkageError){status="The admitted native runtime is not available."}
            finally{scan.cancel()}
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Workspace")}
            Text("Create a voice performance",style=MaterialTheme.typography.headlineSmall)
            val listing=options
            if(listing==null&&status.isBlank())Text("Checking signed Knowledge…")
            else if(listing!=null && listing.tasks.isEmpty())Text("No approved K01 was found with a spoken phrase bound to this exact Voice edition. A character name or study label is not a script.")
            if((listing?.unavailable?:0)>0)Text("Some retained files could not be used. No other voice, recording or script was used.")
            for(task in listing?.tasks.orEmpty()){
                val title=task.title+" · "+task.pin.revision.take(10)
                OutlinedButton(enabled=active==null,onClick={chosen=task;saved=null;status=""}){
                    Text(if(chosen==task)"Selected: "+title else title)
                }
            }
            chosen?.let{Text(it.text)}
            Button(enabled=chosen!=null && active==null,onClick={
                val selected=chosen?:return@Button
                if(active!=null)return@Button
                val signal=CancellationSignal();active=signal;saved=null;status="Rendering voice…"
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){NexusSignedVoice.run(applicationContext,pin,project,selected,signal)}
                        signal.throwIfCanceled();saved=result;status="WAV saved. Listen to check the words and timing."
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(e:Exception){status=if(signal.isCanceled)"Stopped. Any completed native work is retained." else e.message?:"Could not create this WAV."}
                    catch(_:LinkageError){status="The admitted native runtime is not available."}
                    finally{if(active===signal)active=null}
                }
            }){Text("Run")}
            if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
            if(status.isNotBlank())Text(status)
            saved?.let{result->Button(onClick={startActivity(NexusExecutableResultsActivity.focus(
                this@NexusArrangementActivity,NexusResultIndex.media(result)))}){Text("Listen to saved WAV")}}
            TextButton(enabled=active==null,onClick={status="";reload++}){Text("Refresh Knowledge")}
            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusArrangementActivity,pin.profile,project))}){Text("Saved Voice performances")}
        }
    }

    @Composable private fun Arrange(pin:NexusPrivateReviewSource.Binding){
        val scope=rememberCoroutineScope()
        var brief by remember{mutableStateOf("")}
        var score by remember{mutableStateOf("")}
        var search by remember{mutableStateOf(false)}
        var barMemory by remember{mutableStateOf(false)}
        var maximum by remember{mutableStateOf("256")}
        var tempo by remember{mutableStateOf("120")}
        var beats by remember{mutableStateOf("4")}
        var bars by remember{mutableStateOf("1")}
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        val simpleTask = permit == null && intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK, false)
        var details by remember { mutableStateOf(false) }
        val showDetails = !simpleTask || details
        var seed by remember{mutableStateOf(if(permit==null)"1" else "0")}
        var status by remember{mutableStateOf("")}
        var chosen by remember{mutableStateOf<JSONObject?>(null)}
        var artists by remember{mutableStateOf(emptyList<JSONObject>())}
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        var retaking by remember{mutableStateOf(false)}
        var completed by remember(pin){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        var inspection by remember(pin,permit){mutableIntStateOf(0)}
        val inspectSignal=remember(pin,permit,inspection){CancellationSignal()}
        var inspecting by remember(inspectSignal){mutableStateOf(true)}
        var snapshot by remember(inspectSignal){mutableStateOf<NexusSoundEstimate.Snapshot?>(null)}
        var notice by remember(inspectSignal){mutableStateOf("")}
        var knowledgeNotice by remember(pin){mutableStateOf("")}
        DisposableEffect(pin){onDispose{job?.cancel()}}
        DisposableEffect(inspectSignal){onDispose{inspectSignal.cancel()}}
        LaunchedEffect(inspectSignal){
            try{
                snapshot=withContext(Dispatchers.IO){
                    NexusSoundEstimate.inspect(applicationContext,pin,permit,inspectSignal)
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){notice=NexusAudioReadiness.advice(e)?:
                "Could not read this edition’s limits. Recheck the workspace or resume an already saved take."}
            catch(_:LinkageError){notice="The native Sound runtime is unavailable."}
            finally{inspecting=false}
        }
        LaunchedEffect(pin,permit){
            if(permit==null)try{
                artists=withContext(Dispatchers.IO){NexusVisualKnowledge.list(applicationContext,"E05")
                    .onEach{NexusVisualKnowledge.label(it)}}
            }catch(e:CancellationException){throw e}
            catch(_:Exception){knowledgeNotice="Artist Knowledge is unavailable. No artist is selected."}
            catch(_:LinkageError){knowledgeNotice="The Artist runtime is unavailable. No artist is selected."}
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                TextButton(onClick={finish()}){Text("‹  Workspace")}
                Text(if(simpleTask)"Create sound" else "Arrange a score",style=MaterialTheme.typography.headlineSmall)
                val full=snapshot?.fullArrangement==true
                if(permit!=null)Text("Reviewed route · fixed seed 0 and pinned Knowledge. Use distinct phrases, fixed ends and a middle section with alternatives. The ending may reprise the opening. "+
                    if(full)"Search and bar memory are available together or separately." else "Use the general edition for whole-form search and bar memory.")
                Text(if(showDetails)
                    "Use one section per line. Separate optional alternatives with |. The acquired form and score heads must agree to replace the first choice. Tempo controls section boundaries. Timing inside a phrase depends on learning."
                else "Describe what you want to hear. Nexus uses your words for one short section with the current timing. Sound options lets you add more sections.")
                val idle=job==null&&!retaking
                if(showDetails&&brief.isBlank()&&score.isBlank())TextButton(enabled=idle,onClick={
                    brief="Soft felt piano over brushed drums"
                    score=if(permit==null)"D minor, bass pulse and a rising piano line"
                        else "Low piano pulse\nHigh reply | Brushes answer\nLow piano pulse"
                }){Text("Start with an editable score")}
                if(permit==null)NexusAssetBriefPanel(this@NexusArrangementActivity,pin,idle,
                    useDirection=if(brief.isBlank())({text:String->brief=text})else null,
                    useScore={old->
                        if(brief.isBlank()&&score.isBlank()){
                            brief=old.brief;score=old.parts;tempo=old.bpm.toString()
                            beats=old.beats.toString();bars=old.bars.toString()
                            status="Score and timing copied into this draft. Choose the seed and any approved Knowledge yourself."
                        }else status="Your current draft is not blank. It was kept."
                    },allowScopedSound=true,soundBusyChanged={retaking=it})
                OutlinedTextField(brief,{brief=it},enabled=idle,label={Text("Sound brief")})
                if(showDetails)snapshot?.layout?.let{layout->
                    val used=NexusCorpusProtocol.utf8(brief.trim()).size
                    val floor=layout.briefFloor
                    val help=when{
                        floor==null->"Brief: $used UTF-8 bytes. The edition checks the full text."
                        !layout.merges->"Brief: $used of $floor UTF-8 bytes."
                        else->"Brief: $used UTF-8 bytes. Above $floor, fit depends on this edition’s tokenizer."
                    }
                    Text("$help Each score choice: up to ${layout.phraseBytes} UTF-8 bytes.",style=MaterialTheme.typography.bodySmall)
                }
                if(showDetails)OutlinedTextField(score,{score=it},enabled=idle,minLines=3,
                    label={Text(if(simpleTask)"Score sections (optional)" else "Score sections")},
                    supportingText=if(simpleTask){{Text("Leave blank for one section from your brief.")}}else null)
                else if(score.isNotBlank())Text("Using your saved or edited score. Open Sound options to review it.")
                if(simpleTask)TextButton(onClick={details=!details},enabled=idle){
                    Text(if(details)"Hide sound options" else "Sound options")
                }
                if(showDetails) {
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        OutlinedTextField(tempo,{tempo=it},Modifier.weight(1f),enabled=idle,label={Text("BPM")})
                        OutlinedTextField(beats,{beats=it},Modifier.weight(1f),enabled=idle,label={Text("Beats")})
                        OutlinedTextField(bars,{bars=it},Modifier.weight(1f),enabled=idle,label={Text("Bars each")})
                    }
                    OutlinedTextField(seed,{seed=it.take(128)},enabled=idle&&permit==null,label={Text("Seed")})
                    if(knowledgeNotice.isNotEmpty())Text(knowledgeNotice)
                    for(a in artists)Row{
                        Checkbox(chosen===a,{chosen=if(it)a else null},enabled=idle)
                        Text(NexusVisualKnowledge.label(a))
                    }
                    if(permit==null||full)Row{
                        Checkbox(search,{search=it},enabled=idle)
                        Text("Reconsider earlier sections across the whole score. Keep up to four paths including the original. This can take up to 16 scoring calls per section.")
                    }
                    if(permit==null||full)Row{
                        Checkbox(barMemory,{barMemory=it},enabled=idle)
                        Text("Follow the previous bar · use 2 or more bars per section. Compare two generated continuations at matching beats and keep the closer rhythm only if tone and the join hold up. Short tails and section reprises use one pass.")
                    }
                    OutlinedTextField(maximum,{maximum=it.take(4)},enabled=idle,label={Text("Limit per WAV in MiB · 1–4096")})
                }
                val approved=maximum.toLongOrNull()?.takeIf{it in 1L..4096L}
                val taskScore=remember(simpleTask,brief,score){NexusSoundEstimate.taskScore(simpleTask,brief,score)}
                val plan=remember(snapshot,brief,taskScore,tempo,beats,bars,approved,barMemory,permit){
                    NexusSoundEstimate.preview(snapshot,brief,taskScore.score,tempo,beats,bars,approved,barMemory,permit!=null)
                }
                val preflightProblem=taskScore.problem?:plan.problem
                if(inspecting)Text(if(simpleTask)"Checking this Sound edition…" else "Reading this edition’s clock and limits…")
                if(notice.isNotEmpty())Text(notice)
                if(showDetails&&plan.summary.isNotEmpty())Text(plan.summary)
                preflightProblem?.let{problem->
                    Text(if(!showDetails&&taskScore.fromBrief&&(problem.startsWith("Shorten the sound brief")||
                        problem.startsWith("Section 1: keep each choice")))
                        "This description is too long for one section. Shorten it or add a shorter score in Sound options."
                    else problem,color=MaterialTheme.colorScheme.error)
                }
                if(showDetails)Text("Keep all settings, including the WAV limit, unchanged to resume. Available space is checked again before writing.",
                    style=MaterialTheme.typography.bodySmall)
                if(!inspecting&&idle&&(showDetails||notice.isNotEmpty()))TextButton(onClick={inspection++}){
                    Text(if(simpleTask)"Check again" else "Refresh limits and free space")
                }
                if(idle)Button(enabled=!inspecting&&preflightProblem==null&&approved!=null&&brief.isNotBlank()&&
                    taskScore.score.isNotBlank()&&seed.isNotBlank()&&(!taskScore.fromBrief||snapshot!=null),onClick={
                    if(job!=null||retaking)return@Button
                    // Bind the exact brief and the same resolved score that
                    // passed preflight, without changing any renderer gate.
                    val direction=brief.trim()
                    val lines=NexusSoundEstimate.lines(taskScore.score)
                    val options=listOf(tempo,beats,bars).map{it.trim().toInt()}
                    val fixedSeed=seed
                    val artist=chosen
                    val useSearch=search
                    val useBarMemory=barMemory
                    val limit=requireNotNull(approved) shl 20
                    val signal=CancellationSignal()
                    job=signal;completed=null
                    status=if(simpleTask)"Preparing your sound…" else "Opening the acquired Sound edition"
                    scope.launch{
                        try{
                            val saved=withContext(Dispatchers.IO){
                                NexusArrangement.run(applicationContext,pin,direction,lines,options[0],options[1],options[2],
                                    fixedSeed,artist,signal,useSearch,limit,project=intent.getStringExtra("project"),
                                    permit=permit,barMemory=useBarMemory){step->
                                    scope.launch(Dispatchers.Main){if(job===signal)status=step}
                                }
                            }
                            completed=saved
                            status="Saved ${saved.name} · ${saved.bytes} bytes"
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed windows retained." else NexusAudioReadiness.advice(e)?:e.message?:"Arrangement incomplete"}
                        catch(_:LinkageError){status="Native runtime unavailable"}
                        finally{job=null}
                    }
                }){Text(if(simpleTask)"Create sound" else "Generate or resume")}
                else if(job!=null)TextButton(onClick={job?.cancel()}){Text("Stop and keep progress")}
                Text(status)
                completed?.let{saved->
                    Button(onClick={startActivity(NexusExecutableResultsActivity.focus(this@NexusArrangementActivity,
                        NexusResultIndex.media(saved)))}){Text("Listen to this WAV or export")}
                }
                TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusArrangementActivity,pin.profile,intent.getStringExtra("project").orEmpty()))}){Text("Open results and export")}
            }
        }
    }
}
