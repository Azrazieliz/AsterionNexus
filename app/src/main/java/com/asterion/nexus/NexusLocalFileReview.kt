package com.asterion.nexus

import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

@Composable
internal fun NexusLocalFileReview(owner:ComponentActivity,controller:NexusLocalFile,
                                 choose:()->Unit,refresh:()->Unit,open:(NexusRegistry.Item,NexusCopyChoice)->Unit){
    val current by controller.state.collectAsState()
    val step=current?:return
    if(step is NexusLocalFile.Picker)return
    val scope=rememberCoroutineScope()
    var checking by remember(step){mutableStateOf(false)}
    var inspectFailed by remember(step){mutableStateOf(false)}
    fun close():Boolean{
        if(!controller.dismiss(step))return false
        if(step is NexusLocalFile.Saved)refresh()
        return true
    }
    fun size(bytes:Long)=Formatter.formatFileSize(owner,bytes)
    fun inspect(pkg:NexusLocalFile.Package){
        if(checking)return
        checking=true
        inspectFailed=false
        scope.launch{
            try{
                val app=owner.applicationContext
                runInterruptible(Dispatchers.IO){check(NexusPhoneUpload.document(app,pkg.uri)==pkg.source)}
                if(controller.state.value===pkg&&owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)){
                    // The viewer checks the wire itself. No task, profile,
                    // publisher trust, execution or learning grant is passed.
                    check(NexusFileOpen.openNative(owner,pkg.uri,NexusAsterionPackage.MIME,pkg.source.name,-1L))
                    close()
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){inspectFailed=true}
            finally{checking=false}
        }
    }
    AlertDialog(
        onDismissRequest={close()},
        title={Text(when(step){
            is NexusLocalFile.Review->"Keep a private copy?"
            is NexusLocalFile.Package->"Inspect Asterion file?"
            is NexusLocalFile.Saved->"Saved on this phone"
            is NexusLocalFile.Problem->"Check local file"
            is NexusLocalFile.Progress->when{
                step.committing->"Verifying the saved copy"
                step.copying->"Copying to Library"
                else->"Checking local file"
            }
            is NexusLocalFile.Picker->"Add local file"
        })},
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            when(step){
                is NexusLocalFile.Review->{
                    var details by remember(step){mutableStateOf(false)}
                    Text(step.source.name)
                    Text(size(step.bytes),style=MaterialTheme.typography.bodySmall)
                    Text("Keep a copy in Nexus. The original stays where it is. Supported books are indexed privately. This doesn’t upload the file or authorize training.",
                        Modifier.padding(vertical=12.dp))
                    TextButton(onClick={details=!details}){Text(if(details)"Hide details" else "File details")}
                    if(details){
                        Text(step.bytes.toString()+" bytes · "+step.mime,style=MaterialTheme.typography.bodySmall)
                        Text("SHA-256 · "+step.sha,style=MaterialTheme.typography.bodySmall)
                    }
                }
                is NexusLocalFile.Package->{
                    Text(step.source.name)
                    Text("Asterion packages can be inspected from the original. This action won’t add a copy to Library, install a model or authorize computation.",
                        Modifier.padding(top=12.dp))
                    if(checking)LinearProgressIndicator(Modifier.fillMaxWidth())
                    if(inspectFailed)Text("Couldn’t open the original. Check access and choose it again.")
                }
                is NexusLocalFile.Progress->{
                    Text(when{
                        step.committing->"Checking and saving your copy…"
                        step.done<=0->"Waiting for file access…"
                        step.total<=0->size(step.done)+" read"
                        else->size(step.done)+" of "+size(step.total)
                    })
                    val bar=Modifier.fillMaxWidth().padding(top=12.dp)
                    if(step.total>0&&!step.committing)
                        LinearProgressIndicator(progress={step.done.toFloat()/step.total},modifier=bar)
                    else LinearProgressIndicator(bar)
                }
                is NexusLocalFile.Problem->Text(step.detail)
                is NexusLocalFile.Saved->{
                    Text(step.item.displayName)
                    Text(size(step.item.length),style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={if(close())open(step.item,NexusCopyChoice.ACTIONS)}){Text("File actions")}
                }
                is NexusLocalFile.Picker->Unit
            }
        }},
        confirmButton={
            when(step){
                is NexusLocalFile.Review->TextButton(onClick={controller.approve(owner,step)}){Text("Save copy")}
                is NexusLocalFile.Package->TextButton(enabled=!checking,onClick={inspect(step)}){Text("Inspect")}
                is NexusLocalFile.Problem->TextButton(onClick={if(close())choose()}){Text("Choose file")}
                is NexusLocalFile.Saved->TextButton(onClick={if(close())open(step.item,NexusCopyChoice.OPEN)}){Text("Open copy")}
                else->Unit
            }
        },
        dismissButton={
            if(step !is NexusLocalFile.Progress||!step.committing)
                TextButton(onClick={close()}){Text(when(step){
                    is NexusLocalFile.Progress->"Stop"
                    is NexusLocalFile.Review,is NexusLocalFile.Package->"Cancel"
                    else->"Close"
                })}
        }
    )
}
