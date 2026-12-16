package com.ailm.android.ui.screens

import android.os.CancellationSignal
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ailm.android.runtime.FusionDuplicateGroups.Copy
import com.ailm.android.runtime.FusionDuplicateGroups.Group
import com.ailm.android.runtime.FusionDuplicateGroups.Page
import com.ailm.android.runtime.FusionDuplicateGroups.Selection
import com.ailm.android.runtime.StandaloneRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Entry into ordinary Review. Only the explicit comparison action can
 * create a notice, never a merge, upload, download, move or deletion. */
@Composable
internal fun ExactDuplicatePicker(busy:Boolean,onOpen:(Int)->Unit,onChanged:()->Unit){
    var showing by remember{mutableStateOf(false)}
    TextButton(onClick={showing=true},enabled=!busy){Text("Exact matches")}
    if(!showing)return
    ExactDuplicateBrowser(busy,onOpen,null,null){changed->
        showing=false
        if(changed)onChanged()
    }
}

/** A File Details entry starts inside the same Review picker with the
 * reference pinned. No filename query or ordinal can select its survivor. */
@Composable
fun NexusSelectedExactCopies(id:Int,source:StandaloneRuntime.NexusRatingSource,
    openPinned:suspend (Int,String,StandaloneRuntime.NexusRatingSource)->Unit,onClose:()->Unit){
    var generation by remember(id,source){mutableIntStateOf(0)}
    val signal=remember(id,source,generation){CancellationSignal()}
    var selected by remember(signal){mutableStateOf<Selection?>(null)}
    var failed by remember(signal){mutableStateOf(false)}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        if(source.sha256==null)return@LaunchedEffect
        try{
            selected=withContext(Dispatchers.IO){StandaloneRuntime.duplicateGroups().selection(id,source,signal)}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true}
    }
    val choice=selected
    if(choice?.group!=null){
        key(choice){ExactDuplicateBrowser(false,{},choice,openPinned){onClose()}}
        return
    }
    AlertDialog(
        title={Text("Exact copies")},
        onDismissRequest=onClose,
        text={
            when{
                source.sha256==null->Text("No saved fingerprint yet. Analyse the artwork first, then reopen its details.")
                failed->Text("This original, its fingerprint or its access changed. Reopen the selected artwork.")
                choice==null->LinearProgressIndicator(Modifier.fillMaxWidth())
                else->Text("No other available artwork has this saved fingerprint. Unanalysed files are not compared.")
            }
        },
        confirmButton={TextButton(onClick=onClose){Text("Close")}},
        dismissButton={if(failed||choice!=null)TextButton(onClick={generation++}){Text("Refresh")}},
    )
}

@Composable
private fun ExactDuplicateBrowser(busy:Boolean,onOpen:(Int)->Unit,initial:Selection?,
    openPinned:(suspend (Int,String,StandaloneRuntime.NexusRatingSource)->Unit)?,onClose:(Boolean)->Unit){
    val pinned=initial?.reference
    var notice by remember{mutableStateOf<Long?>(null)}
    val currentNotice=notice
    if(currentNotice!=null){
        DuplicateComparisonSheet(currentNotice,busy,onOpen,openPinned){onClose(true)}
        return
    }

    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var typed by remember{mutableStateOf("")}
    var query by remember{mutableStateOf("")}
    var group by remember{mutableStateOf(initial?.group)}
    var groupEdge by remember{mutableStateOf<Pair<String,Boolean>?>(null)}
    val current=group
    var memberEdge by remember(current){mutableStateOf<Pair<Int,Boolean>?>(null)}
    var chosen by remember(current){mutableStateOf(listOfNotNull(pinned))}
    var reload by remember{mutableIntStateOf(0)}
    var submitting by remember{mutableStateOf(false)}
    val signal=remember(query,current,groupEdge,memberEdge,reload){CancellationSignal()}
    var groups by remember(signal){mutableStateOf<Page<Group>?>(null)}
    var members by remember(signal){mutableStateOf<Page<Copy>?>(null)}
    var problem by remember(signal){mutableStateOf("")}
    val scroll=key(signal){rememberScrollState()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        try {
            if(current==null){
                val edge=groupEdge
                groups=withContext(Dispatchers.IO){
                    StandaloneRuntime.duplicateGroups().groups(query,edge?.first,edge?.second==true,signal)
                }
            }else{
                val edge=memberEdge
                val captured=chosen
                members=withContext(Dispatchers.IO){
                    val page=StandaloneRuntime.duplicateGroups().members(current,edge?.first,edge?.second==true,signal,pinned)
                    check(captured.all{it.source==StandaloneRuntime.nexusRatingSource(it.id)})
                    page
                }
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){
            chosen=listOfNotNull(pinned)
            problem=if(pinned!=null)"Artwork or access changed. Reopen this file." else "Artwork or access changed. Refresh the groups."
        }
    }
    val loading=groups==null && members==null && problem.isEmpty()
    val ready=!busy && !submitting && !loading
    fun leave(){
        if(submitting)return
        if(current==null||pinned!=null)onClose(false) else group=null
    }
    fun refresh(){
        group=initial?.group;groupEdge=null;query=typed.trim()
        chosen=listOfNotNull(pinned);memberEdge=null;reload++
    }
    fun compare(){
        val selected=chosen
        if(!ready || selected.size!=2 || (pinned!=null&&selected.first()!=pinned))return
        submitting=true
        problem=""
        scope.launch{
            try{
                val a=selected.first()
                val b=selected.last()
                val result=withContext(Dispatchers.IO){
                    checkNotNull(StandaloneRuntime.queueExactComparison(a.id,a.source,b.id,b.source))
                }
                if(result.pending)notice=result.id
                else problem="This pair already has a decision. Previous combinations are in Duplicate decisions."
            }catch(e:CancellationException){throw e}
            catch(_:Exception){chosen=listOfNotNull(pinned);problem="Could not confirm both originals. Refresh and choose again."}
            finally{submitting=false}
        }
    }

    AlertDialog(
        title={Text(if(pinned!=null)"Choose another copy" else if(current==null)"Exact artwork matches" else "Choose two originals")},
        onDismissRequest={leave()},
        text={
            Column(Modifier.verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(problem.isNotEmpty()){
                    Text(problem,style=MaterialTheme.typography.bodyMedium)
                    TextButton(onClick={refresh()},enabled=!submitting){Text(if(pinned==null)"Refresh groups" else "Refresh")}
                }
                if(current==null){
                    OutlinedTextField(typed,{typed=it.take(160)},singleLine=true,
                        modifier=Modifier.fillMaxWidth(),label={Text("Name of any copy")},
                        trailingIcon={TextButton(onClick={refresh()}){Text("Find")}})
                    Text("Matching saved fingerprints, not similar-looking images. Both originals are rechecked before any combination.",
                        style=MaterialTheme.typography.bodySmall)
                    groups?.let{page->
                        if(page.rows.isEmpty())Text(if(query.isBlank())"No matching analysed originals here."
                            else "No matching groups. Clear the name and tap Find to browse.")
                        for(row in page.rows){
                            HorizontalDivider()
                            Text(row.name,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleSmall)
                            TextButton(enabled=ready,onClick={group=row}){
                                Text("View ${row.count} entries · ${Formatter.formatFileSize(context,row.bytes)} each")
                            }
                        }
                        if(page.rows.isNotEmpty())Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            TextButton(enabled=ready && page.previous,onClick={groupEdge=page.rows.first().sha to true}){Text("Previous")}
                            TextButton(enabled=ready && page.next,onClick={groupEdge=page.rows.last().sha to false}){Text("Next")}
                        }
                    }
                }else{
                    Text("Opens a comparison in Review. Combining metadata and releasing storage need separate confirmations.",
                        style=MaterialTheme.typography.bodySmall)
                    if(pinned!=null&&members!=null){
                        Text("Selected · ${pinned.name}",style=MaterialTheme.typography.titleSmall)
                        Text(duplicateLocation(pinned.id,pinned.source),style=MaterialTheme.typography.bodySmall)
                        pinned.source.path?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
                    }
                    if(!loading)for(item in chosen.filter{it!=pinned}){
                        TextButton(enabled=ready,onClick={chosen=chosen-item}){
                            Text("Remove #${item.id} from selection · ${item.name}",maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                    }
                    members?.let{page->
                        if(page.rows.isEmpty()){
                            Text("No more available copies on this page.")
                            TextButton(onClick={refresh()},enabled=!submitting){Text("Refresh")}
                        }
                        for(item in page.rows){
                            HorizontalDivider()
                            val checked=item in chosen
                            Row(Modifier.fillMaxWidth()){
                                Checkbox(checked=checked,enabled=ready && (checked || chosen.size<2),
                                    onCheckedChange={chosen=if(it)chosen+item else chosen-item})
                                Column(Modifier.weight(1f)){
                                    Text(item.name,style=MaterialTheme.typography.titleSmall)
                                    Text(duplicateLocation(item.id,item.source),style=MaterialTheme.typography.bodySmall)
                                    item.source.path?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
                                }
                            }
                        }
                        if(page.rows.isNotEmpty())Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            TextButton(enabled=ready && page.previous,onClick={memberEdge=page.rows.first().id to true}){Text("Previous")}
                            TextButton(enabled=ready && page.next,onClick={memberEdge=page.rows.last().id to false}){Text("Next")}
                        }
                    }
                }
                if(loading || submitting)LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton={
            if(current!=null)Button(enabled=ready && chosen.size==2,onClick={compare()}){Text("Compare in Review")}
            else TextButton(onClick={leave()}){Text("Close")}
        },
        dismissButton={if(current!=null)TextButton(enabled=!submitting,onClick={leave()}){
            Text(if(pinned==null)"Back to groups" else "Close")
        }},
    )
}
