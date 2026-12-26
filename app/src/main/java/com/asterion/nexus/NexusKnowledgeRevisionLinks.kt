package com.asterion.nexus

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject

/** Inspect recorded dependencies without changing project, operational
 * selection or issue authority. Resolve a predecessor by SHA *and* revision,
 * not the current head of a similarly named document. */
private data class Link(val namespace:String,val profile:String,val sha:String,val revision:String){
    fun resolve(c:Context):NexusResultIndex.Ref {
        val ref=NexusResultIndex.knowledge(NexusKnowledgeFiles.resolve(c,namespace,sha))
        require(ref.revision==revision&&ref.profile==profile&&ref.id==namespace&&ref.sha==sha)
        NexusResultIndex.resolve(c,ref)
        return ref
    }
}
private fun JSONObject.dependencies():List<Link>{
    val pins=optJSONArray("pins")?:return emptyList()
    return List(pins.length()){i->
        val pin=pins.getJSONObject(i)
        Link(pin.getString("namespace"),pin.getString("profile"),pin.getString("sha256"),pin.getString("revision"))
    }
}

@Composable internal fun KnowledgeRevisionLinks(row:JSONObject,enabled:Boolean){
    val host=LocalContext.current
    val app=host.applicationContext
    val digest=row.getString("sha256")
    val count=row.optJSONArray("pins")?.length()?:0
    var expanded by rememberSaveable(digest){mutableStateOf(false)}
    Text(NexusDownloadMeter.size(row.getLong("bytes"))+" · "+count+" direct "+if(count==1)"dependency" else "dependencies",
        style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Hide revision details" else "History and dependencies")}
    if(!expanded)return
    val scope=rememberCoroutineScope()
    var opening by remember(digest){mutableStateOf(false)}
    var feedback by remember(digest){mutableStateOf("")}
    var report by remember(row){mutableStateOf("")}
    var first by rememberSaveable(digest){mutableIntStateOf(0)}
    val prior=remember(row){row.optString("previousSha").takeIf{it.isNotBlank()}?.let{
        Link(row.getString("namespace"),row.getString("profile"),it,row.optString("previousRevision"))
    }}
    fun open(link:Link){
        if(opening||!enabled)return
        opening=true;feedback=""
        scope.launch {
            try{
                val intent=runInterruptible(Dispatchers.IO){
                    if(link.profile=="K07"){
                        val row=NexusK07Transfer.resolve(app,link.namespace,link.sha)
                        val pin=NexusFirstFiles.binding(row)
                        require(pin.namespace==link.namespace&&pin.profile=="K07"&&pin.sha==link.sha&&pin.revision==link.revision)
                        NexusKnowledgeQuestionsActivity.intent(host,pin)
                    }else NexusExecutableResultsActivity.focus(host,link.resolve(app))
                }
                host.startActivity(intent)
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){feedback="The pinned revision is not available. The current edition was not substituted."}
            finally{opening=false}
        }
    }
    LaunchedEffect(row,prior){
        if(prior!=null)try{
            report=runInterruptible(Dispatchers.IO){
                val ref=prior.resolve(app)
                val before=NexusKnowledgeFiles.resolve(app,ref.id,ref.sha)
                val old=before.dependencies().toSet()
                val now=row.dependencies().toSet()
                val bytes=row.getLong("bytes")-ref.bytes
                "Compared with "+ref.revision.take(12)+": "+(now-old).size+" added, "+(old-now).size+
                    " removed, "+(now intersect old).size+" unchanged pins. "+
                    if(bytes==0L)"Same length." else NexusDownloadMeter.size(kotlin.math.abs(bytes))+
                        if(bytes>0)" larger." else " smaller."
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){report="The previous revision could not be compared."}
    }
    if(prior!=null){
        Text(report.ifBlank{"Checking the previous revision…"},style=MaterialTheme.typography.bodyMedium)
        TextButton(enabled=enabled&&!opening,onClick={open(prior)}){Text("Inspect previous revision")}
    }
    if(opening)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(feedback.isNotBlank())Text(feedback,color=NexusVisual.error)
    if(count>0){
        val pins=row.getJSONArray("pins")
        val end=minOf(count,first+6)
        Text("Direct dependencies · "+(first+1)+"–"+end+" of "+count,style=MaterialTheme.typography.labelLarge)
        for(i in first until end){
            val pin=pins.optJSONObject(i)
            if(pin==null){Text("Reference unavailable",color=NexusVisual.error);continue}
            val link=Link(pin.optString("namespace"),pin.optString("profile"),pin.optString("sha256"),pin.optString("revision"))
            val label=link.profile+" · "+(NexusInitialBaselines.profiles[link.profile]?:"Reference")+" · "+link.revision.take(12)
            TextButton(enabled=enabled&&!opening,onClick={open(link)}){Text("Inspect "+label)}
        }
        if(count>6)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(enabled=first>0,onClick={first=(first-6).coerceAtLeast(0)}){Text("Previous")}
            TextButton(enabled=end<count,onClick={first=end}){Text("More")}
        }
    }
    NexusRetainedWorkShelf(NexusResultIndex.Filter(uses=digest),"Knowledge using this revision",hideEmpty=true)
    SelectionContainer {
        Text(buildString{
            append("Revision · ").append(row.getString("revision"))
            append("\nFile SHA-256 · ").append(digest)
            for((key,label) in listOf("producer" to "Producer","producerRevision" to "Producer revision",
                "producerSha256" to "Producer SHA-256","manifestChunk" to "Manifest")){
                row.optString(key).takeIf{it.isNotBlank()}?.let{append('\n').append(label).append(" · ").append(it)}
            }
        },style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
    }
}
