package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** A read-only view of the exact written source, plus an optional text-file
 * export chosen by the user. No new Knowledge is constructed or mutated. */
class NexusWrittenMethodologyActivity:ComponentActivity(){
    companion object{
        internal fun intent(c:Context,pin:NexusPrivateReviewSource.Binding):Intent{
            require(pin.kind=="knowledge"&&pin.profile=="K02")
            return Intent(c,NexusWrittenMethodologyActivity::class.java).setData(NexusPrivateReviewSource.uri(c,pin))
        }
    }
    private var selectedDocument:android.net.Uri? by mutableStateOf(null)
    private val createDocument=registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){
        selectedDocument=it
    }
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}.getOrNull()
            ?.takeIf{it.kind=="knowledge"&&it.profile=="K02"}?:run{finish();return}
        setContent{NexusSkin{Writing(pin)}}
    }
    @Composable private fun Writing(pin:NexusPrivateReviewSource.Binding){
        var source by remember{mutableStateOf<String?>(null)}
        var busy by remember{mutableStateOf(true)}
        var message by remember{mutableStateOf("")}
        var retry by remember{mutableIntStateOf(0)}
        var exporting by remember{mutableStateOf(false)}
        val signal=remember(retry){CancellationSignal()}
        DisposableEffect(signal){onDispose{signal.cancel()}}
        LaunchedEffect(signal){
            busy=true;message="";source=null
            try{
                source=runInterruptible(Dispatchers.IO){
                    NexusKnowledgeQuestions.writtenMethodology(applicationContext,pin,signal)
                }
                if(source==null)message="This Methodology does not retain an original written source."
            }catch(cancel:CancellationException){signal.cancel();throw cancel}
            catch(e:Exception){message=e.message?:"The exact written source could not be opened."}
            finally{busy=false}
        }
        val destination=selectedDocument
        LaunchedEffect(destination,source){
            val target=destination?:return@LaunchedEffect
            val text=source?:return@LaunchedEffect
            exporting=true;message=""
            try{
                runInterruptible(Dispatchers.IO){
                    val bytes=text.toByteArray(Charsets.UTF_8)
                    contentResolver.openOutputStream(target,"wt")?.use{it.write(bytes)}
                        ?:error("The selected document could not be opened.")
                    val readback=contentResolver.openInputStream(target)?.use{input->
                        val digest=java.security.MessageDigest.getInstance("SHA-256")
                        val buffer=ByteArray(32*1024);var count=0L
                        while(true){val n=input.read(buffer);if(n<0)break;if(n>0){digest.update(buffer,0,n);count+=n}}
                        count==bytes.size.toLong()&&digest.digest().contentEquals(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
                    }?:false
                    require(readback){"The saved text could not be verified against the signed source."}
                }
                message="Original text saved and verified."
            }catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){message=e.message?:"The written source could not be saved."}
            finally{selectedDocument=null;exporting=false}
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("Back")}
            Text("Original writing",style=MaterialTheme.typography.headlineSmall)
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodyMedium)
            if(!busy&&source==null)TextButton(onClick={retry++}){Text("Reload")}
            source?.let{text->
                Text("Exact signed source · "+text.toByteArray(Charsets.UTF_8).size+" UTF-8 bytes",style=MaterialTheme.typography.bodySmall)
                Button(enabled=!exporting,onClick={createDocument.launch("Methodology-"+pin.revision.take(12)+".txt")}){
                    Text(if(exporting)"Saving…" else "Save written file")
                }
                // A short on-screen preview keeps huge authored documents
                // responsive. Save always exports the entire verified source.
                val preview=text.take(4096)
                if(preview.length<text.length)Text("Preview · save to retrieve the complete writing.",style=MaterialTheme.typography.bodySmall)
                SelectionContainer{Text(preview,Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()))}
            }
        }
    }
}
