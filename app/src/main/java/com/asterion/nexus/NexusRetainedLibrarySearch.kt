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
    fun invalidate(){pin=null;rows=emptyList();cursor=null}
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
                    p to NexusRetainedLibraryQuery.page(c,p,if(more)cursor else null)
                }
                pin=result.first;availableSources=result.first.sources;cursor=result.second.next
                rows=if(more)rows+result.second.rows else result.second.rows
                if(!more)prefs.edit().putString("name",name).putString("mime",mime).putString("source",source)
                    .putString("minimum",minimum).putString("maximum",maximum).putString("order",order).apply()
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){invalidate();error=e.message?:"Retained source search unavailable"}
            finally{busy=false}
        }
    }
    LaunchedEffect(Unit){search()}
    Column(modifier.padding(horizontal=8.dp)){
        Text("Retained Library search",style=MaterialTheme.typography.titleMedium)
        Text("Literal names, MIME and extent. Results are retained observations, not live verification or Asterion semantic search.")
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
                OutlinedButton(enabled=!busy,onClick={sourceMenu=true}){Text(if(source.isEmpty())"All sources" else source.take(8))}
                DropdownMenu(sourceMenu,{sourceMenu=false}){
                    DropdownMenuItem(text={Text("All sources")},onClick={source="";sourceMenu=false;invalidate()})
                    choices.forEach{item->
                        DropdownMenuItem(text={Text(item.kind+" · "+item.collection.take(8))},onClick={source=item.collection;sourceMenu=false;invalidate()})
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
            Text("${p.covered} / ${p.sources.size} source observations complete · ${p.sources.sumOf{it.count}} observed locations",style=MaterialTheme.typography.bodySmall)
            if(p.sources.any{it.capture.contains("device-targeted-subtree")})Text("Includes targeted device observations; untouched locations retain their historical metadata.",style=MaterialTheme.typography.bodySmall)
            if(p.covered!=p.sources.size)Text("Incomplete or missing sources: "+p.sources.filter{it.state!="READY"}.joinToString{it.kind+" "+it.collection.take(8)+" ("+it.state+")"},style=MaterialTheme.typography.bodySmall)
        }
        TextButton(enabled=!busy,onClick={
            busy=true;error=""
            tasks.launch{
                try{runInterruptible(Dispatchers.IO){NexusLibraryInventory.begin(c)}
                    busy=false;search()
                }catch(cancelled:CancellationException){throw cancelled}
                catch(e:Exception){error=e.message?:"Could not start metadata observation";busy=false}
            }
        }){Text("Observe missing sources (metadata only)")}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)){
            items(rows,key={it.source.inventory+":"+it.entry.ordinal}){row->
                val e=row.entry
                val modified=when(row.source.kind){
                    "terabox"->com.openlocal.office.core.FgCloudRevision.canonicalMillis(e.modified)
                    "device-tree"->e.modified
                    else->0L
                }
                NexusCompactFileRow(e.name.ifBlank{e.path},e.mime,e.bytes,modified,
                    account=row.source.kind+" · "+row.source.collection.take(8),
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
            if(pin!=null&&rows.isEmpty()&&!busy)item{Text("No matches in the pinned retained observations.")}
        }
    }
}
