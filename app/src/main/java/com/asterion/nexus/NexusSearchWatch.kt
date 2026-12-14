package com.asterion.nexus

import android.app.Activity
import androidx.compose.foundation.layout.*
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Public queries only. A one-shot receipt is not a recurring grant. */
@Composable
internal fun SearchWatchAction(query:String,mode:Int,revision:Int){
    if(!AsterionSearchHub.watchable(query))return
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val modes=remember(mode){NexusOnlineFederationPolicy.modes(mode).toSet()}
    var watches by remember(query,mode){mutableStateOf<List<SourceIndexDb.DiscoverySeed>?>(null)}
    var dialog by remember(query,mode){mutableStateOf(false)}
    var saving by remember(query,mode){mutableStateOf(false)}
    var outside by remember(query,mode){mutableStateOf(false)}
    var error by remember(query,mode){mutableStateOf("")}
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
    TextButton(onClick={if(current==null)retry++ else dialog=true},enabled=!saving&&(current!=null||error.isNotBlank())){
        Text(when{
            current==null&&error.isNotBlank()->"Retry watch status"
            current==null->"Checking…"
            active->"Stop watching"
            current.isNotEmpty()->"Watching ${current.size}/${modes.size}"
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
                            if(remove)db.unwatch(current) else db.watchSearch(query,modes-current.map{it.mode}.toSet(),outside)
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
        AlertDialog(onDismissRequest={if(!saving)dialog=false},
            title={Text(if(active)"Stop watching?" else "Watch this search?")},
            text={Column{
                Text(query,maxLines=3,overflow=TextOverflow.Ellipsis)
                Text(modes.joinToString(" · "){NexusOnlineFederationPolicy.label(it)},fontSize=13.sp)
                Spacer(Modifier.height(10.dp))
                Text(if(active)"Stop future checks. A request already sent may finish. Saved results stay on this phone."
                    else "Nexus will send this query to public indexes about every six hours while enabled. Open Watched searches to see matches. Nothing is downloaded automatically.")
                if(!active){
                    if(current.isNotEmpty())Text("Existing categories keep their scope.",fontSize=12.sp)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(checked=outside,onCheckedChange={outside=it},enabled=!saving)
                        Text("Keep only matches outside connected websites",fontSize=13.sp)
                    }
                }
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
                if(current.isNotEmpty()&&!active)TextButton(onClick={update(true)},enabled=!saving){Text("Stop current watches")}
            }},
            confirmButton={TextButton(onClick={update(active)},enabled=!saving){Text(if(active)"Stop watching" else "Watch this search")}},
            dismissButton={TextButton(onClick={dialog=false},enabled=!saving){Text("Cancel")}})
    }
}

/** All opt-ins remain reachable even after the last search has changed. */
@Composable
internal fun WatchedSearchesDialog(close:()->Unit){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var selected by remember{mutableStateOf<SourceIndexDb.DiscoverySeed?>(null)}
    selected?.let{seed->
        WatchMatchesDialog(seed){selected=null}
        return
    }
    var offset by remember{mutableIntStateOf(0)}
    var revision by remember{mutableIntStateOf(0)}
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
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(watch.term,maxLines=3,overflow=TextOverflow.Ellipsis)
                            Text(NexusOnlineFederationPolicy.label(watch.mode)+
                                (if(watch.externalOnly)" · outside sites" else " · all")+
                                (if(watch.failures>0)" · retry pending" else if(watch.checked==0L)" · waiting for first check" else ""),
                                fontSize=12.sp)
                        }
                        TextButton(enabled=!pending,onClick={selected=watch}){Text("Matches")}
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
    var offset by remember(seed.watchId){mutableIntStateOf(0)}
    var revision by remember{mutableIntStateOf(0)}
    var rows by remember{mutableStateOf<List<NexusUnifiedEntry>>(emptyList())}
    var pending by remember{mutableStateOf(true)}
    var more by remember{mutableStateOf(false)}
    var acquiring by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    LaunchedEffect(offset,revision){
        pending=true;rows=emptyList();more=false;notice=""
        try{
            val (items,next)=withContext(Dispatchers.IO){
                val page=SourceIndexDb(app).use{db->
                    check(db.stillWatching(seed))
                    db.watchedMatches(seed,offset)
                }
                val excluded=if(seed.externalOnly)NexusSourceScope.registeredHosts(app) else emptySet()
                page.take(24).filterNot{
                    ProviderRetirement.isRetired(it.url)||ProviderRetirement.isRetired(it.source)||
                        ProviderRetirement.isRetired(it.referer.orEmpty())||
                        seed.externalOnly&&NexusSourceScope.covered(excluded,it.url,it.source,it.referer)
                }.map{it.nexusEntry()} to (page.size>24)
            }
            rows=items;more=next
        }catch(e:CancellationException){throw e}
        catch(_:Exception){notice="Watch changed or unavailable. Reload to check."}
        finally{pending=false}
    }
    AlertDialog(onDismissRequest=close,
        title={Text(seed.term,maxLines=2,overflow=TextOverflow.Ellipsis)},
        text={Column{
            Text(NexusOnlineFederationPolicy.label(seed.mode)+" · saved public matches",fontSize=12.sp)
            if(pending||acquiring)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(notice.isNotEmpty())Text(notice,fontSize=13.sp)
            else if(!pending&&rows.isEmpty())Text(if(more)"No eligible match on this page."
                else if(seed.checked==0L)"Waiting for the first check." else "No saved matches here.")
            LazyColumn(Modifier.heightIn(max=320.dp)){
                items(rows,key={it.web!!}){item->
                    NexusExternalSearchTile(item){
                        if(!acquiring&&!pending){
                            acquiring=true;notice="Resolving selected original"
                            scope.launch{
                                try{
                                    notice=withContext(Dispatchers.IO){
                                        check(SourceIndexDb(app).use{it.stillWatching(seed)})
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
                if(offset>0)TextButton(onClick={offset-=24},enabled=!pending&&!acquiring){Text("Previous")}
                if(more)TextButton(onClick={offset+=24},enabled=!pending&&!acquiring){Text("Next")}
            }
        }},
        confirmButton={TextButton(onClick=close){Text("Back")}},
        dismissButton={TextButton(onClick={revision++},enabled=!pending&&!acquiring){Text("Reload")}})
}
