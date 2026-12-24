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
 * The current Sound edition is preselected as its cooperating producer.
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
    val active by rememberUpdatedState(running)
    DisposableEffect(pin,project){onDispose{active?.cancel()}}
    OutlinedButton(enabled=enabled&&running==null,onClick={
        open=true;rows=emptyList();problem=""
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
                Text("Choose an independent Artist file. Its native musical and vocal studies open with this Sound edition already selected.")
                if(running!=null)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error)
                if(rows.isEmpty()&&running==null&&problem.isBlank())Text("No complete Artist Knowledge is saved yet.")
                for(row in rows)OutlinedButton(enabled=running==null,onClick={
                    val signal=CancellationSignal();running=signal;problem=""
                    scope.launch{
                        try{
                            val intent=withContext(Dispatchers.IO){
                                val c=activity.applicationContext
                                NexusKnowledgeFiles.requireStudySelection(c,row)
                                require(NexusControlAssetWork.general(c,"E05")==pin){"Reopen the current Sound edition."}
                                NexusKnowledgeFiles.opening(c,row)
                                    .putExtra("artistProducer",NexusPrivateReviewSource.uri(c,pin).toString())
                                    .putExtra("project",project)
                            }
                            signal.throwIfCanceled()
                            if(open){open=false;activity.startActivity(intent)}
                        }catch(e:CancellationException){signal.cancel();throw e}
                        catch(e:Exception){problem=e.message?:"The Artist or Sound edition changed."}
                        finally{if(running===signal)running=null}
                    }
                },modifier=Modifier.fillMaxWidth()){Text(row.optString("title").ifBlank{NexusVisualKnowledge.label(row)})}
            }
        },confirmButton={TextButton(onClick={running?.cancel();open=false}){Text("Close")}})
}
