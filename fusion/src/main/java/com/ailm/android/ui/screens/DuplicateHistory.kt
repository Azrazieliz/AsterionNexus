package com.ailm.android.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ailm.android.runtime.FusionDuplicateStorage.Receipt
import com.ailm.android.runtime.StandaloneRuntime
import kotlinx.coroutines.*

/** Review remains the owner surface even after a comparison leaves the queue. */
@Composable
internal fun DuplicateHistory(busy:Boolean,onChanged:()->Unit) {
    var show by remember{mutableStateOf(false)}
    TextButton(onClick={show=true},enabled=!busy){Text("Duplicate decisions")}
    if (!show)return
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var before by remember{mutableStateOf(Long.MAX_VALUE)}
    var refresh by remember{mutableIntStateOf(0)}
    var rows by remember{mutableStateOf<List<Pair<Receipt,Boolean>>>(emptyList())}
    var selected by remember{mutableStateOf<Receipt?>(null)}
    var undo by remember{mutableStateOf(false)}
    var waiting by remember{mutableStateOf(false)}
    var running by remember{mutableStateOf<Job?>(null)}
    var message by remember{mutableStateOf("")}
    LaunchedEffect(before,refresh){
        waiting=true
        rows=emptyList()
        try {
            rows=withContext(Dispatchers.IO){
                val storage=StandaloneRuntime.duplicateStorage()
                storage.history(before).map{entry->entry to runCatching { storage.canRelease(entry) }.getOrDefault(false)}
            }
        } catch(e:CancellationException){throw e}
        catch(_:Exception){message="Could not read the duplicate history."}
        finally{waiting=false}
    }
    fun size(row:Receipt)=android.text.format.Formatter.formatFileSize(context,row.bytes)
    fun summary(row:Receipt)=when {
        row.undone -> "Metadata restored"
        row.state=="CLOUD_ONLY" -> "Offline copy released"
        row.state=="RETAINED" -> "Metadata combined"
        else -> "Storage change needs verification"
    }
    fun action(row:Receipt)=when(row.state){
        "CLOUD_ONLY"->"Restore offline"
        "RETAINED"->"Verify and release offline copy"
        else->"Check storage"
    }
    val confirm=selected
    AlertDialog(
        title={Text(if(confirm==null)"Duplicate decisions" else if(undo)"Undo metadata changes?" else action(confirm))},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodyMedium)
                when {
                    waiting -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    confirm!=null -> {
                        Text("Receipt #${confirm.id} · keep #${confirm.keeper} · second copy #${confirm.donor} · ${size(confirm)}")
                        Text(when {
                            undo -> "Restore only the labels, favourite and memberships changed by this decision. Reopen this exact comparison in Review."
                            confirm.state=="RETAINED" -> "Recheck the complete TeraBox survivor and local copy. Only the unpinned Nexus copy will be removed. Entries sharing its bytes will need TeraBox until you restore offline. No cloud object is deleted."
                            confirm.state=="CLOUD_ONLY" -> "Download the exact verified original and pin it offline. This uses device storage and data."
                            else -> "Inspect the current copy and recovery receipt. This does not retry the interrupted operation."
                        })
                    }
                    else -> {
                        Text("Only verified, unpinned Nexus copies with a matching TeraBox survivor can be released. Independent originals are always retained.",
                            style=MaterialTheme.typography.bodySmall)
                        if(rows.isEmpty())Text("No more saved decisions.")
                        for ((row,eligible) in rows){
                            HorizontalDivider()
                            Text("#${row.id} · ${summary(row)}",style=MaterialTheme.typography.titleSmall)
                            Text("Primary #${row.keeper} · second #${row.donor} · ${size(row)}",
                                style=MaterialTheme.typography.bodySmall)
                            if(!row.undone && (eligible || row.state!="RETAINED"))
                                TextButton(onClick={selected=row;undo=false;message=""}){Text(action(row))}
                            if(!row.undone && row.state=="RETAINED")
                                TextButton(onClick={selected=row;undo=true;message=""}){Text("Undo metadata")}
                        }
                        if(rows.size==20)TextButton(onClick={before=rows.last().first.id;message=""}){Text("Older decisions")}
                        if(before!=Long.MAX_VALUE)TextButton(onClick={before=Long.MAX_VALUE;message=""}){Text("Newest decisions")}
                    }
                }
            }
        },
        onDismissRequest={if(!waiting){if(selected==null)show=false else selected=null}},
        confirmButton={
            if(confirm!=null)Button(enabled=!waiting,onClick={
                // Capture before entering the I/O queue and storage lock.
                // Undo is local metadata only; keep it usable while paused.
                val power=if(undo)null else StandaloneRuntime.duplicatePowerGate()
                waiting=true
                running=scope.launch {
                    try {
                        message=if(power==null)withContext(Dispatchers.IO){
                            check(StandaloneRuntime.undoDuplicate(confirm))
                            "Metadata restored. Both originals retained."
                        }else{
                            val job=currentCoroutineContext()
                            val completed=runInterruptible(Dispatchers.IO){
                                StandaloneRuntime.changeDuplicateStorage(confirm){job.isActive && power()}
                            }
                            if(completed.state=="RETAINED")"Offline copy verified on this phone."
                            else "TeraBox survivor retained. Offline copy released."
                        }
                        onChanged()
                    } catch(e:CancellationException){
                        message="Stopped. Check the saved receipt before another change."
                        throw e
                    }
                    catch(_:Exception){message=when{
                        power==null->"The receipt or artwork changed. Later edits were not overwritten."
                        !power()->"Nexus paused or restarted. Turn Nexus on and check the receipt before trying again."
                        else->"Storage could not be confirmed. Check the receipt and access before trying again."
                    }}
                    finally{selected=null;running=null;refresh++}
                }
            }){Text(if(undo)"Undo" else action(confirm))}
        },
        dismissButton={TextButton(enabled=!waiting || (running!=null && !undo),onClick={
            if(running!=null)running?.cancel() else if(confirm==null)show=false else selected=null
        }){
            Text(if(running!=null)"Stop" else if(confirm==null)"Close" else "Cancel")
        }}
    )
}
