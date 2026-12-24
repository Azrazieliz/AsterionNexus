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
        fun open(host:Activity,project:String?=null){
            host.startActivity(Intent(host,NexusSoundMixActivity::class.java).putExtra("project",project))
        }
    }
    private data class Track(val sound:E04Sound,val name:String,val seconds:String="0",val gain:Float=0.5f,val id:String=java.util.UUID.randomUUID().toString())
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        setContent{NexusSkin{Workspace(intent.getStringExtra("project")?.takeIf{it.isNotBlank()})}}
    }
    @Composable private fun Workspace(project:String?){
        val app=applicationContext
        val scope=rememberCoroutineScope()
        var tracks by remember{mutableStateOf(emptyList<Track>())}
        var active by remember{mutableStateOf<CancellationSignal?>(null)}
        var choosing by remember{mutableStateOf(false)}
        var flac by remember{mutableStateOf(false)}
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
                    tracks=tracks+Track(sound,name);saved=null;choosing=false;message=""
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
                TextButton(onClick={finish()}){Text("‹  Sound")}
                Text("Mix recordings",style=MaterialTheme.typography.headlineSmall)
                Text("Combine existing Sound, Voice and other recordings. Set when each starts and its level. The originals stay unchanged.")
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedButton(enabled=active==null,onClick={choosing=!choosing}){Text(if(choosing)"Close results" else "Add Sound / Voice")}
                    TextButton(enabled=active==null,onClick={pick.launch(arrayOf("audio/*"))}){Text("Add recording")}
                }
                if(choosing){
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        FilterChip(!flac,{flac=false},label={Text("WAV")},enabled=active==null)
                        FilterChip(flac,{flac=true},label={Text("FLAC")},enabled=active==null)
                    }
                    CreativeResultPicker(if(flac)listOf("E05")else listOf("E05","E06"),
                        if(flac)"audio/flac" else "audio/wav",active==null,project){item->
                        add(item.name){stop->
                            require(project==null||item.project==project){"Use a recording from this project."}
                            if(item.profile=="E05"&&NexusSoundLibrary.nativeArtifact(app,item))
                                NexusAnimationOriginalAudio.capture(app,NexusIntegratedResults.uri(app,item),stop)
                            else E04Sound.approve(app,item,stop,project)
                        }
                    }
                }
                for((index,track) in tracks.withIndex())key(track.id){
                    OutlinedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                            Text(track.sound.label?:track.name,style=MaterialTheme.typography.titleMedium)
                            Text("${track.sound.samples.toDouble()/track.sound.rate} s · ${track.sound.rate} Hz")
                            OutlinedTextField(track.seconds,{next->tracks=tracks.mapIndexed{i,t->if(i==index)t.copy(seconds=next)else t};saved=null},
                                label={Text("Starts at (seconds)")},enabled=active==null,singleLine=true)
                            Text("Level · ${(track.gain*100).toInt()}%")
                            Slider(track.gain,{next->tracks=tracks.mapIndexed{i,t->if(i==index)t.copy(gain=next)else t};saved=null},
                                enabled=active==null,valueRange=0f..1f)
                            TextButton(enabled=active==null,onClick={tracks=tracks.filterIndexed{i,_->i!=index};saved=null}){Text("Remove track")}
                        }
                    }
                }
                Button(enabled=active==null&&tracks.size>=2,onClick={
                    val layers=runCatching{tracks.map{track->
                        val micros=java.math.BigDecimal(track.seconds.trim()).movePointRight(6).longValueExact()
                        NexusRetainedSoundMix.Layer(track.sound,micros,track.gain.toDouble())
                    }.also{NexusRetainedSoundMix.timeline(it)}}.getOrElse{message=it.message?:"Check track positions";return@Button}
                    val stop=CancellationSignal();active=stop;saved=null;message="Mixing existing samples and verifying the new WAV…"
                    scope.launch{
                        try{
                            val result=withContext(Dispatchers.IO){NexusRetainedSoundMix.publish(app,layers,project,stop)}
                            saved=result;message=if(result.queued)"Saved in Library; TeraBox publication queued."else "Saved in Library on this device."
                        }catch(e:CancellationException){stop.cancel();throw e}
                        catch(e:Exception){message=if(stop.isCanceled)"Stopped. Any verified committed result is retained." else e.message?:"Mix not completed"}
                        finally{if(active===stop)active=null}
                    }
                },modifier=Modifier.fillMaxWidth()){Text("Save mix")}
                if(active!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={active?.cancel()}){Text("Stop")}}
                if(message.isNotBlank())Text(message)
                saved?.let{result->
                    Button(onClick={NexusFileOpen.open(this@NexusSoundMixActivity,NexusLibraryProvider.uriForItem(app,result.item),result.item.mime,result.item.displayName)}){Text("Listen to saved mix")}
                }
            }
        }
    }
}
