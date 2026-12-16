package com.asterion.nexus

import android.app.Activity
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

@Composable internal fun NexusSavedEpisodePage(back:()->Unit){
    val app=LocalContext.current.applicationContext
    var query by rememberSaveable{mutableStateOf("")}
    var anchor by rememberSaveable{mutableLongStateOf(0L)}
    var retry by remember{mutableIntStateOf(0)}
    var rows by remember(anchor,query,retry){mutableStateOf<List<NexusSavedEpisodes.Saved>?>(null)}
    var problem by remember(anchor,query,retry){mutableStateOf(false)}
    var selected by remember{mutableStateOf<NexusSavedEpisodes.Saved?>(null)}
    BackHandler{if(selected!=null)selected=null else back()}
    LaunchedEffect(anchor,query,retry){
        delay(180)
        try {
            rows=runInterruptible(Dispatchers.IO){
                NexusRegistry(app).retainedResultIndex().use{
                    NexusSavedEpisodes.page(it.readableDatabase,query,anchor,25)
                }
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){problem=true}
    }
    val saved=selected
    if(saved!=null){
        key(saved){NexusSavedMovie(saved){selected=null}}
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Saved MP4s",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            TextButton(onClick=back){Text("Back to assembly")}
        }
        OutlinedTextField(query,{if(it.length<=256 && '\u0000' !in it){query=it;anchor=0L}},
            label={Text("Find a title")},singleLine=true,modifier=Modifier.fillMaxWidth())
        val result=rows
        val page=result.orEmpty().take(24).let{if(anchor<0L)it.reversed() else it}
        val more=result!=null && result.size>page.size
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)){
            if(problem)item{Text("The saved video list couldn’t be read. Refresh to retry.")}
            else if(result==null)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            else if(page.isEmpty())item{
                Text(if(anchor!=0L)"This page has changed. Refresh for the newest videos."
                    else if(query.isBlank())"No completed episode assemblies yet." else "No saved assembly matches this title.")
            }
            items(page,key={it.item.locationId}){entry->
                val item=entry.item
                OutlinedCard(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(12.dp)){
                        Text(item.displayName,style=MaterialTheme.typography.titleMedium)
                        Text((if(entry.encoded)"Timeline" else "Lossless assembly")+" · "+
                            Formatter.formatShortFileSize(app,item.length)+" · Copy #"+item.locationId,
                            style=MaterialTheme.typography.bodySmall)
                        TextButton(onClick={selected=entry}){Text("Verify MP4 and review joins")}
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            if(page.isNotEmpty() && (anchor>0L || anchor<0L && more))
                TextButton(onClick={anchor=-page.first().item.locationId}){Text("Newer")}
            TextButton(onClick={anchor=0L;retry++}){Text("Refresh")}
            if(page.isNotEmpty() && (anchor<0L || anchor>=0L && more))
                TextButton(onClick={anchor=page.last().item.locationId}){Text("Older")}
        }
    }
}

@Composable private fun NexusSavedMovie(saved:NexusSavedEpisodes.Saved,back:()->Unit){
    val activity=LocalContext.current as Activity
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    val item=saved.item
    var checked by remember{mutableStateOf<NexusSavedEpisodes.Checked?>(null)}
    var retry by remember{mutableIntStateOf(0)}
    var failed by remember(retry){mutableStateOf(false)}
    var progress by remember(retry){mutableLongStateOf(0L)}
    var opening by remember{mutableStateOf(false)}
    LaunchedEffect(retry){
        try{
            checked=runInterruptible(Dispatchers.IO){
                NexusSavedEpisodes.verify(app,saved){read->progress=read}
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){failed=true}
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text(item.displayName,style=MaterialTheme.typography.titleLarge)
        val ready=checked
        when {
            failed->{
                Text("This local MP4 and its saved edit couldn’t be verified together. If the file was moved to TeraBox, restore the exact copy in Library. Older edits may not have full join records.")
                TextButton(onClick={retry++}){Text("Verify again")}
            }
            ready==null->{
                Text("Checking the saved edit and reading the full MP4 on this phone.")
                LinearProgressIndicator(progress={progress.toFloat()/item.length.toFloat()},modifier=Modifier.fillMaxWidth())
                Text(Formatter.formatShortFileSize(app,progress)+" of "+Formatter.formatShortFileSize(app,item.length))
            }
            else->{
                fun checkedAction(target:NexusRegistry.Item,action:()->Unit){
                    if(opening)return
                    opening=true
                    scope.launch{
                        try{
                            runInterruptible(Dispatchers.IO){ready.recheck(app,target)}
                            if(!activity.isFinishing && !activity.isDestroyed)action()
                        }catch(cancel:CancellationException){throw cancel}
                        catch(_:Exception){
                            Toast.makeText(activity,"This selection changed. Reopen the saved video and verify its source.",
                                Toast.LENGTH_LONG).show()
                        }finally{opening=false}
                    }
                }
                val uri=NexusLibraryProvider.uriForItem(activity,item)
                Text("Verified MP4 · "+ready.review.originals.size+" episodes")
                Button(enabled=!opening,onClick={checkedAction(item){
                    NexusFileOpen.open(activity,uri,item.mime,item.displayName)
                }}){Text("Open verified MP4")}
                NexusEpisodeJoinActions(ready.review){source,at->
                    checkedAction(source){
                        NexusFileOpen.openAt(activity,NexusLibraryProvider.uriForItem(activity,source),
                            source.mime,source.displayName,at)
                    }
                }
                if(ready.review.originals.values.any{it==null})
                    Text("Some originals need their exact copy restored or TeraBox reconnected.",style=MaterialTheme.typography.bodySmall)
                TextButton(enabled=!opening,onClick={checkedAction(item){
                    NexusPhoneUploadActions.offerEdition(activity,uri)
                }}){Text("Upload this MP4 to TeraBox")}
            }
        }
        TextButton(onClick=back){Text(if(ready==null && !failed)"Cancel check" else "Back to saved MP4s")}
    }
}
