package com.asterion.nexus

import android.app.Activity
import android.net.Uri
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import com.ailm.android.runtime.NexusAutomationActivityJournal as Journal
import com.ailm.android.runtime.NexusAutomationPolicy
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.startup.AppBootstrap
import com.ailm.android.ui.viewmodel.AppViewModel
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Locale

private val Added=Color(0xFFA9C9BD)
private val Corrected=Color(0xFFCDB78C)
private val Removed=Color(0xFFDDA5AE)
private fun category(kind:String)=when(kind){
    "image"->"Illustrations"
    "video"->"Videos"
    "audio"->"Audio"
    "book"->"Written books"
    "comic"->"Illustrated books"
    "pdf"->"PDFs"
    "document"->"Documents"
    "model"->"Models"
    "archive"->"Archives"
    "midi"->"MIDI"
    "app"->"Packages"
    "other"->"Other files"
    else->kind.replace('_',' ').replaceFirstChar{it.uppercase()}
}
private fun count(value:Long)=NumberFormat.getIntegerInstance(Locale.ENGLISH).format(value)
private fun encode(entry:Journal.Entry)=JSONObject().apply{
    put("id",entry.id);put("uri",entry.source.uri);put("path",entry.source.path);put("kind",entry.source.kind)
    put("account",entry.source.account);put("object",entry.source.objectId);put("bytes",entry.source.bytes)
    put("modified",entry.source.modified);put("checksum",entry.source.checksum)
    put("operation",entry.operation);put("stage",entry.stage);put("state",entry.state);put("started",entry.started)
    put("updated",entry.updated);put("identity",entry.identity);put("tags",JSONArray(entry.tags))
    put("added",JSONArray(entry.addedTags));put("destination",entry.destination);put("note",entry.note)
}.toString()
private fun decode(raw:String):Journal.Entry?=runCatching{
    val j=JSONObject(raw)
    fun list(key:String):List<String>{val a=j.getJSONArray(key);return List(a.length()){a.getString(it)}}
    Journal.Entry(j.getString("id"),Journal.Source(j.getString("uri"),j.getString("path"),j.getString("kind"),
        j.getString("account"),j.getLong("object"),j.getLong("bytes"),j.getLong("modified"),j.getString("checksum")),
        j.getString("operation"),j.getString("stage"),j.getString("state"),j.getLong("started"),j.getLong("updated"),
        j.getString("identity"),list("tags"),list("added"),j.getString("destination"),j.getString("note"))
}.getOrNull()

/** Automation observes the original owners of the work. Neither selecting a
 * lane nor freezing its presentation touches queues, resource guards or the
 * master policy. Actual Pause is a separate durable control. */
@Composable
internal fun NexusAutomationActivityPane(onRoute:(String)->Unit,onOpen:(Uri,String,String,Int)->Unit){
    val host=LocalContext.current as Activity
    val app=host.applicationContext
    val io=rememberCoroutineScope()
    // Use the very same Activity-owned Core ViewModel as the embedded Core route.
    val vm=remember(host){ViewModelProvider(host as ViewModelStoreOwner)[AppViewModel::class.java]}
    val viewModelState by vm.uiState.collectAsState()
    val info=viewModelState.aiOverview
    val generation=(info["automation_generation"] as? Number)?.toLong()
    val status=info["automation_status"]?.toString()
    val update=(info["automation_updated_at_ms"] as? Number)?.toLong()
    var controls by remember{mutableStateOf(NexusAutomationPolicy.state(app))}
    var changing by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var restoreNeeded by remember{mutableStateOf(false)}
    var runtimeReady by remember{mutableStateOf(AppBootstrap.isRuntimeInitialized())}
    var bootstrapAttempt by remember{mutableIntStateOf(0)}
    var accounts by remember{mutableStateOf<Set<String>>(emptySet())}
    var progress by remember{mutableStateOf<NexusAutomationProgress.Snapshot?>(null)}
    var progressFailed by remember{mutableStateOf(false)}
    var current by remember{mutableStateOf<List<Journal.Entry>>(emptyList())}
    var last by remember{mutableStateOf<Journal.Entry?>(null)}
    var journalFailed by remember{mutableStateOf(false)}
    var selectedKind by rememberSaveable{mutableStateOf("")} // empty: follow live; "*" explicitly all
    var inspectedId by rememberSaveable{mutableStateOf("")}
    var inspected by remember{mutableStateOf<Journal.Entry?>(null)}
    var frozenJson by rememberSaveable{mutableStateOf("")}
    val frozen=remember(frozenJson){decode(frozenJson)}
    var showCategories by rememberSaveable{mutableStateOf(false)}
    var showLanes by rememberSaveable{mutableStateOf(false)}
    var screen by rememberSaveable{mutableStateOf("activity")}
    var technical by rememberSaveable{mutableStateOf<String?>(null)}
    var reconnect by rememberSaveable{mutableStateOf(false)}
    val chrome=LocalNexusContextualChrome.current
    val sessions=rememberTeraBoxSessions(accounts)
    val version by Journal.version.collectAsState()
    val observed by rememberUpdatedState(info)
    val latestReady by rememberUpdatedState(runtimeReady)
    val detailsScroll=rememberScrollState()
    LaunchedEffect(app,bootstrapAttempt){
        AppBootstrap.initializeApplication(app)
        AppBootstrap.awaitInitialization()
        runtimeReady=AppBootstrap.isRuntimeInitialized()
        while(true){
            if(runtimeReady)vm.refreshAutomationHeartbeat()
            // Account/power checks read local durable settings, never request originals.
            val checked=withContext(Dispatchers.IO){
                Triple(runCatching{FgTeraboxClient.accounts(app).map{it.scope}.toSet()}.getOrNull(),
                    NexusAutomationPolicy.state(app),runtimeReady&&vm.nexusAutomationRestoreNeeded(app,observed))
            }
            checked.first?.let{accounts=it}
            if(!changing)controls=checked.second
            restoreNeeded=checked.third
            delay(3500L)
        }
    }
    LaunchedEffect(app){
        // Counting current unique revised files is an indexed metadata
        // read, independent of the immediate event stream. No scan or
        // artificial delay is imposed on the processing engines.
        progress=withContext(Dispatchers.IO){runCatching{NexusAutomationProgress.retained(app)}.getOrNull()}
        while(true){
            val result=withContext(Dispatchers.IO){runCatching{NexusAutomationProgress.read(app)}}
            if(result.isSuccess){progress=result.getOrNull();progressFailed=false}
            else progressFailed=true
            delay(12_000L)
        }
    }
    LaunchedEffect(version,selectedKind,inspectedId,accounts){
        val result=withContext(Dispatchers.IO){runCatching{
            val all=Journal.active(app).filter{it.source.account.isBlank()||it.source.account in accounts}
            val filtered=all.filter{selectedKind in setOf("","*")||it.source.kind==selectedKind}
            val historyKind=selectedKind.takeUnless{it in setOf("","*")}
            val retained=Journal.history(app,kind=historyKind).firstOrNull{it.source.account.isBlank()||it.source.account in accounts}
            val chosen=inspectedId.takeIf(String::isNotBlank)?.let{Journal.get(app,it)}
                ?.takeIf{it.source.account.isBlank()||it.source.account in accounts}
            Triple(filtered,retained,chosen)
        }}
        result.onSuccess{(a,b,c)->current=a;last=b;inspected=c;journalFailed=false}.onFailure{journalFailed=true}
    }
    fun closeOverlay(){screen="activity"}
    DisposableEffect(screen,chrome){
        chrome(screen!="activity")
        onDispose{chrome(false)}
    }
    BackHandler(enabled=screen!="activity"){closeOverlay()}
    technical?.let{scope->NexusFileTechnicalNotices(scope){technical=null}}
    if(reconnect)NexusSavedReconnectDialog({reconnect=false}){reconnect=false;error=""}

    fun change(feature:NexusAutomationPolicy.Feature?,enabled:Boolean){
        if(changing)return
        changing=true;error=""
        val expectedGeneration=generation;val expectedStatus=status
        io.launch{
            try{
                controls=withContext(Dispatchers.IO){
                    if(feature==null)NexusAutomationPolicy.setMaster(app,enabled)
                    else NexusAutomationPolicy.setFeature(app,feature,enabled)
                }
                // Restore an old explicitly held generation only after its
                // exact displayed generation is checked by existing admission.
                if(feature==null&&enabled&&expectedGeneration!=null&&expectedStatus in setOf("paused","stopped")&&
                    withContext(Dispatchers.IO){latestReady&&StandaloneRuntime.automationOwnerHeld()})
                    vm.resumeDisplayedLibraryAutomation(app,expectedGeneration,checkNotNull(expectedStatus))
                if(runtimeReady)vm.refreshAutomationHeartbeat()
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){error="Automation control could not be saved."}
            finally{changing=false}
        }
    }
    val observedEntry=frozen?:inspected?:current.firstOrNull()?:last
    val focusedKind=when(selectedKind){""->observedEntry?.source?.kind;"*"->null;else->selectedKind}
    val categoryCount=progress?.count(focusedKind)
    val paused=!controls.master||status in setOf("paused","stopped")
    fun toggleProcessing(){
        if(changing)return
        if(controls.master&&status in setOf("paused","stopped")&&generation!=null){
            vm.resumeDisplayedLibraryAutomation(app,generation,checkNotNull(status));return
        }
        change(null,!controls.master)
    }
    fun choose(id:String){inspectedId=id;frozenJson="";showLanes=false;screen="activity"}
    val kinds=(listOf("image","video","audio","book","comic","pdf","model","document","archive","midi","app")+
        progress?.counts?.keys.orEmpty()+current.map{it.source.kind}).distinct()
    if(screen=="history"){
        AutomationHistory(selectedKind.takeUnless{it in setOf("","*")},accounts,::closeOverlay,::choose){
            NexusCloudActions.history(host)
        }
        return
    }
    if(screen=="settings"){
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=14.dp,vertical=8.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                NexusFloatingAction("Back","Back to Activity",::closeOverlay)
                Text("Automation settings",style=MaterialTheme.typography.titleLarge)
            }
            AutomationSwitch("Automation",controls.master,!changing){change(null,it)}
            listOf(
                NexusAutomationPolicy.Feature.RECOGNITION to "Recognition and learning",
                NexusAutomationPolicy.Feature.ORGANIZATION to "Organization",
                NexusAutomationPolicy.Feature.DUPLICATES to "Duplicate cleanup",
                NexusAutomationPolicy.Feature.JUNK to "Junk cleanup",
                NexusAutomationPolicy.Feature.LOW_RATING to "Low-rating deletion"
            ).forEach{(feature,label)->AutomationSwitch(label,controls.selected(feature),!changing){change(feature,it)}}
            if(accounts.isEmpty())TextButton(onClick={onRoute("CloudConnect")}){Text("Connect TeraBox")}
            else if(accounts.any{sessions.disconnected(it)})TextButton(onClick={reconnect=true}){Text("Reconnect TeraBox")}
            if(!runtimeReady)TextButton(onClick={
                AppBootstrap.retryInitialization(app);bootstrapAttempt++
            }){Text("Retry Automation preparation")}
            if(runtimeReady&&controls.master){
                if(restoreNeeded&&generation!=null)TextButton(onClick={vm.restoreAutomationWorker(app,generation)}){Text("Restore interrupted processing")}
                if(paused&&generation!=null&&status!=null)TextButton(onClick={vm.resumeDisplayedLibraryAutomation(app,generation,status)}){Text("Resume saved processing")}
                else if(status !in setOf("running","queued","pausing")){
                    TextButton(onClick={vm.startLibraryAutomation(app)}){Text("Run pending work")}
                    if(((info["automation_failed"] as? Number)?.toInt()?:0)>0||((info["automation_skipped"] as? Number)?.toInt()?:0)>0)
                        TextButton(onClick={vm.startLibraryAutomation(app,failedOnly=true)}){Text("Retry failed or unavailable originals")}
                }
                if(generation!=null&&update!=null&&vm.nexusAutomationSourceRetryAvailable(info))
                    TextButton(onClick={vm.retryAutomationSource(app,generation,update)}){Text("Retry source access now")}
            }
            accounts.forEach{scope->TextButton(onClick={technical=scope}){Text("File processing issues")}}
            TextButton(onClick={NexusCloudActions.history(host)}){Text("Move history")}
            TextButton(onClick={NexusTranslationBrowser.show(host)}){Text("Translation jobs")}
            TextButton(onClick={NexusTranslationBrowser.show(host,index=true)}){Text("Private book index and coverage")}
            if(error.isNotBlank())Text(error,color=Removed)
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(NexusVisual.canvas)){
        val landscape=maxWidth>maxHeight*1.25f
        val mediaHeight=(maxHeight*.56f).coerceIn(140.dp,650.dp)
        Column(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxWidth().padding(horizontal=18.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    val label=focusedKind?.let(::category)?:"All files"
                    Text(label+"  ⌄",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f)
                        .clickable{showCategories=!showCategories})
                    IconButton(onClick=::toggleProcessing,enabled=!changing,modifier=Modifier.size(44.dp)){
                        Canvas(Modifier.size(24.dp).semantics{contentDescription=if(paused)"Resume processing" else "Pause processing"}){
                            val u=size.width/24f
                            if(paused){
                                val path=androidx.compose.ui.graphics.Path().apply{moveTo(8*u,5*u);lineTo(19*u,12*u);lineTo(8*u,19*u);close()}
                                drawPath(path,NexusVisual.accent,style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u,cap=StrokeCap.Round))
                            }else{
                                for(x in listOf(9f,15f))drawLine(NexusVisual.accent,Offset(x*u,5*u),Offset(x*u,19*u),1.8f*u,cap=StrokeCap.Round)
                            }
                        }
                    }
                    NexusFloatingAction("Settings","Automation settings"){screen="settings"}
                }
                if(showCategories){
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(16.dp)){
                        (listOf("" to "Live","*" to "All files")+kinds.map{it to category(it)}).forEach{(kind,name)->
                            Text(name,color=if(selectedKind==kind)NexusVisual.accent else NexusVisual.muted,
                                modifier=Modifier.clickable{selectedKind=kind;inspectedId="";frozenJson="";showCategories=false}
                                    .padding(vertical=10.dp),style=MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth()){
                    if(categoryCount!=null){
                        Text(count(categoryCount.processed),style=MaterialTheme.typography.headlineSmall)
                        Text(" of "+count(categoryCount.total)+(if(progress?.complete==true)" processed" else " indexed"),
                            color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                    }else Text(if(progressFailed)"Progress unavailable" else if(accounts.isEmpty())"Library not connected" else "Reading indexed Library",
                        color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.weight(1f))
                    Text("History ›",color=NexusVisual.accent,modifier=Modifier.clickable{screen="history"}.padding(vertical=10.dp),
                        style=MaterialTheme.typography.labelLarge)
                }
                categoryCount?.let{
                    LinearProgressIndicator(progress={if(it.total>0)(it.processed.toDouble()/it.total).toFloat().coerceIn(0f,1f) else 0f},
                        modifier=Modifier.fillMaxWidth().padding(top=8.dp,bottom=12.dp).height(1.dp),
                        color=NexusVisual.accent,trackColor=NexusVisual.border)
                }
                if(current.size>1||inspectedId.isNotBlank()||frozen!=null){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        if(current.isNotEmpty())Text("${current.size} active operations  ⌄",color=NexusVisual.muted,
                            modifier=Modifier.weight(1f).clickable{showLanes=!showLanes}.padding(vertical=7.dp),style=MaterialTheme.typography.labelMedium)
                        else Spacer(Modifier.weight(1f))
                        if(inspectedId.isNotBlank()||frozen!=null)Text("Follow live",color=NexusVisual.accent,
                            modifier=Modifier.clickable{inspectedId="";frozenJson=""}.padding(vertical=7.dp),style=MaterialTheme.typography.labelMedium)
                    }
                }
                if(showLanes){
                    current.forEach{entry->
                        Row(Modifier.fillMaxWidth().clickable{choose(entry.id)}.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                            Text(entry.source.path.substringAfterLast('/'),modifier=Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(entry.stage,color=NexusVisual.muted,style=MaterialTheme.typography.labelSmall,maxLines=2)
                        }
                    }
                }
            }
            if(observedEntry==null){
                Box(Modifier.fillMaxSize().padding(24.dp),contentAlignment=Alignment.Center){
                    Column(horizontalAlignment=Alignment.CenterHorizontally){
                        Text(when{
                            journalFailed->"Activity unavailable"
                            paused->"Processing paused"
                            progress?.complete==true&&categoryCount!=null&&categoryCount.settled==categoryCount.total->"Library is current"
                            else->"Awaiting actual processing"
                        },style=MaterialTheme.typography.titleMedium)
                        if(accounts.isEmpty())TextButton(onClick={onRoute("CloudConnect")}){Text("Connect Library")}
                    }
                }
            }else{
                val entry=observedEntry
                val isFrozen=frozen!=null
                fun freeze(){frozenJson=if(isFrozen)"" else encode(entry)}
                if(landscape){
                    Row(Modifier.fillMaxSize()){
                        AutomationMedia(entry,isFrozen,::freeze,Modifier.weight(1.2f).fillMaxHeight())
                        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(detailsScroll).padding(18.dp)){
                            AutomationReceiptDetails(entry,isFrozen,paused,categoryCount,progress?.complete==true,current.isEmpty(),error,onOpen)
                        }
                    }
                }else{
                    Column(Modifier.fillMaxSize().verticalScroll(detailsScroll)){
                        AutomationMedia(entry,isFrozen,::freeze,Modifier.fillMaxWidth().height(mediaHeight))
                        Column(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=15.dp)){
                            AutomationReceiptDetails(entry,isFrozen,paused,categoryCount,progress?.complete==true,current.isEmpty(),error,onOpen)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutomationSwitch(label:String,value:Boolean,enabled:Boolean,change:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Text(label,modifier=Modifier.weight(1f))
        Switch(checked=value,onCheckedChange=change,enabled=enabled)
    }
}

@Composable
private fun AutomationMedia(entry:Journal.Entry,frozen:Boolean,onFreeze:()->Unit,modifier:Modifier){
    val app=LocalContext.current.applicationContext
    val source=entry.source
    val initialUri=remember(source.uri){NexusMediaPreviews.source(source.uri)}
    val rawUri by produceState(initialUri,source,entry.destination){
        val destination=entry.destination.takeIf{it.isNotBlank()&&it!=source.path}?:return@produceState
        val current=withContext(Dispatchers.IO){runCatching{
            com.openlocal.office.core.FgTeraboxSearchIndex.currentExactObjectLocation(app,source.account,
                source.objectId,source.bytes,source.checksum)
        }.getOrNull()}
        current?.takeIf{it.path==destination}?.let{value=FgTeraboxDocumentsProvider.uriForAccountSelection(source.account,it)}
    }
    val book=remember(source.path){NexusMediaPreviews.bookCover(source.path)}
    var bitmap by remember(source.account,source.objectId,source.bytes,source.modified,source.checksum,source.uri){
        mutableStateOf<Bitmap?>(rawUri?.let{NexusMediaPreviews.cachedSelection(app,it,1080)})
    }
    LaunchedEffect(source,rawUri,entry.state=="removed"){
        val uri=rawUri?:return@LaunchedEffect
        val selected=runCatching{FgTeraboxDocumentsProvider.revisionForUri(uri)}.getOrNull()
        val modified=selected?.modified?:source.modified
        val local=withContext(Dispatchers.IO){
            runCatching{
                if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
                    NexusMediaPreviews.cachedCloudDisk(app,uri,book,source.bytes,modified,
                        source.objectId.toString(),queueMissing=entry.state!="removed",targetEdge=1080)
                else null
            }.getOrNull()
        }
        if(local!=null)bitmap=local
        if(bitmap==null&&entry.state!="removed"){
            // Reuse the background preview lane. Activity never opens a
            // competing remote original just to animate the visualization.
            if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
                NexusMediaPreviews.awaitPreparedSized(app,uri,book,source.bytes,modified,source.objectId.toString(),1080){bitmap=it}
            else NexusMediaPreviews.thumbnailOnly(app,uri)?.let{bitmap=it}
        }
    }
    Box(modifier.background(NexusVisual.canvas).clickable(onClick=onFreeze),contentAlignment=Alignment.Center){
        bitmap?.let{Image(it.asImageBitmap(),source.path.substringAfterLast('/'),Modifier.fillMaxSize(),contentScale=ContentScale.Fit)}
            ?:Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.padding(24.dp)){
                Text(source.path.substringAfterLast('/'),style=MaterialTheme.typography.titleLarge,maxLines=3,overflow=TextOverflow.Ellipsis)
                Text(if(entry.state=="removed")"Original removed; retained preview unavailable" else category(source.kind),
                    color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
            }
        if(frozen)Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=.65f)))).padding(12.dp)){
            Text("Inspection frozen · tap to follow live",color=NexusVisual.text,style=MaterialTheme.typography.bodySmall,
                modifier=Modifier.align(Alignment.Center))
        }
    }
}

@Composable
private fun AutomationReceiptDetails(entry:Journal.Entry,frozen:Boolean,paused:Boolean,
                                     count:NexusAutomationProgress.Count?,complete:Boolean,noActive:Boolean,error:String,
                                     onOpen:(Uri,String,String,Int)->Unit){
    val app=LocalContext.current.applicationContext
    val tint=when(entry.state){
        "removed"->Removed
        "failed","review","unresolved","interrupted"->Corrected
        else->Added
    }
    val source=entry.source
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Canvas(Modifier.size(12.dp)){drawCircle(tint,radius=size.width*.28f);drawCircle(tint.copy(alpha=.45f),radius=size.width*.49f,style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))}
        Spacer(Modifier.width(6.dp))
        Text(entry.stage,color=tint,style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
        if(entry.identity.isNotBlank())Text(entry.identity,color=NexusVisual.muted,style=MaterialTheme.typography.labelMedium,
            modifier=Modifier.weight(1f),maxLines=3,overflow=TextOverflow.Ellipsis)
    }
    if(paused)Text("Processing paused · saved progress retained",style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
    else if(frozen)Text("Inspection frozen; processing continues",style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
    else if(noActive&&complete&&count!=null&&count.settled==count.total)
        Text("Library is current · latest operation",style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
    else if(noActive&&complete&&count!=null&&count.processed==count.total)
        Text("All indexed files checked · unresolved work retained",style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
    if(entry.tags.isNotEmpty()||entry.addedTags.isNotEmpty()){
        Spacer(Modifier.height(20.dp))
        Text("TAGS",style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted,letterSpacing=1.5.sp)
        if(entry.tags.isNotEmpty())Text(entry.tags.joinToString(" · "),style=MaterialTheme.typography.bodyLarge)
        if(entry.addedTags.isNotEmpty())Text(entry.addedTags.joinToString("  "){"+"+it},style=MaterialTheme.typography.bodyLarge,color=Added)
    }
    Spacer(Modifier.height(20.dp))
    Text("FILENAME",style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted,letterSpacing=1.5.sp)
    Text(source.path.substringAfterLast('/'),style=MaterialTheme.typography.bodyMedium,color=NexusVisual.muted)
    if(entry.destination.isNotBlank()){
        Text("→ "+entry.destination.substringAfterLast('/'),style=MaterialTheme.typography.titleMedium)
        Text(entry.destination.substringBeforeLast('/').ifBlank{"/"},style=MaterialTheme.typography.bodyMedium,color=Added)
    }else if(entry.state=="removed")Text("Removed after verification",color=Removed)
    if(entry.note.isNotBlank())Text(entry.note,style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted,modifier=Modifier.padding(top=10.dp))
    if(error.isNotBlank())Text(error,color=Removed)
    if(frozen&&entry.state!="removed"){
        val io=rememberCoroutineScope()
        var openingError by remember(entry.id){mutableStateOf("")}
        TextButton(onClick={
            io.launch{
                val path=entry.destination.takeIf(String::isNotBlank)?:source.path
                val uri=if(path!=source.path&&source.account.isNotBlank()){
                    val selected=withContext(Dispatchers.IO){runCatching{
                        com.openlocal.office.core.FgTeraboxSearchIndex.currentExactObjectLocation(app,source.account,
                            source.objectId,source.bytes,source.checksum)
                    }.getOrNull()}
                    selected?.takeIf{it.path==path}?.let{FgTeraboxDocumentsProvider.uriForAccountSelection(source.account,it)}
                }else NexusMediaPreviews.source(source.uri)
                if(uri!=null)onOpen(uri,path.substringAfterLast('/'),FgTeraboxClient.mime(path),-1)
                else openingError="Verified location is not yet available in the retained catalogue."
            }
        }){Text("Open original")}
        if(openingError.isNotBlank())Text(openingError,color=Corrected,style=MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun AutomationHistory(kind:String?,accounts:Set<String>,close:()->Unit,inspect:(String)->Unit,moveHistory:()->Unit){
    val app=LocalContext.current.applicationContext
    var rows by remember(kind,accounts){mutableStateOf<List<Journal.Entry>>(emptyList())}
    var edge by remember(kind,accounts){mutableStateOf<Pair<Long,String>?>(null)}
    var exhausted by remember(kind,accounts){mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var failure by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val list=rememberLazyListState()
    fun more(){
        if(busy||exhausted)return
        busy=true
        scope.launch{
            val page=withContext(Dispatchers.IO){runCatching{Journal.history(app,edge,kind)}}
            page.onSuccess{items->
                rows=rows+items.filter{it.source.account.isBlank()||it.source.account in accounts}
                edge=items.lastOrNull()?.let{it.updated to it.id}?:edge
                exhausted=items.size<32;failure=false
            }.onFailure{failure=true}
            busy=false
        }
    }
    LaunchedEffect(kind,accounts){more()}
    Column(Modifier.fillMaxSize().background(NexusVisual.canvas)){
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
            NexusFloatingAction("Back","Back to live activity",close)
            Text("History",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            TextButton(onClick=moveHistory){Text("Moves")}
        }
        LazyColumn(state=list,modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(horizontal=18.dp,vertical=12.dp)){
            items(rows,key={it.id}){entry->
                Column(Modifier.fillMaxWidth().clickable{inspect(entry.id)}.padding(vertical=12.dp)){
                    Text(entry.stage,color=when(entry.state){"removed"->Removed;"complete"->Added;else->Corrected},
                        style=MaterialTheme.typography.titleMedium)
                    Text(entry.source.path.substringAfterLast('/'),maxLines=2,overflow=TextOverflow.Ellipsis)
                    if(entry.destination.isNotBlank())Text("→ "+entry.destination,color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                }
            }
            item{
                if(failure)TextButton(onClick=::more){Text("Retry history")}
                else if(busy)Text("Reading saved activity",color=NexusVisual.muted)
                else if(!exhausted)TextButton(onClick=::more){Text("More history")}
                else if(rows.isEmpty())Text("No recorded operations",color=NexusVisual.muted)
            }
        }
    }
}
