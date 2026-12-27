package com.asterion.nexus

import android.app.Activity
import android.content.Intent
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
import java.math.BigDecimal

/** One user-triggered run of retained authored directions, producing separate
 * native layer results and a verified master. No hidden prompt generation. */
class NexusLayeredSoundActivity:ComponentActivity(){
    companion object{
        internal fun open(host:Activity,pin:NexusPrivateReviewSource.Binding,project:String){
            host.startActivity(Intent(host,NexusLayeredSoundActivity::class.java)
                .setData(NexusPrivateReviewSource.uri(host,pin)).putExtra("project",project))
        }
    }
    private data class Choice(val direction:NexusSoundDirectionStore.Direction,val start:String="0",val volume:Float?=null)
    private data class VoiceChoice(val direction:NexusVoiceDirections.Direction,val start:String="0",val volume:Float?=null)
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}
            .getOrNull()?.takeIf{it.kind=="integrated"&&it.profile=="E05"}?:run{finish();return}
        setContent{NexusSkin{Workspace(pin,intent.getStringExtra("project").orEmpty())}}
    }
    @Composable private fun Workspace(pin:NexusPrivateReviewSource.Binding,project:String){
        val app=applicationContext
        val scope=rememberCoroutineScope()
        var available by remember{mutableStateOf(emptyList<NexusSoundDirectionStore.Direction>())}
        var originalEnsemble by remember{mutableStateOf(false)}
        var choices by remember{mutableStateOf(emptyList<Choice>())}
        var voiceDirections by remember{mutableStateOf(emptyList<NexusVoiceDirections.Direction>())}
        var voices by remember{mutableStateOf(emptyList<VoiceChoice>())}
        var voiceBalance by remember{mutableStateOf(true)}
        var backingHarmony by remember{mutableStateOf(false)}
        var harmonyGain by remember{mutableStateOf(0.30f)}
        var previous by remember{mutableStateOf<NexusLayeredSound.Plan?>(null)}
        var loading by remember{mutableStateOf(true)}
        var mixOptions by remember{mutableStateOf(false)}
        var active by remember{mutableStateOf<CancellationSignal?>(null)}
        var message by remember{mutableStateOf("")}
        var result by remember{mutableStateOf<NexusLayeredSound.Result?>(null)}
        val current by rememberUpdatedState(active)
        DisposableEffect(pin,project){onDispose{current?.cancel()}}
        LaunchedEffect(pin,project){
            try{
                val data=withContext(Dispatchers.IO){
                    val voicePin=runCatching{NexusControlAssetWork.general(app,"E06")}.getOrNull()
                    val availableVoices=voicePin?.let{v->listOf(true,false).mapNotNull{literal->runCatching{NexusVoiceDirections.latest(app,v,project,literal)}.getOrNull()}}?:emptyList()
                    Triple(NexusSoundDirectionStore.list(app,project),NexusLayeredSound.resume(app,pin,project),availableVoices)
                }
                available=data.first;previous=data.second;voiceDirections=data.third
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.message?:"Saved directions could not be opened."}
            finally{loading=false}
        }
        fun start(plan:NexusLayeredSound.Plan){
            if(active!=null)return
            val stop=CancellationSignal();active=stop;result=null;message="Preparing layered Sound…"
            scope.launch{
                try{
                    result=withContext(Dispatchers.IO){
                        NexusLayeredSound.run(app,pin,plan,stop){status->
                            scope.launch(Dispatchers.Main){if(active===stop)message=status}
                        }
                    }
                    previous=plan
                    message="Separate layers and the master are retained. The master is saved in Library."
                }catch(e:CancellationException){stop.cancel();throw e}
                catch(e:Exception){
                    message=if(stop.isCanceled)"Stopped. Reopen this plan to resume completed native layers." else e.message?:"Layered Sound interrupted."
                    previous=withContext(Dispatchers.IO){runCatching{NexusLayeredSound.resume(app,pin,project)}.getOrNull()}
                }finally{if(active===stop)active=null}
            }
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                if(originalEnsemble){
                    NexusOriginalEnsembleEditor(app,pin,project){originalEnsemble=false}
                    return@Column
                }
                TextButton(onClick={finish()}){Text("‹  Sound")}
                Button(enabled=active==null,onClick={originalEnsemble=true}){Text("Create original ensemble from one brief")}
                Text("Create layered sound",style=MaterialTheme.typography.headlineSmall)
                Text("Choose authored Sound directions and, optionally, a saved Voice performance. Nexus renders the selected native Sound and Voice editions together, keeps each recording, and saves the finished master.")
                previous?.let{plan->
                    OutlinedButton(enabled=active==null,onClick={start(plan)},modifier=Modifier.fillMaxWidth()){
                        Text("Resume previous plan · ${plan.layers.size+plan.voices.size} layers")
                    }
                }
                if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(!loading&&available.isEmpty())Text("No saved Sound directions for this project. Save a direction in Sound options first.")
                for(d in available){
                    val checked=choices.any{it.direction==d}
                    Row(Modifier.fillMaxWidth()){
                        Checkbox(checked,{take->
                            choices=if(take)choices+Choice(d)else choices.filterNot{it.direction==d}
                            result=null
                        },enabled=active==null)
                        Column(Modifier.weight(1f).padding(top=8.dp)){
                            Text(d.title,style=MaterialTheme.typography.titleMedium)
                            Text(if(d.elapsed)"Elapsed-time direction"else "Musical-clock direction")
                        }
                    }
                }
                Text("Voice performance",style=MaterialTheme.typography.titleMedium)
                if(!loading&&voiceDirections.isEmpty())Text("No saved direction for the current Voice edition. Save a speech or sung direction in Voice first.",style=MaterialTheme.typography.bodySmall)
                for(d in voiceDirections){
                    val selected=voices.any{it.direction==d}
                    Row(Modifier.fillMaxWidth()){
                        Checkbox(selected,{take->voices=if(take)voices+VoiceChoice(d)else voices.filterNot{it.direction==d};result=null},enabled=active==null)
                        Column(Modifier.weight(1f).padding(top=8.dp)){
                            Text(if(d.event!=null)"Saved vocal expression"else if(d.singingPlan!=null)"Saved original sung performance"else if(d.literal)"Saved speech"else "Saved controlled vocal performance",style=MaterialTheme.typography.titleMedium)
                            Text(d.script.lineSequence().firstOrNull().orEmpty().take(80),style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if(voices.isNotEmpty())Row{
                    Checkbox(voiceBalance,{voiceBalance=it;result=null},enabled=active==null)
                    Column(Modifier.padding(top=10.dp)){
                        Text("Make space for the voice in the master")
                        Text("Automatically ease accompaniment during actual vocal activity; individual recordings and chosen base levels are preserved.",style=MaterialTheme.typography.bodySmall)
                    }
                }
                if(voices.any{it.direction.singingPlan!=null}){
                    Row{
                        Checkbox(backingHarmony,{backingHarmony=it;result=null},enabled=active==null)
                        Column(Modifier.padding(top=10.dp)){
                            Text("Create a lower backing vocal")
                            Text("Generate an independent original harmony through Voice, keeping the lead's words, notes timing and pauses.",style=MaterialTheme.typography.bodySmall)
                        }
                    }
                    if(backingHarmony){
                        Text("Backing vocal level · ${(harmonyGain*100).toInt()}% of lead")
                        Slider(harmonyGain,{harmonyGain=it;result=null},enabled=active==null,valueRange=0.05f..1f)
                    }
                }
                if(choices.isNotEmpty()||voices.isNotEmpty()){
                    TextButton(enabled=active==null,onClick={mixOptions=!mixOptions}){
                        Text(if(mixOptions)"Hide mix options" else "Mix options · aligned starts and automatic levels")
                    }
                    if(mixOptions)for((i,track) in choices.withIndex())key(track.direction){
                        Text(track.direction.title,style=MaterialTheme.typography.titleSmall)
                        OutlinedTextField(track.start,{v->choices=choices.mapIndexed{j,t->if(i==j)t.copy(start=v)else t}},
                            enabled=active==null,singleLine=true,label={Text("Starts at (seconds)")})
                        var level=track.volume?:1f/(choices.size+voices.size)
                        Text("Level · ${(level*100).toInt()}%")
                        Slider(level,{v->choices=choices.mapIndexed{j,t->if(i==j)t.copy(volume=v)else t}},
                            enabled=active==null,valueRange=0f..1f)
                        TextButton(enabled=active==null,onClick={choices=choices.mapIndexed{j,t->if(i==j)t.copy(volume=null)else t}}){
                            Text("Automatic level")
                        }
                    }
                    if(mixOptions)for((i,track)in voices.withIndex())key(track.direction){
                        Text("Voice ${i+1}",style=MaterialTheme.typography.titleSmall)
                        OutlinedTextField(track.start,{v->voices=voices.mapIndexed{j,t->if(i==j)t.copy(start=v)else t}},
                            enabled=active==null,singleLine=true,label={Text("Starts at (seconds)")})
                        val level=track.volume?:1f/(choices.size+voices.size)
                        Text("Level · ${(level*100).toInt()}%")
                        Slider(level,{v->voices=voices.mapIndexed{j,t->if(i==j)t.copy(volume=v)else t}},enabled=active==null,valueRange=0f..1f)
                        TextButton(enabled=active==null,onClick={voices=voices.mapIndexed{j,t->if(i==j)t.copy(volume=null)else t}}){Text("Automatic level")}
                    }
                }
                Button(enabled=active==null&&choices.isNotEmpty()&&choices.size+voices.size>=2,onClick={
                    val plan=runCatching{
                        val harmony=if(backingHarmony&&voices.any{it.direction.singingPlan!=null})harmonyGain.toDouble()else null
                        val automatic=1.0/(choices.size+voices.size+(harmony?:0.0)*voices.count{it.direction.singingPlan!=null})
                        val layers=choices.map{d->
                            NexusLayeredSound.Layer(d.direction,BigDecimal(d.start.trim()).movePointRight(6).longValueExact(),
                                d.volume?.toDouble()?:automatic)
                        }
                        val vocal=voices.map{v->NexusLayeredSound.VoiceLayer(v.direction,BigDecimal(v.start.trim()).movePointRight(6).longValueExact(),
                            v.volume?.toDouble()?:automatic)}
                        NexusLayeredSound.Plan(pin.sha,pin.revision,project,layers,vocal,voiceBalance&&vocal.isNotEmpty(),harmony,sharedRhythm=true)
                    }.getOrElse{message=it.message?:"Check layer settings.";return@Button}
                    start(plan)
                },modifier=Modifier.fillMaxWidth()){Text("Create layers and master")}
                if(active!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={active?.cancel()}){Text("Stop and retain completed layers")}}
                if(message.isNotBlank())Text(message)
                result?.let{saved->
                    Button(onClick={NexusFileOpen.open(this@NexusLayeredSoundActivity,NexusLibraryProvider.uriForItem(app,saved.mix.item),
                        saved.mix.item.mime,saved.mix.item.displayName)}){Text("Listen to master")}
                    Text("Separate recordings")
                    for((i,stem) in saved.stems.withIndex())TextButton(onClick={
                        startActivity(NexusExecutableResultsActivity.focus(this@NexusLayeredSoundActivity,NexusResultIndex.media(stem)))
                    }){Text(if(stem.profile=="E06")"Open Voice ${i+1}"else "Open Sound ${i+1}")}
                }
            }
        }
    }
}
