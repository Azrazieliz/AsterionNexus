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

/** Direct ordinary E05 entry to the existing complete K05 native studio.
 * The current Sound edition is selected only when its signed contract declares the score role.
 * A K05 Artist is not falsely treated as a signed preauthored task carrier,
 * and the native studio still verifies any required cooperation grant. */
@Composable internal fun NexusSoundArtistPicker(activity:NexusArrangementActivity,pin:NexusPrivateReviewSource.Binding,
                                                project:String,enabled:Boolean){
    require(pin.profile=="E05")
    val scope=rememberCoroutineScope()
    var open by remember{mutableStateOf(false)}
    var running by remember{mutableStateOf<CancellationSignal?>(null)}
    var rows by remember{mutableStateOf(emptyList<JSONObject>())}
    var problem by remember{mutableStateOf("")}
    var selectedArtist by remember{mutableStateOf<JSONObject?>(null)}
    var alternate by remember{mutableStateOf<NexusPrivateReviewSource.Binding?>(null)}
    val active by rememberUpdatedState(running)
    DisposableEffect(pin,project){onDispose{active?.cancel()}}
    OutlinedButton(enabled=enabled&&running==null,onClick={
        open=true;rows=emptyList();problem="";selectedArtist=null;alternate=null
        val signal=CancellationSignal();running=signal
        scope.launch{
            try{
                rows=withContext(Dispatchers.IO){
                    NexusKnowledgeFiles.entries(activity.applicationContext,signal).filter{row->
                        row.optString("profile")=="K05"&&!row.optBoolean("visual")&&!row.optBoolean("incomplete")&&
                            row.optString("project").let{it.isBlank()||it==project}
                    }
                }
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){problem=e.message?:"Artist Knowledge could not be opened."}
            finally{if(running===signal)running=null}
        }
    }){Text("Choose Artist Knowledge")}
    if(open)AlertDialog(onDismissRequest={running?.cancel();open=false},title={Text("Create with an Artist")},
        text={
            Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text("Choose an independent Artist file. A Sound edition is selected only when its signed native producer accepts the Artist's actual musical score.")
                if(running!=null)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error)
                if(rows.isEmpty()&&running==null&&problem.isBlank())Text("No independently retained musical Artist Knowledge is saved yet.")
                val chosen=selectedArtist
                if(chosen==null)for(row in rows)OutlinedButton(enabled=running==null,onClick={
                    val signal=CancellationSignal();running=signal;problem=""
                    scope.launch{
                        try{
                            val c=activity.applicationContext
                            val producer=withContext(Dispatchers.IO){
                                NexusKnowledgeFiles.requireStudySelection(c,row)
                                require(NexusControlAssetWork.general(c,"E05")==pin){"Reopen the current Sound edition."}
                                if(NexusArtistSoundCapability.hasScoreProducer(c,pin,signal))pin else null
                            }
                            signal.throwIfCanceled()
                            if(producer!=null&&open){
                                val intent=withContext(Dispatchers.IO){NexusKnowledgeFiles.opening(c,row)
                                    .putExtra("artistProducer",NexusPrivateReviewSource.uri(c,producer).toString())
                                    .putExtra("project",project)}
                                signal.throwIfCanceled()
                                if(open){open=false;activity.startActivity(intent)}
                            }else if(open){
                                selectedArtist=row
                                alternate=withContext(Dispatchers.IO){NexusArtistSoundCapability.earlier(c,pin,signal)}
                            }
                        }catch(e:CancellationException){signal.cancel();throw e}
                        catch(e:Exception){problem=e.message?:"The Artist or Sound edition changed."}
                        finally{if(running===signal)running=null}
                    }
                },modifier=Modifier.fillMaxWidth()){Column{
                    Text(row.optString("title").ifBlank{NexusVisualKnowledge.label(row)})
                    Text(NexusArtistKnowledgeStatus.label(row),style=MaterialTheme.typography.bodySmall)
                }}
                if(chosen!=null){
                    Text("The current Sound edition does not declare the native musical-score input. It can still use independently authored Sound layers.")
                    if(running==null&&alternate==null)Text("No compatible earlier retained Sound edition was found.")
                    alternate?.let{producer->OutlinedButton(enabled=running==null,onClick={
                        val signal=CancellationSignal();running=signal;problem=""
                        scope.launch{
                            try{
                                val intent=withContext(Dispatchers.IO){
                                    val c=activity.applicationContext
                                    NexusKnowledgeFiles.requireStudySelection(c,chosen)
                                    require(NexusArtistSoundCapability.hasScoreProducer(c,producer,signal))
                                    NexusKnowledgeFiles.opening(c,chosen)
                                        .putExtra("artistProducer",NexusPrivateReviewSource.uri(c,producer).toString())
                                        .putExtra("project",project)
                                }
                                signal.throwIfCanceled()
                                if(open){open=false;activity.startActivity(intent)}
                            }catch(e:CancellationException){signal.cancel();throw e}
                            catch(e:Exception){problem=e.message?:"The earlier exact producer is unavailable."}
                            finally{if(running===signal)running=null}
                        }
                    },modifier=Modifier.fillMaxWidth()){Text("Use compatible edition · "+producer.revision.take(10))}}
                    TextButton(enabled=running==null,onClick={
                        try{
                            val c=activity.applicationContext
                            NexusKnowledgeFiles.requireStudySelection(c,chosen)
                            activity.startActivity(NexusKnowledgeFiles.opening(c,chosen).putExtra("project",project))
                            open=false
                        }catch(e:Exception){problem=e.message?:"Artist studies unavailable."}
                    }){Text("Open Artist studies only")}
                    TextButton(enabled=running==null,onClick={selectedArtist=null;alternate=null;problem=""}){Text("Choose another Artist")}
                }
            }
        },confirmButton={TextButton(onClick={running?.cancel();open=false}){Text("Close")}})
}
