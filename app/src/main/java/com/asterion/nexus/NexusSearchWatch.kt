package com.asterion.nexus

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.AsterionSearchHub
import com.azrael.pixivdumpsync.SourceIndex
import com.azrael.pixivdumpsync.SourceIndexDb
import com.azrael.pixivdumpsync.ProviderRetirement
import com.azrael.pixivdumpsync.NexusSourceScope
import com.azrael.pixivdumpsync.IndexedItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only public hits of this exact category, never merged catalogue cards. */
internal fun suggestionHits(category:Int,rows:List<NexusUnifiedEntry>)=rows.asSequence().mapNotNull{row->
    val url=row.web?:return@mapNotNull null
    if(row.area!=AsterionSearchHub.modeArea(category)||row.queued)return@mapNotNull null
    AsterionSearchHub.Found(row.title,url,row.source,row.preview.orEmpty(),
        row.filename.orEmpty(),kind=row.kind,referer=row.origin,creators=row.creators)
}

/** Public queries only. A one-shot receipt is not a recurring grant. */
@Composable
internal fun SearchWatchAction(query:String,mode:Int,revision:Int,
    results:Map<Int,List<NexusUnifiedEntry>>,keepable:Map<Int,List<NexusUnifiedEntry>>,incomplete:Boolean,
    onSuggestions:()->Unit){
    if(!AsterionSearchHub.watchable(query))return
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val modes=remember(mode){NexusOnlineFederationPolicy.modes(mode).toSet()}
    var watches by remember(query,mode){mutableStateOf<List<SourceIndexDb.DiscoverySeed>?>(null)}
    var dialog by remember(query,mode){mutableStateOf(false)}
    var saving by remember(query,mode){mutableStateOf(false)}
    var outside by remember(query,mode){mutableStateOf(false)}
    var error by remember(query,mode){mutableStateOf("")}
    var snapshot by remember(query,mode){mutableStateOf<Map<Int,List<NexusUnifiedEntry>>>(emptyMap())}
    var snapshotIncomplete by remember(query,mode){mutableStateOf(false)}
    var kept by remember(query,mode){mutableStateOf("")}
    var retry by remember(query,mode){mutableIntStateOf(0)}
    LaunchedEffect(query,mode,revision,retry){
        try{
            watches=withContext(Dispatchers.IO){SourceIndexDb(app).use{db->db.watches(query).filter{it.mode in modes}}}
            error=""
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error="Watch status unavailable";watches=null}
    }
    val current=watches
    val active=current?.size==modes.size
    val canKeep=keepable.any{(category,hits)->category in modes&&hits.isNotEmpty()}
    TextButton(onClick={
        if(current==null)retry++ else{
            snapshot=keepable.filter{(category,hits)->category in modes&&hits.isNotEmpty()}
            snapshotIncomplete=incomplete
            kept="";dialog=true
        }
    },enabled=!saving&&(current!=null||error.isNotBlank())){
        Text(when{
            current==null&&error.isNotBlank()->"Retry watch status"
            current==null->"Checking…"
            active&&canKeep->"Keep or manage"
            active->"Stop watching"
            current.isNotEmpty()->"Watching ${current.size}/${modes.size}"
            canKeep->"Keep or watch"
            else->"Watch this search"
        },maxLines=1,fontSize=12.sp)
    }
    if(dialog&&current!=null){
        fun update(remove:Boolean){
            if(saving)return
            saving=true;error=""
            scope.launch{
                try{
                    watches=withContext(Dispatchers.IO){
                        SourceIndexDb(app).use{db->
                            if(remove)db.unwatch(current) else db.watchSearch(query,modes-current.map{it.mode}.toSet(),outside){category->
                                suggestionHits(category,results[category].orEmpty())
                            }
                            db.watches(query).filter{it.mode in modes}
                        }
                    }
                    if(!remove&&AppPower.enabled(app))withContext(Dispatchers.IO){
                        SourceIndex.scheduleCatchup(app,delayMs=6L*60*60*1000)
                    }
                    dialog=false
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error="Couldn’t confirm the change. Check saved watches.";retry++}
                finally{saving=false}
            }
        }
        fun keepOnce(){
            if(saving||snapshot.isEmpty())return
            val selected=snapshot
            saving=true;error=""
            scope.launch{
                try{
                    val added=runInterruptible(Dispatchers.IO){
                        SourceIndexDb(app).use{db->
                            db.keepForSuggestions(query,selected.mapValues{(category,rows)->suggestionHits(category,rows)})
                        }
                    }
                    kept=if(added==0)"No new reusable outside links. Nothing was scheduled."
                        else "$added new candidates saved. Open Suggestions for relevant matches. No new watch."
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error="Couldn’t confirm the save. Reopen Suggestions to check."}
                finally{saving=false}
            }
        }
        AlertDialog(onDismissRequest={if(!saving)dialog=false},
            title={Text(when{
                kept.isNotEmpty()->"Suggestions"
                active&&snapshot.isNotEmpty()->"Keep results or manage watch?"
                active->"Stop watching?"
                snapshot.isNotEmpty()->"Keep results or watch?"
                else->"Watch this search?"
            })},
            text={Column(Modifier.verticalScroll(rememberScrollState())){
                Text(query,maxLines=3,overflow=TextOverflow.Ellipsis)
                if(kept.isNotEmpty())Text(kept) else{
                if(snapshot.isNotEmpty()){
                    Text("Keep reusable matches from the public cards shown. This does not start a search, download, or change a watch.",fontSize=13.sp)
                    Text(snapshot.keys.joinToString(" · "){NexusOnlineFederationPolicy.label(it)},fontSize=12.sp)
                    if(snapshotIncomplete)Text("Some search results are incomplete. Only the displayed matches can be kept.",fontSize=12.sp)
                    TextButton(onClick=::keepOnce,enabled=!saving){Text("Keep in Suggestions")}
                    HorizontalDivider()
                }
                Text(modes.joinToString(" · "){NexusOnlineFederationPolicy.label(it)},fontSize=13.sp)
                Spacer(Modifier.height(10.dp))
                Text(if(active)"Stop future checks. A request already sent may finish. Saved results stay on this phone."
                    else "Save current public matches with reusable links in Watched searches. While enabled, Nexus repeats this query on public indexes about every six hours. Nothing downloads automatically.")
                if(!active){
                    if(current.isNotEmpty())Text("Existing categories keep their scope.",fontSize=12.sp)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(checked=outside,onCheckedChange={outside=it},enabled=!saving)
                        Text("Keep only matches outside connected websites",fontSize=13.sp)
                    }
                }
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
                if(current.isNotEmpty()&&!active)TextButton(onClick={update(true)},enabled=!saving){Text("Stop current watches")}
                }
            }},
            confirmButton={if(kept.isNotEmpty())TextButton(onClick={dialog=false;onSuggestions()}){Text("Open Suggestions")}
                else TextButton(onClick={update(active)},enabled=!saving){Text(if(active)"Stop watching" else "Watch this search")}},
            dismissButton={TextButton(onClick={dialog=false},enabled=!saving){Text(if(kept.isEmpty())"Cancel" else "Done")}})
    }
}

/** All opt-ins remain reachable even after the last search has changed. */
@Composable
internal fun WatchedSearchesDialog(close:()->Unit){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var selected by remember{mutableStateOf<SourceIndexDb.DiscoverySeed?>(null)}
    var offset by remember{mutableIntStateOf(0)}
    var revision by remember{mutableIntStateOf(0)}
    selected?.let{seed->
        WatchMatchesDialog(seed){selected=null;revision++}
        return
    }
    var pending by remember{mutableStateOf(true)}
    var rows by remember{mutableStateOf<List<SourceIndexDb.DiscoverySeed>>(emptyList())}
    var error by remember{mutableStateOf("")}
    LaunchedEffect(offset,revision){
        pending=true
        try{
            rows=withContext(Dispatchers.IO){SourceIndexDb(app).use{it.watchPage(offset)}}
            error=""
            if(rows.isEmpty()&&offset>0)offset=(offset-24).coerceAtLeast(0)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error="Couldn’t load your watched searches."}
        finally{pending=false}
    }
    AlertDialog(onDismissRequest=close,title={Text("Watched searches")},
        text={Column{
            if(pending)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(error.isNotBlank()){
                Text(error,color=MaterialTheme.colorScheme.error)
                TextButton(onClick={revision++},enabled=!pending){Text("Reload")}
            }else if(!pending&&rows.isEmpty())Text("No search is scheduled. Choose Watch this search after searching online.")
            LazyColumn(Modifier.heightIn(max=360.dp)){
                items(rows.take(24),key={it.watchId}){watch->
                    val eligible=watch.mode in 0..AsterionSearchHub.MODELS&&AsterionSearchHub.watchable(watch.term)
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(if(eligible)watch.term else "Blocked private search",maxLines=3,overflow=TextOverflow.Ellipsis)
                            Text(if(!eligible)"Not sent. Stop this watch and enter search text only." else NexusOnlineFederationPolicy.label(watch.mode)+
                                (if(watch.externalOnly)" · outside sites" else " · all")+
                                (if(watch.failures>0)" · retry pending" else if(watch.checked==0L)" · waiting for first check" else ""),
                                fontSize=12.sp)
                        }
                        if(eligible)TextButton(enabled=!pending,onClick={selected=watch}){Text("Matches")}
                        TextButton(enabled=!pending,onClick={
                            pending=true
                            scope.launch{
                                try{
                                    withContext(Dispatchers.IO){SourceIndexDb(app).use{it.unwatch(listOf(watch))}}
                                    revision++
                                }catch(e:CancellationException){throw e}
                                catch(_:Exception){error="Watch changed or unavailable. Reload to check.";pending=false}
                            }
                        }){Text("Stop")}
                    }
                }
            }
            Row{
                if(offset>0)TextButton(enabled=!pending,onClick={offset-=24}){Text("Previous")}
                if(rows.size>24)TextButton(enabled=!pending,onClick={offset+=24}){Text("Next")}
            }
        }},confirmButton={TextButton(onClick=close){Text("Close")}})
}

@Composable
private fun WatchMatchesDialog(seed:SourceIndexDb.DiscoverySeed,close:()->Unit){
    val activity=LocalContext.current as Activity
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    var edge by remember(seed.watchId){mutableStateOf<SourceIndexDb.WatchEdge?>(null)}
    var revision by remember{mutableIntStateOf(0)}
    var page by remember{mutableStateOf<SourceIndexDb.WatchWindow?>(null)}
    var current by remember{mutableStateOf(seed)}
    var pending by remember{mutableStateOf(true)}
    var checking by remember{mutableStateOf(false)}
    var acquiring by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    var outcome by remember{mutableStateOf("")}
    fun eligible(hosts:Set<String>,item:IndexedItem)=!ProviderRetirement.isRetired(item.url)&&
        !ProviderRetirement.isRetired(item.source)&&!ProviderRetirement.isRetired(item.referer.orEmpty())&&
        (!seed.externalOnly||!NexusSourceScope.covered(hosts,item.url,item.source,item.referer))
    fun exclusions()=if(seed.externalOnly)NexusSourceScope.registeredHosts(app) else emptySet()
    LaunchedEffect(edge,revision){
        pending=true;page=null;notice=""
        try{
            val after=edge
            val (updated,results)=runInterruptible(Dispatchers.IO){
                val excluded=exclusions()
                SourceIndexDb(app).use{db->
                    val results=db.watchedWindow(seed,after){item->
                        if(Thread.currentThread().isInterrupted)throw InterruptedException()
                        eligible(excluded,item)
                    }
                    requireNotNull(db.currentWatch(seed)) to results
                }
            }
            current=updated
            if(results.rows.isEmpty()&&after!=null)edge=null else page=results
        }catch(e:CancellationException){throw e}
        catch(_:Exception){notice="Watch changed or unavailable. Reload to check."}
        finally{pending=false}
    }
    val busy=pending||acquiring||checking
    AlertDialog(onDismissRequest=close,
        title={Text(seed.term,maxLines=2,overflow=TextOverflow.Ellipsis)},
        text={Column{
            Text(NexusOnlineFederationPolicy.label(seed.mode)+" · saved public matches",fontSize=12.sp)
            Text(when{
                checking->"Checking this watch…"
                current.checked==0L&&!page?.rows.isNullOrEmpty()->"Saved from your search · waiting for the first repeat"
                current.checked==0L->"Waiting for the first check"
                else->(if(current.failures>0)"Incomplete · retry pending · " else "Checked ")+
                    android.text.format.DateUtils.getRelativeTimeSpanString(current.checked).toString()
            },fontSize=12.sp)
            TextButton(enabled=!busy&&page!=null,onClick={
                checking=true;outcome="";notice=""
                scope.launch{
                    try{
                        outcome=runInterruptible(Dispatchers.IO){
                            if(!AppPower.enabled(app))"Resume downloads to check this watch."
                            else{
                                val report=AsterionSearchHub.refreshPublicDiscovery(app,
                                    AsterionSearchHub.modeArea(seed.mode),force=true,selected=seed,
                                    stop={Thread.currentThread().isInterrupted})
                                when{
                                    report.first>0->"Checked this watch. No downloads started."
                                    report.second>0->"Some sources didn’t respond. Saved matches are still here."
                                    else->"A check is busy or ran recently. Try again in a minute."
                                }
                            }
                        }
                        edge=null;revision++
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){notice="Couldn’t check this watch. Saved matches are unchanged."}
                    finally{checking=false}
                }
            }){Text("Check now")}
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(notice.isNotEmpty())Text(notice,fontSize=13.sp)
            else if(outcome.isNotEmpty())Text(outcome,fontSize=13.sp)
            if(!busy&&page?.rows?.isEmpty()==true&&current.checked!=0L)Text("No eligible saved matches.")
            LazyColumn(Modifier.heightIn(max=320.dp)){
                items(page?.rows.orEmpty(),key={it.url}){observed->
                    val item=observed.nexusEntry()
                    NexusExternalSearchTile(item){
                        if(!acquiring&&!pending&&!checking){
                            acquiring=true;notice="Resolving selected original";outcome=""
                            scope.launch{
                                try{
                                    notice=withContext(Dispatchers.IO){
                                        val excluded=exclusions()
                                        val latest=SourceIndexDb(app).use{it.watchedMatch(seed,observed.url)}
                                        if(latest!=observed||!eligible(excluded,observed))
                                            return@withContext "This match changed or is no longer available. Reload before selecting it."
                                        acquireNexusEntry(activity,item)
                                    }
                                }catch(e:CancellationException){throw e}
                                catch(_:Exception){notice="Couldn’t open this selection. Refresh matches or check Downloads."}
                                finally{acquiring=false}
                            }
                        }
                    }
                }
            }
            Row{
                page?.previous?.let{before->TextButton(onClick={edge=before;outcome=""},enabled=!busy){Text("Previous")}}
                page?.next?.let{next->TextButton(onClick={edge=next;outcome=""},enabled=!busy){Text("Next")}}
            }
        }},
        confirmButton={TextButton(onClick=close){Text("Back")}},
        dismissButton={TextButton(onClick={edge=null;outcome="";revision++},enabled=!busy){Text("Reload")}})
}
