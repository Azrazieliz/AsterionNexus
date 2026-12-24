package com.asterion.nexus

import android.content.Intent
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

/** Artist vocal identity is the actual K05 voice operation, not a spectral
 * profile or the instrument-articulation role. The native cooperation
 * studio remains authoritative for admissibility and source-owner grants. */
internal object NexusVoiceArtists {
    const val EXTRA="nexus.selected-artist-voice"
    fun accepts(row:JSONObject,project:String)=row.optString("profile")=="K05"&&
        !row.optBoolean("visual")&&!row.optBoolean("incomplete")&&row.optBoolean("artistVoiceAvailable")&&
        row.optString("project").let{it.isBlank()||it==project}
    fun exact(c:android.content.Context,row:JSONObject,project:String,signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        require(accepts(row,project))
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val manifest=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                .put("namespace",pin.namespace).put("revision",pin.revision).put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K05"&&manifest.getString("revision")==pin.revision&&
                manifest.getJSONObject("exports").has("artist.voice")){"The actual Artist edition has no owned vocal operation."}
            pin
        }
    }
}
@Composable internal fun NexusVoiceArtistPicker(activity:NexusArrangementActivity,pin:NexusPrivateReviewSource.Binding,
                                                project:String,enabled:Boolean){
    val scope=rememberCoroutineScope();val c=activity.applicationContext
    var open by remember{mutableStateOf(false)};var busy by remember{mutableStateOf<CancellationSignal?>(null)}
    var rows by remember{mutableStateOf(emptyList<JSONObject>())};var selected by remember{mutableStateOf<JSONObject?>(null)}
    var status by remember{mutableStateOf("")};val active by rememberUpdatedState(busy)
    DisposableEffect(pin,project){onDispose{active?.cancel()}}
    fun launch(row:JSONObject,produce:Boolean){
        val signal=CancellationSignal();busy=signal;status=""
        scope.launch {
            try{
                val intent=withContext(Dispatchers.IO){
                    val artist=NexusVoiceArtists.exact(c,row,project,signal)
                    if(produce)Intent(activity,NexusNativeAsterionActivity::class.java)
                        .setData(NexusPrivateReviewSource.uri(c,pin))
                        .putExtra(NexusVoiceArtists.EXTRA,NexusPrivateReviewSource.uri(c,artist).toString())
                        .putExtra("title","Voice · "+row.optString("title"))
                    else NexusKnowledgeFiles.opening(c,row)
                }.putExtra("project",project)
                signal.throwIfCanceled();if(open){open=false;activity.startActivity(intent)}
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=e.message?:"Artist voice unavailable."}
            finally{if(busy===signal)busy=null}
        }
    }
    OutlinedButton(enabled=enabled&&busy==null,onClick={
        open=true;selected=null;rows=emptyList();status="";val signal=CancellationSignal();busy=signal
        scope.launch{
            try{rows=withContext(Dispatchers.IO){NexusKnowledgeFiles.entries(c,signal).filter{NexusVoiceArtists.accepts(it,project)}}}
            catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=e.message?:"Artist Knowledge unavailable."}
            finally{if(busy===signal)busy=null}
        }
    }){Text("Artist voice")}
    if(open)AlertDialog(onDismissRequest={busy?.cancel();open=false},title={Text("Select an Artist voice")},text={
        Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())){
            if(busy!=null)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(status.isNotBlank())Text(status,color=MaterialTheme.colorScheme.error)
            if(rows.isEmpty()&&busy==null)Text("No retained Artist with an owned vocal operation is available.")
            val choice=selected
            if(choice==null)for(row in rows)TextButton(enabled=busy==null,onClick={selected=row}){Text(NexusVisualKnowledge.label(row))}
            else{
                Text(NexusVisualKnowledge.label(choice))
                Text("The native Voice workspace checks whether this edition can cooperate with the selected vocal operation.")
                Button(enabled=busy==null,onClick={launch(choice,true)}){Text("Open Voice workspace")}
                TextButton(enabled=busy==null,onClick={launch(choice,false)}){Text("Inspect Artist voice package")}
                TextButton(enabled=busy==null,onClick={selected=null}){Text("Choose another")}
            }
        }
    },confirmButton={TextButton(onClick={busy?.cancel();open=false}){Text("Close")}})
}
