package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel

/** Rotation may restart the read. The URI is not placed inside a saved-state
 * parcel, logged or adopted as a Library import. Even identical URI choices
 * are separate user actions. */
internal class NexusPickedDocument:ViewModel(){
    class Selection(val uri:Uri)
    var pending by mutableStateOf<Selection?>(null)
        private set
    fun choose(uri:Uri){pending=Selection(uri)}
    fun cancel(){pending=null}
    fun finish(selected:Selection){if(pending===selected)cancel()}
}

@Composable
internal fun NexusPickedDocumentProgress(owner:ComponentActivity,picker:NexusPickedDocument){
    val choice=picker.pending?:return
    DisposableEffect(owner,choice){
        val signal=CancellationSignal()
        val dispatch=NexusIncomingFileActivity.openSelected(owner,choice.uri,null,
            onFailure={message->Toast.makeText(owner,message,Toast.LENGTH_LONG).show()},
            onFinished={picker.finish(choice)},signal=signal,stillCurrent={picker.pending===choice})
        onDispose{
            signal.cancel()
            dispatch.cancel()
        }
    }
    AlertDialog(
        onDismissRequest={picker.finish(choice)},
        title={Text("Opening file")},
        text={Column{
            Text("Checking access and file type…")
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=12.dp))
        }},
        confirmButton={TextButton(onClick={picker.finish(choice)}){Text("Cancel")}}
    )
}
