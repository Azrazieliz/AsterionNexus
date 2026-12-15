package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

/** One projection of the actual Library receipt index. The cursor advances
 * even if an indexed row no longer resolves to a supported asset. */
@Composable internal fun CreativeResultPicker(
    profiles:List<String>,mime:String,enabled:Boolean,project:String?=null,
    eligible:(NexusIntegratedResults.Saved)->Boolean={true},
    onSelected:(NexusIntegratedResults.Saved)->Unit
){
    val app=LocalContext.current.applicationContext
    var profile by remember(profiles){mutableStateOf(profiles.first())}
    var cursor by remember(profile,project,mime){mutableStateOf<NexusResultIndex.Cursor?>(null)}
    var page by remember(profile,project,mime,cursor){mutableStateOf<NexusResultIndex.Page?>(null)}
    var failed by remember(profile,project,mime,cursor){mutableStateOf(false)}
    var attempt by remember{mutableIntStateOf(0)}
    LaunchedEffect(profile,mime,project,cursor,attempt){
        failed=false;page=null
        val filter=NexusResultIndex.Filter(project=project,profile=profile,mediaOnly=true,mime=mime)
        val after=cursor
        try{
            page=withContext(Dispatchers.IO){NexusResultIndex.page(app,filter,after,5)}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true}
    }
    if(profiles.size>1)Row{
        for(id in profiles)FilterChip(selected=profile==id,enabled=enabled,onClick={profile=id},
            label={Text(NexusInitialBaselines.profiles[id]?:id)})
    }
    val current=page
    if(failed)Text("Unable to read saved results.",color=MaterialTheme.colorScheme.error)
    else if(current==null)Text("Checking retained results…")
    if(current!=null){
        if(current.incomplete)Text("Some retained items could not be checked. Refresh to recover them.")
        val rows=current.items.mapNotNull{it.media}.filter{it.mime==mime&&eligible(it)}
        if(!current.incomplete&&rows.isEmpty())Text("No matching retained result on this page.")
        for(item in rows)OutlinedButton(modifier=Modifier.fillMaxWidth(),enabled=enabled,onClick={onSelected(item)}){
            Text(item.profile+" · "+item.name.take(40)+" · "+item.sha.take(12))
        }
    }
    Row{
        TextButton(enabled=enabled,onClick={cursor=null;attempt++}){Text(if(cursor==null)"Refresh" else "Latest")}
        current?.next?.let{next->TextButton(enabled=enabled,onClick={cursor=next}){Text("Older")}}
    }
}
