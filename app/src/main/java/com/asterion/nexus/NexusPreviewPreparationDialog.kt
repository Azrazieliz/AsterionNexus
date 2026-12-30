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
    var registered by remember{mutableStateOf<NexusPreviewPreparation.RegistryStatus?>(null)}
    LaunchedEffect(scopes){
        while(true){
            val snapshot=withContext(Dispatchers.IO){
                NexusPreviewPreparation.status(c,scopes,"/") to NexusPreviewPreparation.registryStatus(c)
            }
            statuses=snapshot.first;registered=snapshot.second
            delay(1500L)
        }
    }
    AlertDialog(onDismissRequest=close,title={Text("Preview preparation")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("All indexed Library folders")
            Text("Previews are prepared automatically in the background. Existing verified previews are retained and reused; originals are not permanently duplicated.")
            Text("Indexed paths with verified previews: "+statuses.sumOf{it.ready})
            Text("Indexed paths examined: "+statuses.sumOf{it.visited})
            Text("Indexed paths awaiting retry: "+statuses.sumOf{it.pending})
            registered?.let{
                // Registry aliases can overlap provider paths. Report the
                // two inventories separately rather than double-counting.
                Text("Registered locations with verified previews: "+it.ready)
                Text("Registered locations examined: "+it.visited)
                Text("Registered locations awaiting retry: "+it.pending)
                if(it.recovering)Text("Checking earlier preview preparation records")
            }
            Text("A failed or unavailable preview remains pending; examining a file does not mean its preview is ready.")
            Text(statuses.map{it.state}.distinct().joinToString(" · "))
        }
    },confirmButton={TextButton(onClick=close){Text("Close")}})
}
