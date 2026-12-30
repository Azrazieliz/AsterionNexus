package com.asterion.nexus

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ailm.android.runtime.FusionCollectionOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** A registry cursor per page, never the entire collection. The selected
 * exact roster is instead admitted against actual metadata workspace. */
internal class NexusEpisodeSubset {
    private val selected=linkedMapOf<String,Pair<Long,Long>>()
    fun contains(sha:String)=sha in selected
    val size get()=selected.size
    fun toggle(sha:String,location:Long,ordinal:Long){
        require(location>0L&&ordinal>=0L&&NexusAssemblyRequest.HEX.matches(sha))
        if(selected.remove(sha)==null){
            NexusEpisodeResources.rows(Math.addExact(selected.size,1),512L,"Episode selection")
            require(selected.values.none{it.second==ordinal})
            selected[sha]=location to ordinal
        }
    }
    fun ordered():List<Pair<String,Long>>{
        require(size>=2)
        return selected.entries.sortedBy{it.value.second}.map{it.key to it.value.first}
    }
}

@Composable
internal fun NexusCollectionEpisodePicker(title:String,rule:Pair<String,String>,
                                         view:FusionCollectionOrder.View,onDismiss:()->Unit){
    val ctx=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val needsOutputTitle=remember(title){!NexusEpisodeOrder.validTitle(title.trim())}
    var outputTitle by remember(title){mutableStateOf(title.trim())}
    val registry=remember(ctx){NexusRegistry(ctx.applicationContext)}
    val scope=rememberCoroutineScope()
    val pageSize=40
    val anchors=remember{mutableStateListOf(0L)}
    var stamp by remember{mutableStateOf<String?>(null)}
    var page by remember{mutableStateOf<List<NexusRegistry.Item>>(emptyList())}
    var loading by remember{mutableStateOf(true)}
    var admitting by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var picked by remember{mutableStateOf(NexusEpisodeSubset())}
    var count by remember{mutableIntStateOf(0)}
    var reload by remember{mutableIntStateOf(0)}
    var names by remember{mutableStateOf<Map<String,String>>(emptyMap())}
    val plan=remember(count,picked,names){
        if(count<2)null else NexusEpisodeOrder.plan(picked.ordered().map{names.getValue(it.first)})
    }
    var numbered by remember(picked,names){mutableStateOf(false)}
    var showOrder by remember{mutableStateOf(false)}
    fun selectedOrder():List<Pair<String,Long>>{
        val chosen=picked.ordered()
        return if(numbered&&plan?.changesOrder==true)plan.indices.map{chosen[it]} else chosen
    }
    fun revision()=if(rule.first=="continue_watching")registry.historyViewStamp() else registry.collectionViewStamp()
    val anchor=anchors.last()
    val scroll=key(anchor,reload){rememberLazyListState()}
    LaunchedEffect(anchor,reload){
        loading=true;error="";page=emptyList()
        try{
            val (epoch,rows)=runInterruptible(Dispatchers.IO){
                val before=revision()
                check(stamp==null||before==stamp){"Collection changed. Refresh before choosing episodes."}
                val rows=registry.collectionEpisodePage(rule.first,rule.second,anchor,pageSize+1,view)
                check(revision()==before){"Collection changed while choosing episodes."}
                before to rows
            }
            stamp=epoch;page=rows
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.message?:"Could not read the collection."}
        finally{loading=false}
    }
    fun launchEditor(export:Boolean){
        val exactTitle=outputTitle.trim()
        if(loading||admitting||count<2||error.isNotBlank()||(export&&!NexusEpisodeOrder.validTitle(exactTitle)))return
        admitting=true
        val order=selectedOrder()
        scope.launch{
            try{
                val ids=order.map{it.first}
                val modes=runInterruptible(Dispatchers.IO){
                    check(revision()==stamp){"Collection changed. Refresh before continuing."}
                    for((sha,location) in order){
                        check(registry.findLocation(location,sha)?.mime?.startsWith("video/")==true){
                            "A selected original changed. Refresh before continuing."
                        }
                    }
                    check(revision()==stamp){"Collection changed while checking the selection."}
                    NexusTimelineDrafts.saved(ctx,ids)
                }
                if(!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return@launch
                // An existing edit must open for review. Do not start a worker
                // just to have it reject the same known draft. The worker's
                // independent check still covers drafts saved after this read.
                val automatic=modes.isEmpty()||true in modes
                NexusVideoEditActivity.openSelection(ctx,ids,exactTitle,order.map{it.second},
                    automatic=automatic,autoExport=export&&modes.isEmpty())
                onDismiss()
            }catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.message?:"Could not prepare the selected episodes."}
            finally{admitting=false}
        }
    }
    val ready=!loading&&!admitting&&error.isBlank()
    AlertDialog(onDismissRequest={if(!admitting)onDismiss()},title={Text("Assemble videos")},text={
        Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
            if(needsOutputTitle)OutlinedTextField(value=outputTitle,
                onValueChange={if(it.length<=150)outputTitle=it},
                label={Text("MP4 title")},singleLine=true,enabled=!admitting,
                isError=!NexusEpisodeOrder.validTitle(outputTitle.trim()),
                supportingText={Text("Choose a filename without slashes. The collection name stays unchanged.")},
                modifier=Modifier.fillMaxWidth())
            Text("$count selected · "+if(numbered)"Episode number order" else view.order,style=MaterialTheme.typography.titleSmall)
            Text("Select registered videos across pages. Your current filters and sort order apply.",
                style=MaterialTheme.typography.bodySmall)
            if(loading||admitting)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(error.isNotBlank()){
                Text(error,color=MaterialTheme.colorScheme.error)
                TextButton(onClick={
                    anchors.clear();anchors.add(0L);stamp=null;picked=NexusEpisodeSubset();names=emptyMap();count=0;reload++
                }){Text("Refresh and clear selection")}
            }else if(!loading&&page.isEmpty())Text("No matching registered videos")
            else if(!loading){
                LazyColumn(Modifier.heightIn(max=300.dp),state=scroll){
                    if(plan!=null)item(key="order-controls"){
                        Column {
                            Text(NexusEpisodeOrder.mp4Policy,style=MaterialTheme.typography.bodySmall)
                            plan.notes.forEach{Text(it,style=MaterialTheme.typography.bodyMedium)}
                            TextButton(enabled=ready,onClick={showOrder=true}){Text("Check playback order")}
                        }
                    }
                    itemsIndexed(page.take(pageSize),key={_,item->item.sha256}){i,item->
                        val checked=remember(count,picked,item.sha256){picked.contains(item.sha256)}
                        val enabled=ready
                        fun toggle(){
                            try{
                                picked.toggle(item.sha256,item.locationId,anchors.lastIndex.toLong()*pageSize+i)
                                names=if(picked.contains(item.sha256))names+(item.sha256 to item.displayName)
                                    else names-item.sha256
                                count=picked.size
                            }catch(e:IllegalArgumentException){android.widget.Toast.makeText(ctx,e.message?:"Could not admit this episode.",android.widget.Toast.LENGTH_LONG).show()}
                        }
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(enabled=enabled){toggle()},
                            verticalAlignment=Alignment.CenterVertically){
                            Checkbox(checked,onCheckedChange=null,enabled=enabled)
                            Text(item.displayName,Modifier.padding(start=8.dp).weight(1f),maxLines=2,
                                overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                    TextButton(enabled=ready&&anchors.size>1,onClick={loading=true;anchors.removeAt(anchors.lastIndex)}){Text("Previous")}
                    Text("Page "+anchors.size)
                    TextButton(enabled=ready&&page.size>pageSize,onClick={loading=true;anchors.add(page[pageSize-1].locationId)}){Text("Next")}
                }
            }
        }
    },confirmButton={
        Column(horizontalAlignment=Alignment.End){
            TextButton(enabled=ready&&count>=2,onClick={launchEditor(false)}){Text("Review timeline")}
            Button(enabled=ready&&count>=2&&NexusEpisodeOrder.validTitle(outputTitle.trim()),onClick={launchEditor(true)}){Text("Assemble MP4")}
        }
    },dismissButton={TextButton(enabled=!admitting,onClick=onDismiss){Text("Cancel")}})
    if(showOrder && plan!=null)AlertDialog(onDismissRequest={showOrder=false},
        title={Text(if(numbered)"Episode number order" else "Selected collection order")},
        text={LazyColumn(Modifier.heightIn(max=360.dp)){
            itemsIndexed(selectedOrder(),key={_,row->row.first}){i,row->
                Text((i+1).toString()+". "+names.getValue(row.first),Modifier.padding(vertical=6.dp))
            }
        }},
        confirmButton={TextButton(onClick={showOrder=false}){Text("Done")}},
        dismissButton={if(plan.changesOrder)TextButton(onClick={numbered=!numbered}){
            Text(if(numbered)"Restore collection order" else "Use episode numbers")
        }})
}
