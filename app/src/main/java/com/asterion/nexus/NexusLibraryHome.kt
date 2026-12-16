package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.azrael.pixivdumpsync.AsterionContentSuggestions
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.UnifiedDownloadsUi
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext

private data class HomeRegistryEntry(val item:NexusRegistry.Item,val remoteKey:String?)
private data class HomeLocations(val visits:List<NexusFolderVisit> = emptyList(),
                                 val labels:Map<String,String> = emptyMap()){
    val keys=visits.map{NexusFolderVisits.key(it.target)}
}

@Composable
internal fun HomeFolderPinAction(target:NexusFolderTarget,pinned:Boolean,close:()->Unit){
    val context=LocalContext.current
    DropdownMenuItem(text={Text(if(pinned)"Unpin from Home" else "Pin folder path to Home")},onClick={
        val saved=runCatching{NexusFolderVisits.pin(context,target,!pinned)}.isSuccess
        val message=when{
            !saved->"Could not update this shortcut. Check the TeraBox connection."
            pinned->"Unpinned. Frequently opened paths can still appear."
            !context.getSharedPreferences("nexus_home",Context.MODE_PRIVATE).getBoolean("frequent_locations",true)->
                "Pinned. Turn on folders in Customize Home to see them."
            else->"Pinned to Home. Download settings are unchanged."
        }
        close()
        android.widget.Toast.makeText(context,message,android.widget.Toast.LENGTH_SHORT).show()
    })
}
private data class HomeHistory(val entries:List<NexusRegistry.Continuation> = emptyList(),
                               val failed:Boolean=false,val loading:Boolean=false)

private suspend fun historyRows(
    query:(android.os.CancellationSignal)->List<NexusRegistry.Continuation>
):List<NexusRegistry.Continuation>?=try{
    kotlinx.coroutines.withTimeoutOrNull(12_000L){
        withContext(Dispatchers.IO){
            kotlinx.coroutines.suspendCancellableCoroutine<List<NexusRegistry.Continuation>>{result->
                val signal=android.os.CancellationSignal()
                result.invokeOnCancellation{signal.cancel()}
                result.resumeWith(runCatching{query(signal)})
            }
        }
    }
}catch(cancelled:CancellationException){throw cancelled}
catch(_:Exception){null}

@Composable
private fun homeHistory(registry:NexusRegistry,watching:Boolean,enabled:Boolean,refresh:Boolean,
                        resume:Int,retry:Int):HomeHistory{
    // Never re-present a previous permission epoch while a replacement
    // history is being read. Pausing the host also cancels this lookup.
    if(!enabled||!refresh)return HomeHistory()
    return key(registry,watching,resume,retry){
        val resolver=LocalContext.current.contentResolver
        val history by produceState(HomeHistory(loading=true)){
            // onPause writes asynchronously. Subscribe before the first read:
            // a commit during the query must queue another read, not disappear.
            val updates=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            val observer=object:android.database.ContentObserver(null){
                override fun onChange(selfChange:Boolean){updates.trySend(Unit)}
            }
            val registered=runCatching{
                resolver.registerContentObserver(registry.historyChanges(watching),false,observer)
            }.isSuccess
            suspend fun refreshRows(){
                value=HomeHistory(loading=true)
                suspend fun local()=historyRows{signal->registry.recentLibraryContinuation(watching,4,signal)}
                val first=local()
                if(!first.isNullOrEmpty())value=HomeHistory(first,loading=true)
                val rows=historyRows{signal->registry.recentContinuation(watching,4,signal)}
                // A timeout can outlive an eviction or location change. Do
                // not restore either the old cloud rows or a stale local pin.
                value=if(rows==null)HomeHistory(local().orEmpty(),failed=true) else HomeHistory(rows)
            }
            try{
                if(registered){
                    updates.trySend(Unit)
                    updates.receiveAsFlow().collectLatest{refreshRows()}
                }else{
                    // One bounded catch-up if the observer was refused. Never poll.
                    refreshRows()
                    kotlinx.coroutines.delay(1000L)
                    refreshRows()
                }
            }finally{
                updates.close()
                if(registered)runCatching{resolver.unregisterContentObserver(observer)}
            }
        }
        history
    }
}
private fun homeShelf(kind:String)=when(kind){"image"->"image";"video"->"video";else->"reading"}
private fun homeCloudLocation(entry:FgTeraboxSearchIndex.HomeMedia)=entry.scope+":"+entry.objectId

internal data class HomeDownloadStatus(val view:String,val label:String,val count:Long)
/** Retained acquisition states only. An upload is not a second download,
 * and an active worker is not evidence that bytes are arriving. */
internal fun homeDownloadStatuses(ledger:UnifiedDownloadsUi.NexusLedgerRead):List<HomeDownloadStatus>{
    val sources=ledger.acquisitions.values
    return listOf(
        HomeDownloadStatus("Active","Active work",sources.sumOf{it.active.toLong()}),
        HomeDownloadStatus("Queued","Queued",sources.sumOf{it.queued.toLong()}),
        HomeDownloadStatus("Needs action","Paused or held",sources.sumOf{it.paused.toLong()+it.held}),
        HomeDownloadStatus("Failed","Failed",sources.sumOf{it.failed.toLong()})
    ).filter{it.count>0L}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NexusLibraryHome(
    modifier: Modifier,
    refresh: Boolean,
    onLocalHomeReady: () -> Unit,
    onRoute: (String) -> Unit,
    homeHandoff:NexusHomeHandoff,
    onRead: (Uri, String, String, Int) -> Unit,
    onOpenFolder:(NexusFolderTarget)->Unit,
    onOpenDeviceFolder:(NexusDeviceFolderLink)->Unit,
    onLibraryRefresh:()->Unit,
    onCustomize:()->Unit,
    onBrowseAccount:(String)->Unit,
    customization:Boolean=false,
    onCloseCustomization:()->Unit={}
) {
    val activity = LocalContext.current as Activity
    val registry = remember(activity) { NexusRegistry(activity) }
    val prefs = remember(activity) { activity.getSharedPreferences("nexus_home", Context.MODE_PRIVATE) }
    var continuation by remember { mutableStateOf(prefs.getBoolean("continuation", true)) }
    var showRecent by remember { mutableStateOf(prefs.getBoolean("recent_media", true)) }
    val firstChoices=linkedMapOf("art" to "Artwork","video" to "Videos","books" to "Books & comics",
        "continue" to "Continue","shortcuts" to "Shortcuts","locations" to "Folders",
        "downloads" to "Downloads & uploads")
    var firstShelf by remember{mutableStateOf(prefs.getString("first_shelf","art")
        ?.takeIf{it in firstChoices}?:"art")}
    var showAcquisition by remember{mutableStateOf(prefs.getBoolean("home_downloads",true))}
    var showRecommendations by remember { mutableStateOf(prefs.getBoolean("recommendations", true)) }
    var showCreative by remember { mutableStateOf(prefs.getBoolean("creative_continuation",true)) }
    var showNativeWork by remember{mutableStateOf(prefs.getBoolean("native_work",true))}
    // Keep the existing Folders preference key. Device folders, retained
    // search and indexed artwork must never silently open that cloud route.
    val shortcutChoices=linkedMapOf("Folders" to "TeraBox folders",
        "Library:DeviceFolders" to "Device files and folders","Library:RetainedSearch" to "Search saved sources",
        "Core:AdvancedSearch" to "Advanced artwork search","Collections" to "Collections",
        "Review" to "Review","Activity" to "Automation",
        "Transfers" to "Downloads","SavingHistory" to "TeraBox uploads",
        AcquisitionModule.Models.route to "Followed models",
        "EpisodeAssembly" to "Episode assembly","Astra:Art" to "Art", "Astra:Sound" to "Sound",
        "Astra:Writer" to "Writer","Astra:Foundry" to "Foundry","Astra:Executables" to "Executables")
    var shortcuts by remember{mutableStateOf(prefs.getStringSet("shortcuts",emptySet()).orEmpty().toSet())}
    var suggestionEpoch by remember{mutableIntStateOf(0)}
    val preference=rememberSuggestionFeedback(activity)
    val admission=rememberOriginalAdmission(activity)
    var status by remember { mutableStateOf("") }
    var historyFilter by rememberSaveable{mutableStateOf(HomeHistoryFilter.All)}
    val tasks = rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(homeHandoff){onDispose{homeHandoff.cancel()}}
    fun canOpen(ticket:Any)=homeHandoff.accepts(ticket)&&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)&&!activity.isFinishing&&!activity.isDestroyed
    var resumeEpoch by remember{mutableIntStateOf(0)}
    var opening by remember(resumeEpoch){mutableStateOf(false)}
    var resumeFailure by remember(resumeEpoch){mutableStateOf("")}
    DisposableEffect(lifecycle){
        // addObserver can replay ON_RESUME synchronously when switching
        // back to Home. Don't launch a duplicate set of account probes.
        var left=false
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_PAUSE)left=true
            if(event==Lifecycle.Event.ON_RESUME&&left){left=false;resumeEpoch++}
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    var showLocations by remember{mutableStateOf(prefs.getBoolean("frequent_locations",true))}
    var locationRevision by remember{mutableIntStateOf(0)}
    var deviceRevision by remember{mutableIntStateOf(0)}
    // Keep pinned device folders usable even if account discovery fails.
    // A resumed Home must start without labels from an earlier permission.
    val devicePins by key(refresh,showLocations,resumeEpoch,deviceRevision){
        produceState<Result<List<NexusDeviceHomePins.Pin>>?>(null,refresh,showLocations,resumeEpoch,deviceRevision){
            if(refresh&&showLocations)value=withContext(Dispatchers.IO){
                runCatching{NexusDeviceHomePins.read(activity)}
            }
        }
    }
    val deviceLocations=devicePins?.getOrNull().orEmpty()
    // Visits, retained cloud receipts and reconnect must agree on the
    // account directory. One checked read per visit, not four competing
    // reads. Discard older cloud rows synchronously while it is pending.
    // Only consult upload settings to distinguish a genuinely empty first
    // setup from an existing destination whose browser access is missing.
    var accountRetry by remember{mutableIntStateOf(0)}
    val accountRead by key(activity,refresh,resumeEpoch,accountRetry){
        produceState<Result<NexusCloudAccess.Snapshot>?>(null){
            if(refresh)value=try{
                val directory=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                    val app=activity.applicationContext
                    val browser=NexusCloudAccess(app,controls=false).read()
                    if(browser.accounts.isNotEmpty())browser else NexusCloudAccess(app,controls=true).read()
                }
                Result.success(directory)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(failure:Exception){Result.failure(failure)}
        }
    }
    val directory=accountRead?.getOrNull()
    val homeAccounts=directory?.accounts
    val accountsUnavailable=accountRead?.isFailure==true
    val locationInfo by key(homeAccounts){produceState(HomeLocations(),refresh,resumeEpoch,showLocations,locationRevision){
        val accounts=homeAccounts?:return@produceState
        if(!refresh||!showLocations){value=HomeLocations();return@produceState}
        value=try{withContext(Dispatchers.IO){
            val labels=accounts.mapIndexed{index,account->
                val label=account.label.orEmpty().trim()
                account.scope to when{
                    label.isEmpty()->"Account "+(index+1)
                    accounts.count{it.label.orEmpty().trim()==label}>1->label+" · "+(index+1)
                    else->label
                }
            }.toMap()
            HomeLocations(NexusFolderVisits.recent(activity,labels.keys),labels)
        }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){HomeLocations()}
    }}
    // Keep lazy item keys, labels and rows on the very same snapshot.
    val locationView=locationInfo
    val locations=if(refresh&&showLocations)locationView.visits else emptyList()
    val creative by produceState(emptyList<NexusAstraRecents.Entry>(),refresh,resumeEpoch,showCreative){
        value=if(refresh&&showCreative)withContext(Dispatchers.IO){NexusAstraRecents.read(activity)}else emptyList()
    }
    var nativeWorkUnavailable by remember{mutableStateOf(false)}
    val nativeWork by produceState(NexusNativeJobPresentation.Shelf(),activity,refresh,resumeEpoch,showNativeWork,lifecycle){
        nativeWorkUnavailable=false
        value=NexusNativeJobPresentation.Shelf()
        if(!refresh||!showNativeWork)return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
            val updates=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            val observer=object:android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())){
                override fun onChange(selfChange:Boolean){updates.trySend(Unit)}
            }
            val observing=runCatching{
                activity.contentResolver.registerContentObserver(NexusNativeAcquisitionJobs.changes(activity),false,observer)
            }.isSuccess
            try{
                while(true){
                    try{
                        value=kotlinx.coroutines.runInterruptible(Dispatchers.IO){NexusNativeAcquisitionJobs.homeWork(activity)}
                        nativeWorkUnavailable=false
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){value=NexusNativeJobPresentation.Shelf();nativeWorkUnavailable=true}
                    // Coalesce bursts of native checkpoints. A missed or
                    // denied subscription cannot leave stale jobs forever.
                    kotlinx.coroutines.withTimeoutOrNull(if(observing)60_000L else 15_000L){updates.receive()}
                    kotlinx.coroutines.delay(750L)
                }
            }finally{
                updates.close()
                if(observing)runCatching{activity.contentResolver.unregisterContentObserver(observer)}
            }
        }
    }
    fun openNativeWork(id:String?=null){
        homeHandoff.cancel()
        try{
            activity.startActivity(android.content.Intent(activity,NexusNativeAcquisitionActivity::class.java).apply{
                if(id!=null)putExtra(NexusNativeAcquisitionActivity.EXTRA_FOCUS_JOB,id)
            })
        }catch(_:Exception){android.widget.Toast.makeText(activity,"Could not open retained operations.",
            android.widget.Toast.LENGTH_SHORT).show()}
    }
    var recommendationsFailed by remember{mutableStateOf(false)}
    val recommendations by produceState(emptyList<AsterionContentSuggestions.Pick>(),refresh,resumeEpoch,
        showRecommendations,suggestionEpoch,preference.revision){
        recommendationsFailed=false
        value=if(!refresh||!showRecommendations)emptyList() else try{
            kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                AsterionContentSuggestions.homeRecommendations(activity).distinctBy{it.url}.take(6)
            }
        }catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){
            recommendationsFailed=true
            emptyList()
        }
    }
    var assemblyUnavailable by remember{mutableStateOf(false)}
    val assembly by produceState<androidx.work.WorkInfo?>(null,activity,refresh,resumeEpoch){
        if(!refresh){value=null;return@produceState}
        assemblyUnavailable=false
        try{
            androidx.work.WorkManager.getInstance(activity.applicationContext)
                .getWorkInfosForUniqueWorkFlow(NexusEpisodeAssemblyWorker.WORK).collect{jobs->
                    value=jobs.firstOrNull{!it.state.isFinished}
                        ?:jobs.maxByOrNull{NexusEpisodeAssemblyWorker.submissionTime(it.tags)}
                            ?.takeIf{it.state==androidx.work.WorkInfo.State.FAILED}
                }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){value=null;assemblyUnavailable=true}
    }
    var publicationWork by remember(refresh,resumeEpoch,showAcquisition){mutableStateOf<NduCloudQueue.PublicationWork?>(null)}
    var publicationFailed by remember(refresh,resumeEpoch,showAcquisition){mutableStateOf(false)}
    fun savingHistory(openOnly:Boolean){
        homeHandoff.cancel()
        try{activity.startActivity(com.asterion.videoflow.MainActivity.savingHistory(activity,openOnly))}
        catch(_:Exception){android.widget.Toast.makeText(activity,"Could not open TeraBox saving history.",
            android.widget.Toast.LENGTH_SHORT).show()}
    }
    var downloadActivityUnavailable by remember(refresh,resumeEpoch,showAcquisition){mutableStateOf(false)}
    var downloadActivity by remember(refresh,resumeEpoch,showAcquisition){
        mutableStateOf<UnifiedDownloadsUi.NexusLedgerRead?>(null)
    }
    androidx.compose.runtime.LaunchedEffect(refresh,resumeEpoch,showAcquisition,lifecycle){
        if(!refresh||!showAcquisition)return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
            // Share only the invalidation signal. An OS download-manager
            // read can block, but must not freeze TeraBox queue updates.
            val saves=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            val downloads=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            val observer=object:android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())){
                override fun onChange(selfChange:Boolean){saves.trySend(Unit);downloads.trySend(Unit)}
            }
            val observing=runCatching{activity.contentResolver.registerContentObserver(
                com.azrael.pixivdumpsync.DownloadStateSignals.uri(activity),false,observer)}.isSuccess
            suspend fun watch(updates:kotlinx.coroutines.channels.Channel<Unit>,read:suspend ()->Unit){
                while(true){
                    read()
                    kotlinx.coroutines.delay(2000L)
                    kotlinx.coroutines.withTimeoutOrNull(15000L){updates.receive()}
                }
            }
            try{
                kotlinx.coroutines.coroutineScope{
                    launch{watch(saves){
                        try{
                            publicationWork=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                                NduCloudQueue(activity).use{it.publicationWork()}
                            }
                            publicationFailed=false
                        }catch(cancelled:CancellationException){throw cancelled}
                        catch(_:Exception){publicationWork=null;publicationFailed=true}
                    }}
                    watch(downloads){
                        try{
                            val snapshot=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                                com.azrael.pixivdumpsync.UnifiedDownloadsUi.sourceLedgerForNexus(activity)
                            }
                            downloadActivity=snapshot
                            downloadActivityUnavailable=snapshot.acquisitions.isEmpty()
                        }catch(cancelled:CancellationException){throw cancelled}
                        catch(_:Exception){downloadActivity=null;downloadActivityUnavailable=true}
                    }
                }
            }finally{
                saves.close();downloads.close()
                if(observing)runCatching{activity.contentResolver.unregisterContentObserver(observer)}
            }
        }
    }
    var readingRetry by remember{mutableIntStateOf(0)}
    var watchingRetry by remember{mutableIntStateOf(0)}
    val readingState=homeHistory(registry,false,continuation,refresh,resumeEpoch,readingRetry)
    val reading=readingState.entries
    var homeRetry by remember{mutableIntStateOf(0)}
    fun refreshShelves(){
        if(accountsUnavailable)accountRetry++
        val edit=prefs.edit()
        prefs.all.keys.filter{it.startsWith("home_probe:")}.forEach{edit.remove(it)}
        edit.apply()
        homeRetry++
    }
    var localMediaFailed by remember(refresh,resumeEpoch,showRecent,homeRetry){mutableStateOf(false)}
    var receiptsFailed by remember(homeAccounts,refresh,resumeEpoch,showRecent,homeRetry){mutableStateOf(false)}
    // Device originals do not need an account listing. Publish them before
    // waiting on any credential, cloud catalogue or receipt lookup.
    val recentMedia by produceState<Map<String,List<HomeRegistryEntry>>?>(null,refresh,resumeEpoch,showRecent,homeRetry) {
        value=null
        if(!refresh||!showRecent)return@produceState
        try{
            val result=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                NexusHomeShelves.read{category->
                    registry.searchDevicePage("",0,48,category).distinctBy{it.sha256}
                        .take(if(category=="Images")12 else 16).map{HomeRegistryEntry(it,null)}
                }
            }
            value=result.shelves
            localMediaFailed=result.failed
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){localMediaFailed=true}
    }
    val verifiedMedia by key(homeAccounts){produceState<Map<String,List<HomeRegistryEntry>>?>(null,refresh,resumeEpoch,showRecent,homeRetry){
        value=null
        if(!refresh||!showRecent||homeAccounts==null)return@produceState
        try{
            val result=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                val connected=homeAccounts.map{it.scope}.toSet()
                NexusHomeShelves.read{category->
                    if(connected.isEmpty())emptyList() else registry.searchPage("",0,48,category).asSequence()
                        .filter{it.sourceKind=="cloud-verified"&&it.accountKey in connected}
                        .mapNotNull{item->
                            val location=registry.exactVerifiedCloudLocation(item)?:return@mapNotNull null
                            if(!FgTeraboxClient.scopeActive(activity,location.account))return@mapNotNull null
                            HomeRegistryEntry(item,location.account+":"+location.fsId)
                        }.distinctBy{it.item.sha256}.take(if(category=="Images")12 else 16).toList()
                }
            }
            value=result.shelves
            receiptsFailed=result.failed
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){receiptsFailed=true}
    }}
    var homeLoading by remember(accountRead,refresh,resumeEpoch,showRecent,homeRetry){
        mutableStateOf(refresh&&showRecent&&!accountsUnavailable)
    }
    var unavailableAccounts by remember(accountRead,refresh,resumeEpoch,showRecent,homeRetry){
        mutableIntStateOf(if(accountsUnavailable)1 else 0)
    }
    val cloudHome by key(homeAccounts){produceState(emptyList<FgTeraboxSearchIndex.HomeMedia>(),refresh,resumeEpoch,showRecent,homeRetry){
        if(!refresh||!showRecent||homeAccounts==null){value=emptyList();return@produceState}
        homeLoading=true
        try{
            data class AccountFolders(val client:FgTeraboxClient,val paths:List<String>,val scope:String)
            val failures=mutableSetOf<String>()
            val folders=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                val folderPrefs=activity.getSharedPreferences("nexus_folder_views",Context.MODE_PRIVATE)
                homeAccounts.mapNotNull{account->
                    val remembered=folderPrefs.all.entries.mapNotNull folder@{(key,value)->
                        if(!key.startsWith("folder:")||value !is String)return@folder null
                        val owner=folderPrefs.getString("scope:"+key.removePrefix("folder:"),"")
                        value.takeIf{owner==account.scope}
                    }.distinct().take(8)
                    try{AccountFolders(FgTeraboxClient.forScope(activity,account.scope),remembered,account.scope)}
                    catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){failures+=account.scope;null}
                }
            }
            val cached=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                folders.flatMap{account->
                    runCatching{
                        buildList<FgTeraboxSearchIndex.HomeMedia>{
                            addAll(FgTeraboxSearchIndex.cachedHomeDirectoryMedia(account.client,account.paths))
                            for(kind in listOf("image","video","book","comic","pdf"))
                                addAll(FgTeraboxSearchIndex.cachedHomeMedia(activity,account.client,kind,8))
                        }
                    }.getOrElse{failure->
                        if(failure is CancellationException)throw failure
                        failures+=account.scope;emptyList()
                    }
                }
            }
            suspend fun ordered(items:List<FgTeraboxSearchIndex.HomeMedia>) =
                kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                    val live=items.map{it.scope}.distinct().filterTo(hashSetOf()){
                        FgTeraboxClient.scopeActive(activity,it)
                    }
                    NexusHomeShelves.recent(items,onConflict={failures.add(it)}){item->
                        if(item.scope !in live)return@recent null
                        try{
                            val id=item.objectId.toLong()
                            require(id>0&&item.size>0&&item.modified>0&&!item.name.isNullOrBlank()&&
                                !item.path.isNullOrBlank()&&!item.parent.isNullOrBlank())
                            // Validate provider encoding before a row can reach
                            // composition or take the place of a local tile.
                            item.uri()
                            NexusHomeShelves.MediaRevision(item.scope,item.path,id,item.size,
                                com.openlocal.office.core.FgCloudRevision.canonicalMillis(item.modified),item.checksum)
                        }catch(cancel:CancellationException){throw cancel}
                        catch(_:Exception){failures+=item.scope;null}
                    }
                }
            // A local revocation can race the cache queries. Retain prior
            // metadata only for the exact, still connected failed account.
            val retained=value.filter{it.scope in failures}
            val observed=ArrayList(cached+retained)
            value=ordered(observed)
            unavailableAccounts=failures.size
            for(account in folders){
                val present=value.filter{it.scope==account.scope}.map{homeShelf(it.kind)}.toSet()
                val missing=setOf("image","video","reading")-present
                if(missing.isEmpty())continue
                try{
                    // Home uses retained metadata on ordinary re-entry.
                    // A missing shelf gets a bounded account-specific probe,
                    // not a new account-wide indexing pass on each frame.
                    val available=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                        val now=System.currentTimeMillis()
                        // Cool down each shelf independently. A recovered book
                        // must never suppress recovery of an absent video shelf.
                        val due=missing.filterTo(linkedSetOf()){shelf->
                            NexusHomeShelves.due(now,prefs.getLong("home_probe:"+account.scope+":"+shelf,0L))
                        }
                        if(due.isEmpty())emptyList()
                        else FgTeraboxSearchIndex.homeDirectoryMedia(account.client,account.paths,true,due)
                            .also{
                                val edit=prefs.edit()
                                due.forEach{shelf->
                                    edit.putLong("home_probe:"+account.scope+":"+shelf,now)
                                }
                                edit.apply()
                            }
                    }
                    if(available.isNotEmpty())failures.remove(account.scope)
                    observed.addAll(available)
                    value=ordered(observed)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){
                    failures+=account.scope
                    if(!withContext(Dispatchers.IO){FgTeraboxClient.scopeActive(activity,account.scope)})
                        value=value.filterNot{it.scope==account.scope}
                }
                unavailableAccounts=failures.size
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){value=emptyList();unavailableAccounts++}
        finally{homeLoading=false}
    }}
    val cloudArtwork=cloudHome.filter{it.kind=="image"}.take(6)
    val watchingState=homeHistory(registry,true,continuation,refresh,resumeEpoch,watchingRetry)
    val watching=watchingState.entries
    // Empty and failed reads are ready states too. Do not wait for account
    // probes, recommendations, art decoding or an arbitrary minimum duration.
    val localReady=refresh && (
        reading.isNotEmpty() || watching.isNotEmpty() || cloudHome.isNotEmpty() ||
        recentMedia?.values?.any{it.isNotEmpty()}==true || locations.isNotEmpty() || deviceLocations.isNotEmpty() ||
        creative.isNotEmpty() || nativeWork.count>0 ||
        ((!showRecent||recentMedia!=null||localMediaFailed)&&!readingState.loading&&!watchingState.loading)
    )
    androidx.compose.runtime.LaunchedEffect(localReady){if(localReady)onLocalHomeReady()}
    fun continuedCloud(entries:List<NexusRegistry.Continuation>):Set<String> =
        entries.mapNotNull{entry->
            entry.identity().split(':').takeIf{it.size==4&&entry.uri().authority==FgTeraboxDocumentsProvider.AUTHORITY}
                ?.let{it[0]+":"+it[1]}
        }.toSet()
    val readingCloud=continuedCloud(reading)
    val watchingCloud=continuedCloud(watching)
    val readingUris=reading.map{it.uri().toString()}.toSet()
    val watchingUris=watching.map{it.uri().toString()}.toSet()
    val cloudVideos=cloudHome.filter{it.kind=="video"&&homeCloudLocation(it) !in watchingCloud&&
        it.uri().toString() !in watchingUris}.take(4)
    val cloudBooks=cloudHome.filter{it.kind in setOf("book","comic","pdf")&&homeCloudLocation(it) !in readingCloud&&
        it.uri().toString() !in readingUris}.take(6)
    fun recentRegistry(category:String,continuing:List<NexusRegistry.Continuation>,
                       cloud:List<FgTeraboxSearchIndex.HomeMedia>):List<NexusRegistry.Item>{
        val continuingHashes=continuing.mapNotNull{entry->
            entry.uri().takeIf{it.authority==activity.packageName+".library"&&
                it.pathSegments.firstOrNull()=="original"}?.lastPathSegment
        }.toSet()
        val excludedCloud=cloud.map(::homeCloudLocation).toSet()+continuedCloud(continuing)
        return (recentMedia?.get(category).orEmpty()+verifiedMedia?.get(category).orEmpty()).filter{
            it.item.sha256 !in continuingHashes&&(it.remoteKey==null||it.remoteKey !in excludedCloud)
        }.distinctBy{it.item.sha256}.map{it.item}
    }
    val recentVideos=recentRegistry("Videos",watching,cloudVideos)
    val recentBooks=recentRegistry("Books",reading,cloudBooks)
    val recentArtwork=recentRegistry("Images",emptyList(),cloudArtwork)
    var artworkStrip by rememberSaveable{mutableStateOf<ArrayList<String>?>(null)}
    artworkStrip?.let{strip->
        // Resolve the tapped set from the full bounded observations. A
        // cloud response can displace a local tile after the owner opens it.
        HomeArtworkGallery(strip,cloudHome,recentMedia?.get("Images").orEmpty(),
            verifiedMedia?.get("Images").orEmpty(),
            loading=!refresh||showRecent&&(homeLoading||(recentMedia==null&&!localMediaFailed)||
                (verifiedMedia==null&&!receiptsFailed&&!accountsUnavailable)),
            close={artworkStrip=null})
    }

    if(customization)androidx.compose.material3.AlertDialog(
        onDismissRequest=onCloseCustomization,
        title={Text("Home content")},
        text={Column(Modifier.heightIn(max=480.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())){
            Text("Show first when available",Modifier.semantics{heading()},style=MaterialTheme.typography.labelLarge)
            FlowRow(Modifier.fillMaxWidth(),
                horizontalArrangement=Arrangement.spacedBy(8.dp)){
                firstChoices.forEach{(id,label)->
                    androidx.compose.material3.FilterChip(selected=firstShelf==id,label={Text(label)},onClick={
                        firstShelf=id;prefs.edit().putString("first_shelf",id).apply()
                        if(id in setOf("art","video","books")){
                            showRecent=true;prefs.edit().putBoolean("recent_media",true).apply()
                        }else if(id=="continue"){
                            continuation=true;prefs.edit().putBoolean("continuation",true).apply()
                        }else if(id=="locations"){
                            showLocations=true;prefs.edit().putBoolean("frequent_locations",true).apply()
                        }else if(id=="downloads"){
                            showAcquisition=true;prefs.edit().putBoolean("home_downloads",true).apply()
                        }
                    })
                }
            }
            HomePreference("Downloads and TeraBox saves",showAcquisition){
                showAcquisition=it;prefs.edit().putBoolean("home_downloads",it).apply()
            }
            HomePreference("Continue reading and watching",continuation){
                continuation=it;prefs.edit().putBoolean("continuation",it).apply()
            }
            HomePreference("Recent library media",showRecent){
                showRecent=it;prefs.edit().putBoolean("recent_media",it).apply()
            }
            HomePreference("Continue creating",showCreative){
                showCreative=it;prefs.edit().putBoolean("creative_continuation",it).apply()
            }
            HomePreference("Native work",showNativeWork){
                showNativeWork=it;prefs.edit().putBoolean("native_work",it).apply()
            }
            HomePreference("Pinned and frequently opened folders",showLocations){
                showLocations=it;prefs.edit().putBoolean("frequent_locations",it).apply()
            }
            Text("Shortcuts",Modifier.semantics{heading()},style=MaterialTheme.typography.labelLarge)
            shortcutChoices.forEach{(route,label)->
                val pinned=route in shortcuts
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(value=pinned,role=Role.Checkbox){checked->
                    shortcuts=if(checked)shortcuts+route else shortcuts-route
                    prefs.edit().putStringSet("shortcuts",shortcuts).apply()
                },verticalAlignment=Alignment.CenterVertically){
                    Text(label,Modifier.weight(1f))
                    Checkbox(checked=pinned,onCheckedChange=null)
                }
            }
            HomePreference("Recommendations",showRecommendations){
                showRecommendations=it;prefs.edit().putBoolean("recommendations",it).apply()
            }
        }},confirmButton={TextButton(onClick=onCloseCustomization){Text("Close")}})
    val pinned=shortcutChoices.keys.filter{it in shortcuts}
    val homeList=androidx.compose.foundation.lazy.rememberLazyListState()
    var previousFirst by remember{mutableStateOf(firstShelf)}
    androidx.compose.runtime.LaunchedEffect(firstShelf){
        // Preserve the current item on recreation and normal background updates.
        // Only an explicit change to the lead shelf requests a jump to it.
        if(previousFirst!=firstShelf){
            previousFirst=firstShelf
            homeList.scrollToItem(0)
        }
    }
    // Only the visible shelf order changes. Keep each existing owner,
    // continuation and media locator; never synthesize a lead picture.
    fun NexusHomeRows.recentShelves(){
        if(showRecent){
            val art=homeTiles(recentArtwork,cloudArtwork,6)
            val video=homeTiles(recentVideos,cloudVideos,4)
            val books=homeTiles(recentBooks,cloudBooks,6)
            // A Home shelf contains actual media, not a second gallery with
            // blank cells inserted to complete rows. Preserve stable card slots
            // and all source aspect ratios until the user opens a folder.
            for((label,entries,width) in listOf(
                Triple("Recent artwork",art,132.dp),
                Triple("Recent videos",video,164.dp),
                Triple("Recent books & comics",books,112.dp)
            ).sortedBy{(_,entries,_)->when(firstShelf){
                "video"->if(entries===video)0 else 1
                "books"->if(entries===books)0 else 1
                else->if(entries===art)0 else 1
            }}){
                if(entries.isEmpty())continue
                item(key="home-shelf:"+label){
                    Column{
                        HomeShelfHeader(label,null,{})
                        val strip=androidx.compose.foundation.lazy.rememberLazyListState()
                        val keys=remember(entries){entries.map{it.key}}
                        NexusHomeAnchor(strip,keys,label,refresh,resumeEpoch)
                        LazyRow(state=strip,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            itemsIndexed(entries,key={index,_->keys[index]}){index,(cloud,local)->
                                val open:(Uri,String,String,Int)->Unit={uri,mime,name,position->
                                    if(entries===art){
                                        homeHandoff.cancel()
                                        artworkStrip=arrayListOf(keys[index]).apply{addAll(keys)}
                                    }else onRead(uri,mime,name,position)
                                }
                                if(cloud!=null)HomeCloudMediaTile(cloud,open,width)
                                else if(local!=null)HomeRegistryMediaTile(local,open,width)
                            }
                        }
                    }
                }
            }
        }
    }
    val mediaLead=firstShelf !in setOf("continue","shortcuts","locations","downloads")
    fun NexusHomeRows.locationShelf(){
        if(devicePins?.isFailure==true)item(key="device-locations-unavailable"){
            TextButton(onClick={deviceRevision++}){Text("Device shortcuts unavailable · Retry")}
        }
        if(deviceLocations.isNotEmpty())item(key="device-locations"){
            Column{
                HomeShelfHeader("Pinned on this device","Browse"){onRoute("Library:DeviceFolders")}
                val slider=androidx.compose.foundation.lazy.rememberLazyListState()
                val keys=remember(deviceLocations){deviceLocations.map{it.link.key}}
                NexusHomeAnchor(slider,keys,"device-locations",refresh,resumeEpoch)
                LazyRow(state=slider,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    items(deviceLocations,key={it.link.key}){pin->
                        val link=pin.link
                        val title=remember(link){NexusDeviceRootLabel.literal(link.name)}
                        val hint=pin.source+" · "+link.key.take(8)
                        Surface(Modifier.width(216.dp),color=NexusVisual.panel,shape=RoundedCornerShape(10.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Row(Modifier.weight(1f).heightIn(min=56.dp)
                                    .clickable(role=Role.Button,onClickLabel="Open device folder"){onOpenDeviceFolder(link)}
                                    .padding(start=10.dp,top=8.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically){
                                    NexusMediaGlyph("folder",NexusVisual.accent,Modifier.size(24.dp))
                                    Column(Modifier.weight(1f).padding(start=8.dp)){
                                        Text(title,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                                        Text(hint,fontSize=11.sp,color=NexusVisual.muted,maxLines=2,overflow=TextOverflow.Ellipsis)
                                    }
                                }
                                Box{
                                    var menu by remember{mutableStateOf(false)}
                                    var busy by remember{mutableStateOf(false)}
                                    NexusFloatingAction("More","Device folder options for "+title){menu=true}
                                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                                        DropdownMenuItem(text={Text("Unpin from Home")},enabled=!busy,onClick={
                                            menu=false;busy=true
                                            tasks.launch{
                                                try{
                                                    withContext(Dispatchers.IO){NexusDeviceHomePins.remove(activity,link.key)}
                                                    deviceRevision++
                                                }catch(cancel:CancellationException){throw cancel}
                                                catch(_:Exception){status="Could not unpin this device folder."}
                                                finally{busy=false}
                                            }
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if(locations.isEmpty())return
        item(key="locations"){
            Column{
                val title=when{
                    locations.all{it.pinned}->"Pinned folders"
                    locations.any{it.pinned}->"Pinned and frequent"
                    else->"Frequently opened"
                }
                HomeShelfHeader(title,"Browse"){onRoute("Folders")}
                val slider=androidx.compose.foundation.lazy.rememberLazyListState()
                val keys=locationView.keys
                NexusHomeAnchor(slider,keys,"locations",refresh,resumeEpoch)
                LazyRow(state=slider,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    itemsIndexed(locations,key={index,_->keys[index]}){_,entry->
                        val target=entry.target
                        val leaf=target.path.substringAfterLast('/')
                        Surface(Modifier.width(202.dp),color=NexusVisual.panel,shape=RoundedCornerShape(10.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Row(Modifier.weight(1f).heightIn(min=56.dp).clickable(onClickLabel="Open folder"){
                                    if(runCatching{FgTeraboxClient.scopeActive(activity,target.scope)}.getOrDefault(false))onOpenFolder(target)
                                    else{locationRevision++;status="Folder connection unavailable."}
                                }.padding(start=10.dp,top=8.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically){
                                    NexusMediaGlyph("folder",if(entry.pinned)NexusVisual.accent else NexusVisual.silver,Modifier.size(24.dp))
                                    Column(Modifier.weight(1f).padding(start=8.dp)){
                                        Text(leaf,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                                        val hint=remember(target,locationView){
                                            NexusFolderVisits.hint(target,locations,locationView.labels)
                                        }
                                        val line=listOfNotNull("Pinned".takeIf{entry.pinned},hint.takeIf{it.isNotBlank()})
                                            .joinToString(" · ")
                                        if(line.isNotEmpty())Text(line,fontSize=11.sp,color=NexusVisual.muted,maxLines=2,overflow=TextOverflow.Ellipsis)
                                    }
                                }
                                Box{
                                    var menu by remember{mutableStateOf(false)}
                                    NexusFloatingAction("More","Folder options for "+leaf){menu=true}
                                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                                        HomeFolderPinAction(target,entry.pinned){menu=false;locationRevision++}
                                        if(!entry.pinned)DropdownMenuItem(text={Text("Clear visits to this folder")},onClick={
                                            menu=false;NexusFolderVisits.forgetVisits(activity,target);locationRevision++
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    fun NexusHomeRows.ownerLinks(){
        // Keep Home usable even when every optional shelf is switched off.
        // These are scrolling owner actions, never another floating destination.
        item(key="owner-shortcuts"){
            @Composable fun PinnedLinks(mod:Modifier){
                LazyRow(mod,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    items(pinned,key={it}){route->
                        TextButton(onClick={
                            if(route=="SavingHistory")savingHistory(false) else onRoute(route)
                        }){Text(shortcutChoices.getValue(route))}
                    }
                }
            }
            // A visible account action, independent of the auto-hiding overflow.
            val access=homeAccounts
            @Composable fun AccountAction(){
                if(access!=null&&access.isNotEmpty())BrowseReconnectAction(access){_,verified->onBrowseAccount(verified.scope)}
                else if(accountsUnavailable)TextButton(onClick={accountRetry++}){Text("Retry account list")}
                else if(refresh&&directory!=null)TextButton(onClick={onRoute("CloudConnect")}){
                    Text(if(directory.uploadChoice()==NexusCloudAccess.UploadChoice.CONNECT_FIRST)
                        "Connect TeraBox" else "Review TeraBox access")
                }
            }
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()){
                val wide=maxWidth>=320.dp*androidx.compose.ui.platform.LocalDensity.current.fontScale
                Column(Modifier.fillMaxWidth()){
                    if(wide)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                        verticalAlignment=Alignment.CenterVertically){
                        AccountAction()
                        TextButton(onClick=onCustomize){Text("Customize Home",fontSize=13.sp)}
                    }else{
                        TextButton(onClick=onCustomize){Text("Customize Home")}
                        AccountAction()
                    }
                    if(pinned.isNotEmpty())PinnedLinks(Modifier.fillMaxWidth())
                }
            }
        }
    }
    fun NexusHomeRows.transfers(){
        if(!refresh||!showAcquisition)return
        val snapshot=downloadActivity
        val unavailable=downloadActivityUnavailable
        if(unavailable||snapshot?.unavailable?.isNotEmpty()==true)item(key="download-unavailable"){
            TextButton(onClick={onRoute("Transfers")}){Text(if(unavailable)"Download status unavailable · open queue"
                else "Some download sources unavailable · check counts")}
        }
        if(!unavailable&&snapshot!=null){
            val statuses=homeDownloadStatuses(snapshot)
            if(statuses.isNotEmpty())item(key="download-activity"){
                Column{
                    HomeShelfHeader("Downloads","Open board"){onRoute("Transfers")}
                    val time=android.text.format.DateFormat.getTimeFormat(activity).format(java.util.Date(snapshot.at))
                    Text("Retained records · "+time+" · choose a status to see recent jobs",fontSize=12.sp,color=NexusVisual.muted)
                    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        statuses.forEach{status->
                            TextButton(onClick={
                                if(activity is NexusPremiumHomeActivity)activity.openDownloadStatus(status.view)
                                else onRoute("Transfers")
                            }){
                                Text(status.label+" · "+status.count,
                                    color=if(status.view=="Failed")NexusVisual.error else NexusVisual.silver)
                            }
                        }
                    }
                }
            }
        }
        if(showAcquisition&&publicationFailed)item(key="uploads-unavailable"){
            TextButton(onClick={savingHistory(false)}){Text("Upload status unavailable · open saving history")}
        }
        publicationWork?.takeIf{showAcquisition&&it.total>0L}?.let{work->
            item(key="home-saving"){
                Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="Review unfinished uploads"){
                    savingHistory(true)
                }.heightIn(min=56.dp).padding(horizontal=12.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    NexusActionMark("Cloud",NexusVisual.accent,24)
                    Column(Modifier.weight(1f).padding(horizontal=12.dp)){
                        Text("TeraBox uploads",fontWeight=FontWeight.Medium)
                        Text(listOfNotNull(
                            "${work.waiting} pending".takeIf{work.waiting>0L},
                            "${work.checks} awaiting checks".takeIf{work.checks>0L},
                            "${work.paused} paused".takeIf{work.paused>0L},
                            "${work.problems} with issues".takeIf{work.problems>0L}
                        ).joinToString(" · "),fontSize=12.sp,color=NexusVisual.muted)
                    }
                    Text("Review",color=NexusVisual.silver,fontSize=12.sp)
                }
            }
        }
    }
    NexusHomeViewport(homeList,modifier,firstShelf,refresh,resumeEpoch){
        if(status.isNotBlank())item(key="home-action-status"){
            Text(status,color=NexusVisual.muted,fontSize=12.sp)
        }
        if(firstShelf=="shortcuts")ownerLinks()
        if(firstShelf=="locations")locationShelf()
        if(firstShelf=="downloads")transfers()
        if(mediaLead)recentShelves()
        // Pending, unavailable and no eligible progress are distinct states.
        // A missing Continue shelf is otherwise indistinguishable from a
        // personalization reset, especially after returning from a viewer.
        if(continuation&&refresh&&reading.isEmpty()&&watching.isEmpty()&&
            !readingState.failed&&!watchingState.failed)item(key="history-state"){
            val checking=readingState.loading||watchingState.loading
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(if(checking)"Checking reading and playback progress…"
                    else "Continue · No unfinished items in available sources",
                    Modifier.weight(1f).padding(6.dp),color=NexusVisual.muted,fontSize=12.sp)
                if(!checking)TextButton(onClick={readingRetry++;watchingRetry++}){Text("Refresh")}
            }
        }
        if(continuation&&(readingState.failed||watchingState.failed))item(key="history-unavailable"){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(when{
                    readingState.failed&&watchingState.failed&&(reading.isNotEmpty()||watching.isNotEmpty())->
                        "Showing local history only. Some sources couldn’t be checked."
                    readingState.failed&&watchingState.failed->"Reading and playback history unavailable"
                    readingState.failed&&reading.isNotEmpty()->"Showing local reading history only."
                    watchingState.failed&&watching.isNotEmpty()->"Showing local playback history only."
                    readingState.failed->"Reading history unavailable"
                    else->"Playback history unavailable"
                },Modifier.weight(1f),color=NexusVisual.muted,fontSize=12.sp)
                TextButton(onClick={
                    if(readingState.failed)readingRetry++
                    if(watchingState.failed)watchingRetry++
                }){Text("Retry")}
            }
        }
        if(reading.isNotEmpty()||watching.isNotEmpty()){
            item(key="continuing"){
                Column{
                    val mixed=reading.isNotEmpty()&&watching.isNotEmpty()
                    // A missing, loading or failed half must never hide the other.
                    val visibleFilter=if(mixed)historyFilter else HomeHistoryFilter.All
                    val heading=when{
                        mixed||readingState.loading||watchingState.loading->"Continue"
                        reading.isNotEmpty()->"Continue reading"
                        else->"Continue watching"
                    }
                    HomeShelfHeader(heading,"Collections"){onRoute("Collections")}
                    if(readingState.loading||watchingState.loading)
                        Text("Checking other sources…",Modifier.padding(horizontal=6.dp),
                            color=NexusVisual.muted,fontSize=12.sp)
                    if(mixed)HomeHistoryChoices(visibleFilter){historyFilter=it}
                    if(opening){
                        Text("Checking original…",color=NexusVisual.silver,fontSize=12.sp)
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=6.dp).height(2.dp))
                    }else if(resumeFailure.isNotEmpty()){
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Text(resumeFailure,Modifier.weight(1f),color=NexusVisual.text,fontSize=13.sp)
                            TextButton(onClick={resumeFailure="";readingRetry++;watchingRetry++}){Text("Refresh history")}
                        }
                    }
                    val entries=(reading.map{it to false}+watching.map{it to true})
                        .filter{(_,video)->visibleFilter.includes(video)}
                        .sortedByDescending{it.first.updatedAt()}
                    val strip=key(visibleFilter){androidx.compose.foundation.lazy.rememberLazyListState()}
                    val keys=remember(entries){entries.map{(entry,video)->
                        NexusCorpusProtocol.digest(org.json.JSONArray(listOf(video,entry.uri().toString(),entry.identity())).toString())
                    }}
                    NexusHomeAnchor(strip,keys,"continue:"+visibleFilter.name,refresh,resumeEpoch)
                    LazyRow(state=strip,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        itemsIndexed(entries,key={index,_->keys[index]}){_,(entry,video)->
                            ContinuationPreview(entry,video,!opening){
                                if(!opening){
                                    val ticket=homeHandoff.begin()
                                    opening=true;resumeFailure=""
                                    tasks.launch{
                                        try{
                                            val original=NexusFileOpen.PlaybackItem(entry.uri(),entry.mime(),entry.name(),entry.identity())
                                            val savedQueue=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                                                val verified=homePlaybackBinding(activity,entry)
                                                if(video)NexusPlaybackQueueStore.resume(activity,original,verified) else null
                                            }
                                            if(!canOpen(ticket))return@launch
                                            if(video){
                                                // Keep the verified Home anchor. The queue store must
                                                // match this exact location and access mode, not a hash alias.
                                                val queue=savedQueue?.snapshot()
                                                if(savedQueue?.previousQueueUnavailable()==true)
                                                    android.widget.Toast.makeText(activity,
                                                        "Playing this original. Its earlier queue is unavailable.",
                                                        android.widget.Toast.LENGTH_SHORT).show()
                                                val entries=queue?.items()?.toMutableList()
                                                val index=queue?.index()?:0
                                                entries?.set(index,original)
                                                val opened=awaitPlaybackDispatch{finished->
                                                    NexusFileOpen.openPlaybackQueue(activity,entries?:listOf(original),
                                                        index,entry.position(),queue?.continuation(),{canOpen(ticket)},finished)
                                                }
                                                if(!opened&&canOpen(ticket))
                                                    resumeFailure="Could not open this playlist. Check available storage and try again."
                                            }else NexusFileOpen.resumeReading(activity,entry)
                                        }catch(e:CancellationException){throw e}
                                        catch(_:Exception){if(canOpen(ticket))
                                            resumeFailure="This original changed or is unavailable. Check access and refresh."}
                                        finally{opening=false}
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if(!mediaLead)recentShelves()
        if(firstShelf!="shortcuts")ownerLinks()
        if(creative.isNotEmpty())item(key="creative-continuation"){
            Column{
                HomeShelfHeader("Continue creating",null,{})
                LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    items(creative,key={it.uri.toString()+":"+it.specialist+":"+it.mode+":"+it.project}){entry->
                        Surface(Modifier.width(180.dp).clickable(enabled=!opening){
                            val ticket=homeHandoff.begin()
                            opening=true;status=""
                            tasks.launch{
                                try{
                                    val approved=withContext(Dispatchers.IO){
                                        NexusAstraRecents.approveRecentOpen(activity,entry)
                                    }
                                    if(canOpen(ticket)){
                                        approved()
                                        onRoute("Astra:"+entry.specialist)
                                    }
                                }catch(cancel:CancellationException){throw cancel}
                                catch(_:Exception){if(canOpen(ticket))status="This saved workspace changed or lost access. Open its original from Astra."}
                                finally{opening=false}
                            }
                        },color=NexusVisual.panel,shape=RoundedCornerShape(10.dp)){
                            Column(Modifier.padding(10.dp)){
                                Text(entry.namespace,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                                Text(entry.specialist,fontSize=11.sp,color=NexusVisual.muted)
                            }
                        }
                    }
                }
            }
        }
        if(firstShelf!="locations")locationShelf()
        if(showCreative&&refresh)item(key="retained-creation"){
            NexusRetainedWorkShelf(NexusResultIndex.Filter(),"Recent creations",hideEmpty=true,epoch=resumeEpoch)
        }
        if(showNativeWork&&refresh&&nativeWorkUnavailable)item(key="native-work-unavailable"){
            TextButton(onClick={openNativeWork()}){
                Text("Native work status unavailable — open retained jobs")
            }
        }
        val operations=nativeWork
        if(showNativeWork&&refresh&&operations.count>0)item(key="native-work"){
            Column{
                HomeShelfHeader("Native work · "+operations.count,"All jobs"){openNativeWork()}
                operations.entries.forEach{job->
                    key(job.id){
                        Column(Modifier.fillMaxWidth().heightIn(min=52.dp)
                            .clickable(role=Role.Button,onClickLabel="Inspect operation"){openNativeWork(job.id)}
                            .padding(horizontal=8.dp,vertical=6.dp)){
                            Text(job.title,fontSize=14.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(job.detail,fontSize=12.sp,color=NexusVisual.muted)
                        }
                    }
                }
            }
        }
        if(firstShelf!="downloads")transfers()
        if(assemblyUnavailable)item(key="assembly-unavailable"){
            TextButton(onClick={onRoute("EpisodeAssembly")}){Text("Episode assembly status unavailable — open queue")}
        }
        assembly?.let{work->
            item(key="assembly-activity"){
                Surface(Modifier.fillMaxWidth().clickable{onRoute("EpisodeAssembly")},color=NexusVisual.panel,
                    shape=RoundedCornerShape(10.dp)){
                    Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text("Episode assembly",fontWeight=FontWeight.Medium)
                            val progress=work.progress
                            val description=when(work.state){
                                androidx.work.WorkInfo.State.RUNNING->assemblyStageLabel(progress.getString("stage"),
                                    progress.getInt("episode",0),progress.getInt("total",0))
                                androidx.work.WorkInfo.State.FAILED->work.outputData.getString("problem")?:"Assembly needs attention"
                                else->"Assembly queued"
                            }
                            Text(description,color=NexusVisual.muted,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                        Text("Open",color=NexusVisual.silver,fontSize=12.sp)
                    }
                }
            }
        }
        if(showRecent&&(homeLoading||(recentMedia==null&&!localMediaFailed)))item(key="loading-library"){
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        }
        if(showRecommendations&&(recommendations.isNotEmpty()||recommendationsFailed||
            preference.message.isNotEmpty()||admission.at(NexusOriginalAdmission.Surface.Home)!=null))item(key="recommendations"){
            Column{
                HomeShelfHeader("Suggestions","More"){onRoute("Suggestions")}
                NexusOriginalNotice(activity,admission,NexusOriginalAdmission.Surface.Home)
                NexusSuggestionNotice(activity,preference)
                if(recommendationsFailed)Row(verticalAlignment=Alignment.CenterVertically){
                    Text("Couldn’t read saved suggestions.",modifier=Modifier.weight(1f))
                    TextButton(onClick={suggestionEpoch++}){Text("Retry")}
                }
                LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    items(recommendations,key={it.url}){pick->
                        val entry=pick.suggestionEntry()
                        Box(Modifier.width(154.dp)){
                            NexusSearchTile(entry,onDismissRecommendation={
                                preference.choose(activity,pick.url,pick.title,false)
                            },onPreferRecommendation={
                                preference.choose(activity,pick.url,pick.title,true)
                            }){
                                admission.submit(tasks,activity,NexusOriginalAdmission.Surface.Home,entry,onLibraryRefresh)
                            }
                        }
                    }
                }
            }
        }
        if(refresh&&showRecent&&!homeLoading&&recentMedia!=null&&verifiedMedia!=null&&
            !localMediaFailed&&!receiptsFailed&&unavailableAccounts==0&&cloudHome.isEmpty()&&
            recentArtwork.isEmpty()&&recentVideos.isEmpty()&&recentBooks.isEmpty()&&
            reading.isEmpty()&&watching.isEmpty()&&!readingState.loading&&!watchingState.loading){
            item(key="home-media-empty"){
                Column(Modifier.fillMaxWidth().padding(horizontal=6.dp)){
                    Text("No recent media to show",style=MaterialTheme.typography.titleSmall)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())){
                        TextButton(onClick={onRoute("Library:DeviceFolders")}){Text("Browse device files")}
                        if(!homeAccounts.isNullOrEmpty())
                            TextButton(onClick={onRoute("Folders")}){Text("TeraBox folders")}
                        TextButton(onClick=::refreshShelves){Text("Refresh")}
                    }
                }
            }
        }
        if(showRecent&&(unavailableAccounts>0||localMediaFailed||receiptsFailed))item(key="home-unavailable"){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(when{
                    !localMediaFailed->"Some TeraBox media could not be loaded."
                    unavailableAccounts==0&&!receiptsFailed->"Some device media could not be loaded."
                    else->"Some library media could not be loaded."
                },color=NexusVisual.muted,
                    fontSize=12.sp,modifier=Modifier.weight(1f).padding(6.dp))
                TextButton(onClick=::refreshShelves){Text("Retry")}
            }
        }
    }
}

private enum class HomeHistoryFilter(val label:String){
    All("All"),Reading("Reading"),Watching("Watching");
    fun includes(video:Boolean)=when(this){All->true;Reading->!video;Watching->video}
}

@Composable
private fun HomeHistoryChoices(current:HomeHistoryFilter,onSelect:(HomeHistoryFilter)->Unit){
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()
        .padding(bottom=6.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        HomeHistoryFilter.values().forEach{choice->
            val selected=current==choice
            val ink=if(selected)NexusVisual.canvas else NexusVisual.silver
            Row(Modifier.heightIn(min=48.dp).clip(RoundedCornerShape(14.dp))
                .background(if(selected)NexusVisual.silver else NexusVisual.panel)
                .selectable(selected=selected,role=Role.RadioButton,onClick={onSelect(choice)})
                .padding(horizontal=14.dp,vertical=8.dp),
                horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically){
                if(choice!=HomeHistoryFilter.All)
                    NexusMediaGlyph(if(choice==HomeHistoryFilter.Watching)"video" else "book",ink,Modifier.size(16.dp))
                Text(choice.label,color=ink,fontSize=13.sp,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun HomePreference(label:String,checked:Boolean,change:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
        .toggleable(value=checked,role=Role.Switch,onValueChange=change),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Text(label,Modifier.weight(1f))
        androidx.compose.material3.Switch(checked=checked,onCheckedChange=null)
    }
}

@Composable
private fun HomeShelfHeader(title:String,action:String?,onAction:()->Unit){
    Row(Modifier.fillMaxWidth().padding(horizontal=2.dp),verticalAlignment=Alignment.CenterVertically){
        Text(title,Modifier.weight(1f).semantics{heading()},color=NexusVisual.text,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
        if(action!=null)TextButton(onClick=onAction){Text(action,fontSize=13.sp)}
    }
}

private fun homeMediaKey(entry:FgTeraboxSearchIndex.HomeMedia):String=
    NexusOriginalStore.sourceKey(com.openlocal.office.core.FgDerivedPreviewCache.identity(
        "home-item-v2",entry.scope,entry.path,entry.name,entry.kind,entry.objectId,
        entry.size.toString(),entry.modified.toString(),entry.checksum.orEmpty()))

private data class HomeTile(val cloud:FgTeraboxSearchIndex.HomeMedia?=null,val local:NexusRegistry.Item?=null){
    val key by lazy(LazyThreadSafetyMode.NONE){
        cloud?.let(::homeMediaKey)?:checkNotNull(local).registeredSelectionKey()
    }
}

private fun homeTiles(local:List<NexusRegistry.Item>,cloud:List<FgTeraboxSearchIndex.HomeMedia>,
                      count:Int)=NexusHomeShelves.mix(local.take(count).map{HomeTile(local=it)},
    cloud.take(count).map{HomeTile(cloud=it)},count)

/** The first key identifies the tap. The remainder is exactly the visible
 * sequence at that instant, not credentials, paths or a second gallery
 * index. The same native viewer rechecks the selected source on open. */
@Composable
private fun HomeArtworkGallery(strip:List<String>,cloud:List<FgTeraboxSearchIndex.HomeMedia>,
                               device:List<HomeRegistryEntry>,verified:List<HomeRegistryEntry>,
                               loading:Boolean,close:()->Unit){
    val context=LocalContext.current.applicationContext
    val images=remember(strip,cloud,device,verified,context){
        val available=cloud.filter{it.kind=="image"}.map{HomeTile(cloud=it)}+
            (device+verified).filter{it.item.mime.startsWith("image/")}.map{HomeTile(local=it.item)}
        NexusHomeShelves.resolve(strip.drop(1),available){it.key}.map{entry->
            val source=entry.cloud
            if(source!=null)NexusGalleryItem(entry.key,source.uri(),FgTeraboxClient.mime(source.path),source.name,entry.key)
            else{
                val original=checkNotNull(entry.local)
                NexusGalleryItem(entry.key,NexusLibraryProvider.uriForItem(context,original),
                    original.mime,original.displayName,entry.key)
            }
        }
    }
    var current by rememberSaveable(strip){mutableStateOf(strip.first())}
    // A returning account can reinsert an earlier member after a local
    // member was restored. Re-anchor before decoding another ordinal.
    key(images.map{it.key}){
        val anchor=remember{current}
        NexusGalleryDialog(images,anchor,hasMore=false,loading=loading&&images.size<strip.size-1,failed=false,
            onMore={},onRetry={},onClose=close,onCurrent={current=it},preview={item->
                remember(item.key){NexusMediaPreviews.cachedSelection(context,item.uri)}
            })
    }
}

internal data class HomePreview(val image:Bitmap?,val loading:Boolean,val failed:Boolean,val retry:()->Unit)

/** A failed card owns its retry. Recomposition or retrying a neighbour must
 * not restart a successful observer or clear its warm source-bound preview. */
@Composable
internal fun homePreview(revision:String,warm:Bitmap?,load:suspend ((Bitmap)->Unit,()->Unit)->Unit):HomePreview{
    var attempt by remember(revision){mutableIntStateOf(0)}
    var image by remember(revision){mutableStateOf(warm)}
    var loading by remember(revision){mutableStateOf(warm==null)}
    var failed by remember(revision){mutableStateOf(false)}
    androidx.compose.runtime.LaunchedEffect(revision,attempt){
        failed=false
        try{
            val completed=kotlinx.coroutines.withTimeoutOrNull(60_000L){
                load({pixels->image=pixels;loading=false;failed=false},{if(image==null)failed=true})
                true
            }
            if(completed==null&&image==null)failed=true
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:com.openlocal.office.core.FgRounderOriginalPreviews.NoPoster){/* No usable poster. */}
        catch(_:Exception){failed=image==null}
        catch(_:OutOfMemoryError){failed=image==null}
        finally{loading=false}
    }
    return HomePreview(image,loading,failed&&!loading){
        if(image==null&&!loading){loading=true;attempt++}
    }
}

/** Render attributable, existing cloud media. Full source identity is used by
 * the shared preview pipeline, and a missing preview is never called loaded. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeCloudMediaTile(entry:FgTeraboxSearchIndex.HomeMedia,onRead:(Uri,String,String,Int)->Unit,
                              width:androidx.compose.ui.unit.Dp){
    val context=LocalContext.current
    val identity=remember(entry){homeMediaKey(entry)}
    val uri=remember(identity){entry.uri()}
    val mime=remember(entry.kind,entry.path){
        when(entry.kind){
            "comic"->if(entry.path.endsWith(".cbr",true))"application/vnd.comicbook-rar" else "application/vnd.comicbook+zip"
            "book"->"application/epub+zip"
            "pdf"->"application/pdf"
            else->FgTeraboxClient.mime(entry.path)
        }
    }
    val restored=NexusPreviewRestoration.version(uri)
    val warm=remember(identity,restored){
        NexusMediaPreviews.cachedCloud(context,entry.scope,entry.path,entry.size,entry.modified,
            entry.objectId,entry.kind in setOf("book","comic","pdf"))
    }
    val state=homePreview(identity+":$restored",warm){publish,onFailure->
        if(entry.kind in setOf("book","comic","pdf")){
            if(warm==null)publish(kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                NexusBookCovers.load(context,uri,entry.name,entry.size,entry.modified,entry.objectId)
            })
        }else NexusMediaPreviews.observePreview(context,uri,identity,entry.size,entry.modified,
            entry.parent,entry.page,entry.objectId,warm,true,onFailure,publish)
    }
    val preview=state.image
    val image=entry.kind=="image"
    val video=entry.kind=="video"
    val cardWidth=when {
        image->homeMediaWidth(preview,width,132f,identity)
        video->homeMediaWidth(preview,width,112f,identity)
        else->width
    }
    val frame=when {
        image->Modifier.fillMaxWidth().height(132.dp)
        video->Modifier.fillMaxWidth().height(112.dp)
        else->Modifier.fillMaxWidth().aspectRatio(.70f)
    }
    Column(Modifier.width(cardWidth).clip(RoundedCornerShape(8.dp)).combinedClickable(
        role=Role.Button,onClickLabel="Open original",onLongClickLabel="File details",
        onClick={onRead(uri,mime,entry.name,-1)},
        onLongClick={NexusFileDetails.show(context as Activity,uri,mime,entry.name)})){
        HomeMediaFrame(preview,entry.name,entry.kind,state.loading,frame,state.retry,state.failed)
        if(entry.kind!="image")HomeMediaTitle(entry.name)
    }
}

/** Home and registered grids retry the same authorized location and cache
 * revision. The attempt belongs to this composition, never the whole list. */
@Composable
internal fun registeredPreview(entry:NexusRegistry.Item):HomePreview{
    val context=LocalContext.current.applicationContext
    val uri=remember(entry.locationId,entry.sha256){NexusLibraryProvider.uriForItem(context,entry)}
    val revision=NexusPreviewRestoration.version(uri)
    return homePreview(NexusContentThumbnail.identity(entry)+":restore:"+revision,null){publish,_->
        kotlinx.coroutines.runInterruptible(Dispatchers.IO){NexusContentThumbnail.loadChecked(context,entry)}?.let(publish)
    }
}

/** Verified registry media remains available even before a recursive
 * cloud index supplies an item of that type. No artificial cover is generated. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeRegistryMediaTile(entry:NexusRegistry.Item,onRead:(Uri,String,String,Int)->Unit,
                                  width:androidx.compose.ui.unit.Dp){
    val context=LocalContext.current
    val state=registeredPreview(entry)
    val preview=state.image
    val image=entry.mime.startsWith("image/")
    val video=entry.mime.startsWith("video/")
    val cardWidth=when {
        image->homeMediaWidth(preview,width,132f,entry.sha256)
        video->homeMediaWidth(preview,width,112f,entry.sha256)
        else->width
    }
    val frame=when {
        image->Modifier.fillMaxWidth().height(132.dp)
        video->Modifier.fillMaxWidth().height(112.dp)
        else->Modifier.fillMaxWidth().aspectRatio(.70f)
    }
    Column(Modifier.width(cardWidth).clip(RoundedCornerShape(8.dp)).combinedClickable(
        role=Role.Button,onClickLabel="Open original",onLongClickLabel="File details",
        onClick={onRead(NexusLibraryProvider.uriForItem(context,entry),entry.mime,entry.displayName,-1)},
        onLongClick={NexusFileDetails.show(context as Activity,NexusLibraryProvider.uriForItem(context,entry),entry.mime,entry.displayName)})){
        val kind=when{
            video->"video";image->"image";entry.mime=="application/pdf"->"pdf"
            entry.mime.contains("comic",true)->"comic";else->"book"
        }
        HomeMediaFrame(preview,entry.displayName,kind,state.loading,frame,state.retry,state.failed)
        if(!image)HomeMediaTitle(entry.displayName)
    }
}

/** Image and video shelves keep a common row height and respect media proportions.
 * Once the first preview has arrived, a later sharper decode must not resize
 * the card or shift its neighbours. Extremely wide images remain fitted. */
@Composable
private fun homeMediaWidth(preview:Bitmap?,fallback:androidx.compose.ui.unit.Dp,height:Float,revision:String):androidx.compose.ui.unit.Dp{
    var measured by remember(revision){mutableStateOf<Float?>(null)}
    androidx.compose.runtime.LaunchedEffect(preview,revision){
        if(measured==null&&preview!=null&&preview.width>0&&preview.height>0)
            measured=preview.width.toFloat()/preview.height
    }
    val ratio=measured?:preview?.takeIf{it.width>0&&it.height>0}?.let{it.width.toFloat()/it.height}
    return ratio?.let{(height*it).coerceIn(44f,300f).dp}?:fallback
}

@Composable
private fun HomeMediaTitle(name:String,continuation:Boolean=false){
    val frame=if(continuation)Modifier.fillMaxWidth() else Modifier.fillMaxWidth().heightIn(min=42.dp)
    Text(remember(name){NexusMediaCaption.title(name)},
        frame.padding(horizontal=5.dp,vertical=4.dp),
        color=NexusVisual.text,fontSize=12.sp,minLines=2,
        maxLines=2,overflow=TextOverflow.Ellipsis)
}

/** A stable media slot is reserved before the preview resolves. Missing
 * pixels are never silently counted as a loaded image. Original viewers
 * retain their own aspect-ratio/zoom policy; Home thumbnails fit their frames. */
@Composable
private fun HomeMediaFrame(preview:Bitmap?,name:String,kind:String,loading:Boolean,modifier:Modifier,retry:()->Unit,failed:Boolean=false){
    Box(modifier.background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
        if(preview!=null){
            Image(preview.asImageBitmap(),name,Modifier.fillMaxSize(),
                contentScale=ContentScale.Fit)
            if(kind=="video")Text("▶",color=androidx.compose.ui.graphics.Color.White,fontSize=24.sp)
        }else{
            Column(Modifier.fillMaxWidth().padding(6.dp),horizontalAlignment=Alignment.CenterHorizontally,
                verticalArrangement=Arrangement.spacedBy(3.dp)){
                if(loading)NexusMediaGlyph(kind,NexusVisual.muted,Modifier.size(24.dp))
                if(kind=="image")Text(name.substringBeforeLast('.',name),color=NexusVisual.text,fontSize=12.sp,
                    maxLines=2,overflow=TextOverflow.Ellipsis,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                if(loading)LinearProgressIndicator(Modifier.width(38.dp).height(2.dp))
                else{
                    Text(if(failed)"Preview failed" else when(kind){
                        "pdf"->"PDF preview unavailable"
                        "comic","book"->"Cover unavailable"
                        else->"Preview unavailable"
                    },color=NexusVisual.muted,fontSize=10.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                    TextButton(onClick=retry){Text("Retry")}
                }
            }
        }
    }
}

/** Actual existing media covers, never a downloaded library duplicate. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinuationPreview(entry:NexusRegistry.Continuation,video:Boolean,enabled:Boolean,onOpen:()->Unit){
    val context=LocalContext.current
    val activity=context as Activity
    val uri=entry.uri()
    val cloudFile=remember(entry.identity(),uri){
        if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
            runCatching{FgTeraboxDocumentsProvider.scopedFile(uri)}.getOrNull() else null
    }
    val revision=remember(entry.identity(),cloudFile){
        entry.identity().split(':').takeIf{it.size==4&&it[0]==cloudFile?.scope}
    }
    val modified=revision?.get(3)?.toLongOrNull()?:0L
    val objectId=revision?.get(1).orEmpty()
    val warm=remember(entry.identity(),uri){
        cloudFile?.let{NexusMediaPreviews.cachedCloud(context,it.scope,it.path,it.size,modified,objectId,!video)}
    }
    val state=homePreview(entry.identity()+":"+uri,warm){publish,onFailure->
        if(cloudFile!=null&&video){
            NexusMediaPreviews.observePreview(context,uri,entry.identity(),cloudFile.size,modified,
                cloudFile.path.substringBeforeLast('/').ifEmpty{"/"},-1,objectId,warm,true,onFailure,publish)
        }else if(warm==null){
            kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                if(cloudFile!=null)NexusBookCovers.load(context,uri,entry.name(),cloudFile.size,modified,objectId)
                else if(uri.authority==context.packageName+".library"){
                    NexusContentThumbnail.loadChecked(context,NexusLibraryProvider.selectedOriginal(context,uri),
                        retainedPin=NexusLibraryProvider.retainedPin(context,uri))
                }else{
                    val actual=NexusDeviceRevision.read(context,uri)
                    if(actual==null||actual.identity()!=entry.identity())null
                    else if(video)com.openlocal.office.core.FgRounderVideoPreviews.local(context,uri,actual.size(),actual.modified()).use{
                        BitmapFactory.decodeStream(it)
                    } else NexusBookCovers.load(context,uri,entry.name(),actual.size(),actual.modified(),"")
                }
            }?.let(publish)
        }
    }
    val preview=state.image
    val cardWidth=if(video)homeMediaWidth(preview,172.dp,132f,entry.identity()) else 100.dp
    Column(Modifier.width(cardWidth).clip(RoundedCornerShape(6.dp))
        .combinedClickable(enabled=enabled,role=Role.Button,
            onClickLabel=if(video)"Continue watching" else "Continue reading",onLongClickLabel="File details",
            onClick=onOpen,onLongClick={
            NexusFileDetails.show(activity,entry.uri(),entry.mime(),entry.name())
        })){
        val mediaKind=if(video)"video" else if(entry.mime()=="application/pdf")"pdf" else "book"
        HomeMediaFrame(preview,entry.name(),mediaKind,state.loading,
            Modifier.fillMaxWidth().height(132.dp),state.retry,state.failed)
        HomeMediaTitle(entry.name(),continuation=true)
        NexusMediaCaption.resumePosition(video,entry.position(),entry.total())?.let{marker->
            Text(marker,Modifier.padding(start=5.dp,end=5.dp,bottom=5.dp),color=NexusVisual.silver,
                fontSize=12.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        val progress=(entry.position().toDouble()/entry.total().coerceAtLeast(1L)).coerceIn(0.0,1.0).toFloat()
        if(entry.total()>0)LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth().height(2.dp),
            color=NexusVisual.silver,trackColor=NexusVisual.panel)
    }
}

internal fun checkPlaybackSource(context: Context, entry: NexusRegistry.Continuation) =
    homePlaybackBinding(context,entry)

private fun homePlaybackBinding(context: Context, entry: NexusRegistry.Continuation):NexusPlaybackHistory.Binding {
    val uri=entry.uri()
    if(uri.authority==context.packageName+".library"&&uri.getQueryParameter("location")!=null){
        val item=NexusLibraryProvider.selectedOriginal(context,uri)
        check(item.displayName==entry.name()&&(entry.originalBytes()<0||entry.originalBytes()==item.length)){
            "The selected Library location changed. Refresh before continuing."
        }
        if(item.sourceKind=="cloud-verified"&&!NexusLibraryProvider.retainedPin(context,uri)){
            val exact=checkNotNull(NexusRegistry(context).exactVerifiedCloudLocation(item)){"The verified original changed."}
            FgTeraboxClient.forScope(context,exact.account).requireScope(exact.account)
        }
    }
    val binding=NexusPlaybackHistory.bind(context,
        NexusFileOpen.PlaybackItem(entry.uri(),entry.mime(),entry.name(),entry.identity()),entry.identity().takeIf{
            entry.uri().authority==FgTeraboxDocumentsProvider.AUTHORITY||it.startsWith("device-revision:")
        })
    check(binding!=null){"Reading/playback history has no verified source revision. Open the original again."}
    return binding
}
