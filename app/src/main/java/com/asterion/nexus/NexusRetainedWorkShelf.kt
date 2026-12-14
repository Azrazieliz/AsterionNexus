package com.asterion.nexus

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.asterion.art.creation.DurableWorkspace
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

@Composable internal fun rememberResultCursor(filter:NexusResultIndex.Filter):MutableState<NexusResultIndex.Cursor?>{
    val scope=remember(filter){filter.scope()}
    val saver=remember(scope){Saver<MutableState<NexusResultIndex.Cursor?>,String>(
        save={state->state.value?.encode(scope)},
        restore={value->mutableStateOf(NexusResultIndex.Cursor.decode(scope,value))}
    )}
    return rememberSaveable(scope,saver=saver){mutableStateOf<NexusResultIndex.Cursor?>(null)}
}

/** Output membership is independent of evidence, original grants and the
 * source inventory. The same receipt opens from Home, Library and Astra. */
@Composable
internal fun NexusRetainedWorkShelf(
    filter:NexusResultIndex.Filter, title:String, hideEmpty:Boolean=false, epoch:Int=0
){
    val host=LocalContext.current
    val app=host.applicationContext
    var anchor by rememberResultCursor(filter)
    val after=anchor
    var retry by remember{mutableIntStateOf(0)}
    var error by remember(filter,after,epoch){mutableStateOf(false)}
    var names by remember{mutableStateOf(emptyMap<String,String>())}
    var page by remember(filter,after,epoch,retry){mutableStateOf<NexusResultIndex.Page?>(null)}
    LaunchedEffect(filter,after,epoch,retry){
        error=false
        try{
            page=runInterruptible(Dispatchers.IO){NexusResultIndex.page(app,filter,after,8)}
            names=runInterruptible(Dispatchers.IO){
                runCatching{DurableWorkspace(File(app.filesDir,"art-reconstruction-v1")).projects().associate{it.id to it.name}}
                    .getOrDefault(emptyMap())
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){error=true}
    }
    val shown=page
    if(hideEmpty&&!error&&shown?.incomplete!=true&&shown?.items.isNullOrEmpty()&&after==null&&shown?.next==null)return
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            shown?.previous?.let{prior->TextButton(onClick={anchor=prior}){Text("Previous")}}
            shown?.next?.let{next->TextButton(onClick={anchor=next}){Text("Next")}}
            if(after!=null&&shown?.previous==null)TextButton(onClick={anchor=null}){Text("Latest")}
        }
        if(error||shown?.incomplete==true){
            Text(if(error)"Saved work is unavailable." else "Some retained references could not be verified.",
                style=MaterialTheme.typography.bodySmall,color=NexusVisual.error)
            TextButton(onClick={anchor=null;retry++}){Text("Check again")}
        }else if(shown==null)LinearProgressIndicator(Modifier.fillMaxWidth())
        else if(shown.items.isEmpty())Text("No matching retained work.",style=MaterialTheme.typography.bodySmall)
        if(shown!=null)key(filter,after){
            LazyRow(horizontalArrangement=Arrangement.spacedBy(16.dp)){
                items(shown.items,key={it.ref.key}){item->
                    val ref=item.ref
                    Column(Modifier.width(184.dp).clickable(onClickLabel="Review retained revision"){
                        try{host.startActivity(NexusExecutableResultsActivity.focus(host,ref))}
                        catch(_:Exception){error=true}
                    }.padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text(if(ref.knowledge)"Knowledge · "+NexusInitialBaselines.profiles[ref.profile]
                            else NexusInitialBaselines.profiles[ref.profile].orEmpty(),
                            style=MaterialTheme.typography.labelMedium,color=NexusVisual.accent)
                        item.media?.let{NexusResultPreview(it,compact=true)}
                        Text(ref.title,style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(when(val project=ref.project){
                            null->"No recorded project"
                            ""->"Independent work"
                            else->names[project]?:"Retained project"
                        },style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis,color=NexusVisual.muted)
                        Text(NexusDownloadMeter.size(ref.bytes)+" · "+ref.revision.take(10),
                            style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted)
                    }
                }
            }
        }
    }
}
