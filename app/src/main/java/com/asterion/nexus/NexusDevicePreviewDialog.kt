package com.asterion.nexus

import android.net.Uri
import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun NexusDevicePreviewDialog(tree:Uri,close:()->Unit){
    val c=LocalContext.current.applicationContext;val coroutine=rememberCoroutineScope()
    var status by remember(tree){mutableStateOf<NexusDevicePreviewPreparation.Status?>(null)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    LaunchedEffect(tree){
        while(true){
            status=withContext(Dispatchers.IO){NexusDevicePreviewPreparation.status(c,tree)}
            delay(1500)
        }
    }
    fun change(enabled:Boolean,refresh:Boolean=false){
        busy=true;error=""
        coroutine.launch{
            try{withContext(Dispatchers.IO){NexusDevicePreviewPreparation.set(c,tree,enabled,refresh)}}
            catch(e:Exception){error=e.message?:"Preview operation unavailable"}
            finally{busy=false}
        }
    }
    AlertDialog(onDismissRequest=close,title={Text("Device-tree previews")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Prepare persistent original-derived previews from this connected device tree. Reuses its retained inventory where possible; does not import originals or train Asterion.")
            status?.let{Text(it.state);Text("${it.ready} prepared at observation · ${it.visited} examined · ${it.skipped} non-preview assets · ${it.pending} unresolved")}
            Text("Preview cache entries can be evicted under storage pressure. Changed documents require a refreshed observation.")
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            Button(enabled=!busy&&status?.enabled!=true,onClick={change(true)}){Text("Start / resume")}
            OutlinedButton(enabled=!busy&&status?.enabled==true,onClick={change(false)}){Text("Pause")}
            OutlinedButton(enabled=!busy,onClick={change(true,true)}){Text("Prepare latest retained observation")}
        }
    },confirmButton={TextButton(onClick=close){Text("Done")}})
}
