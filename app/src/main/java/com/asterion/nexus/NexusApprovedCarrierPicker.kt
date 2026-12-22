package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Browsing only lists compatible types. The receiver verifies the signed
 * task after selection, and the owner must still choose Run explicitly. */
@Composable
internal fun NexusApprovedCarrierPicker(enabled:Boolean,project:String,profiles:Set<String>,
                                        select:(NexusSignedCarrierStage.RetainedChoice)->Unit){
    NexusApprovedCarrierPicker(enabled,project,profiles,startsCreation=false,select=select)
}

@Composable
internal fun NexusApprovedCarrierPicker(enabled:Boolean,project:String,profiles:Set<String>,startsCreation:Boolean,
                                        select:(NexusSignedCarrierStage.RetainedChoice)->Unit){
    val app=LocalContext.current.applicationContext
    var show by remember(project,profiles){mutableStateOf(false)}
    OutlinedButton(enabled=enabled,onClick={show=true}){Text(if(startsCreation)"More saved Knowledge" else "Choose saved Knowledge")}
    if(show&&enabled){
        val signal=remember(project,profiles){CancellationSignal()}
        var available by remember(project,profiles){mutableStateOf<NexusSignedCarrierStage.RetainedList?>(null)}
        var error by remember(project,profiles){mutableStateOf<String?>(null)}
        DisposableEffect(signal){onDispose{signal.cancel()}}
        LaunchedEffect(app,signal){
            try{available=withContext(Dispatchers.IO){NexusSignedCarrierStage.choices(app,project,profiles,signal)}}
            catch(stop:CancellationException){throw stop}
            catch(_:Exception){if(!signal.isCanceled)error="Saved Knowledge could not be read."}
        }
        AlertDialog(onDismissRequest={show=false},title={Text("Saved Knowledge")},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                val current=available
                Text(if(startsCreation)"Choose the file to create the result. Its exact task and approval are checked first."
                    else "Choose a compatible file. Its task and approval will be checked before you can run it.")
                when{
                    error!=null->Text(checkNotNull(error))
                    current==null->Text("Reading saved Knowledge…")
                    current.rows.isEmpty()->Text("No compatible saved Knowledge in this project. You can still choose a file.")
                    else->LazyColumn(Modifier.heightIn(max=300.dp)){
                        items(current.rows,key={it.pin.kind+":"+it.pin.namespace+":"+it.pin.revision+":"+it.pin.sha}){row->
                            TextButton(modifier=Modifier.fillMaxWidth(),onClick={show=false;select(row)}){
                                Column(Modifier.fillMaxWidth()){
                                    Text(row.label)
                                    Text((if(startsCreation)"Create with this file · " else "")+
                                        row.pin.profile+" · revision "+row.pin.revision.take(12),
                                        style=MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                if(current!=null&&current.unavailable>0)Text("${current.unavailable} saved entries could not be read.")
            }
        },confirmButton={TextButton(onClick={show=false}){Text("Cancel")}})
    }
}
