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
    companion object{const val ELAPSED_SOUND="com.asterion.nexus.elapsed-sound"
        const val SIGNED_AUDIO_TASK="com.asterion.nexus.signed-audio-task"
        const val ORIGINAL_ENSEMBLE="com.asterion.nexus.original-ensemble"}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))
        require(pin.kind=="integrated"&&pin.profile in setOf("E05","E06"))
        val claimsReview=intent.hasExtra(NexusMeasuredProduction.EXTRA)||intent.hasExtra(NexusControlAssetWork.EXTRA)
        val ordinary=intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)
        if(ordinary&&claimsReview){finish();return}
        setContent{NexusSkin{
            when{
                intent.getBooleanExtra(ORIGINAL_ENSEMBLE,false)&&pin.profile=="E05"&&!claimsReview->Surface(Modifier.fillMaxSize()){
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                        NexusOriginalEnsembleEditor(applicationContext,pin,intent.getStringExtra("project").orEmpty(),
                            onListen={item->NexusFileOpen.open(this@NexusArrangementActivity,NexusLibraryProvider.uriForItem(applicationContext,item),item.mime,item.displayName)}){finish()}
                    }
                }
                ordinary&&intent.getBooleanExtra(SIGNED_AUDIO_TASK,false)->NexusApprovedAudioScreen(this@NexusArrangementActivity,pin,intent.getStringExtra("project").orEmpty())
                ordinary->Surface(Modifier.fillMaxSize()){
                    Column(Modifier.fillMaxSize().safeDrawingPadding()){
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            NexusFloatingAction("Back","Back to Astra"){finish()}
                            TextButton(onClick={startActivity(NexusExecutableLearningActivity.training(this@NexusArrangementActivity,pin.profile,intent.getStringExtra("project"),""))}){Text("Training")}
                        }
                        NexusAudioStudio(this@NexusArrangementActivity,pin.profile,intent.getStringExtra("project"),true,requiredProducer=pin)
                    }
                }
                pin.profile=="E06"->NexusVoicePhraseEditor(this@NexusArrangementActivity,pin)
                else->Arrange(pin)
            }
        }}
    }
    @Composable private fun Arrange(pin:NexusPrivateReviewSource.Binding){
        val scope=rememberCoroutineScope()
        var brief by remember{mutableStateOf("")}
        var score by remember{mutableStateOf("")}
        var search by remember{mutableStateOf(false)}
        var barMemory by remember{mutableStateOf(false)}
        var maximum by remember{mutableStateOf("4096")}
        var tempo by remember{mutableStateOf("120")}
        var beats by remember{mutableStateOf("4")}
        var bars by remember{mutableStateOf("1")}
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        val timedEntry=permit==null&&intent.getBooleanExtra(ELAPSED_SOUND,false)
        var elapsed by remember{mutableStateOf(timedEntry)}
        var seconds by remember{mutableStateOf("5")}
        val simpleTask = permit == null && (timedEntry||intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK, false))
        var details by remember { mutableStateOf(false) }
        val showDetails = !simpleTask || details
        var seed by remember{mutableStateOf(if(permit==null)"1" else "0")}
        var status by remember{mutableStateOf("")}
        var chosen by remember{mutableStateOf<JSONObject?>(null)}
        var additionalArtists by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var artists by remember{mutableStateOf(emptyList<JSONObject>())}
        var methods by remember{mutableStateOf(emptyList<JSONObject>())}
        var selectedMethod by remember{mutableStateOf<JSONObject?>(null)}
        var missingMethod by remember{mutableStateOf(false)}
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        var retaking by remember{mutableStateOf(false)}
        var completed by remember(pin){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        var inspection by remember(pin,permit){mutableIntStateOf(0)}
        val inspectSignal=remember(pin,permit,inspection){CancellationSignal()}
        var inspecting by remember(inspectSignal){mutableStateOf(true)}
        var snapshot by remember(inspectSignal){mutableStateOf<NexusSoundEstimate.Snapshot?>(null)}
        var notice by remember(inspectSignal){mutableStateOf("")}
        var knowledgeNotice by remember(pin){mutableStateOf("")}
        val project=intent.getStringExtra("project").orEmpty()
        var savedDirections by remember(project){mutableStateOf(emptyList<NexusSoundDirectionStore.Direction>())}
        var showSavedDirections by remember{mutableStateOf(false)}
        var saveDirection by remember{mutableStateOf(false)}
        var directionTitle by remember{mutableStateOf("")}
        var draftArtistMissing by remember{mutableStateOf(false)}
        LaunchedEffect(project){savedDirections=withContext(Dispatchers.IO){NexusSoundDirectionStore.list(applicationContext,project)}}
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
                val loaded=withContext(Dispatchers.IO){NexusVisualKnowledge.list(applicationContext,"E05")
                    .onEach{NexusVisualKnowledge.label(it)} to NexusAudioMethodology.choices(applicationContext,project)}
                artists=loaded.first;methods=loaded.second
            }catch(e:CancellationException){throw e}
            catch(_:Exception){knowledgeNotice="Artist Knowledge is unavailable. No artist is selected."}
            catch(_:LinkageError){knowledgeNotice="The Artist runtime is unavailable. No artist is selected."}
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                TextButton(onClick={finish()}){Text("‹  Workspace")}
                Text(if(elapsed)"Create effects / ambience" else if(simpleTask)"Create sound" else "Arrange a score",style=MaterialTheme.typography.headlineSmall)
                val full=snapshot?.fullArrangement==true
                if(permit!=null)Text("Reviewed route · fixed seed 0 and pinned Knowledge. Use distinct phrases, fixed ends and a middle section with alternatives. The ending may reprise the opening. "+
                    if(full)"Search and bar memory are available together or separately." else "Use the general edition for whole-form search and bar memory.")
                if(permit==null)Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    FilterChip(!elapsed,{elapsed=false},label={Text("Music clock")},enabled=job==null&&!retaking)
                    FilterChip(elapsed,{elapsed=true;barMemory=false},label={Text("Elapsed time")},enabled=job==null&&!retaking)
                }
                Text(if(elapsed)"Choose a saved sound direction or enter one. Set the duration in seconds; no musical clock is required."
                else if(showDetails)
                    "Use one section per line. Separate optional alternatives with |. The acquired form and score heads must agree to replace the first choice. Tempo controls section boundaries. Timing inside a phrase depends on learning."
                else "Describe what you want to hear. Nexus uses your words for one short section with the current timing. Sound options lets you add more sections.")
                val idle=job==null&&!retaking
                if(permit==null){
                    OutlinedButton(enabled=idle,onClick={
                        startActivity(android.content.Intent(this@NexusArrangementActivity,NexusArrangementActivity::class.java)
                            .setData(NexusPrivateReviewSource.uri(this@NexusArrangementActivity,pin)).putExtra("project",project)
                            .putExtra(ORIGINAL_ENSEMBLE,true))
                    }){Text("Create original song or complete arrangement")}
                    TextButton(enabled=idle,onClick={
                        startActivity(android.content.Intent(this@NexusArrangementActivity,NexusArrangementActivity::class.java)
                            .setData(NexusPrivateReviewSource.uri(this@NexusArrangementActivity,pin)).putExtra("project",project)
                            .putExtra(NexusFirstUse.SIMPLE_TASK,true).putExtra(SIGNED_AUDIO_TASK,true))
                    }){Text("Open signed task")}
                }
                if(!elapsed&&showDetails&&brief.isBlank()&&score.isBlank())TextButton(enabled=idle,onClick={
                    brief="Soft felt piano over brushed drums"
                    score=if(permit==null)"D minor, bass pulse and a rising piano line"
                        else "Low piano pulse\nHigh reply | Brushes answer\nLow piano pulse"
                }){Text("Start with an editable score")}
                if(permit==null)NexusAssetBriefPanel(this@NexusArrangementActivity,pin,idle,
                    useDirection=if(brief.isBlank())({text:String->brief=text})else null,
                    useScore={old->
                        if(brief.isBlank()&&score.isBlank()){
                            brief=old.brief;score=old.parts
                            elapsed=old.durationUs!=null
                            if(elapsed){seconds=java.math.BigDecimal.valueOf(checkNotNull(old.durationUs),6).stripTrailingZeros().toPlainString();barMemory=false}
                            else{tempo=checkNotNull(old.bpm).toString();beats=checkNotNull(old.beats).toString();bars=checkNotNull(old.bars).toString()}
                            status="Sound direction and timing copied into this draft. Choose the seed and any approved Knowledge yourself."
                        }else status="Your current draft is not blank. It was kept."
                    },allowScopedSound=true,soundBusyChanged={retaking=it})
                if(permit==null){
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        OutlinedButton(enabled=idle&&savedDirections.isNotEmpty(),onClick={showSavedDirections=true}){Text("Saved directions")}
                        TextButton(enabled=idle&&brief.isNotBlank(),onClick={directionTitle="";saveDirection=true}){Text("Save direction")}
                    }
                    if(showSavedDirections)AlertDialog(onDismissRequest={showSavedDirections=false},title={Text("Choose a saved sound direction")},
                        text={
                            Column(Modifier.heightIn(max=300.dp).verticalScroll(rememberScrollState())){
                                for(d in savedDirections)Row{
                                    TextButton(modifier=Modifier.weight(1f),onClick={
                                        brief=d.brief;score=d.sections;elapsed=d.elapsed;seconds=d.seconds
                                        tempo=d.tempo;beats=d.beats;bars=d.bars;seed=d.seed
                                        search=d.search;barMemory=d.barMemory&&!d.elapsed
                                        chosen=artists.singleOrNull{it.optString("sha256")==d.artistSha}
                                        additionalArtists=d.additionalArtistShas.mapNotNull{sha->artists.singleOrNull{it.optString("sha256")==sha}}
                                        draftArtistMissing=(d.artistSha!=null&&chosen==null)||additionalArtists.size!=d.additionalArtistShas.size
                                        selectedMethod=methods.singleOrNull{it.optString("sha256")==d.methodologySha}
                                        missingMethod=d.methodologySha!=null&&selectedMethod==null
                                        if(draftArtistMissing||missingMethod)details=true
                                        showSavedDirections=false;status="Saved direction opened."
                                    }){Text(d.title)}
                                    TextButton(onClick={
                                        scope.launch{
                                            withContext(Dispatchers.IO){NexusSoundDirectionStore.remove(applicationContext,project,d)}
                                            savedDirections=savedDirections.filterNot{it==d}
                                        }
                                    }){Text("Remove")}
                                }
                            }
                        },confirmButton={TextButton(onClick={showSavedDirections=false}){Text("Close")}})
                    if(saveDirection)AlertDialog(onDismissRequest={saveDirection=false},title={Text("Save this direction")},
                        text={OutlinedTextField(directionTitle,{directionTitle=it},label={Text("Name")},singleLine=true)},
                        confirmButton={Button(enabled=directionTitle.isNotBlank()&&!draftArtistMissing&&!missingMethod,onClick={
                            val draft=NexusSoundDirectionStore.Direction(directionTitle.trim(),brief,score,elapsed,seconds,
                                tempo,beats,bars,seed,chosen?.getString("sha256"),search,barMemory,selectedMethod?.getString("sha256"),additionalArtists.map{it.getString("sha256")})
                            saveDirection=false
                            scope.launch{
                                try{
                                    savedDirections=withContext(Dispatchers.IO){
                                        NexusSoundDirectionStore.save(applicationContext,project,draft)
                                        NexusSoundDirectionStore.list(applicationContext,project)
                                    };status="Direction saved."
                                }catch(e:Exception){status=e.message?:"Direction not saved"}
                            }
                        }){Text("Save")}},dismissButton={TextButton(onClick={saveDirection=false}){Text("Cancel")}})
                }
                OutlinedTextField(brief,{brief=it},enabled=idle,label={Text("Sound direction")})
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
                    label={Text(if(elapsed)"Sound sections (optional)" else if(simpleTask)"Score sections (optional)" else "Score sections")},
                    supportingText=if(simpleTask){{Text("Leave blank for one section from your brief.")}}else null)
                else if(score.isNotBlank())Text("Using your saved or edited score. Open Sound options to review it.")
                if(simpleTask)TextButton(onClick={details=!details},enabled=idle){
                    Text(if(details)"Hide sound options" else "Sound options")
                }
                if(elapsed)OutlinedTextField(seconds,{seconds=it},enabled=idle,label={Text("Seconds per section")},singleLine=true)
                if(permit==null)NexusAudioMethodologyPicker(methods,selectedMethod,missingMethod,idle){row->
                    selectedMethod=row;missingMethod=false
                }
                if(showDetails) {
                    if(!elapsed)Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        OutlinedTextField(tempo,{tempo=it},Modifier.weight(1f),enabled=idle,label={Text("BPM")})
                        OutlinedTextField(beats,{beats=it},Modifier.weight(1f),enabled=idle,label={Text("Beats")})
                        OutlinedTextField(bars,{bars=it},Modifier.weight(1f),enabled=idle,label={Text("Bars each")})
                    }
                    OutlinedTextField(seed,{seed=it.take(128)},enabled=idle&&permit==null,label={Text("Seed")})
                    if(knowledgeNotice.isNotEmpty())Text(knowledgeNotice)
                    if(draftArtistMissing){
                        Text("The saved Artist edition is no longer selected. Choose its current edition or continue without one.",color=MaterialTheme.colorScheme.error)
                        TextButton(enabled=idle,onClick={draftArtistMissing=false;chosen=null;additionalArtists=emptyList()}){Text("Continue without Artist")}
                    }
                    for(a in artists)Row{
                        val selected=chosen===a||a in additionalArtists
                        Checkbox(selected,{checked->
                            if(checked){
                                if(chosen==null)chosen=a
                                else if(a!==chosen&&(NexusArtistReferenceDynamics.accepts(a)||a.optBoolean("artistAcquiredDescriptions")))additionalArtists=additionalArtists+a
                            }else if(chosen===a){
                                chosen=additionalArtists.firstOrNull();additionalArtists=additionalArtists.drop(1)
                            }else additionalArtists=additionalArtists-a
                            draftArtistMissing=false
                        },enabled=idle&&(chosen==null||selected||permit==null&&(NexusArtistReferenceDynamics.accepts(a)||a.optBoolean("artistAcquiredDescriptions"))))
                        Text(NexusVisualKnowledge.label(a)+(if(NexusArtistReferenceDynamics.accepts(a)&&!a.optBoolean("visual"))" · reference dynamics" else ""))
                    }
                    if(permit==null||full)Row{
                        Checkbox(search,{search=it},enabled=idle)
                        Text("Reconsider earlier sections across the whole score. Keep up to four paths including the original. This can take up to 16 scoring calls per section.")
                    }
                    if(!elapsed&&(permit==null||full))Row{
                        Checkbox(barMemory,{barMemory=it},enabled=idle)
                        Text("Follow the previous bar · use 2 or more bars per section. Compare two generated continuations at matching beats and keep the closer rhythm only if tone and the join hold up. Short tails and section reprises use one pass.")
                    }
                    OutlinedTextField(maximum,{maximum=it.take(4)},enabled=idle,label={Text("Limit per WAV in MiB · 1–4096")})
                }
                val approved=maximum.toLongOrNull()?.takeIf{it in 1L..4096L}
                val taskScore=remember(simpleTask,elapsed,brief,score){NexusSoundEstimate.taskScore(simpleTask||elapsed,brief,score)}
                val plan=remember(snapshot,brief,taskScore,tempo,beats,bars,seconds,elapsed,approved,barMemory,permit){
                    if(elapsed)NexusSoundEstimate.durationPreview(snapshot,brief,taskScore.score,seconds,approved)
                    else NexusSoundEstimate.preview(snapshot,brief,taskScore.score,tempo,beats,bars,approved,barMemory,permit!=null)
                }
                val preflightProblem=taskScore.problem?:plan.problem
                if(inspecting)Text(if(simpleTask)"Checking this Sound edition…" else "Reading this edition’s clock and limits…")
                if(notice.isNotEmpty())Text(notice)
                if((showDetails||elapsed)&&plan.summary.isNotEmpty())Text(plan.summary)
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
                if(idle)Button(enabled=!inspecting&&!draftArtistMissing&&!missingMethod&&preflightProblem==null&&approved!=null&&brief.isNotBlank()&&(!elapsed||snapshot!=null)&&
                    taskScore.score.isNotBlank()&&seed.isNotBlank()&&(!taskScore.fromBrief||snapshot!=null),onClick={
                    if(job!=null||retaking)return@Button
                    // Bind the exact brief and the same resolved score that
                    // passed preflight, without changing any renderer gate.
                    val direction=brief.trim()
                    val lines=NexusSoundEstimate.lines(taskScore.score)
                    val time=if(elapsed)NexusSoundEstimate.parseDuration(seconds) else null
                    val options=if(time!=null)listOf(120,4,1) else listOf(tempo,beats,bars).map{it.trim().toInt()}
                    val fixedSeed=seed
                    val artist=chosen
                    val influences=additionalArtists.toList()
                    val method=selectedMethod
                    val useSearch=search
                    val useBarMemory=barMemory&&!elapsed
                    val autoGoal=taskScore.fromBrief&&snapshot?.layout?.acousticGoal==true&&!useSearch&&!useBarMemory
                    val limit=requireNotNull(approved) shl 20
                    val signal=CancellationSignal()
                    job=signal;completed=null
                    status=if(simpleTask)"Preparing your sound…" else "Opening the acquired Sound edition"
                    scope.launch{
                        try{
                            val saved=withContext(Dispatchers.IO){
                                NexusArrangement.run(applicationContext,pin,direction,lines,options[0],options[1],options[2],
                                    fixedSeed,artist,signal,useSearch,limit,project=intent.getStringExtra("project"),
                                    permit=permit,barMemory=useBarMemory,durationUs=time,autoGoal=autoGoal,harmonicGoal=autoGoal&&snapshot?.layout?.harmonicGoal==true,wholeForm=autoGoal&&snapshot?.layout?.wholeForm==true,timbreGoal=autoGoal&&snapshot?.layout?.timbreGoal==true,methodology=method,additionalArtists=influences){step->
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
                }){Text(if(elapsed||simpleTask)"Create sound" else "Generate or resume")}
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
