package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun NexusVoiceDialogueEditor(activity:NexusArrangementActivity,pin:NexusPrivateReviewSource.Binding,project:String,onBack:()->Unit){
    val c=activity.applicationContext
    val scope=rememberCoroutineScope()
    var script by remember{mutableStateOf("")}
    var choices by remember{mutableStateOf(emptyList<JSONObject>())}
    var selected by remember{mutableStateOf<Map<String,JSONObject?>>(emptyMap())}
    var choosing by remember{mutableStateOf<String?>(null)}
    var missing by remember{mutableStateOf(emptySet<String>())}
    var pause by remember{mutableStateOf("180")}
    var seed by remember{mutableStateOf("1")}
    var maximum by remember{mutableStateOf("4096")}
    var status by remember{mutableStateOf("")}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    var completed by remember{mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    val pref=c.getSharedPreferences("nexus-voice-dialogue-"+NexusCorpusProtocol.digest(pin.sha+"/"+project),android.content.Context.MODE_PRIVATE)
    LaunchedEffect(pin,project){
        runCatching{withContext(Dispatchers.IO){(NexusVisualKnowledge.list(c,"E06")+NexusKnowledgeFiles.entries(c,CancellationSignal()).filter{NexusVoiceArtists.acceptsOrdinary(it,project)})
            .distinctBy{it.getString("sha256")}.filter{row->row.optString("project").let{it.isBlank()||it==project}}}}
            .onSuccess{choices=it}.onFailure{if(it is CancellationException)throw it;status="Voice Knowledge unavailable; independent speakers remain available."}
        pref.getString("draft",null)?.let{raw->
            val draft=JSONObject(raw);script=draft.getString("script");seed=draft.getString("seed");pause=draft.getString("pause");maximum=draft.getString("maximum")
            val cast=draft.getJSONObject("cast")
            missing=cast.keys().asSequence().filter{name->!cast.isNull(name)&&choices.none{it.optString("sha256")==cast.getString(name)}}.toSet()
            selected=cast.keys().asSequence().associateWith{name->if(cast.isNull(name))null else choices.singleOrNull{it.optString("sha256")==cast.getString(name)}}
            if(missing.isNotEmpty())status="The saved dialogue has unavailable selected voice revisions. Choose explicitly before resuming."
        }
    }
    val turns=remember(script){runCatching{NexusVoiceDialoguePlan.parse(script)}.getOrNull()}
    val speakers=turns?.map{it.speaker}?.distinct().orEmpty()
    val gap=pause.toIntOrNull()?.takeIf{it>=0}
    val limit=maximum.toLongOrNull()?.takeIf{it in 1L..4096L}
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        TextButton(enabled=active==null,onClick=onBack){Text("‹  Voice")}
        Text("Create dialogue",style=MaterialTheme.typography.headlineSmall)
        Text("Enter one named speaker and their words per line. Each speaker keeps an independent learned performance history; unknown voices remain independent, without an identity claim.")
        OutlinedTextField(script,{next->try{NexusVoiceScript.admit(next);script=next}catch(e:Exception){status=e.message.orEmpty()}},
            modifier=Modifier.fillMaxWidth(),enabled=active==null,minLines=6,label={Text("Speaker: words")},placeholder={Text("A: Are we ready?\nB: Almost.\nA: Let's go.")})
        for(name in speakers){
            OutlinedButton(enabled=active==null,onClick={choosing=name}){Text(name+" · "+(selected[name]?.let(NexusVisualKnowledge::label)?:if(name in missing)"Choose replacement" else "Independent voice"))}
        }
        choosing?.let{name->
            AlertDialog(onDismissRequest={choosing=null},title={Text("Voice for $name")},text={
                Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())){
                    TextButton(onClick={selected=selected+(name to null);missing=missing-name;choosing=null}){Text("Independent voice")}
                    for(row in choices)TextButton(onClick={selected=selected+(name to row);missing=missing-name;choosing=null}){Text(NexusVisualKnowledge.label(row)+" · "+NexusVoiceArtists.ordinaryLabel(row,project))}
                }
            },confirmButton={TextButton(onClick={choosing=null}){Text("Close")}})
        }
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            OutlinedTextField(pause,{pause=it},modifier=Modifier.weight(1f),enabled=active==null,label={Text("Turn pause · ms")})
            OutlinedTextField(seed,{seed=it},modifier=Modifier.weight(1f),enabled=active==null,label={Text("Seed")})
        }
        OutlinedTextField(maximum,{maximum=it},enabled=active==null,label={Text("WAV allowance · MiB")})
        if(active==null)Button(enabled=turns!=null&&gap!=null&&limit!=null&&seed.isNotBlank()&&missing.none{it in speakers},onClick={
            val signal=CancellationSignal();active=signal
            val text=script;val cast=selected.filterKeys{it in speakers};val chosenSeed=seed
            val savedCast=JSONObject();for(name in speakers){savedCast.put(name,cast[name]?.getString("sha256")?:JSONObject.NULL)}
            val draft=JSONObject().put("script",text).put("seed",chosenSeed).put("pause",pause).put("maximum",maximum).put("cast",savedCast)
            if(!pref.edit().putString("draft",draft.toString()).commit()){active=null;status="Could not retain the dialogue direction.";return@Button}
            scope.launch{
                try{
                    val saved=withContext(Dispatchers.IO){
                        NexusVoiceDialogue.produce(c,pin,text,cast,chosenSeed,checkNotNull(gap),checkNotNull(limit) shl 20,project,signal){message->
                            scope.launch(Dispatchers.Main){if(active===signal)status=message}
                        }
                    }
                    completed=saved;status="Dialogue retained and queued for Library."
                }catch(e:CancellationException){throw e}
                catch(_:android.os.OperationCanceledException){status="Stopped. Repeat the same settings to resume retained turns."}
                catch(e:Exception){status=e.message?:"Dialogue render incomplete."}
                finally{active=null}
            }
        }){Text("Create / resume dialogue")}
        else OutlinedButton(onClick={active?.cancel()}){Text("Stop")}
        if(status.isNotBlank())Text(status)
        completed?.let{saved->Text("Saved dialogue · ${saved.bytes} bytes")}
    }
}
