package com.asterion.nexus

import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NexusPreviewPreparationDialog(scopes:List<String>,folder:String,close:()->Unit){
    val c=LocalContext.current.applicationContext
    val coroutine=rememberCoroutineScope()
    var statuses by remember(scopes,folder){mutableStateOf<List<NexusPreviewPreparation.Status>>(emptyList())}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    LaunchedEffect(scopes,folder){
        while(true){
            statuses=withContext(Dispatchers.IO){NexusPreviewPreparation.status(c,scopes,folder)}
            delay(1500L)
        }
    }
    val enabled=statuses.any{it.enabled}
    fun change(value:Boolean){
        busy=true
        coroutine.launch{
            try{withContext(Dispatchers.IO){NexusPreviewPreparation.setEnabled(c,scopes,folder,value)}}
            catch(e:Exception){error=e.message?:"Could not change preview preparation"}
            finally{busy=false}
        }
    }
    AlertDialog(onDismissRequest=close,title={Text("Prepare previews")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(if(folder=="/")"All indexed folders in the selected accounts" else folder)
            Text("Prepare and retain WebP previews, including from original file bytes when needed. This can use substantial network data and storage. Existing indexed files and cached previews are reused; originals are not permanently duplicated.")
            Text("Prepared revision observations: "+statuses.sumOf{it.ready})
            Text("Inspected revision observations: "+statuses.sumOf{it.visited})
            Text("Awaiting retry: "+statuses.sumOf{it.pending})
            Text(statuses.map{it.state}.distinct().joinToString(" · "))
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={TextButton(enabled=!busy&&statuses.isNotEmpty(),onClick={change(!enabled)}){Text(if(enabled)"Pause" else "Start / resume")}},
       dismissButton={TextButton(onClick=close){Text("Close")}})
}
