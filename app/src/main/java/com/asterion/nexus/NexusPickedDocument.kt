package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel

internal enum class NexusDocumentIssue(val message:String,val retryable:Boolean){
    EXPIRED("Read access expired. Select this file again to allow reading.",false),
    MISSING("File unavailable. Reconnect the source, then retry or choose another copy.",true),
    UNSUPPORTED("Nexus has no native viewer for this file type. Open it with another app.",false),
    UNAVAILABLE("Couldn’t open this file. Check the source and available storage, then retry.",true);
    companion object{
        fun from(failure:Exception)=when(failure){
            is SecurityException->EXPIRED
            is java.io.FileNotFoundException->MISSING
            else->UNAVAILABLE
        }
    }
}

/** Rotation may restart the read. The URI is not placed inside a saved-state
 * parcel, logged or adopted as a Library import. Even identical URI choices
 * are separate user actions. */
internal class NexusPickedDocument:ViewModel(){
    class Selection(val uri:Uri,val issue:NexusDocumentIssue?=null)
    var pending by mutableStateOf<Selection?>(null)
        private set
    fun choose(uri:Uri){pending=Selection(uri)}
    fun failed(selected:Selection,issue:NexusDocumentIssue){
        if(pending===selected)pending=Selection(selected.uri,issue)
    }
    fun retry(selected:Selection){
        if(pending===selected&&selected.issue?.retryable==true)choose(selected.uri)
    }
    fun cancel(){pending=null}
    fun finish(selected:Selection){if(pending===selected)cancel()}
}

@Composable
internal fun NexusPickedDocumentProgress(owner:ComponentActivity,picker:NexusPickedDocument,
                                         nativeOnly:Boolean=false,chooseAnother:(()->Boolean)?=null,
                                         finished:()->Unit={}){
    val choice=picker.pending?:return
    val issue=choice.issue
    fun close(){
        if(picker.pending!==choice)return
        picker.finish(choice)
        finished()
    }
    if(issue==null)DisposableEffect(owner,choice,nativeOnly){
        val signal=CancellationSignal()
        val incoming=if(nativeOnly)owner.intent else null
        val dispatch=NexusIncomingFileActivity.openSelected(owner,choice.uri,incoming?.type,
            onFailure={problem->picker.failed(choice,problem)},onFinished=::close,
            nativeOnly=nativeOnly,fallbackTitle=runCatching{incoming?.getStringExtra("nexus_fallback_title")}.getOrNull(),
            signal=signal,stillCurrent={picker.pending===choice})
        onDispose{
            signal.cancel()
            dispatch.cancel()
        }
    }
    AlertDialog(
        onDismissRequest=::close,
        title={Text(if(issue==null)"Opening file" else "Couldn’t open file")},
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            Text(issue?.message?:"Checking access and file type…",Modifier.semantics{liveRegion=LiveRegionMode.Polite})
            if(issue==null)LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=12.dp))
            else if(!nativeOnly&&chooseAnother!=null)TextButton(onClick={
                if(picker.pending===choice&&chooseAnother())close()
            }){Text("Choose another file")}
        }},
        confirmButton={
            if(issue?.retryable==true)TextButton(onClick={picker.retry(choice)}){Text("Retry")}
            else TextButton(onClick=::close){Text(if(issue==null)"Cancel" else "Close")}
        },
        dismissButton={if(issue?.retryable==true)TextButton(onClick=::close){Text("Close")}}
    )
}
