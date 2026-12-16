package com.asterion.nexus

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible

@Composable internal fun NexusTimelinePage(back:()->Unit){
    val activity=LocalContext.current as Activity
    val app=activity.applicationContext
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var query by rememberSaveable{mutableStateOf("")}
    var anchor by rememberSaveable{mutableStateOf("")}
    var newer by rememberSaveable{mutableStateOf(false)}
    var refresh by remember{mutableIntStateOf(0)}
    var opening by remember{mutableStateOf(false)}
    var page by remember(query,anchor,newer,refresh){mutableStateOf<NexusTimelineHistory.Page?>(null)}
    var problem by remember(query,anchor,newer,refresh){mutableStateOf("")}
    val date=remember{DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT)}
    BackHandler{back()}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_RESUME){opening=false;refresh++}
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(query,anchor,newer,refresh){
        delay(180)
        try{
            page=runInterruptible(Dispatchers.IO){
                NexusTimelineHistory.page(NexusTimelineHistory.preferences(app).all,query,anchor,newer)
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){problem="The timeline list couldn’t be read. Refresh to retry."}
    }
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Saved timelines",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            TextButton(onClick=back){Text("Back to assembly")}
        }
        OutlinedTextField(query,{if(it.length<=256 && '\u0000' !in it){query=it;anchor="";newer=false}},
            label={Text("Find a project title")},singleLine=true,modifier=Modifier.fillMaxWidth())
        val result=page
        val rows=result?.rows.orEmpty()
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(problem.isNotBlank())item{Text(problem,color=MaterialTheme.colorScheme.error)}
            else if(result==null)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            else if(rows.isEmpty())item{
                Text(when{
                    anchor.isNotEmpty()->"This page changed. Refresh for recent edits."
                    query.isNotBlank()->"No saved timeline matches this title."
                    else->"Edits appear here when you leave the timeline. Finished exports are under Saved MP4s."
                })
            }
            if(result?.legacy==true)item{
                Text("Earlier drafts without a saved order are still available by selecting their original videos in the same order.",
                    style=MaterialTheme.typography.bodySmall)
            }
            items(rows,key={it.key}){entry->
                OutlinedCard(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text(entry.title,style=MaterialTheme.typography.titleMedium)
                        Text((if(entry.automatic)"Episode review" else "Manual edit")+" · "+date.format(Date(entry.whenMs)),
                            style=MaterialTheme.typography.bodySmall)
                        Text("Originals: "+entry.originals+" · Clips: "+entry.clips,style=MaterialTheme.typography.bodyMedium)
                        if(entry.cloud>0)Text("TeraBox originals: "+entry.cloud+". Opening uses temporary phone storage.",
                            style=MaterialTheme.typography.bodySmall)
                        TextButton(enabled=!opening,onClick={
                            if(!opening && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)){
                                opening=true
                                try{NexusVideoEditActivity.resume(activity,entry)}
                                catch(_:Exception){opening=false;problem="Couldn’t reopen this timeline. Refresh and try again."}
                            }
                        }){Text("Resume editing")}
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            if(rows.isNotEmpty() && result?.newer==true)
                TextButton(onClick={anchor=rows.first().cursor;newer=true}){Text("Newer")}
            TextButton(onClick={anchor="";newer=false;refresh++}){Text("Refresh")}
            if(rows.isNotEmpty() && result?.older==true)
                TextButton(onClick={anchor=rows.last().cursor;newer=false}){Text("Older")}
        }
    }
}
