package com.asterion.nexus

import android.graphics.Bitmap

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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** A query of retained source metadata inside the same Library. The
 * ordinary live folders remain available without this optional inventory. */
@Composable internal fun NexusRetainedLibrarySearch(modifier:Modifier,onOpen:(Uri,String,String,Int)->Unit,
    onBrowseAccount:(String)->Unit){
    val c=LocalContext.current.applicationContext;val tasks=rememberCoroutineScope()
    val prefs=remember{c.getSharedPreferences("nexus_retained_search_view_v1",android.content.Context.MODE_PRIVATE)}
    var name by rememberSaveable{mutableStateOf(prefs.getString("name","").orEmpty())}
    var mime by rememberSaveable{mutableStateOf(prefs.getString("mime","").orEmpty())}
    var minimum by rememberSaveable{mutableStateOf(prefs.getString("minimum","").orEmpty())}
    var maximum by rememberSaveable{mutableStateOf(prefs.getString("maximum","").orEmpty())}
    var order by rememberSaveable{mutableStateOf(prefs.getString("order","Observation order")
        .takeIf{it in NexusRetainedLibraryQuery.orders}?:"Observation order")}
    var pin by remember{mutableStateOf<NexusRetainedLibraryQuery.Pin?>(null)}
    var cursor by remember{mutableStateOf<NexusRetainedLibraryQuery.Cursor?>(null)}
    var pageStart by remember{mutableStateOf<NexusRetainedLibraryQuery.Cursor?>(null)}
    val earlier=remember{mutableStateListOf<NexusRetainedLibraryQuery.Cursor?>()}
    val listState=androidx.compose.foundation.lazy.rememberLazyListState()
    var rows by remember{mutableStateOf<List<NexusRetainedLibraryQuery.Row>>(emptyList())}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var mimeMenu by remember{mutableStateOf(false)}
    var orderMenu by remember{mutableStateOf(false)}
    var labels by remember{mutableStateOf(emptyMap<String,String>())}
    var cloudScopes by remember{mutableStateOf(emptyMap<String,String>())}
    var filterPanel by rememberSaveable{mutableStateOf(false)}
    var showSources by rememberSaveable{mutableStateOf(false)}
    var observing by remember{mutableStateOf<kotlinx.coroutines.Job?>(null)}
    var observation by remember{mutableStateOf("")}
    var changed by remember{mutableStateOf(false)}
    val requested=remember{mutableSetOf<Pair<String,String>>()}
    fun label(item:NexusRetainedLibraryQuery.Source)=labels[item.collection]?:when(item.kind){
        "registry-all"->"Registered originals"
        "terabox"->"TeraBox"
        else->"Device folder"
    }
    fun invalidate(){pin=null;rows=emptyList();cursor=null;pageStart=null;earlier.clear();changed=false;observation=""}
    fun search(more:Boolean=false,back:Boolean=false){
        if(busy||more&&cursor==null||back&&earlier.isEmpty())return
        require(!more||!back)
        val start=if(more)cursor else if(back)earlier.last() else null
        val continuation=more||back
        busy=true;error=""
        tasks.launch{
            try{
                val previous=pin
                val filter=if(continuation)checkNotNull(previous).filter else NexusRetainedLibraryQuery.Filter(name.trim(),mime,"",
                    minimum.takeIf{it.isNotBlank()}?.toLong(),maximum.takeIf{it.isNotBlank()}?.toLong(),order)
                val result=runInterruptible(Dispatchers.IO){
                    val p=if(continuation)checkNotNull(previous) else NexusRetainedLibraryQuery.open(c,filter)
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
                    val clouds=p.sources.mapNotNull{item->
                        connected[item.collection]?.takeIf{item.kind=="terabox"&&it.kind==item.kind&&
                            it.connectionEpoch==item.connectionEpoch}?.let{item.collection to it.account}
                    }.toMap()
                    Triple(p,NexusRetainedLibraryQuery.page(c,p,start),names to clouds)
                }
                pin=result.first;cursor=result.second.next
                labels=result.third.first;cloudScopes=result.third.second
                if(!continuation)changed=false
                if(result.first.incomplete.isEmpty())observation=""
                // The exact pinned keyset traverses every retained match.
                // Keep one bounded display page, not millions of Row models;
                // the preceding start cursors permit going back without a
                // fresh inventory scan or a global OFFSET.
                if(more)earlier.add(pageStart) else if(back)earlier.removeAt(earlier.lastIndex) else earlier.clear()
                pageStart=start;rows=result.second.rows
                listState.scrollToItem(0)
                if(!continuation)prefs.edit().putString("name",name).putString("mime",mime).remove("source")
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
    // A remembered bitmap is not authority to show the account again.
    // Hide the old rows across app switches; recheck only local grants and
    // the pinned journal, without rebuilding or repaging a valid snapshot.
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var paused by remember(lifecycle){mutableStateOf(false)}
    var recheck by remember(lifecycle){mutableStateOf(false)}
    val selectionTasks=rememberCoroutineScope()
    val currentOpen by rememberUpdatedState(onOpen)
    var opening by remember(lifecycle){mutableStateOf(false)}
    val selections=remember(lifecycle){NexusRetainedOpenGate({pin},{rows}){
        !paused&&!recheck&&lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    }}
    fun cancelOpen(){
        selections.revoke()
        selectionTasks.coroutineContext.cancelChildren()
    }
    androidx.activity.compose.BackHandler(enabled=opening,onBack=::cancelOpen)
    DisposableEffect(lifecycle,selectionTasks){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_PAUSE){paused=true;recheck=true;cancelOpen()}
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)paused=false
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);cancelOpen()}
    }
    LaunchedEffect(paused,recheck,pin?.digest,busy){
        if(paused||!recheck||busy)return@LaunchedEffect
        val current=pin
        try{
            if(current!=null)runInterruptible(Dispatchers.IO){NexusRetainedLibraryQuery.authorize(c,current)}
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){
            invalidate()
            error="Saved Library access changed or is unavailable. Search again."
        }
        if(pin==null){labels=emptyMap();cloudScopes=emptyMap()}
        recheck=false
    }
    LaunchedEffect(Unit){search()}
    LaunchedEffect(pin?.digest,busy,recheck){
        if(recheck)return@LaunchedEffect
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
                    if(earlier.isNotEmpty())changed=true else search()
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
    if(recheck){
        if(!paused)Column(modifier.padding(12.dp)){
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if(observing!=null)TextButton(onClick={observing?.cancel()}){Text("Stop checking")}
        }
        return
    }
    Column(modifier.padding(horizontal=8.dp)){
        val activeFilters=listOf(mime,minimum,maximum).count{it.isNotBlank()}
        val focus=androidx.compose.ui.platform.LocalFocusManager.current
        fun submit(){focus.clearFocus();filterPanel=false;search()}
        Text("Saved Library",color=NexusVisual.text,style=MaterialTheme.typography.titleMedium)
        Text("Literal metadata only. Not live browsing or semantic search.",color=NexusVisual.muted,
            style=MaterialTheme.typography.bodySmall)
        OutlinedTextField(name,{name=it;invalidate()},enabled=!busy,singleLine=true,
            placeholder={Text("Filename contains")},modifier=Modifier.fillMaxWidth(),
            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions=androidx.compose.foundation.text.KeyboardActions(onSearch={submit()}),
            trailingIcon={IconButton(enabled=!busy,onClick={submit()}){NexusActionMark("Search",NexusVisual.silver,20,"Search saved metadata")}})
        Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Box(Modifier.weight(1f)){
                TextButton(enabled=!busy,onClick={orderMenu=true}){Text(order,maxLines=1)}
                DropdownMenu(orderMenu,{orderMenu=false}){
                    NexusRetainedLibraryQuery.orders.forEach{value->
                        DropdownMenuItem(text={Text(value)},onClick={order=value;orderMenu=false;invalidate();search()})
                    }
                }
            }
            if(activeFilters>0||name.isNotEmpty()||order!="Observation order")TextButton(enabled=!busy,onClick={
                name="";mime="";minimum="";maximum="";order="Observation order";invalidate();submit()
            }){Text("Clear")}
            TextButton(enabled=!busy,onClick={filterPanel=!filterPanel}){
                Text(if(filterPanel)"Hide filters" else if(activeFilters==0)"Filters" else "Filters · "+activeFilters)
            }
        }
        if(filterPanel){
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Box(Modifier.weight(1f)){
                OutlinedButton(enabled=!busy,onClick={mimeMenu=true}){Text(mime.ifBlank{"All media"})}
                DropdownMenu(mimeMenu,{mimeMenu=false}){
                    for(value in listOf("","image/","video/","audio/","text/","application/","model/"))
                        DropdownMenuItem(text={Text(value.ifBlank{"All media"})},onClick={mime=value;mimeMenu=false;invalidate()})
                }
            }
            TextButton(enabled=!busy,onClick={submit()}){Text("Apply")}
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(minimum,{minimum=it;invalidate()},enabled=!busy,singleLine=true,label={Text("Min bytes")},modifier=Modifier.weight(1f))
            OutlinedTextField(maximum,{maximum=it;invalidate()},enabled=!busy,singleLine=true,label={Text("Max bytes")},modifier=Modifier.weight(1f))
        }
        }
        pin?.let{p->
            val selected=p.selected
            // Only offer the exact account(s) belonging to the authorized snapshot.
            // Reconnection never relabels old inventory or changes its consent.
            val allowed=selected.mapNotNull{item->cloudScopes[item.collection]}.toSet()
            val accounts=remember(allowed,p.digest){
                if(allowed.isEmpty())emptyList()
                else com.openlocal.office.core.FgTeraboxClient.accounts(c).filter{it.scope in allowed}
            }
            if(accounts.isNotEmpty()) BrowseReconnectAction(accounts,enabled=!busy){_,verified->
                onBrowseAccount(verified.scope)
            }
            val detail=(selected.size-p.incomplete.size).toString()+" / "+selected.size+" sources ready · "+
                selected.sumOf{it.count}+" saved locations"
            val gap=p.incomplete.singleOrNull()
            val summary=if(gap==null||showSources)detail else label(gap)+" · "+when(gap.state){
                "FAILED"->"metadata check failed"
                "PENDING","SCANNING"->"saving metadata"
                else->"no saved metadata"
            }
            NexusSearchReadout(rows.size,summary,p.incomplete.isNotEmpty(),p.pending,showSources,{showSources=!showSources}){
                if(!showSources&&rows.isNotEmpty()&&gap!=null){
                    if(gap.state=="PENDING"||gap.state=="SCANNING"){
                        TextButton(enabled=!busy,onClick={search()}){Text("Check")}
                    }else TextButton(enabled=!busy,onClick={observe(gap)}){
                        Text(if(gap.state=="FAILED")"Retry" else "Save metadata")
                    }
                }
            }
            if(selected.any{it.capture.contains("device-targeted-subtree")})
                Text("Only the selected subtree was updated. Other locations retain their earlier metadata.",style=MaterialTheme.typography.bodySmall)
        }
        if(observation.isNotBlank())Text(observation,style=MaterialTheme.typography.bodySmall)
        if(observing!=null)TextButton(onClick={observing?.cancel()}){Text("Stop checking")}
        if(changed)TextButton(enabled=!busy,onClick={search()}){Text("Refresh saved results")}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(opening)TextButton(onClick=::cancelOpen){Text("Cancel opening original")}
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=listState,verticalArrangement=Arrangement.spacedBy(4.dp)){
            val currentFilter=pin?.filter
            if(currentFilter!=null&&currentFilter.collection.isEmpty()&&!paused&&!recheck)
                item(key="retained-creative-results"){
                    NexusRetainedWorkShelf(NexusResultIndex.Filter(query=currentFilter.name,
                        mime=currentFilter.mimePrefix,minimum=currentFilter.minimumBytes,maximum=currentFilter.maximumBytes),
                        "Creations · newest first",hideEmpty=true)
                }
            if(showSources)items(pin?.selected.orEmpty().filter{it.state=="READY"},key={"ready:"+it.collection}){item->
                Text(label(item)+" · "+item.count+" saved locations",style=MaterialTheme.typography.bodySmall,
                    color=NexusVisual.muted,modifier=Modifier.padding(horizontal=8.dp,vertical=4.dp))
            }
            if(rows.isEmpty()||showSources)items(pin?.incomplete.orEmpty(),key={"coverage:"+it.collection}){item->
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
                val title=e.name.ifBlank{e.path.substringAfterLast('/')}
                val book=NexusFolderPolicy.visible("Books",e.path,e.mime,false)
                val kind=NexusFederationPolicy.contentKind(false,e.mime,book)
                // Saved search never starts an original read just to fill a
                // thumbnail. Show only an already cached exact revision.
                val account=cloudScopes[row.source.collection]
                val warm=remember(account,row.source.inventory,e.ordinal){
                    if(account==null||row.source.kind!="terabox"||e.fsId<=0||kind !in setOf("Image","Video","Book")&&!NexusMediaPreviews.optionalVisual(title)&&!e.mime.startsWith("audio/"))null
                    else NexusMediaPreviews.cachedCloud(c,account,e.path,e.bytes,modified,e.fsId.toString(),book,e.md5)
                }
                val modelEpoch=NexusMediaPreviews.modelEpoch(title)
                val modelPreview by key(account,row.source.inventory,e.ordinal,modelEpoch){produceState<Bitmap?>(null,account,row.source.inventory,e.ordinal,modelEpoch){
                    if(account!=null&&row.source.kind=="terabox"&&e.fsId>0&&(NexusFilamentPreview.supports(title)||NexusTextPagePreview.supports(title))){
                        val uri=com.openlocal.office.core.FgTeraboxDocumentsProvider.uriForAccountVersion(account,e.path,e.bytes,e.fsId.toString(),modified,
                            com.openlocal.office.core.FgCloudRevision.checksum(e.md5))
                        value=runInterruptible(Dispatchers.IO){
                            NexusMediaPreviews.cachedCloudDisk(c,uri,size=e.bytes,modified=modified,objectId=e.fsId.toString())
                        }
                        if(value==null)NexusMediaPreviews.awaitPrepared(c,uri,false,e.bytes,modified,e.fsId.toString()){value=it}
                    }
                }
                }
                NexusSearchOriginal(title,kind,label(row.source),e.path,e.mime,e.bytes,modified,modelPreview?:warm,false,
                    onOpen={
                        if(!busy)selections.select(row)?.let{selection->
                            selectionTasks.launch(start=CoroutineStart.UNDISPATCHED){
                                busy=true;opening=true;error=""
                                try{
                                    selections.open(selection,{selectedPin,selectedRow->
                                        runInterruptible(Dispatchers.IO){NexusRetainedLibraryQuery.openOriginal(c,selectedPin,selectedRow)}
                                    }){uri->currentOpen(uri,selection.row.entry.mime,title,-1)}
                                }catch(cancelled:CancellationException){throw cancelled}
                                catch(problem:Exception){
                                    if(selections.accepts(selection))error=problem.message?:"Original is no longer available"
                                }finally{opening=false;busy=false}
                            }
                        }
                    })
            }
            if(earlier.isNotEmpty()||cursor!=null)item{
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    TextButton(enabled=!busy&&earlier.isNotEmpty(),onClick={search(back=true)}){Text("Previous")}
                    Text("Page ${earlier.size+1}",style=MaterialTheme.typography.bodySmall)
                    TextButton(enabled=!busy&&cursor!=null,onClick={search(more=true)}){Text("More matches")}
                }
            }
            val current=pin
            if(current!=null&&rows.isEmpty()&&!busy&&cursor==null)item{Text(current.emptyMessage())}
        }
    }
}
