package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.math.BigDecimal
import java.math.RoundingMode

/** Simple Sound workspace for editing an existing Library recording.
 * This path is independent of learned generation editions. */
class NexusSoundEditActivity:ComponentActivity(){
    companion object{
        fun open(host:Activity,uri:Uri?=null){
            host.startActivity(Intent(host,NexusSoundEditActivity::class.java).apply{if(uri!=null)data=uri})
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        setContent{NexusSkin{Workspace(intent.data)}}
    }
    @Composable private fun Workspace(initial:Uri?){
        val app=applicationContext
        val scope=rememberCoroutineScope()
        var query by remember{mutableStateOf("")}
        var page by remember{mutableIntStateOf(0)}
        var rows by remember{mutableStateOf(emptyList<NexusRegistry.Item>())}
        var searching by remember{mutableStateOf(false)}
        var source by remember{mutableStateOf<NexusPcmLibraryEdit.Source?>(null)}
        var signal by remember{mutableStateOf<CancellationSignal?>(null)}
        var start by remember{mutableStateOf("0")}
        var end by remember{mutableStateOf("")}
        var toEnd by remember{mutableStateOf(true)}
        var gain by remember{mutableStateOf(0f)}
        var channel by remember{mutableIntStateOf(-1)}
        var loop by remember{mutableStateOf(false)}
        var loopMs by remember{mutableStateOf("20")}
        var message by remember{mutableStateOf("")}
        var saved by remember{mutableStateOf<NexusPcmLibraryEdit.Saved?>(null)}
        val active by rememberUpdatedState(signal)
        DisposableEffect(Unit){onDispose{active?.cancel()}}
        fun choose(load:()->NexusRegistry.Item){
            if(signal!=null)return
            val stop=CancellationSignal();signal=stop
            source=null;saved=null;message="Opening verified original…"
            scope.launch{
                try{
                    val checked=withContext(Dispatchers.IO){NexusPcmLibraryEdit.inspect(app,load(),stop)}
                    stop.throwIfCanceled()
                    source=checked;start="0";end="";toEnd=true;gain=0f;channel=-1;loop=false;loopMs="20";message=""
                }catch(e:CancellationException){stop.cancel();throw e}
                catch(e:Exception){message=if(stop.isCanceled)"Stopped." else e.message?:"Could not open recording"}
                finally{if(signal===stop)signal=null}
            }
        }
        LaunchedEffect(initial){
            if(initial!=null)choose{requireNotNull(NexusLibraryProvider.selectedOriginal(app,initial))}
        }
        LaunchedEffect(query,page){
            searching=true;rows=emptyList()
            delay(180)
            try{
                rows=withContext(Dispatchers.IO){NexusRegistry(app).searchPage(query,page*50,51,"Audio")}
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.message?:"Library search unavailable"}
            finally{searching=false}
        }
        fun frame(raw:String,rate:Int):Long =
            BigDecimal(raw.trim()).multiply(BigDecimal.valueOf(rate.toLong()))
                .setScale(0,RoundingMode.HALF_UP).longValueExact()
        Surface(Modifier.fillMaxSize()){
            LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)){
                item{
                    TextButton(onClick={finish()}){Text("‹  Sound")}
                    Text("Edit recording",style=MaterialTheme.typography.headlineSmall)
                    Text("Trim, adjust level, create a repeating loop or export an existing channel. The original remains in your Library.")
                }
                val recording=source
                if(recording==null){
                    item{
                        OutlinedTextField(query,{query=it;page=0},label={Text("Search indexed audio")},singleLine=true,
                            enabled=signal==null,modifier=Modifier.fillMaxWidth())
                        Text("Choose an indexed recording. Supported compressed formats are decoded to PCM; AAC can also be trimmed without re-encoding from Library.")
                        if(searching)LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    items(rows.take(50),key={it.locationId}){row->
                        OutlinedCard(onClick={choose{row}},enabled=signal==null,modifier=Modifier.fillMaxWidth()){
                            Text(row.displayName,Modifier.padding(12.dp))
                        }
                    }
                    item{
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            TextButton(enabled=page>0&&signal==null,onClick={page--}){Text("Previous")}
                            TextButton(enabled=rows.size>50&&signal==null,onClick={page++}){Text("Next")}
                        }
                    }
                }else{
                    val f=recording.format
                    val duration=BigDecimal.valueOf(f.frames).divide(BigDecimal.valueOf(f.rate.toLong()),6,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                    item{
                        Text(recording.item.displayName,style=MaterialTheme.typography.titleMedium)
                        Text("$duration s · ${f.rate} Hz · ${f.bits}-bit · ${f.channels} channel(s)")
                        if(recording.decodedSha!=null)Text("Decoded PCM edition. The encoded source stays unchanged.")
                        TextButton(enabled=signal==null,onClick={source=null;saved=null;message=""}){Text("Choose another recording")}
                        TextButton(enabled=signal==null,onClick={
                            NexusFileOpen.open(this@NexusSoundEditActivity,NexusLibraryProvider.uriForItem(app,recording.item),recording.item.mime,recording.item.displayName)
                        }){Text("Listen to original")}
                    }
                    item{
                        OutlinedTextField(start,{start=it;saved=null},enabled=signal==null,
                            label={Text("Start (seconds)")},singleLine=true,modifier=Modifier.fillMaxWidth())
                        Row{
                            Checkbox(toEnd,{toEnd=it;saved=null},enabled=signal==null)
                            Text("Keep to end of recording")
                        }
                        if(!toEnd)OutlinedTextField(end,{end=it;saved=null},enabled=signal==null,
                            label={Text("End (seconds)")},singleLine=true,modifier=Modifier.fillMaxWidth())
                        Text("Level: ${if(gain>0) "+" else ""}${gain.toInt()} dB")
                        Slider(gain,{gain=it;saved=null},valueRange=-24f..12f,steps=35,enabled=signal==null)
                        Row{
                            Checkbox(loop,{loop=it;saved=null},enabled=signal==null)
                            Text("Close loop boundary · preserve duration")
                        }
                        if(loop)OutlinedTextField(loopMs,{loopMs=it;saved=null},enabled=signal==null,
                            label={Text("Boundary blend (milliseconds per side)")},singleLine=true,modifier=Modifier.fillMaxWidth())
                        Text("Channels")
                        FilterChip(channel<0,{channel=-1;saved=null},label={Text("Keep all channels")},enabled=signal==null)
                    }
                    items(if(f.channels>1)(0 until f.channels).toList() else emptyList()){index->
                        FilterChip(channel==index,{channel=index;saved=null},
                            label={Text("Export channel ${index+1}")},enabled=signal==null)
                    }
                    item{
                        Button(enabled=signal==null,onClick={
                            val plan=runCatching {
                                val first=frame(start,f.rate)
                                val last=if(toEnd)f.frames else frame(end,f.rate)
                                val blend=if(loop)BigDecimal(loopMs.trim()).multiply(BigDecimal.valueOf(f.rate.toLong()))
                                    .divide(BigDecimal.valueOf(1000),0,RoundingMode.HALF_UP).longValueExact() else 0L
                                require(!loop||blend>=2){"Choose a positive boundary blend of at least two samples."}
                                NexusPcmEdit.Plan(first,last,channel,gain.toDouble(),blend).also{NexusPcmEdit.outputBytes(f,it)}
                            }.getOrElse{message=it.message?:"Invalid interval";return@Button}
                            if(recording.decodedSha==null&&plan.first==0L&&plan.end==f.frames&&plan.channel<0&&plan.gainDb==0.0&&plan.loopBlendFrames==0L){
                                message="Nothing changed; your original already has these settings.";return@Button
                            }
                            val stop=CancellationSignal();signal=stop;saved=null;message="Editing and verifying the new WAV…"
                            scope.launch{
                                try{
                                    val result=withContext(Dispatchers.IO){NexusPcmLibraryEdit.save(app,recording,plan,stop)}
                                    saved=result
                                    message=if(result.queued)"Saved; Library cloud publication queued." else "Saved locally in your Library."
                                }catch(e:CancellationException){stop.cancel();throw e}
                                catch(e:Exception){message=if(stop.isCanceled)"Stopped. Any committed Library result is retained." else e.message?:"Edit incomplete"}
                                finally{if(signal===stop)signal=null}
                            }
                        },modifier=Modifier.fillMaxWidth()){Text(if(loop)"Save repeating loop" else "Save edited WAV")}
                    }
                }
                item{
                    if(signal!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={signal?.cancel()}){Text("Stop")}}
                    if(message.isNotBlank())Text(message)
                    saved?.let{result->
                        if(result.result.clipped>0)Text("${result.result.clipped} samples reached the PCM limit. Reduce the level for an unclipped edit.",color=MaterialTheme.colorScheme.error)
                        Button(onClick={
                            NexusFileOpen.open(this@NexusSoundEditActivity,NexusLibraryProvider.uriForItem(app,result.item),result.item.mime,result.item.displayName)
                        }){Text("Listen to saved WAV")}
                    }
                }
            }
        }
    }
}
