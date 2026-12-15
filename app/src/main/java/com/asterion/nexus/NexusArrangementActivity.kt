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
        setContent{NexusSkin{if(pin.profile=="E06")NexusVoicePhraseEditor(this@NexusArrangementActivity,pin) else Arrange(pin)}}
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
        var seed by remember{mutableStateOf(if(permit==null)"1" else "0")}
        var status by remember{mutableStateOf("")}
        var chosen by remember{mutableStateOf<JSONObject?>(null)}
        var artists by remember{mutableStateOf(emptyList<JSONObject>())}
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        var retaking by remember{mutableStateOf(false)}
        var completed by remember(pin){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        DisposableEffect(Unit){onDispose{job?.cancel()}}
        LaunchedEffect(Unit){if(permit==null)artists=withContext(Dispatchers.IO){NexusVisualKnowledge.list(applicationContext,"E05")}}
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                TextButton(onClick={finish()}){Text("‹  Workspace")}
                Text("Arrange a score",style=MaterialTheme.typography.headlineSmall)
                if(permit!=null)Text("Reviewed route · priority arrangement at seed 0 with pinned Knowledge. Give distinct phrases, fixed ends and at least one middle section with alternatives. The ending may reprise the opening. For global search or custom inputs use the general edition.")
                Text("Use one section per line. Separate optional alternatives with |. The acquired form and score heads must agree to replace the first choice. Tempo controls section boundaries. Timing inside a phrase depends on learning.")
                val idle=job==null&&!retaking
                if(permit==null)NexusAssetBriefPanel(this@NexusArrangementActivity,pin,idle,
                    useDirection=if(brief.isBlank())({text:String->
                        if(NexusCorpusProtocol.utf8(text).size<=94)brief=text
                        else status="The full direction exceeds 94 UTF-8 bytes. Write a shorter sound brief."
                    })else null,
                    useScore={old->
                        if(brief.isBlank()&&score.isBlank()){
                            brief=old.brief;score=old.parts;tempo=old.bpm.toString()
                            beats=old.beats.toString();bars=old.bars.toString()
                            status="Score and timing copied into this draft. Choose the seed and any approved Knowledge yourself."
                        }else status="Your current draft is not blank. It was kept."
                    },allowScopedSound=true,soundBusyChanged={retaking=it})
                OutlinedTextField(brief,{brief=it},enabled=idle,label={Text("Sound brief · up to 94 UTF-8 bytes")})
                OutlinedTextField(score,{score=it},enabled=idle,minLines=3,label={Text("Score sections")})
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    OutlinedTextField(tempo,{tempo=it},Modifier.weight(1f),enabled=idle,label={Text("BPM")})
                    OutlinedTextField(beats,{beats=it},Modifier.weight(1f),enabled=idle,label={Text("Beats")})
                    OutlinedTextField(bars,{bars=it},Modifier.weight(1f),enabled=idle,label={Text("Bars each")})
                }
                OutlinedTextField(seed,{seed=it.take(128)},enabled=idle&&permit==null,label={Text("Seed")})
                for(a in artists)Row{
                    Checkbox(chosen===a,{chosen=if(it)a else null},enabled=idle)
                    Text(NexusVisualKnowledge.label(a))
                }
                if(permit==null)Row{
                    Checkbox(search,{search=it},enabled=idle)
                    Text("Reconsider earlier sections across the whole score. Keep up to four paths including the original. This can take up to 16 scoring calls per section.")
                }
                if(permit==null)Row{
                    Checkbox(barMemory,{barMemory=it},enabled=idle)
                    Text("Follow the previous bar · use 2 or more bars per section. Compare two generated continuations at matching beats and keep the closer rhythm only if tone and the join hold up. Short tails and section reprises use one pass.")
                }
                OutlinedTextField(maximum,{maximum=it.take(4)},enabled=idle,label={Text("Limit per WAV in MiB · 1–4096")})
                Text("Repeat identical settings to resume. Allow space for two copies, the window journal and recovery reserve. Audio uses the acquired sample rate and channel count with 24-bit PCM.")
                val approved=maximum.toLongOrNull()?.takeIf{it in 1L..4096L}
                if(approved!=null)Text("Up to ${approved*2} MiB for both copies before journal space.")
                if(idle)Button(enabled=approved!=null&&brief.isNotBlank()&&score.isNotBlank()&&seed.isNotBlank(),onClick={
                    val signal=CancellationSignal()
                    job=signal;completed=null;status="Opening the acquired Sound edition"
                    scope.launch{
                        try{
                            val lines=score.lines().filter{it.isNotBlank()}
                            val options=listOf(tempo,beats,bars).map{it.trim().toInt()}
                            val saved=withContext(Dispatchers.IO){
                                NexusArrangement.run(applicationContext,pin,brief.trim(),lines,options[0],options[1],options[2],seed,chosen,signal,search,requireNotNull(approved) shl 20,project=intent.getStringExtra("project"),permit=permit,barMemory=barMemory){step->
                                    scope.launch(Dispatchers.Main){if(job===signal)status=step}
                                }
                            }
                            completed=saved
                            status="Saved ${saved.name} · ${saved.bytes} bytes"
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed windows retained." else e.message?:"Arrangement incomplete"}
                        catch(_:LinkageError){status="Native runtime unavailable"}
                        finally{job=null}
                    }
                }){Text("Generate or resume")}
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
