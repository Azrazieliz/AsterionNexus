package com.asterion.nexus

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

/** A query of retained source metadata inside the same Library. The
 * ordinary live folders remain available without this optional inventory. */
@Composable internal fun NexusRetainedLibrarySearch(modifier:Modifier,onOpen:(Uri,String,String,Int)->Unit){
    val c=LocalContext.current.applicationContext;val tasks=rememberCoroutineScope()
    val prefs=remember{c.getSharedPreferences("nexus_retained_search_view_v1",android.content.Context.MODE_PRIVATE)}
    var name by rememberSaveable{mutableStateOf(prefs.getString("name","").orEmpty())}
    var mime by rememberSaveable{mutableStateOf(prefs.getString("mime","").orEmpty())}
    var source by rememberSaveable{mutableStateOf(prefs.getString("source","").orEmpty())}
    var minimum by rememberSaveable{mutableStateOf(prefs.getString("minimum","").orEmpty())}
    var maximum by rememberSaveable{mutableStateOf(prefs.getString("maximum","").orEmpty())}
    var order by rememberSaveable{mutableStateOf(prefs.getString("order","Observation order")
        .takeIf{it in NexusRetainedLibraryQuery.orders}?:"Observation order")}
    var pin by remember{mutableStateOf<NexusRetainedLibraryQuery.Pin?>(null)}
    var availableSources by remember{mutableStateOf<List<NexusRetainedLibraryQuery.Source>>(emptyList())}
    var cursor by remember{mutableStateOf<NexusRetainedLibraryQuery.Cursor?>(null)}
    var rows by remember{mutableStateOf<List<NexusRetainedLibraryQuery.Row>>(emptyList())}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var mimeMenu by remember{mutableStateOf(false)}
    var sourceMenu by remember{mutableStateOf(false)}
    var orderMenu by remember{mutableStateOf(false)}
    var labels by remember{mutableStateOf(emptyMap<String,String>())}
    var observing by remember{mutableStateOf<kotlinx.coroutines.Job?>(null)}
    var observation by remember{mutableStateOf("")}
    var changed by remember{mutableStateOf(false)}
    val requested=remember{mutableSetOf<Pair<String,String>>()}
    fun label(item:NexusRetainedLibraryQuery.Source)=labels[item.collection]?:when(item.kind){
        "registry-all"->"Registered originals"
        "terabox"->"TeraBox"
        else->"Device folder"
    }
    fun invalidate(){pin=null;rows=emptyList();cursor=null;changed=false;observation=""}
    fun search(more:Boolean=false){
        if(busy)return
        busy=true;error=""
        tasks.launch{
            try{
                val previous=pin
                val filter=if(more)checkNotNull(previous).filter else NexusRetainedLibraryQuery.Filter(name.trim(),mime,source,
                    minimum.takeIf{it.isNotBlank()}?.toLong(),maximum.takeIf{it.isNotBlank()}?.toLong(),order)
                val result=runInterruptible(Dispatchers.IO){
                    val p=if(more)checkNotNull(previous) else NexusRetainedLibraryQuery.open(c,filter)
                    val connected=NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)).associateBy{it.id}
                    val accounts=com.openlocal.office.core.FgTeraboxClient.accounts(c).associate{it.scope to it.label}
                    val names=p.sources.associate{item->
                        val live=connected[item.collection]?.takeIf{it.connectionEpoch==item.connectionEpoch}
                        item.collection to when(item.kind){
                            "registry-all"->"Registered originals"
                            "terabox"->live?.account?.let{accounts[it]}?:"TeraBox"
                            else->runCatching{android.provider.DocumentsContract.getTreeDocumentId(Uri.parse(item.root))
                                .substringAfterLast('/').substringAfterLast(':')}.getOrNull().orEmpty().ifBlank{"Device folder"}
                        }
                    }
                    Triple(p,NexusRetainedLibraryQuery.page(c,p,if(more)cursor else null),names)
                }
                pin=result.first;availableSources=result.first.sources;cursor=result.second.next
                labels=result.third
                if(!more)changed=false
                if(result.first.incomplete.isEmpty())observation=""
                rows=if(more)rows+result.second.rows else result.second.rows
                if(!more)prefs.edit().putString("name",name).putString("mime",mime).putString("source",source)
                    .putString("minimum",minimum).putString("maximum",maximum).putString("order",order).apply()
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){
                invalidate()
                error=when(e){
                    is NexusCorpusProtocol.Denied->e.safeReason
                    is IllegalArgumentException->"Check the saved source and file-size limits, or clear filters."
                    else->"Saved metadata unavailable. Retry this search."
                }
            }
            finally{busy=false}
        }
    }
    fun observe(target:NexusRetainedLibraryQuery.Source){
        if(busy)return
        busy=true;error="";observation="Checking metadata for "+label(target)
        observing=tasks.launch{
            try{
                observation=runInterruptible(Dispatchers.IO){NexusLibraryInventory.observeForSearch(c,target)}
                busy=false;search()
            }catch(cancelled:CancellationException){
                busy=false;observation="Check stopped. Saved pages are preserved."
                throw cancelled
            }catch(e:Exception){
                busy=false;observation=""
                if(e is NexusCorpusProtocol.Denied){invalidate();error=e.safeReason}
                else error="Could not update this source. Check its connection and retry."
            }finally{observing=null}
        }
    }
    LaunchedEffect(Unit){search()}
    LaunchedEffect(pin?.digest,busy){
        val current=pin?:return@LaunchedEffect
        if(busy)return@LaunchedEffect
        try{
            // Automatically reuse only already-complete account indexes.
            // A missing/partial provider catalogue requires the explicit action below.
            var admitted=false
            for(item in current.incomplete){
                if(item.kind!="terabox"||item.state!="NOT_CAPTURED"||
                    !requested.add(item.collection to item.connectionEpoch))continue
                try{
                    val result=runInterruptible(Dispatchers.IO){
                        NexusLibraryInventory.observeForSearch(c,item,retainedOnly=true)
                    }
                    if(result.isNotEmpty())admitted=true
                }catch(cancelled:CancellationException){throw cancelled}
                catch(denied:NexusCorpusProtocol.Denied){throw denied}
                catch(_:Exception){observation="Saved account index unavailable. Retry the affected source."}
            }
            if(!current.pending&&!admitted)return@LaunchedEffect
            // Read the local journal only. Never splice a new snapshot onto
            // paged results or restart provider work while waiting for it.
            for(wait in listOf(250L,1000L,2000L,4000L,8000L,15000L,30000L)){
                kotlinx.coroutines.delay(wait)
                if(busy||pin?.digest!=current.digest)return@LaunchedEffect
                val next=runInterruptible(Dispatchers.IO){NexusRetainedLibraryQuery.open(c,current.filter)}
                val sourceStates=next.selected.associate{it.collection to it.state}
                if(current.selected.any{sourceStates[it.collection]!=it.state}){
                    if(rows.size>64)changed=true else search()
                    return@LaunchedEffect
                }
            }
            changed=true
        }catch(cancelled:CancellationException){throw cancelled}
        catch(e:Exception){
            if(e is NexusCorpusProtocol.Denied){invalidate();error=e.safeReason}
            else changed=true
        }
    }
    Column(modifier.padding(horizontal=8.dp)){
        Text("Saved Library metadata",style=MaterialTheme.typography.titleMedium)
        Text("Literal filename, type and size. Not live browsing or semantic search.",style=MaterialTheme.typography.bodySmall)
        OutlinedTextField(name,{name=it;invalidate()},enabled=!busy,singleLine=true,label={Text("Filename contains")},modifier=Modifier.fillMaxWidth())
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Box{
                OutlinedButton(enabled=!busy,onClick={orderMenu=true}){Text(order)}
                DropdownMenu(orderMenu,{orderMenu=false}){
                    NexusRetainedLibraryQuery.orders.forEach{value->
                        DropdownMenuItem(text={Text(value)},onClick={order=value;orderMenu=false;invalidate();search()})
                    }
                }
            }
            TextButton(enabled=!busy,onClick={
                name="";mime="";source="";minimum="";maximum="";order="Observation order";invalidate();search()
            }){Text("Clear filters")}
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Box{
                OutlinedButton(enabled=!busy,onClick={mimeMenu=true}){Text(mime.ifBlank{"All media"})}
                DropdownMenu(mimeMenu,{mimeMenu=false}){
                    for(value in listOf("","image/","video/","audio/","text/","application/","model/"))
                        DropdownMenuItem(text={Text(value.ifBlank{"All media"})},onClick={mime=value;mimeMenu=false;invalidate()})
                }
            }
            Box{
                val choices=availableSources
                OutlinedButton(enabled=!busy,onClick={sourceMenu=true}){Text(if(source.isEmpty())"All sources"
                    else choices.firstOrNull{it.collection==source}?.let(::label)?:"Choose source",maxLines=1)}
                DropdownMenu(sourceMenu,{sourceMenu=false}){
                    DropdownMenuItem(text={Text("All sources")},onClick={source="";sourceMenu=false;invalidate()})
                    choices.forEach{item->
                        DropdownMenuItem(text={Text(label(item))},onClick={source=item.collection;sourceMenu=false;invalidate()})
                    }
                }
            }
            Button(enabled=!busy,onClick={search()}){Text("Search")}
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(minimum,{minimum=it;invalidate()},enabled=!busy,singleLine=true,label={Text("Min bytes")},modifier=Modifier.weight(1f))
            OutlinedTextField(maximum,{maximum=it;invalidate()},enabled=!busy,singleLine=true,label={Text("Max bytes")},modifier=Modifier.weight(1f))
        }
        pin?.let{p->
            val selected=p.selected
            Text((selected.size-p.incomplete.size).toString()+" / "+selected.size+" sources ready · "+
                selected.sumOf{it.count}+" saved locations",style=MaterialTheme.typography.bodySmall)
            if(selected.any{it.capture.contains("device-targeted-subtree")})
                Text("Only the selected subtree was updated. Other locations retain their earlier metadata.",style=MaterialTheme.typography.bodySmall)
        }
        if(observation.isNotBlank())Text(observation,style=MaterialTheme.typography.bodySmall)
        if(observing!=null)TextButton(onClick={observing?.cancel()}){Text("Stop checking")}
        if(changed)TextButton(enabled=!busy,onClick={search()}){Text("Refresh saved results")}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)){
            items(pin?.incomplete.orEmpty(),key={"coverage:"+it.collection}){item->
                Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    val state=when(item.state){
                        "PENDING","SCANNING"->"Saving metadata"
                        "FAILED"->"Last observation failed"
                        else->"No saved metadata yet"
                    }
                    Text(label(item)+" · "+state,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                    if(item.state=="SCANNING"||item.state=="PENDING"){
                        TextButton(enabled=!busy,onClick={search()}){Text("Check progress")}
                    }else TextButton(enabled=!busy,onClick={observe(item)}){
                        Text(if(item.state=="FAILED")"Retry source" else "Observe metadata")
                    }
                }
            }
            items(rows,key={it.source.inventory+":"+it.entry.ordinal}){row->
                val e=row.entry
                val modified=when(row.source.kind){
                    "terabox"->com.openlocal.office.core.FgCloudRevision.canonicalMillis(e.modified)
                    "device-tree"->e.modified
                    else->0L
                }
                NexusCompactFileRow(e.name.ifBlank{e.path},e.mime,e.bytes,modified,
                    account=label(row.source),
                    onOpen={
                        val p=pin
                        if(!busy&&p!=null){
                            busy=true;error=""
                            tasks.launch{
                                try{val uri=runInterruptible(Dispatchers.IO){NexusRetainedLibraryQuery.openOriginal(c,p,row)}
                                    onOpen(uri,e.mime,e.name,-1)
                                }catch(cancelled:CancellationException){throw cancelled}
                                catch(e:Exception){error=e.message?:"Original is no longer available"}
                                finally{busy=false}
                            }
                        }
                    })
            }
            if(cursor!=null)item{TextButton(enabled=!busy,onClick={search(true)}){Text("More retained matches")}}
            val current=pin
            if(current!=null&&rows.isEmpty()&&!busy&&cursor==null)item{Text(current.emptyMessage())}
        }
    }
}
