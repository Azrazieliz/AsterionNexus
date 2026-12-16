package com.asterion.nexus

import android.app.Activity
import android.net.Uri
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.videoflow.DirectTransferIndex
import com.azrael.pixivdumpsync.UnifiedDownloadsUi
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** All direct selections and creator attachments behind Downloads. This
 * screen never submits a scan, grants publication, or infers a cloud copy. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NexusDirectHistory(activity:Activity){
    val filters=remember{linkedMapOf("ALL" to "All","FAILED" to "Failed","HELD" to "On hold",
        "PAUSED" to "Paused","DONE" to "Downloaded","QUEUED" to "Queued","ACTIVE" to "Active work")}
    var current by rememberSaveable{mutableStateOf("ALL")}
    var anchor by rememberSaveable(current){mutableStateOf("")}
    val phase=current.takeIf{it in DirectTransferIndex.PHASES}
    val edge=remember(anchor){anchor.split('|').takeIf{it.size==3}?.let{
        DirectTransferIndex.Edge(it[0].toLongOrNull()?:return@let null,it[1],it[2]=="1")
    }}
    val list=rememberLazyListState()
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var present by remember{mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))}
    var epoch by remember{mutableIntStateOf(0)}
    var busy by remember{mutableStateOf(false)}
    var problem by remember{mutableStateOf<String?>(null)}
    var pending by remember{mutableStateOf<DirectTransferIndex.Record?>(null)}
    var page by remember(current,anchor,present,epoch){mutableStateOf<DirectTransferIndex.Page?>(null)}
    var failed by remember(current,anchor,present,epoch){mutableStateOf(false)}
    val date=remember{DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT)}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->
            present=lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if(!present)pending=null
            if(event==Lifecycle.Event.ON_RESUME)epoch++
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(current,anchor,present,epoch){
        if(!present)return@LaunchedEffect
        try{
            page=runInterruptible(Dispatchers.IO){
                DirectTransferIndex(activity).use{it.page(phase,edge)}
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){failed=true}
    }
    fun move(to:DirectTransferIndex.Edge?){
        anchor=to?.let{it.stamp.toString()+"|"+it.root+"|"+(if(it.newer)"1" else "0")}.orEmpty()
        problem=null
        scope.launch{list.scrollToItem(0)}
    }
    fun act(record:DirectTransferIndex.Record,command:(UnifiedDownloadsUi.NexusQueueEntry)->Unit){
        if(!present||busy)return
        busy=true;problem=null
        scope.launch{
            try{
                val row=runInterruptible(Dispatchers.IO){
                    val (checked,selection)=DirectTransferIndex(activity).use{index->
                        check(!index.pending(record.root))
                        checkNotNull(index.exact(record.id)) to index.selections(listOf(record))[record.root]
                    }
                    check(checked.root==record.root&&checked.phase==record.phase&&checked.uri==record.uri&&
                        checked.retry==record.retry&&checked.finished==record.finished)
                    UnifiedDownloadsUi.directEntry(activity,checked,selection){epoch++}
                }
                if(!activity.isFinishing&&!activity.isDestroyed&&lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    command(row)
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){problem="The request changed or is unavailable. Refresh before trying again.";epoch++}
            finally{busy=false}
        }
    }
    val window=page
    LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),state=list,
        contentPadding=PaddingValues(horizontal=20.dp,vertical=16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Direct originals",Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                TextButton(onClick={activity.finish()}){Text("Back")}
            }
            Text("One entry for each selection, newest attempt first. Downloads shows live transfer speed and separate TeraBox publication.",
                style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                filters.forEach{(key,label)->
                    FilterChip(selected=current==key,enabled=!busy,onClick={current=key;move(null);epoch++},label={Text(label)})
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                TextButton(enabled=!busy,onClick={problem=null;epoch++}){Text("Refresh")}
                if(edge!=null)TextButton(enabled=!busy,onClick={move(null)}){Text("Latest")}
            }
            problem?.let{Text(it,color=NexusVisual.error)}
            when{
                failed->Text("History unavailable. Refresh to try again.",color=NexusVisual.error)
                window==null->LinearProgressIndicator(Modifier.fillMaxWidth())
                window.rows.isEmpty()->Text(if(edge==null)"No records in this selection." else "This page changed. Return to Latest.")
            }
        }
        if(window!=null){
            window.before?.let{before->item{TextButton(enabled=!busy,onClick={move(before)}){Text("Newer requests")}}}
            items(window.rows,key={it.id.toString()}){record->
                val selection=window.selections[record.root]
                val row=UnifiedDownloadsUi.directEntry(activity,record,selection)
                HorizontalDivider(color=NexusVisual.border)
                Spacer(Modifier.height(10.dp))
                Text(row.title,style=MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(filters[row.state],record.stamp.takeIf{it>0L}?.let{date.format(Date(it))},
                    row.destination).joinToString(" · "),style=MaterialTheme.typography.labelMedium,color=NexusVisual.muted)
                Text(if(row.state=="ACTIVE")"At last refresh: "+row.detail else row.detail,
                    style=MaterialTheme.typography.bodyMedium)
                NexusDownloadMeter.describe(row.transferred,row.expected,null)?.let{Text(it,style=MaterialTheme.typography.labelLarge)}
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    if(selection!=null&&row.state!="DONE")
                        TextButton(enabled=!busy,onClick={showDirectMembers(activity,record)}){
                            Text("Originals · ${selection.saved}/${selection.count} saved")
                        }
                    else if(!row.exactReceipt&&row.savedUri!=null&&row.state=="DONE")
                        TextButton(enabled=!busy,onClick={act(record){selected->
                            NexusFileOpen.openSaved(activity,Uri.parse(checkNotNull(selected.savedUri)),selected.mime,selected.title)
                        }}){Text("Open")}
                    row.actionLabel?.let{label->TextButton(enabled=!busy,onClick={act(record){checkNotNull(it.perform).invoke()}}){
                        Text(label)
                    }}
                    TextButton(enabled=!busy,onClick={pending=record}){Text(if(row.state=="DONE")"Hide" else "Remove")}
                }
            }
            window.after?.let{after->item{TextButton(enabled=!busy,onClick={move(after)}){Text("Older requests")}}}
        }
    }
    pending?.let{record->
        val saved=record.phase=="DONE"
        AlertDialog(onDismissRequest={pending=null},
            title={Text(if(saved)"Hide this record?" else "Remove this request?")},
            text={Text(record.name+"\n\n"+if(saved)"The saved original stays in Library."
                else "Stops this request and its retries. Unfinished progress may be lost. Saved originals are kept.")},
            confirmButton={TextButton(enabled=!busy,onClick={
                pending=null
                act(record){checkNotNull(it.remove).invoke()}
            }){Text(if(saved)"Hide" else "Remove")}},
            dismissButton={TextButton(onClick={pending=null}){Text("Cancel")}})
    }
}

/** One chooser for both Downloads and deep history, including partial
 * selections. Never contact the publisher or read media just to list it. */
internal fun showDirectMembers(activity:Activity,record:DirectTransferIndex.Record){
    if(activity.isFinishing||activity.isDestroyed)return
    val sheet=ComponentDialog(activity).apply{setOwnerActivity(activity)}
    sheet.setContentView(ComposeView(activity).apply{
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent{NexusSkin{
            Surface(shape=MaterialTheme.shapes.large){
                NexusDirectMembers(activity,record){sheet.dismiss()}
            }
        }}
    })
    sheet.show()
    val metrics=activity.resources.displayMetrics
    sheet.window?.setLayout(minOf((metrics.widthPixels*.92f).toInt(),(metrics.density*480).toInt()),
        ViewGroup.LayoutParams.WRAP_CONTENT)
}

@Composable
private fun NexusDirectMembers(activity:Activity,record:DirectTransferIndex.Record,close:()->Unit){
    val app=activity.applicationContext
    var refresh by remember{mutableIntStateOf(0)}
    var rows by remember(record.id,refresh){mutableStateOf<List<DirectTransferIndex.Member>?>(null)}
    var failed by remember(record.id,refresh){mutableStateOf(false)}
    LaunchedEffect(record.id,refresh){
        try{
            rows=runInterruptible(Dispatchers.IO){DirectTransferIndex(app).use{it.members(record)}}
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){failed=true}
    }
    Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("Selected originals",style=MaterialTheme.typography.titleLarge)
        val known=rows
        if(failed)Text("Selection changed or unavailable. Refresh or check Library.",color=NexusVisual.error)
        else if(known==null)LinearProgressIndicator(Modifier.fillMaxWidth())
        else{
            Text("${known.count{it.uri!=null}} of ${known.size} saved · TeraBox saving is tracked separately.",
                style=MaterialTheme.typography.bodySmall)
            LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false).heightIn(max=360.dp)){
                items(known,key={it.ordinal}){slot->
                    var checking by remember(slot,refresh){mutableStateOf(slot.uri!=null)}
                    var item by remember(slot,refresh){mutableStateOf<NexusRegistry.Item?>(null)}
                    LaunchedEffect(slot,refresh){
                        if(slot.uri!=null)try{
                            item=runInterruptible(Dispatchers.IO){
                                NexusDirectOriginal.selected(app,slot.origin,slot.uri,slot.bytes)
                            }
                        }catch(cancel:CancellationException){throw cancel}
                        catch(_:Exception){item=null}
                        finally{checking=false}
                    }
                    HorizontalDivider(color=NexusVisual.border)
                    Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                        val saved=item
                        Column(Modifier.weight(1f)){
                            Text("${slot.ordinal}. "+(saved?.displayName?:when{
                                checking->"Checking…"
                                slot.uri==null->"No saved receipt yet"
                                else->"Saved location unavailable"
                            }),style=MaterialTheme.typography.bodyMedium)
                            if(slot.bytes>0L)Text(NexusDownloadMeter.size(slot.bytes),
                                style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
                        }
                        if(saved!=null)TextButton(onClick={
                            NexusSavedOriginalAccess.show(activity,saved.displayName,saved.mime){
                                NexusDirectOriginal.evidence(app,record,slot)
                            }
                        }){Text("Open")}
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
            TextButton(onClick={refresh++}){Text("Refresh")}
            TextButton(onClick=close){Text("Close")}
        }
    }
}
