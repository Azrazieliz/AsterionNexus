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
    var statuses by remember(scopes){mutableStateOf<List<NexusPreviewPreparation.Status>>(emptyList())}
    LaunchedEffect(scopes){
        while(true){
            statuses=withContext(Dispatchers.IO){NexusPreviewPreparation.status(c,scopes,"/")}
            delay(1500L)
        }
    }
    AlertDialog(onDismissRequest=close,title={Text("Preview preparation")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("All indexed Library folders")
            Text("Previews are prepared automatically in the background. Existing verified previews are retained and reused; originals are not permanently duplicated.")
            Text("Prepared revision observations: "+statuses.sumOf{it.ready})
            Text("Inspected revision observations: "+statuses.sumOf{it.visited})
            Text("Awaiting retry: "+statuses.sumOf{it.pending})
            Text(statuses.map{it.state}.distinct().joinToString(" · "))
        }
    },confirmButton={TextButton(onClick=close){Text("Close")}})
}
