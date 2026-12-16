package com.asterion.nexus

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.videoflow.VideoEngine
import com.asterion.videoflow.VideoDiagnosticsReport
import com.asterion.videoflow.SourceDiagnostics
import com.asterion.videoflow.VideoHistory
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.UnifiedDownloadsUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** An expanded view of the actual Video jobs behind Downloads > By source.
 * Navigation never changes a lease, retries an item or starts a scan. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NexusVideoHistory(activity:Activity){
    var name by rememberSaveable{mutableStateOf(VideoHistory.Group.ALL.name)}
    val group=VideoHistory.Group.entries.singleOrNull{it.name==name}?:VideoHistory.Group.ALL
    var anchor by rememberSaveable(group){mutableStateOf("")}
    val edge=VideoHistory.Anchor.decode(group,anchor)
    val scope=rememberCoroutineScope()
    val list=rememberLazyListState()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var present by remember{mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))}
    var pending by remember{mutableStateOf<UnifiedDownloadsUi.VideoRecord?>(null)}
    var busy by remember{mutableStateOf(false)}
    var epoch by remember{mutableIntStateOf(0)}
    var message by remember{mutableStateOf<String?>(null)}
    var page by remember(group,anchor,epoch,present){mutableStateOf<UnifiedDownloadsUi.VideoWindow?>(null)}
    var failed by remember(group,anchor,epoch,present){mutableStateOf(false)}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->
            present=lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if(!present)pending=null
            if(event==Lifecycle.Event.ON_RESUME)epoch++
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(group,anchor,epoch,present){
        if(!present)return@LaunchedEffect
        try{
            page=runInterruptible(Dispatchers.IO){UnifiedDownloadsUi.videoWindow(activity,group,edge)}
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){failed=true}
        catch(_:OutOfMemoryError){failed=true}
    }
    fun move(next:VideoHistory.Anchor?){
        anchor=next?.encode(group).orEmpty()
        message=null
        scope.launch{list.scrollToItem(0)}
    }
    fun checked(record:UnifiedDownloadsUi.VideoRecord,command:(UnifiedDownloadsUi.NexusQueueEntry)->Unit){
        if(busy||!present)return
        busy=true;message=null
        scope.launch{
            try{
                val current=runInterruptible(Dispatchers.IO){UnifiedDownloadsUi.currentVideo(activity,record){epoch++}}
                if(!activity.isFinishing&&!activity.isDestroyed&&lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    command(current)
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){message="The job changed or could not be opened. Recheck its current state."}
            finally{busy=false;epoch++}
        }
    }
    val window=page
    if(window==null&&!failed){
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(20.dp)){
            Text("Reading video history…")
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick={activity.finish()}){Text("Back")}
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),state=list,
        contentPadding=PaddingValues(horizontal=20.dp,vertical=16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Video history",Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                TextButton(onClick={activity.finish()}){Text("Back")}
            }
            Text("By registration order. Filters use recorded states. Saved entries show available local files or previously verified TeraBox receipts. Open to check current access.",
                style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for(choice in VideoHistory.Group.entries)FilterChip(selected=choice==group,enabled=!busy,
                    onClick={name=choice.name;move(null);epoch++},label={Text(choice.label)})
            }
            if(group==VideoHistory.Group.WORKER)Text("A worker record does not prove a live transfer. Downloads shows current byte movement.",
                style=MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                TextButton(enabled=!busy,onClick={message=null;epoch++}){Text("Refresh")}
                if(edge!=null)TextButton(enabled=!busy,onClick={move(null)}){Text("Latest")}
                TextButton(enabled=!busy,onClick={
                    message=when{
                        !AppPower.enabled(activity)->"Resume Nexus to start queued jobs."
                        runCatching{VideoEngine.launch(activity,false)}.getOrDefault(false)->"Queue processing requested."
                        else->"Could not request a worker. The queue is unchanged."
                    }
                    epoch++
                }){Text("Start queued videos")}
            }
            message?.let{Text(it,style=MaterialTheme.typography.bodyMedium)}
            when{
                failed->Text("Unable to read this page. Refresh to try again.",color=NexusVisual.error)
                window==null->LinearProgressIndicator(Modifier.fillMaxWidth())
                window.records.isEmpty()->Text("No visible records in this selection.")
            }
        }
        if(window!=null){
            window.previous?.let{before->item{TextButton(enabled=!busy,onClick={move(before)}){Text("Newer registrations")}}}
            items(window.records,key={it.entry.key}){record->
                val row=record.entry
                HorizontalDivider(color=NexusVisual.border)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically){
                    if(row.state=="DONE"&&row.savedUri!=null)VideoPoster(activity,row)
                    Column(Modifier.weight(1f)){
                        Text(row.title.ifBlank{"Video job "+record.shown.id},style=MaterialTheme.typography.titleMedium,
                            maxLines=3,overflow=TextOverflow.Ellipsis)
                        Text(when(row.state){
                            "ACTIVE"->"Worker active";"HELD"->"Needs attention";"DONE"->"Saved"
                            "PAUSED"->"Paused";"FAILED"->"Failed";"QUEUED"->"Queued";else->"Status unavailable"
                        }+" · "+android.text.format.DateUtils.formatDateTime(activity,record.shown.updated,
                            android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME),
                            style=MaterialTheme.typography.labelMedium,color=if(row.state=="FAILED")NexusVisual.error else NexusVisual.muted)
                    }
                }
                Text(row.detail,style=MaterialTheme.typography.bodySmall)
                record.stage?.let{Text("Transfer stage · "+VideoDiagnosticsReport.sanitize(it).replace('_',' '),
                    style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)}
                if(record.shown.status=="error"){
                    val problem=VideoDiagnosticsReport.sanitize(record.shown.error.orEmpty())
                    Text(SourceDiagnostics.summary(problem),style=MaterialTheme.typography.bodySmall)
                    Text(SourceDiagnostics.retryAdvice(problem),style=MaterialTheme.typography.bodySmall)
                    if(problem.isNotBlank())TextButton(enabled=!busy,onClick={
                        checked(record){
                            val clipboard=activity.getSystemService(android.content.ClipboardManager::class.java)
                            checkNotNull(clipboard).setPrimaryClip(android.content.ClipData.newPlainText("Video error",problem))
                            message="Redacted error copied."
                        }
                    }){Text("Copy redacted error")}
                }
                if(row.transferred>0)Text(NexusDownloadMeter.size(row.transferred)+" retained",style=MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    if(row.state=="DONE"&&row.savedUri!=null&&!row.exactReceipt)TextButton(enabled=!busy,onClick={
                        checked(record){current->NexusFileOpen.openSaved(activity,Uri.parse(checkNotNull(current.savedUri)),
                            current.mime,current.title)}
                    }){Text("Open")}
                    else if(row.perform!=null&&!row.actionLabel.isNullOrBlank())TextButton(enabled=!busy,onClick={
                        checked(record){current->checkNotNull(current.perform).invoke()}
                    }){Text(row.actionLabel)}
                    if(row.routeSite!=null)TextButton(enabled=!busy,onClick={
                        checked(record){current->NexusNetworkRouteDialog.show(activity,current.routeSite)}
                    }){Text("Network route")}
                    if(row.remove!=null)TextButton(enabled=!busy,onClick={
                        if(row.state=="DONE")checked(record){current->checkNotNull(current.remove).invoke()}
                        else pending=record
                    }){Text(if(row.state=="DONE")"Saved file options" else "Remove")}
                }
            }
            window.next?.let{after->item{TextButton(enabled=!busy,onClick={move(after)}){Text("Older registrations")}}}
        }
    }
    pending?.let{shown->
        AlertDialog(onDismissRequest={pending=null},title={Text("Remove this job?")},
            text={Text(shown.entry.title+"\nThe selected request will stop. Completed originals are kept.")},
            dismissButton={TextButton(onClick={pending=null}){Text("Keep")}},
            confirmButton={TextButton(onClick={pending=null;checked(shown){checkNotNull(it.remove).invoke()}}){Text("Remove job")}})
    }
}

@Composable
private fun VideoPoster(activity:Activity,row:UnifiedDownloadsUi.NexusQueueEntry){
    val uri=remember(row.savedUri){Uri.parse(checkNotNull(row.savedUri))}
    // No publisher request and no implicit cloud replay on a history scroll.
    if(uri.scheme!="content"||uri.authority!=android.provider.MediaStore.AUTHORITY)return
    val signal=remember(row.key,uri){CancellationSignal()}
    var bitmap by remember(signal){mutableStateOf<Bitmap?>(null)}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        try{bitmap=readResultWindow{activity.contentResolver.loadThumbnail(uri,Size(320,180),signal)}}
        catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){/* Original remains directly accessible. */}
        catch(_:OutOfMemoryError){/* Drop only this optional thumbnail. */}
    }
    bitmap?.let{Image(it.asImageBitmap(),null,Modifier.width(104.dp).aspectRatio(16f/9f)
        .background(NexusVisual.imageBackdrop),contentScale=ContentScale.Fit)}
}
