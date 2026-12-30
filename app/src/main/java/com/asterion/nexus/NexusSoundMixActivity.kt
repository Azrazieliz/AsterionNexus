package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

/** A straightforward mixer for existing retained Sound/Voice or selected
 * recordings. It does not claim source separation or create missing vocals. */
class NexusSoundMixActivity:ComponentActivity(){
    companion object{
        fun open(host:Activity,project:String?=null,voice:Boolean=false){
            host.startActivity(Intent(host,NexusSoundMixActivity::class.java).putExtra("project",project).putExtra("voiceAssembly",voice))
        }
    }
    private data class Track(val sound:E04Sound,val name:String,val seconds:String="0",val gain:Float=0.5f,val id:String=java.util.UUID.randomUUID().toString())
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        setContent{NexusSkin{Workspace(intent.getStringExtra("project")?.takeIf{it.isNotBlank()},intent.getBooleanExtra("voiceAssembly",false))}}
    }
    @Composable private fun Workspace(project:String?,voice:Boolean){
        val app=applicationContext
        val scope=rememberCoroutineScope()
        var tracks by remember{mutableStateOf(emptyList<Track>())}
        var active by remember{mutableStateOf<CancellationSignal?>(null)}
        var choosing by remember{mutableStateOf(false)}
        var flac by remember{mutableStateOf(false)}
        var sequential by remember{mutableStateOf(voice)}
        var gap by remember{mutableStateOf("120")}
        var message by remember{mutableStateOf("")}
        var saved by remember{mutableStateOf<NexusRetainedSoundMix.Saved?>(null)}
        val current by rememberUpdatedState(active)
        DisposableEffect(Unit){onDispose{current?.cancel()}}
        fun add(name:String,load:(CancellationSignal)->E04Sound){
            if(active!=null)return
            val stop=CancellationSignal();active=stop;message="Checking the exact recording…"
            scope.launch{
                try{
                    val sound=withContext(Dispatchers.IO){load(stop)}
                    stop.throwIfCanceled()
                    tracks=tracks+Track(sound,name,gain=if(voice)1f else 0.5f);saved=null;choosing=false;message=""
                }catch(e:CancellationException){stop.cancel();throw e}
                catch(e:Exception){message=if(stop.isCanceled)"Stopped." else e.message?:"Recording unavailable"}
                finally{if(active===stop)active=null}
            }
        }
        val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null)add(uri.lastPathSegment?.substringAfterLast('/')?:"Original recording"){
                NexusAnimationOriginalAudio.capture(app,uri,it)
            }
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                TextButton(onClick={finish()}){Text(if(voice)"‹  Voice" else "‹  Sound")}
                Text(if(voice)"Assemble voices" else "Mix recordings",style=MaterialTheme.typography.headlineSmall)
                Text(if(voice)"Arrange retained performances as dialogue, narration, or overlapping voices. Each original stays independently available." else "Combine existing Sound, Voice and other recordings. Set when each starts and its level. The originals stay unchanged.")
                if(voice){
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        FilterChip(sequential,{sequential=true;saved=null},label={Text("In sequence")},enabled=active==null)
                        FilterChip(!sequential,{sequential=false;saved=null},label={Text("Overlap / timed")},enabled=active==null)
                    }
                    if(sequential)OutlinedTextField(gap,{gap=it;saved=null},label={Text("Gap in milliseconds")},singleLine=true,enabled=active==null)
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedButton(enabled=active==null,onClick={choosing=!choosing}){Text(if(choosing)"Close results" else if(voice)"Add Voice" else "Add Sound / Voice")}
                    TextButton(enabled=active==null,onClick={pick.launch(arrayOf("audio/*"))}){Text("Add recording")}
                }
                if(choosing){
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        FilterChip(!flac,{flac=false},label={Text("WAV")},enabled=active==null)
                        FilterChip(flac,{flac=true},label={Text("FLAC")},enabled=active==null)
                    }
                    CreativeResultPicker(if(voice)listOf("E06")else if(flac)listOf("E05")else listOf("E05","E06"),
                        if(flac)"audio/flac" else "audio/wav",active==null,project,personalRelevance=true){item->
                        add(item.name){stop->
                            require(project==null||item.project==project){"Use a recording from this project."}
                            E04Sound.forAssembly(app,item,stop,project)
                        }
                    }
                }
                for((index,track) in tracks.withIndex())key(track.id){
                    OutlinedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                            Text(track.sound.label?:track.name,style=MaterialTheme.typography.titleMedium)
                            Text("${track.sound.samples.toDouble()/track.sound.rate} s · ${track.sound.rate} Hz")
                            if(!sequential)OutlinedTextField(track.seconds,{next->tracks=tracks.mapIndexed{i,t->if(i==index)t.copy(seconds=next)else t};saved=null},
                                label={Text("Starts at (seconds)")},enabled=active==null,singleLine=true)
                            if(sequential&&voice)Row{
                                TextButton(enabled=active==null&&index>0,onClick={tracks=tracks.toMutableList().apply{add(index-1,removeAt(index))};saved=null}){Text("Move earlier")}
                                TextButton(enabled=active==null&&index<tracks.lastIndex,onClick={tracks=tracks.toMutableList().apply{add(index+1,removeAt(index))};saved=null}){Text("Move later")}
                            }
                            Text("Level · ${(track.gain*100).toInt()}%")
                            Slider(track.gain,{next->tracks=tracks.mapIndexed{i,t->if(i==index)t.copy(gain=next)else t};saved=null},
                                enabled=active==null,valueRange=0f..1f)
                            TextButton(enabled=active==null,onClick={tracks=tracks.filterIndexed{i,_->i!=index};saved=null}){Text("Remove track")}
                        }
                    }
                }
                Button(enabled=active==null&&tracks.size>=2,onClick={
                    val layers=runCatching{
                        val starts=if(sequential)NexusVoiceSequence.starts(tracks.map{it.sound.samples.toLong() to it.sound.rate},gap.toLong())
                            else tracks.map{java.math.BigDecimal(it.seconds.trim()).movePointRight(6).longValueExact()}
                        tracks.mapIndexed{index,track->NexusRetainedSoundMix.Layer(track.sound,starts[index],track.gain.toDouble())}
                            .also{NexusRetainedSoundMix.timeline(it)}
                    }.getOrElse{message=it.message?:"Check track positions";return@Button}
                    val stop=CancellationSignal();active=stop;saved=null;message="Mixing existing samples and verifying the new WAV…"
                    scope.launch{
                        try{
                            val result=withContext(Dispatchers.IO){NexusRetainedSoundMix.publish(app,layers,project,stop)}
                            saved=result;message=if(result.queued)"Saved in Library; TeraBox publication queued."else "Saved in Library on this device."
                        }catch(e:CancellationException){stop.cancel();throw e}
                        catch(e:Exception){message=if(stop.isCanceled)"Stopped. Any verified committed result is retained." else e.message?:"Mix not completed"}
                        finally{if(active===stop)active=null}
                    }
                },modifier=Modifier.fillMaxWidth()){Text(if(voice)"Save vocal sequence" else "Save mix")}
                if(active!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={active?.cancel()}){Text("Stop")}}
                if(message.isNotBlank())Text(message)
                saved?.let{result->
                    Button(onClick={NexusFileOpen.open(this@NexusSoundMixActivity,NexusLibraryProvider.uriForItem(app,result.item),result.item.mime,result.item.displayName)}){Text(if(voice)"Listen to saved voices" else "Listen to saved mix")}
                }
            }
        }
    }
}
