package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

@Composable
internal fun NexusEditionHistory(profile:String,refresh:Int){
    val c=LocalContext.current.applicationContext
    val store=NexusIntegratedExecutables
    val scope=rememberCoroutineScope()
    var entries by remember(profile){mutableStateOf<List<NexusIntegratedExecutables.Edition>>(emptyList())}
    var pending by remember(profile){mutableStateOf<NexusIntegratedExecutables.Edition?>(null)}
    var running by remember(profile){mutableStateOf<CancellationSignal?>(null)}
    var message by remember(profile){mutableStateOf("")}
    var expanded by remember(profile){mutableStateOf(false)}
    DisposableEffect(profile){onDispose{running?.cancel()}}
    LaunchedEffect(profile,refresh){
        entries=withContext(Dispatchers.IO){runCatching{store.editions(c,profile)}.getOrDefault(emptyList())}
    }
    val current=entries.firstOrNull()?:return
    fun select(entry:NexusIntegratedExecutables.Edition?){
        val signal=CancellationSignal()
        running=signal
        message=""
        scope.launch{
            try{
                entries=withContext(Dispatchers.IO){
                    if(entry==null)store.reconnect(c,profile,current.sha,signal)
                    else store.restore(c,profile,current.sha,entry.sha,signal)
                    store.editions(c,profile)
                }
                message=if(entry==null)withContext(Dispatchers.IO){
                    store.acquisition(c,profile)?.optString("optimizerOrigin")?.takeIf{it.isNotBlank()}
                        ?:"Original learning journal reconnected."
                }else "Restored. Reopen the workspace to use this revision."
            }catch(cancel:CancellationException){throw cancel}
            catch(_:android.os.OperationCanceledException){message="Cancelled"}
            catch(e:Exception){message=e.message?:"Could not verify this revision"}
            catch(_:LinkageError){message="Native runtime unavailable"}
            finally{running=null}
        }
    }
    Text("Selected edition · "+current.sha.take(16),style=MaterialTheme.typography.titleSmall)
    NexusIndependentImpactUi(profile,current.sha,running==null)
    if(current.attached){
        TextButton(enabled=running==null,onClick={select(null)}){Text("Recheck learning and recover missing optimizer state")}
    }
    if(!current.attached){
        Text("Requires the signed learning index and matching weight spans. The next full refinement starts fresh moments only for parameters with missing optimizer files. All surviving spans must authenticate.",style=MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled=running==null,onClick={select(null)}){Text("Verify and reconnect learning")}
    }
    if(entries.size>1){
        TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Hide revisions" else "Earlier operational revisions")}
        if(expanded)for(entry in entries.drop(1)){
            NexusIndependentImpactUi(profile,entry.sha,running==null)
            OutlinedButton(enabled=running==null,onClick={pending=entry}){
                Text("Restore "+entry.sha.take(16)+if(entry.attached)" · learning linked" else " · journal unlinked")
            }
        }
    }
    if(message.isNotEmpty())Text(message)
    running?.let{signal->TextButton(onClick=signal::cancel){Text("Cancel verification")}}
    pending?.let{entry->
        AlertDialog(onDismissRequest={pending=null},title={Text("Restore earlier edition?")},
            text={Text("Revision "+entry.revision+" will become active after verification. The current edition stays available. Reserve comparison cases again before learning.")},
            confirmButton={TextButton(onClick={pending=null;select(entry)}){Text("Restore")}},
            dismissButton={TextButton(onClick={pending=null}){Text("Cancel")}})
    }
}
