package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.database.ContentObserver
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.FusionDatabaseRepository
import com.azrael.pixivdumpsync.AsterionSearchHub
import com.azrael.pixivdumpsync.AsterionSmartAdd
import com.azrael.pixivdumpsync.AdaptiveProviderActions
import com.azrael.pixivdumpsync.AdaptiveProviderRouting
import com.azrael.pixivdumpsync.KeywordSources
import com.azrael.pixivdumpsync.PublicWebProblem
import com.azrael.pixivdumpsync.SearchRoutePage
import com.azrael.pixivdumpsync.SearchPageCoverage
import com.azrael.pixivdumpsync.AdultGalleryActions
import com.azrael.pixivdumpsync.RegistrationMedia
import com.azrael.pixivdumpsync.UnifiedDownloadsUi
import com.azrael.pixivdumpsync.DownloadStateSignals
import com.azrael.pixivdumpsync.SourceIndex
import com.azrael.pixivdumpsync.ApprovedCosplayActions
import com.azrael.pixivdumpsync.AuthenticatedItemDownloader
import com.azrael.pixivdumpsync.ResourceDownloads
import com.azrael.pixivdumpsync.SelectedVideoRouter
import com.azrael.pixivdumpsync.SourceIndexParser
import com.azrael.pixivdumpsync.SearchRanking
import com.azrael.pixivdumpsync.IndexedItem
import com.azrael.pixivdumpsync.IndexedSource
import com.azrael.pixivdumpsync.SiteControls
import com.azrael.pixivdumpsync.AsterionContentSuggestions
import com.azrael.pixivdumpsync.RemoteImageLoader
import com.azrael.pixivdumpsync.RemotePreviewState
import com.azrael.pixivdumpsync.CloudOriginalRouting
import com.azrael.pixivdumpsync.TeraBoxRemoteOriginals
import com.azrael.pixivdumpsync.ChapterQueue
import com.azrael.pixivdumpsync.ChapterArchives
import com.azrael.pixivdumpsync.ChapterScraper
import com.azrael.pixivdumpsync.NovelEpubService
import com.azrael.pixivdumpsync.NovelEpubParser
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import com.openlocal.office.core.FgSearchIndex
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/** One application surface: donors only supply engines, never separate launchers. */
private val C_CARD=NexusVisual.panel
private val C_BORDER=NexusVisual.border
private val C_SILVER=NexusVisual.silver
private val C_TEXT=NexusVisual.text
private val C_MUTED=NexusVisual.muted

data class NexusUnifiedEntry(
    val title:String,
    val detail:String,
    val source:String,
    val uri:Uri?=null,
    val mime:String="application/octet-stream",
    val chapter:Int=-1,
    val web:String?=null,
    val path:String?=null,
    val size:Long=-1,
    val folder:Boolean=false,
    val preview:String?=null,
    val area:String="",
    val kind:String="",
    val origin:String="",
    val filename:String?=null,
    val account:String="",
    val queued:Boolean=false,
    val creators:List<String> = emptyList(),
    val sources:List<String> = listOf(source),
    val modified:Long=0,
    val objectId:String="",
    val listingPage:Int=-1,
    val publisherBook:com.azrael.pixivdumpsync.PublisherBookOffer?=null,
    val reviewCurrentPost:Boolean=false,
    val suggestionOriginal:IndexedItem?=null,
    // Source attribution is not the selected fetch/referrer address.
    val indexedPublisher:String?=null
)
@Composable private fun UnifiedField(value:String,change:(String)->Unit,hint:String,secret:Boolean=false,modifier:Modifier=Modifier){
    OutlinedTextField(value=value,onValueChange=change,label={Text(hint)},singleLine=true,
        visualTransformation=if(secret)androidx.compose.ui.text.input.PasswordVisualTransformation()
            else androidx.compose.ui.text.input.VisualTransformation.None,
        modifier=modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp),
        colors=OutlinedTextFieldDefaults.colors(
            focusedBorderColor=C_SILVER,unfocusedBorderColor=C_BORDER,
            focusedTextColor=C_TEXT,unfocusedTextColor=C_TEXT,
            focusedLabelColor=C_SILVER,unfocusedLabelColor=C_MUTED))
}
@Composable private fun UnifiedButton(text:String,enabled:Boolean=true,action:()->Unit){
    OutlinedButton(onClick=action,enabled=enabled,
        modifier=Modifier.heightIn(min=50.dp),shape=RoundedCornerShape(13.dp),
        border=BorderStroke(1.dp,C_BORDER)){Text(text)}
}
@Composable private fun NexusUnifiedEntry.creatorCardHidden():Boolean =
    com.azrael.pixivdumpsync.CreatorCardPrivacy.applies(area,source,web,origin,preview,source) &&
        !nexusCreatorPreviewsEnabled()

@Composable private fun UnifiedEntryCard(entry:NexusUnifiedEntry,action:()->Unit){
    Card(modifier=Modifier.fillMaxWidth().clickable(onClick=action),
        colors=CardDefaults.cardColors(containerColor=C_CARD),
        shape=RoundedCornerShape(15.dp),border=BorderStroke(1.dp,C_BORDER)){
        Column(Modifier.fillMaxWidth().padding(15.dp)){
            if(!entry.preview.isNullOrBlank()){
                key(entry.preview,entry.web){
                    AndroidView(factory={context->android.widget.ImageView(context).apply{
                        scaleType=android.widget.ImageView.ScaleType.FIT_CENTER
                        contentDescription=entry.title
                        RemoteImageLoader.load(context,this,entry.preview,entry.web?:entry.origin)
                    }},modifier=Modifier.fillMaxWidth().height(170.dp))
                }
                Spacer(Modifier.height(9.dp))
            }
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(entry.title,color=C_TEXT,fontWeight=FontWeight.Medium,
                    fontSize=14.sp,maxLines=2,overflow=TextOverflow.Ellipsis,
                    modifier=Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                Text(entry.source,color=C_SILVER,fontSize=11.sp)
            }
            if(entry.detail.isNotBlank())Text(entry.detail,color=C_MUTED,
                fontSize=12.sp,maxLines=3,overflow=TextOverflow.Ellipsis,
                modifier=Modifier.padding(top=5.dp))
        }
    }
}

/** All Nexus navigation remains within one Compose Activity. */
@Composable
fun NexusWorkspace(
    section:String,
    onOpen:(Uri,String,String,Int)->Unit,
    onLibraryRefresh:()->Unit,
    onSearchFolder:(Uri?,String,String,Long?,String?)->Unit={_,_,_,_,_->},
    onCoreRoute:(String)->Unit
){
    when(section){
        "EpisodeAssembly"->NexusEpisodeAssemblyPane(onLibraryRefresh)
        "Modules"->NexusDonorModules(onCoreRoute)
        "Suggestions"->NexusAcquisitionCatalog(true,onLibraryRefresh,onRoute=onCoreRoute)
        "Indexed sources"->NexusAcquisitionCatalog(false,onLibraryRefresh,"ALL")
        "Creators"->NexusAcquisitionModule(AcquisitionModule.Sources)
        // Different saved-state keys and different entry points. A private
        // query cannot become an external draft when switching destinations.
        "Library:Search"->key("library-only"){NexusPrivateSearch(onOpen,onSearchFolder,onCoreRoute)}
        "Search"->key("external-only"){NexusUnifiedSearch(onLibraryRefresh,onCoreRoute)}
        "Transfers"->NexusUnifiedTransfers()
        "Asterion Bridges"->NexusPartnerPane()
        "Cloud"->NexusUnifiedCloud(onOpen,onLibraryRefresh)
        "CloudConnect"->NexusUnifiedCloud(onOpen,onLibraryRefresh,true){onCoreRoute("ReturnLibrary")}
        "Collections","Core:Collections"->LaunchedEffect(section){onCoreRoute("ReturnLibrary")}
        "Review","Review:files"->NexusCombinedReview(onCoreRoute,section=="Review:files")
        "Activity"->com.ailm.android.ui.screens.NexusCorePane(section,onCoreRoute){
            Column {
                NexusAnalysisChoiceAction()
                NexusAnalysisRecoveryAction()
                NexusProcessingActivity(onCoreRoute)
            }
        }
        "CoreGallery","Organize","Taxonomy","Intelligence","Preference suggestions"->
            com.ailm.android.ui.screens.NexusCorePane(section,onCoreRoute)
        else -> {
            val module = AcquisitionModule.forRoute(section)
            if(section.startsWith("Indexed sources:")){
                val host=LocalContext.current as? NexusPremiumHomeActivity
                val focus=host?.websiteFocus
                key(section,focus,host?.websiteOpenVersion){
                    val area=section.substringAfter(':')
                    if(focus==null)NexusAcquisitionCatalog(false,onLibraryRefresh,area)
                    else NexusFocusedIndexedCatalogue(area,focus,onLibraryRefresh)
                }
            }else if (module != null) key(module) { NexusAcquisitionModule(module) }
            else if (section.startsWith("Core:")&&com.ailm.android.ui.navigation.AppDestination.entries.any{it.name==section.substringAfter(":")}) com.ailm.android.ui.screens.NexusCorePane(section,onCoreRoute)
            else Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){TextButton(onClick={onCoreRoute("Modules")}){Text("Destination unavailable · Return to modules")}}
        }
    }
}

/** Other native processing queues share Organising Activity, while their
 * actual work, state and control paths remain the existing engines. */
@Composable
private fun NexusProcessingActivity(onRoute:(String)->Unit){
    val activity=LocalContext.current as Activity
    data class CloudCycle(val label:String,val status:String,val enabled:Int,val scope:String,
                          val artwork:Boolean,val powered:Boolean)
    var cloud by remember{mutableStateOf<List<CloudCycle>>(emptyList())}
    var translations by remember{mutableStateOf<List<NexusTranslationQueue.ActivityEntry>>(emptyList())}
    var cloudError by remember{mutableStateOf(false)}
    var translationError by remember{mutableStateOf(false)}
    var ready by remember{mutableStateOf(false)}
    var expanded by rememberSaveable{mutableStateOf(false)}
    var showReconnect by remember{mutableStateOf(false)}
    var reconnectNotice by remember{mutableStateOf(false)}
    val teraBoxSessions=rememberTeraBoxSessions(cloud.map{it.scope}.toSet())
    if(showReconnect)NexusSavedReconnectDialog({showReconnect=false}){
        showReconnect=false;reconnectNotice=true
    }
    LaunchedEffect(activity,expanded){
        while(true){
            val result=withContext(Dispatchers.IO){
                val c=runCatching{FgTeraboxClient.accounts(activity).map{account->
                    val sources=NexusAutomaticOrganization.sources(activity,account.scope)
                    CloudCycle(account.label,NexusAutomaticOrganization.lastStatus(activity,account.scope),
                        sources.count{it.enabled},account.scope,
                        NexusArtworkOrganization.settings(activity,account.scope).enabled,
                        com.azrael.pixivdumpsync.AppPower.enabled(activity))
                }}
                val t=runCatching{NexusTranslationQueue(activity).activityPage(if(expanded)24 else 5)}
                c to t
            }
            cloudError=result.first.isFailure;translationError=result.second.isFailure
            cloud=result.first.getOrDefault(emptyList());translations=result.second.getOrDefault(emptyList())
            ready=true
            delay(6000L)
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        HorizontalDivider(color=C_BORDER)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Cloud organisation",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
            if(ready&&cloud.isEmpty()&&!cloudError)
                TextButton(onClick={onRoute("CloudConnect")}){Text("Connect TeraBox")}
            else TextButton(onClick={NexusOrganizationActions.show(activity)}){Text("Cloud settings")}
        }
        if(cloudError)Text("Could not confirm the current TeraBox settings. Open Cloud settings to retry.",fontSize=12.sp,color=C_MUTED)
        else if(ready&&cloud.isEmpty())Text("No connected cloud account",fontSize=12.sp,color=C_MUTED)
        if(ready&&cloud.any{teraBoxSessions.disconnected(it.scope)})TextButton(onClick={
            reconnectNotice=false;showReconnect=true
        }){Text("Reconnect TeraBox")}
        if(reconnectNotice)Text("TeraBox access verified. Organisation rules and folders are unchanged.",
            modifier=Modifier.semantics{liveRegion=LiveRegionMode.Polite},fontSize=12.sp,color=C_MUTED)
        cloud.forEach{cycle->
            Column(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(cycle.label,color=C_TEXT,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
                    if(cycle.powered&&cycle.enabled>0)
                        TextButton(onClick={NexusOrganizationActions.runNow(activity,cycle.scope,cycle.label)}){Text("Run files")}
                }
                val files=when(cycle.enabled){
                    0->"File moves off"
                    1->"1 file source enabled"
                    else->"${cycle.enabled} file sources enabled"
                }
                Text(files+(if(cycle.artwork)" · Artwork moves enabled" else " · Artwork moves off"),fontSize=12.sp,color=C_MUTED)
                if(!cycle.powered)Text("Nexus paused · Folder choices retained",fontSize=12.sp,color=C_MUTED)
                else if(cycle.enabled>0)Text(cycle.status,fontSize=12.sp,color=C_MUTED)
                else if(!cycle.artwork)Text("Choose where incoming files arrive to get started.",fontSize=12.sp,color=C_MUTED)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    TextButton(onClick={NexusOrganizationActions.configureAccount(activity,cycle.scope,cycle.label)}){Text("File sources")}
                    TextButton(onClick={NexusOrganizationActions.artwork(activity,cycle.scope,cycle.label)}){Text("Artwork folders")}
                }
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(onClick={NexusCloudActions.history(activity)}){Text("Move history")}
            if(cloud.isNotEmpty())TextButton(onClick={onRoute("Review:files")}){Text("Review files")}
        }
        if(ready || translationError || translations.isNotEmpty()){
        HorizontalDivider(color=C_BORDER)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Translation",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
            if(translations.size>=5||expanded)TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Less" else "More")}
            TextButton(onClick={NexusTranslationBrowser.show(activity)}){Text("All jobs")}
        }
        TextButton(onClick={NexusTranslationBrowser.show(activity,index=true)}){Text("Private book index · coverage and gaps")}
        if(translationError)Text("Translation activity unavailable",fontSize=12.sp,color=C_MUTED)
        else if(translations.isEmpty())Text("No active books here. Open a book’s file actions to check its language and private index.",fontSize=12.sp,color=C_MUTED)
        translations.forEach{entry->
            val label=when(entry.state){
                "queued"->"Queued"
                "running"->"Translating"
                "draft_verified"->NexusTranslationQueue.reviewLabel(entry.review)
                "waiting_remote"->"Waiting for original"
                "wording_review"->"English wording needed"
                "blocked_engine","blocked_layout","language_review","failed"->"Needs attention"
                "paused"->"Paused"
                else->entry.state.replace('_',' ')
            }
            Column(Modifier.fillMaxWidth().clickable{
                NexusTranslationBrowser.open(activity,entry.sha,entry.location)
            }.padding(vertical=7.dp)){
                Text(entry.name,color=C_TEXT,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text(label,style=MaterialTheme.typography.bodySmall,color=C_MUTED)
                if(entry.total>0)LinearProgressIndicator(
                    progress={(entry.next.toFloat()/entry.total).coerceIn(0f,1f)},
                    modifier=Modifier.fillMaxWidth().padding(top=5.dp).height(2.dp))
                if(entry.detail.isNotBlank() && entry.review !in setOf("wording","lettering"))Text(entry.detail,fontSize=11.sp,color=C_MUTED,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            HorizontalDivider(color=C_BORDER.copy(alpha=.45f))
        }
        }
    }
}

/** One Review destination, with existing Core recognition and file-level
 * organization exceptions. Neither view contains subjective ratings. */
@Composable
private fun NexusCombinedReview(onCoreRoute:(String)->Unit,showFilesInitially:Boolean){
    val activity=LocalContext.current as Activity
    val registry=remember(activity){NexusRegistry(activity)}
    val scope=rememberCoroutineScope()
    // File organization exceptions are reached from their own contextual action.
    // They are not a second artwork review tab.
    val files=showFilesInitially
    var refresh by remember{mutableIntStateOf(0)}
    var offset by rememberSaveable{mutableIntStateOf(0)}
    var busy by remember{mutableStateOf(false)}
    var problem by remember{mutableStateOf("")}
    var scopes by remember{mutableStateOf<Set<String>?>(null)}
    var rows by remember{mutableStateOf<List<NexusRegistry.OrganizationReview>>(emptyList())}
    LaunchedEffect(files,refresh,offset){
        if(!files)return@LaunchedEffect
        busy=true
        try{
            val (connected,pending)=withContext(Dispatchers.IO){
                val accounts=FgTeraboxClient.accounts(activity).mapTo(linkedSetOf()){it.scope}
                accounts to registry.organizationReviews(accounts,50,offset)
            }
            scopes=connected
            rows=pending
            if(rows.isEmpty()&&offset>0)offset=(offset-50).coerceAtLeast(0)
            problem=""
        }catch(e:CancellationException){throw e}
        catch(e:Exception){scopes=null;rows=emptyList();problem=e.message.orEmpty().ifBlank{"Review unavailable"}}
        finally{busy=false}
    }
    Column(Modifier.fillMaxSize()){
        if(!files){
            // These are actual native workspaces, not duplicate prediction or
            // canonical editors. Opening them never grants research or writes.
            var retainedPairs by remember{mutableStateOf<Int?>(null)}
            var researchReady by remember{mutableStateOf<Int?>(null)}
            var retainedUnavailable by remember{mutableStateOf(false)}
            LaunchedEffect(activity){
                while(true){
                    val reading=withTimeoutOrNull(4000L){
                        runInterruptible(Dispatchers.IO){
                            runCatching{
                                NexusReferenceInbox.count(activity) to
                                    NexusNativeAcquisitionJobs.records(activity).count(NexusResearchReviewNotice::ready)
                            }.getOrNull()
                        }
                    }
                    retainedUnavailable=reading==null
                    retainedPairs=reading?.first
                    researchReady=reading?.second
                    delay(5000L)
                }
            }
            if(LocalNexusChromeVisible.current){
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                    horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    TextButton(modifier=Modifier.weight(1f),onClick={
                        activity.startActivity(Intent(activity,NexusNativeResearchActivity::class.java))
                    }){Text("Series and Character review"+(researchReady?.let{" ($it)"}?:""))}
                    TextButton(modifier=Modifier.weight(1f),onClick={
                        activity.startActivity(Intent(activity,NexusNativeReferenceActivity::class.java))
                    }){Text("Reference inbox"+(retainedPairs?.let{" ($it)"}?:""))}
                }
                if(retainedUnavailable)Text("Retained review counts are unavailable. Open the relevant workspace to retry its own read.",
                    color=C_MUTED,fontSize=12.sp,modifier=Modifier.padding(horizontal=12.dp))
                else if(researchReady==null)Text("Reading retained review queues…",
                    color=C_MUTED,fontSize=12.sp,modifier=Modifier.padding(horizontal=12.dp))
            }
        }
        if(files)Text("Organization exceptions",modifier=Modifier.padding(horizontal=14.dp,vertical=10.dp),
            color=C_TEXT,fontWeight=FontWeight.SemiBold,fontSize=18.sp)
        Box(Modifier.weight(1f).fillMaxWidth()){
        if(!files)Box(Modifier.fillMaxSize()){
            com.ailm.android.ui.screens.NexusCorePane("Review",onCoreRoute)
        }else LazyColumn(Modifier.fillMaxSize(),
            contentPadding=PaddingValues(start=14.dp,end=14.dp,top=8.dp,bottom=78.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(problem.isNotBlank())item{Text(problem,color=C_MUTED)}
            if(rows.isEmpty()&&(busy||scopes==null&&problem.isBlank()))item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if(scopes?.isEmpty()==true&&!busy&&problem.isBlank())item{
                Text("Connect TeraBox to review cloud files",color=C_MUTED)
                TextButton(onClick={onCoreRoute("CloudConnect")}){Text("Connect TeraBox")}
            }else if(!scopes.isNullOrEmpty()&&rows.isEmpty()&&!busy&&problem.isBlank())item{
                Text("Cloud file review is clear",color=C_MUTED)
            }
            items(rows,key={it.account()+":"+it.path()}){row->
                Card(colors=CardDefaults.cardColors(containerColor=C_CARD)){
                    Column(Modifier.fillMaxWidth().padding(12.dp)){
                        Text(row.path().substringAfterLast('/'),fontWeight=FontWeight.Medium,color=C_TEXT)
                        Text(row.path().substringBeforeLast('/',"/"),fontSize=12.sp,color=C_MUTED,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(row.reason(),color=C_TEXT)
                        if(row.proposedFolder().isNotBlank())
                            Text("Proposed folder: "+row.proposedFolder(),fontSize=12.sp,color=C_MUTED)
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            TextButton(enabled=!busy,onClick={
                                scope.launch{
                                    busy=true
                                    try{
                                        val current=withContext(Dispatchers.IO){
                                            NexusCloudOperations.inspect(activity.applicationContext,row.account(),row.path())
                                        }
                                        if(current.fsId!=row.fsId()||current.bytes!=row.bytes()){
                                            withContext(Dispatchers.IO){registry.resolveOrganizationReview(row.account(),row.path(),row.fsId())}
                                            refresh++;problem="The file changed; review will be refreshed by the next cycle"
                                        }else{
                                            val name=row.path().substringAfterLast('/')
                                            val uri=FgTeraboxDocumentsProvider.uriForAccount(row.account(),row.path(),row.bytes())
                                            NexusFileDetails.show(activity,uri,FgTeraboxClient.mime(name),name)
                                        }
                                    }catch(e:CancellationException){throw e}
                                    catch(e:Exception){problem=e.message.orEmpty().ifBlank{"Original unavailable"}}
                                    finally{busy=false}
                                }
                            }){Text("Open file")}
                            TextButton(enabled=!busy,onClick={
                                scope.launch{
                                    busy=true
                                    try{withContext(Dispatchers.IO){registry.dismissOrganizationReview(row)};refresh++}
                                    catch(e:CancellationException){throw e}
                                    catch(e:Exception){problem="Could not save decision"}
                                    finally{busy=false}
                                }
                            }){Text("Dismiss")}
                        }
                    }
                }
            }
            if (offset > 0 || rows.size == 50 || problem.isNotBlank()) item{
                Row(verticalAlignment=Alignment.CenterVertically){
                    TextButton(enabled=!busy&&offset>0,onClick={offset=(offset-50).coerceAtLeast(0)}){Text("Previous")}
                    TextButton(enabled=!busy&&rows.size==50,onClick={offset+=50}){Text("Next")}
                    TextButton(enabled=!busy,onClick={refresh++}){Text("Refresh")}
                }
            }
        }
        }
    }
}

@Composable
private fun NexusPrivateSearch(
    onOpen:(Uri,String,String,Int)->Unit,
    onSearchFolder:(Uri?,String,String,Long?,String?)->Unit,
    onCoreRoute:(String)->Unit
){
    var visual by rememberSaveable{mutableStateOf(false)}
    var nativeVisual by rememberSaveable{mutableStateOf(false)}
    // Editing the term discards stale hits, not the owner's chosen scope.
    var searchGroup by rememberSaveable{mutableStateOf("All sources")}
    var searchScope by rememberSaveable{mutableStateOf<String?>(null)}
    fun chooseSource(group:String,scope:String?){searchGroup=group;searchScope=scope}
    val panels=rememberSaveableStateHolder()
    androidx.activity.compose.BackHandler(visual){visual=false}
    var draft by rememberSaveable{mutableStateOf("")}
    var submitted by rememberSaveable{mutableStateOf("")}
    var request by rememberSaveable{mutableIntStateOf(0)}
    var invalid by remember{mutableStateOf(false)}
    val focus=LocalFocusManager.current
    fun edit(value:String){
        if(value==draft)return
        panels.removeState("artwork")
        panels.removeState("text")
        draft=value;submitted="";invalid=false
    }
    fun submit(){
        val query=draft.trim()
        invalid=query.length !in 2..180&&!NexusCjkTerms.singleLibraryLetter(query)
        if(invalid)return
        focus.clearFocus()
        submitted=query;request++
    }
    Column(Modifier.fillMaxSize()){
        Text("Library · searches connected originals and saved indexes. This query is not sent to public search providers.",
            color=C_MUTED,fontSize=11.sp,modifier=Modifier.padding(horizontal=10.dp,vertical=3.dp))
        if(visual){
            TextButton(onClick={visual=false}){Text("Back to Library search")}
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=6.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(selected=!nativeVisual,onClick={nativeVisual=false},label={Text("Analysed artwork")})
                FilterChip(selected=nativeVisual,onClick={nativeVisual=true},label={Text("Nexus observations")})
            }
            if(nativeVisual){
                Text("Open a saved Identification observation to compare the learned visual responses of compatible originals.",
                    color=C_MUTED,modifier=Modifier.padding(10.dp))
                NexusRetainedWorkShelf(NexusResultIndex.Filter(profile="E08",mediaOnly=true,mime="application/json",
                    query=draft.trim().take(180)),"Choose an observed image")
                if(draft.isNotBlank())TextButton(onClick={edit("")}){Text("Clear name filter")}
            }else panels.SaveableStateProvider("artwork"){
                NexusVisualComparison(initialName=draft.trim().take(180))
            }
            return@Column
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=6.dp),
            horizontalArrangement=Arrangement.spacedBy(8.dp)){
            AssistChip(onClick={focus.clearFocus();onCoreRoute("Core:AdvancedSearch")},label={Text("Tags & subjects")})
            AssistChip(onClick={focus.clearFocus();visual=true},label={Text("By image")})
            AssistChip(onClick={focus.clearFocus();onCoreRoute("Core:SemanticSearch")},label={Text("Descriptions")})
        }
        OutlinedTextField(value=draft,onValueChange={edit(it)},
            placeholder={Text("File names and book text")},singleLine=true,isError=invalid,
            modifier=Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=2.dp),
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={submit()}),
            trailingIcon={NexusFloatingAction("Search","Search Library"){submit()}})
        if(submitted.isBlank()){
            NexusPrivateSearchSources(searchGroup,searchScope,::chooseSource)
            if(invalid)Text("Enter 2–180 characters, or one Chinese, Japanese, or Korean character",modifier=Modifier.padding(10.dp),color=C_MUTED)
        }else Box(Modifier.weight(1f).fillMaxWidth()){
            panels.SaveableStateProvider("text"){
                key(submitted,request){
                    NexusFederatedLibraryResults(submitted,onOpen,onSearchFolder,searchGroup,searchScope,::chooseSource)
                }
            }
        }
    }
}

/** Only a submitted public query and an observed ordinal, never an index-supplied URL.
 * A partial page can be retried even when there is no trustworthy next ordinal. */
@Composable
private fun NexusUnifiedSearch(onLibraryRefresh:()->Unit,onRoute:(String)->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    // Keep ordinary text drafts, but never serialize a pasted signed URL.
    // Once submitted, the shared dialog owns only the UUID and its admission.
    val draftSaver=remember{
        androidx.compose.runtime.saveable.Saver<String,String>(
            save={it.takeIf(AsterionSearchHub::publicDraft)},restore={it.takeIf(AsterionSearchHub::publicDraft)})
    }
    var term by rememberSaveable(stateSaver=draftSaver){mutableStateOf("")}
    var reviewVideo by rememberSaveable{mutableStateOf(false)}
    // General web search is the ordinary Internet choice; provider-specific search is still selectable.
    var onlineMode by rememberSaveable{mutableStateOf(8)}
    val webMemory=remember(ctx){androidx.lifecycle.ViewModelProvider(ctx as androidx.activity.ComponentActivity)
        .get(NexusPublicWebMemory::class.java)}
    // The workspace restores an ordinary text draft. Only an exact match
    // can recover rows or a retry cursor from the Activity's memory.
    val restoredWeb=remember(webMemory){webMemory.restore(term,onlineMode,0)}
    var onlineQuery by rememberSaveable{mutableStateOf("")}
    var onlineSession by rememberSaveable{mutableStateOf("")}
    var onlineLaunch by remember{mutableStateOf(false)}
    var onlineRequest by rememberSaveable{mutableIntStateOf(0)}
    var retainedPublic by remember{mutableStateOf<com.azrael.pixivdumpsync.NexusPublicSearchJournal.Session?>(null)}
    var retainedPublicProblem by remember{mutableStateOf("")}
    var onlineStop by remember{mutableIntStateOf(0)}
    var onlineSearching by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf(restoredWeb?.status.orEmpty())}
    var loading by remember{mutableStateOf(false)}
    var hits by remember{mutableStateOf(restoredWeb?.rows.orEmpty())}
    var partialBefore by remember{mutableStateOf<Pair<Int,List<NexusUnifiedEntry>>?>(null)}
    var providerErrors by remember{mutableStateOf<List<String>>(emptyList())}
    var providerCount by remember{mutableIntStateOf(restoredWeb?.responders?:0)}
    var coverageByPage by remember{mutableStateOf<Map<Int,List<String>>>(emptyMap())}
    var routePages by remember{mutableStateOf<Map<Int,List<SearchRoutePage>>>(emptyMap())}
    var autoContinue by remember{mutableStateOf(false)}
    var searchPage by remember{mutableIntStateOf(-1)}
    var completedQuery by remember{mutableStateOf("")}
    var completedMode by remember{mutableIntStateOf(-1)}
    var providerFilter by remember{mutableStateOf("")}
    var creatorFilter by remember{mutableStateOf("")}
    var moreOnline by remember{mutableStateOf(false)}
    var nextPageFailed by remember{mutableStateOf(restoredWeb?.failed?:false)}
    val admission=rememberOriginalAdmission(ctx as Activity)
    var providerCursor by remember{mutableStateOf<String?>(null)}
    var providerSource by remember{mutableStateOf<String?>(null)}
    var providerVisited by remember{mutableStateOf<Set<String>>(emptySet())}
    var webAction by remember{mutableStateOf(restoredWeb?.next)}
    var publicWebProblem by remember{mutableStateOf(restoredWeb?.problem)}
    var providerArea by remember{mutableStateOf<String?>(null)}
    var openedSource by rememberSaveable{mutableStateOf<String?>(null)}
    var openedModule by rememberSaveable{mutableStateOf("ALL")}
    var activeSearch by remember{mutableStateOf<Job?>(null)}
    val generation=remember{AtomicInteger()}
    val publicSearchInstance=remember{java.util.UUID.randomUUID().toString()}
    DisposableEffect(Unit){onDispose{generation.incrementAndGet();activeSearch?.cancel()}}
    fun retainWeb(query:String,action:NexusPublicWebAction?=webAction,summary:String=status){
        webMemory.save(NexusPublicWebMemory.Snapshot(query,hits,action,publicWebProblem,summary,
            providerCount,nextPageFailed))
    }
    fun loadPublicWeb(request:NexusPublicWebAction){
        fun current()=request==webAction&&request.matches(term,onlineMode,generation.get())
        if(loading||!current()||!AsterionSearchHub.publicWebQuery(request.query))return
        loading=true;nextPageFailed=false;publicWebProblem=null
        status=when{
            request.retry->"Retrying this web page"
            request.first==1L->"Searching the public web"
            else->"Loading more webpages"
        }
        // Leaving Search cancels the worker. Retain the requested page as
        // an explicit retry, never as a request to resume automatically.
        retainWeb(request.query,request.copy(retry=true),
            if(hits.isEmpty())"Search paused · retry this web page" else "Search paused · previous results retained")
        activeSearch=scope.launch{
            try{
                if(!current())return@launch
                val result=NexusSearchTasks.publicWeb.await(35_000L){
                    KeywordSources.generalWeb(ctx,request.query,request.first,request.provider)
                }?:throw java.util.concurrent.TimeoutException("Public web page deadline")
                if(!current())return@launch
                val before=hits.size
                hits=request.merge(hits,result)
                providerCount=1
                webAction=request.after(result)
                publicWebProblem=PublicWebProblem.INCOMPLETE_CONTINUATION.takeIf{result.incomplete}
                status=if(result.noMatch&&hits.isEmpty())"No matching public webpages"
                    else "${hits.size} public webpages · "+when{
                    result.incomplete->"more pages could not be verified"
                    result.nextFirst==null->"no next page offered"
                    before==hits.size->"no new links on this page"
                    else->"not verified downloads"
                }
                retainWeb(request.query)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(failure:Exception){
                if(current()){
                    // Keep the attempted ordinal and earlier hits; expose only a typed reason.
                    publicWebProblem=PublicWebProblem.from(failure)
                    webAction=request.copy(retry=true)
                    nextPageFailed=true
                    status=when{
                        hits.isEmpty()->"Public web search unavailable"
                        request.retry->"Web page unavailable · existing results retained"
                        else->"Next page unavailable · existing results retained"
                    }
                    retainWeb(request.query)
                }
            }finally{if(request.generation==generation.get())loading=false}
        }
    }
    suspend fun providerPage(query:String,mode:Int,page:Int,token:Int){
        check(mode!=8) // Public web uses its own exact ordinal, not a category page number.
        if (AdaptiveProviderActions.supports(query)) {
            val cursor = providerCursor
            val provider = providerSource
            val main = Handler(Looper.getMainLooper())
            val discovery = runInterruptible(Dispatchers.IO) {
                if(page==0)AdaptiveProviderActions.enroll(ctx,query,
                    requireNotNull(providerArea){"Select a content module"}) { phase ->
                    main.post { if (token == generation.get()&&loading) status = AdaptiveProviderActions.statusLabel(phase) }
                } else AdaptiveProviderActions.next(ctx, requireNotNull(provider), requireNotNull(cursor))
            }
            if (token != generation.get()) return
            val before=hits.size
            hits = (hits + discovery.entries.map { it.nexusEntry() }).distinctBy { it.web }
            autoContinue=hits.size>before
            providerSource = discovery.source
            providerVisited = providerVisited + (if(page==0)discovery.source else requireNotNull(cursor))
            val repeated = discovery.next?.let { it in providerVisited } == true
            providerCursor = discovery.next.takeUnless { repeated }
            providerCount = 1
            moreOnline = providerCursor != null
            searchPage = page
            completedQuery = query
            completedMode = mode
            status = "${discovery.area} · ${hits.size} titles indexed" +
                if(discovery.continuationBlocked)" · ${AdaptiveProviderActions.CONTINUATION_BLOCKED}"
                else if(repeated)" · repeated catalogue cursor; coverage incomplete"
                else if(moreOnline)" · more catalogue pages available" else ""
            return
        }
        fun decode(a:JSONArray):List<NexusUnifiedEntry> = (0 until a.length()).mapNotNull{i->
            val j=a.optJSONObject(i)?:return@mapNotNull null
            val url=j.optString("url")
            if(!url.startsWith("https://")&&!url.startsWith("magnet:"))return@mapNotNull null
            val creators=j.optJSONArray("creators")?:JSONArray()
            val sources=j.optJSONArray("sources")?:JSONArray()
            NexusUnifiedEntry(j.optString("title",url),j.optString("detail",""),
                j.optString("source","Web"),web=url,preview=j.optString("thumbnail").takeIf{it.isNotBlank()},
                area=when(mode){1->"ADULT";2->"HENTAI";3->"GAMES";4->"BOOKS";
                    AsterionSearchHub.COMICS->"COMICS";AsterionSearchHub.MODELS->"ASSETS";else->"VIDEOS"},
                kind=j.optString("kind").ifBlank{if(mode==0)"video" else ""},
                origin=j.optString("referer"),
                filename=j.optString("filename").takeIf{it.isNotBlank()},
                creators=(0 until creators.length()).map{creators.optString(it)}.filter{it.isNotBlank()},
                sources=(0 until sources.length()).map{sources.optString(it)}.filter{it.isNotBlank()}
                    .ifEmpty{listOf(j.optString("source","Web"))})
        }
        fun merge(incoming:List<NexusUnifiedEntry>){
        val indexed=hits.associateByTo(linkedMapOf()){com.azrael.pixivdumpsync.SearchRanking.discoveryKey(it.web.orEmpty())}
        for(result in incoming){
            val key=com.azrael.pixivdumpsync.SearchRanking.discoveryKey(result.web.orEmpty())
            val prior=indexed[key]
            indexed[key]=prior?.copy(
                preview=prior.preview?:result.preview,
                creators=(prior.creators+result.creators).distinct(),
                sources=(prior.sources+result.sources+prior.source+result.source).distinct()
            )?:result
        }
        hits=indexed.values.toList()
        }
        val previousRows=hits.toList()
        partialBefore=token to previousRows
        val accepting=java.util.concurrent.atomic.AtomicBoolean(true)
        val main=Handler(Looper.getMainLooper())
        val response=try{
            runInterruptible(Dispatchers.IO){
                AsterionSearchHub.searchForNexusProgress(ctx as Activity,query,mode,page,publicSearchInstance+":"+token){partial->
                    main.post{
                        if(accepting.get()&&token==generation.get()&&loading){
                            merge(decode(partial))
                            status="${hits.size} matches so far · searching remaining sources"
                        }
                    }
                }
            }
        }catch(e:Exception){
            if(token==generation.get())hits=previousRows
            throw e
        }finally{
            accepting.set(false)
            if(partialBefore?.first==token)partialBefore=null
        }
        if(token!=generation.get())return
        val responded=response.optInt("searched")
        val errors=response.optJSONArray("errors")?:JSONArray()
        val pageErrors=(0 until errors.length()).map{errors.optString(it)}.filter{it.isNotBlank()}.distinct()
            .ifEmpty{if(responded==0)listOf("No search route responded") else emptyList()}
        // Even a completely failed initial page belongs to this query;
        // it must remain retryable without clearing previously received items.
        completedQuery=query;completedMode=mode
        coverageByPage=coverageByPage+(page to pageErrors)
        providerErrors=coverageByPage.entries.sortedBy{it.key}.flatMap{(number,failures)->
            failures.map{"Page "+(number+1)+": "+it}
        }
        providerCount=maxOf(providerCount,responded)
        val routes=response.optJSONArray("route_pages")?:JSONArray()
        val positions=com.azrael.pixivdumpsync.SearchIndexCursor.decode(response.optJSONObject(
            com.azrael.pixivdumpsync.SearchIndexCursor.FIELD))
        val observed=(0 until routes.length()).mapNotNull{i->
            val row=routes.optJSONObject(i)?:return@mapNotNull null
            val id=row.optString("id")
            val fingerprint=row.optString("fingerprint")
            if(id.isBlank()||fingerprint.isBlank())return@mapNotNull null
            SearchRoutePage(id,row.optBoolean("paged"),row.optInt("count"),fingerprint,row.optString("label",id),positions[id])
        }
        // A retry can recover a missing route on this page. Keep all earlier
        // successful observations, but replace a route's own retried result.
        routePages=routePages+(page to (routePages[page].orEmpty()+observed)
            .associateBy{it.id}.values.toList())
        val incoming=decode(response.optJSONArray("items")?:JSONArray())
        // Only the final committed search receipt is eligible for acquisition.
        // Partial results were visible progress, never a substituted receipt.
        hits=previousRows
        if(responded==0&&incoming.isEmpty())throw java.io.IOException("No provider responded on page "+(page+1))
        val previous=previousRows.size
        merge(incoming)
        // A filtered or duplicate-only page can still advance an independent
        // publisher route. End it only on actual empty/repeated route evidence.
        // Do not automatically spin through empty pages; the next action stays usable.
        val added=hits.size-previous
        searchPage=maxOf(searchPage,page)
        if(mode<=2||mode==AsterionSearchHub.MODELS)moreOnline=SearchPageCoverage.hasMore(routePages,searchPage)
        else if(mode==4||page==searchPage)moreOnline=response.optBoolean("has_more")
        autoContinue=added>0
        completedQuery=query;completedMode=mode
    }
    fun resultStatus():String{
        val publishers=hits.mapNotNull{entry->entry.web?.let{address->
            runCatching{Uri.parse(address).host?.lowercase(java.util.Locale.ROOT)?.removePrefix("www.")}.getOrNull()
        }}.distinct().size
        val sources=hits.flatMap{it.sources}.distinct().size
        val count=hits.size.toString()+" matches · "+publishers+" publishers · "+sources+" contributing sources"
        return when{
            providerCount==0->"Search unavailable"
            providerErrors.isNotEmpty()->count+" · incomplete source coverage"
            else->count
        }
    }
    fun nextPage(){
        if(loading||!moreOnline||term.trim()!=completedQuery||onlineMode!=completedMode)return
        val token=generation.get()
        loading=true;nextPageFailed=false
        activeSearch=scope.launch{
            try{
                providerPage(completedQuery,completedMode,searchPage+1,token)
                if(token==generation.get() && completedMode!=8 && !AdaptiveProviderActions.supports(completedQuery))status=resultStatus()
            }
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){
                if(token==generation.get()){
                    nextPageFailed=true
                    status="Next page unavailable · existing results retained"
                }
            }
            finally{if(token==generation.get())loading=false}
        }
    }
    fun execute(chosenModule:String?=null,checkedRegistered:Boolean=false){
        val input=term.trim()
        val query=if(input.startsWith("www.",true))"https://$input" else input
        if(query!=input)term=query
        if(ctx is NexusPremiumHomeActivity&&AsterionSearchHub.isDirectAddress(query)&&
            (onlineMode==8||'?' in query||'#' in query)){
            // Never send a selected locator to a search engine, strip its
            // arguments or turn it into a persistent registration.
            reviewVideo=true
            return
        }
        if(onlineMode==8){
            if(!AsterionSearchHub.publicWebQuery(query)){
                status="Enter a search term up to 180 characters. Paste a link by itself in Add a link.";return
            }
            val token=generation.incrementAndGet()
            activeSearch?.cancel()
            onlineQuery="";onlineSession="";hits=emptyList();providerCount=0;providerErrors=emptyList()
            moreOnline=false;nextPageFailed=false;autoContinue=false;completedQuery="";completedMode=-1
            providerFilter="";creatorFilter="";searchPage=-1
            coverageByPage=emptyMap();routePages=emptyMap()
            val request=NexusPublicWebAction(query,token)
            webAction=request
            loadPublicWeb(request)
            return
        }
        if(!AsterionSearchHub.isDirectAddress(query)&&!AsterionSearchHub.publicDraft(query)){
            status="Use 2–180 characters of search text. Paste a link by itself in Add a link."
            return
        }
        if(com.asterion.videoflow.NexusDirectAcquisition.admissionProblem(query)==null&&
            !AdaptiveProviderActions.isMediaDescription(query)){
            // Search itself is not a request to start a transfer.
            if(ctx is NexusPremiumHomeActivity)reviewVideo=true
            else status="Open Add a link in Downloads to confirm the video transfer"
            return
        }
        if(!checkedRegistered&&com.azrael.galleryflow.AdaptiveProviderUrl.parse(query)!=null){
            val token=generation.incrementAndGet()
            activeSearch?.cancel()
            loading=true;status="Checking registered website"
            activeSearch=scope.launch{
                try{
                    val registered=runInterruptible(Dispatchers.IO){
                        AdaptiveProviderActions.registeredWebsite(ctx,query)
                    }
                    if(token!=generation.get())return@launch
                    loading=false
                    if(registered!=null){
                        if(ctx is NexusPremiumHomeActivity&&AdaptiveProviderActions.isRegistration(registered.adapter)&&
                            AcquisitionModule.forAdaptiveArea(registered.moduleArea)!=null){
                            // Revisiting a pending registration is a read, not another enrollment.
                            ctx.openRegisteredWebsite(registered)
                        }else{
                            openedModule=registered.moduleArea
                            openedSource=registered.url
                        }
                        status=""
                    }else{
                        // The completed lookup is no longer an active search.
                        // Continue only the current, unchanged owner request.
                        activeSearch=null
                        execute(chosenModule,true)
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(error:Exception){
                    if(token==generation.get())status="Registered website check failed · retry"
                }finally{if(token==generation.get())loading=false}
            }
            return
        }
        val providerUrl = AdaptiveProviderActions.supports(query)
        val directAddress = AsterionSearchHub.isDirectAddress(query)
        if(directAddress&&ctx is NexusPremiumHomeActivity&&chosenModule==null&&
            (providerUrl||NexusSelectedLink.plan(query).route!=NexusSelectedLink.Route.UNSUPPORTED)){
            reviewVideo=true
            return
        }
        if(providerUrl&&AdaptiveProviderActions.websiteAddress(query)==null){
            status=AdaptiveProviderActions.CLEAN_WEBSITE
            return
        }
        if(providerUrl&&chosenModule==null){
            val requested=query
            AsterionSmartAdd.chooseProviderModule(ctx as Activity){selected->
                if(term.trim()==requested)execute(selected,true)
            }
            return
        }
        providerArea=chosenModule
        if(!providerUrl && !directAddress && query.length !in 2..180){status="Enter 2–180 characters";return}
        val token=generation.incrementAndGet()
        activeSearch?.cancel()
        providerCursor = null
        providerSource = null
        providerVisited = emptySet()
        loading=true;hits=emptyList();providerErrors=emptyList();coverageByPage=emptyMap();routePages=emptyMap();autoContinue=false;providerCount=0;searchPage=-1;moreOnline=false;nextPageFailed=false;providerFilter="";creatorFilter="";completedQuery="";completedMode=-1;status=if(providerUrl)"Discovering provider" else "Searching external providers"
        if(directAddress && !providerUrl){
            loading=false
            val https=com.azrael.galleryflow.AdaptiveProviderUrl.parse(query)
            if(https==null && !query.startsWith("magnet:?xt=urn:btih:",true)){
                status="Enter a public HTTPS provider or supported torrent link"
                return
            }
            val area=when{
                AdultGalleryActions.isAlbum(query,query)->"ARTWORK"
                ApprovedCosplayActions.isApprovedSelection(query)->"COSPLAY"
                SelectedVideoRouter.isSelectedVideo("VIDEOS",query)->"VIDEOS"
                else->null
            }
            if(area!=null && https!=null){
                loading=true
                status="Resolving the selected original"
                val title=https.pathSegments.lastOrNull{it.isNotBlank()}?.replace('-',' ') ?: https.host
                val item=NexusUnifiedEntry(title,"",https.host,web=query,area=area,origin=query)
                activeSearch=scope.launch{
                    try{status=withContext(Dispatchers.IO){acquireNexusEntry(ctx as Activity,item)};onLibraryRefresh()}
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){status=e.message.orEmpty().ifBlank{"Original unavailable"}}
                    finally{if(token==generation.get())loading=false}
                }
            }else{
                status="Opening source"
                try{
                    AsterionSmartAdd.enrollFromSearch(ctx as Activity,query,{message->
                        if(token==generation.get())status=message
                    },onLibraryRefresh)
                }catch(e:Exception){status=e.message.orEmpty().ifBlank{"Source could not be opened"}}
            }
            return
        }
        val requestedMode=onlineMode
        if(!providerUrl&&!directAddress){
            // One textual acquisition search uses independent retained
            // catalogue and public-category cursors. No adaptive enrollment
            // or network query is initiated by the private Library pane.
            val retained=try{com.azrael.pixivdumpsync.NexusPublicSearchJournal.newSession(ctx,query,requestedMode)}
                catch(e:Exception){loading=false;status=e.message?:"External search request could not be retained";return}
            onlineQuery=query;onlineSession=retained.id;onlineLaunch=true;onlineRequest++;onlineSearching=false
            loading=false;status=""
            return
        }
        activeSearch=scope.launch{
            try{
                providerPage(query,requestedMode,0,token)
                if(token==generation.get() && !providerUrl)status=resultStatus()
            }catch(e:Exception){
                if(e is CancellationException)throw e
                if(token==generation.get())status=if(providerUrl)
                    AdaptiveProviderActions.statusLabel(e.message)
                    else {
                        completedQuery=query;completedMode=requestedMode
                        if(coverageByPage[0].isNullOrEmpty()){
                            coverageByPage=coverageByPage+(0 to listOf(e.message?:"Search request failed"))
                            providerErrors=coverageByPage.values.flatten()
                        }
                        "External search unavailable · retry from Sources"
                    }
            }finally{if(token==generation.get())loading=false}
        }
    }
    fun retryIncomplete(){
        if(loading||completedQuery.isBlank()||completedQuery!=term.trim()||onlineMode!=completedMode)return
        val retryPages=coverageByPage.filterValues{it.isNotEmpty()}.keys.sorted()
        if(retryPages.isEmpty())return
        val token=generation.get()
        val originalPage=searchPage
        val originalMore=moreOnline
        val requestedQuery=completedQuery
        val requestedMode=completedMode
        loading=true;nextPageFailed=false
        activeSearch=scope.launch{
            try{
                for(page in retryPages.take(4)){
                    if(token!=generation.get())break
                    try{providerPage(requestedQuery,requestedMode,page,token)}
                    catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){/* Existing results and unresolved routes stay visible. */}
                }
                if(token==generation.get()){
                    searchPage=maxOf(originalPage,searchPage)
                    moreOnline=if(requestedMode<=2||requestedMode==AsterionSearchHub.MODELS)
                        SearchPageCoverage.hasMore(routePages,searchPage)
                        else originalMore||moreOnline
                    status=resultStatus()
                }
            }finally{if(token==generation.get())loading=false}
        }
    }
    fun invalidateSearch(){
        webMemory.clear()
        webAction=null;publicWebProblem=null
        onlineQuery="";onlineSession="";onlineLaunch=false;onlineSearching=false
        generation.incrementAndGet();activeSearch?.cancel();loading=false;hits=emptyList();providerErrors=emptyList();coverageByPage=emptyMap();routePages=emptyMap();autoContinue=false;providerCount=0
        providerCursor = null
        providerSource = null
        providerVisited = emptySet()
        moreOnline=false;nextPageFailed=false;providerFilter="";creatorFilter="";completedQuery="";completedMode=-1;status=""
    }
    fun submit(){execute()}
    LaunchedEffect(onlineQuery,onlineSession,onlineMode){
        if(onlineMode!=8&&onlineQuery.isBlank()){
            try{
                retainedPublic=withContext(Dispatchers.IO){com.azrael.pixivdumpsync.NexusPublicSearchJournal.lastSession(ctx.applicationContext)}
                retainedPublicProblem=""
            }catch(e:CancellationException){throw e}
            catch(e:Exception){retainedPublic=null;retainedPublicProblem=e.message?:"Retained external search unavailable"}
        }else{retainedPublic=null;retainedPublicProblem=""}
    }
    if(reviewVideo&&ctx is NexusPremiumHomeActivity){
        NexusAcquireDialog(
            initialAddress=term.trim().let(ctx.searchLinkDraft::prefill).takeIf{it.length<=4096}.orEmpty(),
            draft=ctx.searchLinkDraft,
            onCancel={ctx.searchLinkDraft.discard();reviewVideo=false},
            onDownloads={id->ctx.searchLinkDraft.discard();reviewVideo=false;term="";ctx.openDirectDownload(id)},
            onWebsite={site->ctx.searchLinkDraft.discard();reviewVideo=false;term="";ctx.openAcceptedWebsite(site)},
            onRetained={site->ctx.searchLinkDraft.discard();reviewVideo=false;term="";ctx.openRegisteredWebsite(site)})
    }
    if(openedSource!=null){
        val source=openedSource!!
        androidx.activity.compose.BackHandler{openedSource=null}
        Column(Modifier.fillMaxSize()){
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick={openedSource=null}){Text("Back to search")}
                Text(SiteControls.key(source),modifier=Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            Box(Modifier.weight(1f)){
                NexusAcquisitionCatalog(false,onLibraryRefresh,openedModule,source)
            }
        }
        return
    }
    val focus=LocalFocusManager.current
    var modesOpen by remember{mutableStateOf(false)}
    var sourcesOpen by remember{mutableStateOf(false)}
    var diagnostics by remember{mutableStateOf(false)}
    var manageWatches by remember{mutableStateOf(false)}
    var watchRevision by remember{mutableIntStateOf(0)}
    if(manageWatches)WatchedSearchesDialog{manageWatches=false;watchRevision++}
    val modes=listOf(8 to "Web",NexusOnlineFederationPolicy.ALL to "All content",0 to "Videos",1 to "Adult videos",2 to "Animation videos",3 to "Games",4 to "Books",
        AsterionSearchHub.COMICS to "Comics",AsterionSearchHub.MODELS to "3D assets")
    val providers=hits.flatMap{it.sources}.distinct().sorted()
    val creators=remember(hits){
        hits.asSequence().flatMap{NexusOnlineFederationPolicy.displayCredits(it).asSequence()}
            .distinctBy(NexusOnlineFederationPolicy::creditLabelKey)
            .sortedBy(NexusOnlineFederationPolicy::creditLabelKey).toList()
    }
    val shown=remember(hits,providerFilter,creatorFilter){
        hits.filter{row->
            (providerFilter.isBlank()||providerFilter in row.sources) &&
                (creatorFilter.isEmpty()||NexusOnlineFederationPolicy.displayCredits(row)
                    .any{NexusOnlineFederationPolicy.creditLabelKey(it)==creatorFilter})
        }
    }
    val requestGeneration=generation.get()
    val visibleWebAction=webAction?.takeIf{it.matches(term,onlineMode,requestGeneration)}
    val selectionId=remember(requestGeneration,providerFilter,creatorFilter){java.util.UUID.randomUUID().toString()}
    val visibleSelectionId by rememberUpdatedState(selectionId)
    val visibleHits by rememberUpdatedState(shown)
    fun submitOrStop(){
        if(onlineSearching){onlineStop++}
        else if(loading){
            partialBefore?.takeIf{it.first==generation.get()}?.let{hits=it.second}
            partialBefore=null
            val stopped=generation.incrementAndGet()
            activeSearch?.cancel();loading=false;status="Search stopped"
            webAction=webAction?.copy(generation=stopped,retry=true)
            webAction?.takeIf{it.matches(term,onlineMode,stopped)}?.let{retainWeb(it.query)}
        }else{focus.clearFocus();submit()}
    }
    val searching=loading||onlineSearching
    val currentMode=modes.firstOrNull{it.first==onlineMode}?.second?:"Web"
    Column(Modifier.fillMaxSize()){
        // One search bar with a visible scope and a single action. Technical
        // coverage, filters and watches are secondary, not permanent chrome.
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=8.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(value=term,onValueChange={if(it!=term){term=it;invalidateSearch()}},singleLine=true,
                placeholder={Text(if(onlineMode==8)"Search the web" else "Search ${currentMode.lowercase()}",color=C_MUTED)},
                modifier=Modifier.weight(1f),shape=RoundedCornerShape(16.dp),
                colors=OutlinedTextFieldDefaults.colors(focusedBorderColor=C_SILVER,unfocusedBorderColor=C_BORDER,
                    focusedTextColor=C_TEXT,unfocusedTextColor=C_TEXT,
                    focusedContainerColor=C_CARD,unfocusedContainerColor=C_CARD),
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={if(!searching){focus.clearFocus();submit()}}),
                trailingIcon={
                    if(term.isNotBlank()&&!searching)
                        NexusFloatingAction("Close","Clear search"){term="";invalidateSearch()}
                })
            Button(onClick=::submitOrStop,enabled=searching||term.isNotBlank(),
                shape=RoundedCornerShape(14.dp),contentPadding=PaddingValues(horizontal=16.dp,vertical=14.dp),
                modifier=Modifier.heightIn(min=52.dp)){
                Text(if(searching)"Stop" else "Search",fontWeight=FontWeight.Medium)
            }
        }
        Row(Modifier.fillMaxWidth().padding(start=12.dp,end=12.dp,bottom=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Box{
                OutlinedButton(onClick={modesOpen=true},shape=RoundedCornerShape(18.dp),
                    border=BorderStroke(1.dp,C_BORDER),contentPadding=PaddingValues(horizontal=14.dp,vertical=7.dp)){
                    Text(currentMode+" ▾",fontSize=13.sp,fontWeight=FontWeight.Medium)
                }
                DropdownMenu(expanded=modesOpen,onDismissRequest={modesOpen=false}){
                    modes.forEach{(mode,label)->DropdownMenuItem(text={Text(label)},onClick={
                        if(onlineMode!=mode){onlineMode=mode;invalidateSearch()};modesOpen=false
                    },trailingIcon={if(onlineMode==mode)Text("✓",color=C_SILVER)})}
                    HorizontalDivider()
                    DropdownMenuItem(text={Text("Watched searches")},onClick={modesOpen=false;manageWatches=true})
                }
            }
            if(providers.isNotEmpty()||creators.isNotEmpty()){
                Box{
                    TextButton(onClick={sourcesOpen=true}){
                        Text(if(providerFilter.isNotBlank()||creatorFilter.isNotBlank())"Filtered ▾" else "Filter ▾",fontSize=13.sp)
                    }
                    DropdownMenu(expanded=sourcesOpen,onDismissRequest={sourcesOpen=false}){
                        DropdownMenuItem(text={Text("Clear filters")},onClick={
                            providerFilter="";creatorFilter="";sourcesOpen=false
                        })
                        providers.forEach{provider->DropdownMenuItem(text={Text(provider)},onClick={providerFilter=provider;sourcesOpen=false})}
                        creators.forEach{creator->DropdownMenuItem(text={Text(creator)},onClick={
                            creatorFilter=NexusOnlineFederationPolicy.creditLabelKey(creator);sourcesOpen=false
                        })}
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if((onlineQuery.isBlank()||onlineSession.isBlank())&&(providerCount>0||providerErrors.isNotEmpty()||publicWebProblem!=null))
                TextButton(onClick={diagnostics=true}){Text("Sources",fontSize=12.sp)}
        }
        if(loading)LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal=12.dp).height(2.dp))
        if(status.isNotBlank()&&(onlineQuery.isBlank()||onlineSession.isBlank())){
            Text(status,color=C_MUTED,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis,
                modifier=Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=5.dp).semantics{liveRegion=LiveRegionMode.Polite})
        }
        if(onlineQuery.isNotBlank()&&onlineSession.isNotBlank()){
            Box(Modifier.weight(1f).fillMaxWidth()){
                key(onlineQuery,onlineRequest,onlineMode,onlineSession){
                    NexusOnlineFederation(onlineQuery,onlineMode,onlineSession,onlineLaunch,onlineStop,
                        onLaunchConsumed={onlineLaunch=false},onBusy={onlineSearching=it},onLibraryRefresh=onLibraryRefresh,
                        watchRevision=watchRevision,onRoute=onRoute,
                        onPublicWeb={id,category,query->
                            if(!loading&&!onlineSearching&&onlineSession==id&&onlineMode==category&&
                                onlineQuery==query&&term.trim()==query&&AsterionSearchHub.watchable(query)){
                                onlineMode=8;invalidateSearch();submit()
                            }
                        },
                        isCurrent={id,category->onlineSession==id&&onlineMode==category&&onlineQuery==term.trim()})
                }
            }
        }
        if(onlineQuery.isBlank()||onlineSession.isBlank()){
        NexusOriginalNotice(admission,NexusOriginalAdmission.Surface.Search,onRoute,selectionId)
        retainedPublic?.takeIf{onlineMode!=8}?.let{retained->
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("Retained external search",fontSize=12.sp,color=C_MUTED)
                    Text(retained.query,maxLines=2,overflow=TextOverflow.Ellipsis)
                }
                TextButton(enabled=!loading&&!onlineSearching,onClick={
                    invalidateSearch();term=retained.query;onlineMode=retained.mode
                    onlineQuery=retained.query;onlineSession=retained.id;onlineLaunch=false
                    onlineRequest++
                }){Text("Resume")}
            }
        }
        if(retainedPublicProblem.isNotBlank())Text(retainedPublicProblem,color=C_MUTED,fontSize=12.sp,modifier=Modifier.padding(8.dp))
        val resultGrid=rememberLazyStaggeredGridState()
        val lastResult by remember{derivedStateOf{resultGrid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
        LaunchedEffect(lastResult,shown.size,loading,moreOnline,nextPageFailed,autoContinue){
            if(autoContinue&&lastResult>=0&&lastResult>=shown.lastIndex-3&&moreOnline&&!loading&&!nextPageFailed)nextPage()
        }
        LazyVerticalStaggeredGrid(state=resultGrid,columns=StaggeredGridCells.Adaptive(156.dp),modifier=Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement=Arrangement.spacedBy(10.dp),verticalItemSpacing=10.dp,
            contentPadding=PaddingValues(horizontal=12.dp,vertical=10.dp)){
            if(shown.isEmpty()&&!loading&&visibleWebAction==null&&!moreOnline)item(span=StaggeredGridItemSpan.FullLine){
                Column(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=36.dp),
                    horizontalAlignment=Alignment.CenterHorizontally){
                    Text(if(term.isBlank())"Search" else if(status.isBlank())"No results yet" else "No results to display",
                        fontSize=20.sp,fontWeight=FontWeight.Medium,color=C_TEXT)
                    Text(if(term.isBlank())"Choose a scope and enter a title, name or keyword."
                        else if(status.isBlank())"Press Search to look for matching sources."
                        else "You can change your query or search scope.",
                        color=C_MUTED,fontSize=13.sp,modifier=Modifier.padding(top=6.dp))
                }
            }
            staggeredItems(shown,key={entry->
                // A lazy item's saveable key must not retain an exact public link.
                if(entry.kind=="public_web")NexusOriginalStore.sourceKey("public-web:"+entry.web.orEmpty()) else entry.web!!
            },span={entry->
                if(entry.kind=="public_web"||NexusOnlineFederationPolicy.video(entry))StaggeredGridItemSpan.FullLine else StaggeredGridItemSpan.SingleLane
            }){item->
                if(item.kind=="public_web"){
                    val publisher=remember(item){KeywordSources.generalPublisherUrl(item.web.orEmpty())}
                    val destination=remember(item){KeywordSources.publicWebBrowserDestination(item.web.orEmpty(),item.source)}
                    val linked=remember(item){NexusPublicWebAction.linkedFile(item)}
                    fun openWeb(){
                        if(destination!=null)runCatching{ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(destination)))}
                            .onFailure{status="No application can open this webpage"}
                    }
                    Surface(modifier=Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .clickable(enabled=destination!=null,onClickLabel="Open webpage",onClick=::openWeb),
                        color=C_CARD,shape=RoundedCornerShape(14.dp),border=BorderStroke(1.dp,C_BORDER)){
                        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                            Text(publisher?.let{Uri.parse(it).host}.orEmpty().ifBlank{"Brave Web"},
                                color=C_MUTED,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(item.title,color=C_TEXT,fontWeight=FontWeight.SemiBold,fontSize=16.sp,
                                lineHeight=21.sp,maxLines=3,overflow=TextOverflow.Ellipsis)
                            if(item.detail.isNotBlank())Text(item.detail,color=C_MUTED,fontSize=13.sp,
                                lineHeight=18.sp,maxLines=3,overflow=TextOverflow.Ellipsis)
                            if(linked!=null||publisher!=null&&ctx is NexusPremiumHomeActivity){
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                                    if(linked!=null)TextButton(enabled=!admission.pending,onClick={
                                        admission.submit(scope,ctx as Activity,NexusOriginalAdmission.Surface.Search,
                                            linked,searchId=selectionId,stillCurrent={
                                                generation.get()==requestGeneration&&visibleSelectionId==selectionId&&
                                                    onlineMode==8&&onlineSession.isBlank()&&item in visibleHits
                                            }){onLibraryRefresh()}
                                    }){Text("Save original",maxLines=1,overflow=TextOverflow.Ellipsis)}
                                    if(publisher!=null&&ctx is NexusPremiumHomeActivity)TextButton(onClick={
                                        if(publisher.toByteArray(Charsets.UTF_8).size>=4096)
                                            status="Open the publisher page instead."
                                        else ctx.reviewLink(publisher)
                                    }){Text("Review link")}
                                }
                            }
                        }
                    }
                }else NexusExternalSearchTile(item){
                    if(loading&&partialBefore?.second?.none{it.web==item.web}==true){
                        status="Search is receiving results; wait for this page to finish."
                        return@NexusExternalSearchTile
                    }
                    if(item.web!=null)admission.submit(scope,ctx as Activity,NexusOriginalAdmission.Surface.Search,
                        item,searchId=selectionId,stillCurrent={
                            generation.get()==requestGeneration&&visibleSelectionId==selectionId&&
                                onlineSession.isBlank()&&item in visibleHits
                        }){onLibraryRefresh()}
                }
            }
            if(visibleWebAction!=null)item(span=StaggeredGridItemSpan.FullLine){
                TextButton(onClick={loadPublicWeb(visibleWebAction)},enabled=!loading,modifier=Modifier.fillMaxWidth()){
                    Text(when{
                        loading->"Loading…"
                        visibleWebAction.retry->"Retry this web page"
                        nextPageFailed->"Retry next page"
                        else->"More results"
                    })
                }
            }else if(moreOnline&&term.trim()==completedQuery&&onlineMode==completedMode)item(span=StaggeredGridItemSpan.FullLine){
                TextButton(onClick={nextPage()},enabled=!loading,modifier=Modifier.fillMaxWidth()){
                    Text(if(loading)"Loading…" else if(nextPageFailed)"Retry next page" else "More results")
                }
            }
        }
        }
    }
    if(diagnostics)AlertDialog(onDismissRequest={diagnostics=false},title={Text("Search sources")},
        text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())){
            if(onlineMode==8)publicWebProblem?.let{problem->
                Text(problem.explanation,color=MaterialTheme.colorScheme.error)
            }
            Text("$providerCount search routes responded on the most covered page")
            Text("${hits.flatMap{it.sources}.distinct().size} sources contributed visible matches")
            routePages.toSortedMap().forEach{(page,observed)->
                Text("Page "+(page+1),fontWeight=FontWeight.Medium,modifier=Modifier.padding(top=10.dp))
                observed.forEach{route->
                    Text(route.label+" · "+route.count+" indexed candidates"+
                        if(route.paged)"" else " · single or final page",color=C_MUTED,fontSize=12.sp)
                }
            }
            if(providerErrors.isNotEmpty())Text("Results are incomplete",color=MaterialTheme.colorScheme.error)
            providerErrors.forEach{Text(it,color=C_MUTED,modifier=Modifier.padding(top=8.dp))}
        }},confirmButton={
            if(onlineMode==8){
                if(visibleWebAction!=null&&(visibleWebAction.retry||nextPageFailed))
                    TextButton(enabled=!loading,onClick={diagnostics=false;loadPublicWeb(visibleWebAction)}){
                        Text(if(visibleWebAction.retry)"Retry this web page" else "Retry next page")
                    }
            }else TextButton(enabled=!loading&&completedQuery.isNotBlank()&&coverageByPage.values.any{it.isNotEmpty()},
                onClick={diagnostics=false;retryIncomplete()}){Text("Retry incomplete search")}
        },dismissButton={TextButton(onClick={diagnostics=false}){Text("Close")}})

}


@Composable
internal fun NexusSearchTile(entry:NexusUnifiedEntry,onDismissRecommendation:(()->Unit)?=null,
                             onPreferRecommendation:(()->Unit)?=null,action:()->Unit){
    NexusSearchTileBody(entry,onDismissRecommendation,onPreferRecommendation,false,action)
}

@Composable
internal fun NexusExternalSearchTile(entry:NexusUnifiedEntry,action:()->Unit){
    NexusSearchTileBody(entry,null,null,true,action)
}

/** The authentic poster is only a preview, not the result's identity. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NexusSearchTileBody(entry:NexusUnifiedEntry,onDismissRecommendation:(()->Unit)?,
                                onPreferRecommendation:(()->Unit)?,external:Boolean,action:()->Unit){
    val activity=LocalContext.current as Activity
    val video=NexusOnlineFederationPolicy.video(entry)
    val recommendation=onDismissRecommendation!=null||onPreferRecommendation!=null
    val sourceAction=if(recommendation)"Why this suggestion?" else "Source details"
    val safeTitle=remember(entry){NexusOnlineFederationPolicy.displayTitle(entry)}
    val cover=entry.area in setOf("BOOKS","COMICS")
    var menu by remember(entry.web){mutableStateOf(false)}
    var details by remember(entry.web){mutableStateOf(false)}
    fun choose(){
        if(!entry.reviewCurrentPost){action();return}
        // Review the stable post only. Do not announce a successful
        // transfer, guess which expiring link to use, or enqueue a job.
        val post=entry.web
        if(activity is NexusPremiumHomeActivity&&post!=null&&post.toByteArray(Charsets.UTF_8).size<4096&&
            AsterionSearchHub.stablePublicLink(post)&&!com.azrael.pixivdumpsync.ProviderRetirement.isRetired(post)){
            activity.reviewLink(post)
        }else android.widget.Toast.makeText(activity,"Open the publisher and choose a current file in Add link.",
            android.widget.Toast.LENGTH_LONG).show()
    }
    Surface(Modifier.fillMaxWidth().clip(RoundedCornerShape(if(external)14.dp else 8.dp)).combinedClickable(
        onClick=::choose,onClickLabel=if(entry.reviewCurrentPost)"Review current files" else "Acquire original",
        onLongClick={menu=true},onLongClickLabel="Content options"),
        color=C_CARD,shape=RoundedCornerShape(if(external)14.dp else 8.dp),
        border=if(external)BorderStroke(1.dp,C_BORDER)else null){
        val visual=video||!entry.preview.isNullOrBlank()
        val hidden=visual&&entry.creatorCardHidden()
        @Composable fun preview(frame:Modifier){
                val ratio=if(video)16f/9f else if(cover).72f else 1f
                BoxWithConstraints(frame.aspectRatio(ratio)
                    .background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
                    val density=LocalDensity.current
                    val requested=with(density){maxOf(maxWidth,maxHeight).roundToPx()}
                    var previewState by remember(entry.preview,entry.web,requested){mutableStateOf(RemotePreviewState.LOADING)}
                    key(entry.preview,entry.web,entry.origin,entry.kind,requested){
                        AndroidView(factory={context->android.widget.ImageView(context).apply{
                            scaleType=android.widget.ImageView.ScaleType.FIT_CENTER
                            contentDescription=if((external||recommendation)&&video)null else safeTitle
                            if(AdaptiveProviderActions.isItem(entry.kind))
                                RemoteImageLoader.loadAdaptive(context,this,entry.preview,entry.origin,entry.web.orEmpty(),
                                    requestedPx=requested,onState={previewState=it})
                            else if(video)com.azrael.pixivdumpsync.VideoSearchPreviews.display(activity,this,entry.preview,entry.web,
                                requestedPx=requested,onState={previewState=it})
                            else RemoteImageLoader.load(context,this,entry.preview,entry.web?:entry.origin,
                                requestedPx=requested,onState={previewState=it})
                        }},modifier=Modifier.fillMaxSize())
                    }
                    if(previewState!=RemotePreviewState.READY)Column(
                        Modifier.padding(8.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Text(if(previewState==RemotePreviewState.LOADING)"Loading preview" else "Preview unavailable",
                            color=C_MUTED,fontSize=11.sp)
                        if(!((external||recommendation)&&video)&&previewState==RemotePreviewState.UNAVAILABLE)Text(safeTitle,color=C_TEXT,fontSize=12.sp,
                            maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                }
        }
        if(entry.reviewCurrentPost){
            Column(Modifier.padding(8.dp)){
                if(!hidden&&entry.preview?.let(AsterionSearchHub::stablePublicLink)==true)
                    preview(Modifier.fillMaxWidth())
                Text(safeTitle,color=C_TEXT,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text("Review current files",color=C_SILVER,fontSize=12.sp)
                if(hidden)Text("Previews hidden",color=C_MUTED,fontSize=11.sp)
            }
        }else if((external||recommendation)&&video){
            // A successfully loaded poster can still be blurred by the publisher.
            // Keep the text beside it; never unmask, re-fetch or infer the pixels.
            val identity=remember(entry.title,entry.source,entry.web){
                NexusOnlineFederationPolicy.videoIdentity(entry)
            }
            Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                if(!hidden)preview(Modifier.widthIn(max=480.dp).fillMaxWidth(.42f).clip(RoundedCornerShape(6.dp)))
                Column(Modifier.weight(1f).padding(start=if(hidden)0.dp else 10.dp)){
                    Text(identity.first,color=C_TEXT,fontWeight=FontWeight.Medium,fontSize=14.sp,
                        maxLines=3,overflow=TextOverflow.Ellipsis)
                    Text(identity.second,color=C_SILVER,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                    if(hidden)Text("Previews hidden",color=C_MUTED,fontSize=11.sp)
                }
            }
        }else if(hidden){
            Column(Modifier.padding(8.dp)){
                Text(safeTitle,color=C_TEXT,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text("Previews hidden",color=C_MUTED,fontSize=11.sp)
            }
        }else if(external){
            Column(Modifier.fillMaxWidth()){
                if(visual)preview(Modifier.fillMaxWidth())
                Column(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=10.dp),
                    verticalArrangement=Arrangement.spacedBy(3.dp)){
                    Text(safeTitle,color=C_TEXT,fontSize=14.sp,fontWeight=FontWeight.Medium,
                        maxLines=3,overflow=TextOverflow.Ellipsis)
                    Text(entry.source,color=C_MUTED,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    if(entry.detail.isNotBlank()&&entry.detail.length<80&&entry.detail!=entry.source)
                        Text(entry.detail,color=C_SILVER,fontSize=11.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                }
            }
        }else if(visual)preview(Modifier.fillMaxWidth())
        else Text(safeTitle,color=C_TEXT,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis,
            modifier=Modifier.padding(6.dp))
        DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
            DropdownMenuItem(text={Text(sourceAction)},onClick={menu=false;details=true})
            if(onPreferRecommendation!=null)DropdownMenuItem(text={Text("More like this")},onClick={
                menu=false;onPreferRecommendation()
            })
            if(onDismissRecommendation!=null)DropdownMenuItem(text={Text("Dismiss recommendation")},onClick={
                menu=false;onDismissRecommendation()
            })
        }
    }
    if(details){
        val (title,labels)=NexusOnlineFederationPolicy.sourceDetails(entry)
        AlertDialog(onDismissRequest={details=false},title={Text(sourceAction)},
            text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(title,color=C_TEXT,fontWeight=FontWeight.Medium)
                labels.forEach{Text(it,color=C_MUTED)}
            }},confirmButton={TextButton(onClick={details=false;choose()}){
                Text(if(entry.reviewCurrentPost)"Review current files" else "Acquire")
            }},
            dismissButton={TextButton(onClick={details=false}){Text("Close")}})
    }
}

internal fun IndexedItem.nexusEntry()=NexusUnifiedEntry(title,
    if(reviewCurrentPost)SourceIndexParser.TEMPORARY_ORIGINAL else if(queued)"Already submitted to native engine" else kind,
    providerName?:source,web=url,
    preview=preview,area=if(com.azrael.pixivdumpsync.RegistrationMedia.mayUseModule(source,area)) area else "ARTWORK",
    kind=kind,origin=if(AdaptiveProviderActions.isItem(kind))source else referer?:source,queued=queued,
    filename=filename,creators=creators,publisherBook=publisherBook,reviewCurrentPost=reviewCurrentPost,
    indexedPublisher=source)

/** Every candidate either reaches an existing original resolver/queue or reports
 * why it cannot be submitted. No browser launch is used as a download result. */
internal suspend fun acquireNexusEntry(activity:Activity,item:NexusUnifiedEntry):String{
    check(!item.reviewCurrentPost){SourceIndexParser.TEMPORARY_ORIGINAL}
    val url=requireNotNull(item.web){"No original source selected"}
    require(!RegistrationMedia.removedGallerySource(url,item.origin,item.indexedPublisher)){
        RegistrationMedia.GALLERY_SOURCE_REMOVED
    }
    require(url.startsWith("https://")||url.startsWith("magnet:?",true)){"Only HTTPS or supported torrent originals"}
    NexusDownloadRecovery.power(activity)
    val requestedArea=item.area.uppercase(java.util.Locale.ROOT)
    val area=com.azrael.pixivdumpsync.SelectedOriginalDestination.areaForUrl(url,requestedArea)
        ?:requestedArea
    val source=item.origin.takeIf{SourceIndexParser.safe(it)}?:url
    item.publisherBook?.let{offer->
        if(item.queued)return "Already submitted. Check Downloads for publication status."
        check(area==requestedArea&&source==item.origin&&item.filename==offer.name){
            "Publisher selection changed. Refresh the catalogue and choose the file again."
        }
        val ownership=runInterruptible(Dispatchers.IO){NexusLibraryOwnership.state(activity.applicationContext,
            NexusLibraryOwnership.Request(area,url,offer.name,item.title))}
        if(ownership==NexusLibraryOwnership.State.OWNED)return "This edition is already in Library"
        val queued=withContext(Dispatchers.IO){
            SourceIndex.submitPublisherBook(activity.applicationContext,IndexedItem(url,item.title,item.preview,source,
                area,item.kind,offer.discoveredAt,false,filename=offer.name,publisherBook=offer))
        }
        return if(queued)"Edition queued for TeraBox · file verification pending" else "This edition is already tracked"
    }
    if (AdaptiveProviderActions.isItem(item.kind))
        return AdaptiveProviderActions.acquire(activity, source, url, item.title)
    if (AdultGalleryActions.isAlbum(source, url))
        return AdultGalleryActions.selectedGallery(activity, source, url, item.title)
    val plan=NexusProviderDispatch.route(url,area,item.kind,item.filename,item.queued,
        recordedOrigin=source,indexedPublisher=item.indexedPublisher)
    if(plan in setOf(NexusProviderDispatch.Route.PUBLIC_FILE,NexusProviderDispatch.Route.MODEL_ORIGINAL)||
        plan==NexusProviderDispatch.Route.WEB_VIDEO&&TeraBoxRemoteOriginals.verifiedPublicFileLink(url)){
        val ownership=runInterruptible(Dispatchers.IO){NexusLibraryOwnership.state(activity.applicationContext,
            NexusLibraryOwnership.Request(area,url,item.filename.orEmpty(),item.title))}
        if(ownership==NexusLibraryOwnership.State.OWNED)return "Already in Library"
    }
    // A public image/video may already be imported in the selected TeraBox
    // account. Never start the parallel Android/provider path on reselection.
    val genericMedia=when{
        area=="ARTWORK"&&plan==NexusProviderDispatch.Route.PUBLIC_FILE->"images"
        area=="VIDEOS"&&plan==NexusProviderDispatch.Route.WEB_VIDEO->"videos"
        else->null
    }
    if(genericMedia!=null&&AsterionSearchHub.stablePublicLink(url)){
        val account=NexusCloudPublication.directDestination(activity)
        if(account!=null){
            val existing=runInterruptible(Dispatchers.IO){
                com.azrael.pixivdumpsync.TeraBoxRemoteQueue(activity.applicationContext).use{cloudQueue->
                    cloudQueue.reopenTrackedSelection(activity.applicationContext,url,genericMedia,account)
                }
            }
            if(existing!=null)return existing.detail
        }
    }
    when(plan){
        NexusProviderDispatch.Route.ALREADY_TRACKED->return "Already submitted. Check Acquisition activity for publication status."
        NexusProviderDispatch.Route.TORRENT->{
            val folder=when(area){"VIDEOS"->"Videos";"BOOKS"->"Books";"ASSETS","KOIKATSU"->"Assets";else->"Games"}
            withContext(Dispatchers.Main){ResourceDownloads.route(activity,url,folder)}
            return "Torrent file selection requested; transfer and security verification pending"
        }
        NexusProviderDispatch.Route.GALLERY->{
            val owner=source.takeIf{ApprovedCosplayActions.isGalleryPage(url)}
                ?:error("Choose the exact publisher gallery, not a preview")
            check(ApprovedCosplayActions.enqueueExactOriginal(activity,owner,url,item.title)){"Gallery original request not accepted"}
            return "Selected gallery queued · original count and verification pending"
        }
        NexusProviderDispatch.Route.BOOK_SERIES->{
            val created=NovelEpubService.enqueue(activity,url,item.title)
            return if(created)"Book archive requested; verification pending" else "Book already tracked"
        }
        NexusProviderDispatch.Route.COMIC_SERIES->{
            require(!ChapterScraper.isSingleChapter(url)){"Select the complete comic series, not one chapter"}
            ChapterQueue(activity).use{it.enqueue(url,item.title)}
            ChapterArchives.start(activity)
            return "Complete comic requested; verification pending"
        }
        NexusProviderDispatch.Route.NATIVE_VIDEO->{
            if(com.asterion.videoflow.HentaiHavenEpisodeSource.isSeries(url)){
                check(withContext(Dispatchers.Main){SelectedVideoRouter.request(activity,url,item.title,area)}){"Selected series is unavailable"}
                return "Choose an episode from this series"
            }
            return runInterruptible(Dispatchers.IO){SelectedVideoRouter.enqueueOriginal(activity.applicationContext,url,item.title)}
        }
        NexusProviderDispatch.Route.WEB_VIDEO->{
            if(area=="VIDEOS"&&item.indexedPublisher==null){
                val shared=com.asterion.videoflow.NexusDirectAcquisitionWorker.submitSharedPublicResult(
                    activity.applicationContext,url,item.title,item.origin,item.filename)
                if(shared!=null)return "Selected video is tracked in Downloads"
            }
            return runInterruptible(Dispatchers.IO){SelectedVideoRouter.enqueueOriginal(activity.applicationContext,url,item.title)}
        }
        NexusProviderDispatch.Route.PUBLIC_FILE,NexusProviderDispatch.Route.MODEL_ORIGINAL->{
            val suggested=com.azrael.pixivdumpsync.SelectedOriginalDestination.filenameForSelection(
                url,item.filename,Uri.parse(url).lastPathSegment?:item.title)
            val name=if(plan==NexusProviderDispatch.Route.MODEL_ORIGINAL)
                com.azrael.pixivdumpsync.ModelOriginalPayloadFormat.filename(activity.applicationContext,url,item.title,suggested)
                else suggested
            val destination=com.azrael.pixivdumpsync.SelectedOriginalDestination.areaForName(name,area)
                ?:area
            val accepted=com.azrael.pixivdumpsync.NexusDownloadStaging.enqueue(
                activity.applicationContext,url,
                com.azrael.pixivdumpsync.ModuleOriginalAgents.folder(destination),
                name,source.takeIf{it.isNotBlank()})
            return if(accepted!=null) "Acquisition queued for TeraBox" else "This original is already tracked"
        }
        NexusProviderDispatch.Route.AUTHORIZED_ITEM->{
            val indexed=IndexedItem(url,item.title,item.preview,source,area,item.kind,System.currentTimeMillis(),false)
            withContext(Dispatchers.Main){AuthenticatedItemDownloader.download(activity,indexed)}
            return "Native original resolution requested; access and verification pending"
        }
    }
}

@Composable
private fun NexusAddWebsite(host:NexusPremiumHomeActivity, close:()->Unit){
    val scope=rememberCoroutineScope()
    // Never persist a private website draft in Android saved state.
    var address by remember{mutableStateOf("")}
    var target by remember{mutableStateOf<String?>(null)}
    var saving by remember{mutableStateOf(false)}
    var failure by remember{mutableStateOf("")}
    AlertDialog(onDismissRequest={if(!saving)close()},title={Text("Add website")},
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            UnifiedField(address,{if(!saving){address=it;failure=""}},"HTTPS website")
            TextButton(enabled=!saving,onClick={
                AsterionSmartAdd.chooseProviderModule(host){target=it;failure=""}
            }){Text(target?.let{AdaptiveProviderRouting.modules[it]}?:"Choose destination")}
            if(failure.isNotEmpty())Text(failure,color=MaterialTheme.colorScheme.error)
        }},
        confirmButton={TextButton(enabled=!saving&&target!=null&&address.isNotBlank(),onClick={
            val area=target?:return@TextButton
            val url=address.trim()
            if(AdaptiveProviderActions.websiteAddress(url)==null){
                failure=AdaptiveProviderActions.CLEAN_WEBSITE
                return@TextButton
            }
            saving=true
            scope.launch{
                try{
                    val site=runInterruptible(Dispatchers.IO){
                        AdaptiveProviderActions.prepareWebsite(host.applicationContext,url,area)
                    }
                    if(!host.isFinishing&&!host.isDestroyed){
                        close()
                        host.openAcceptedWebsite(site)
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(problem:Exception){failure=AdaptiveProviderActions.statusLabel(problem.message)}
                finally{saving=false}
            }
        }){Text(if(saving)"Saving…" else "Add website")}},
        dismissButton={TextButton(enabled=!saving,onClick=close){Text("Cancel")}})
}

@Composable
private fun NexusDonorModules(onRoute: (String) -> Unit){
    val context=LocalContext.current
    var adding by remember{mutableStateOf(false)}
    if(adding)NexusAddWebsite(context as NexusPremiumHomeActivity){adding=false}
    var registeredAreas by remember{mutableStateOf(emptySet<String>())}
    var catalogueUnavailable by remember{mutableStateOf(false)}
    val changes=remember{Channel<Unit>(Channel.CONFLATED)}
    DisposableEffect(context){
        val observer=object:ContentObserver(Handler(Looper.getMainLooper())){
            override fun onChange(selfChange:Boolean){changes.trySend(Unit)}
        }
        val registered=runCatching{
            context.contentResolver.registerContentObserver(DownloadStateSignals.catalogUri(context),false,observer)
        }.isSuccess
        changes.trySend(Unit)
        onDispose{if(registered)context.contentResolver.unregisterContentObserver(observer)}
    }
    LaunchedEffect(context){
        for(event in changes){
            var failed=false
            try{
                registeredAreas=withContext(Dispatchers.IO){SourceIndex.websiteModuleAreas(context)}
            }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(_:Exception){failed=true}
            catalogueUnavailable=failed
        }
    }
    val tileWidth=(150f*LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
    LazyVerticalGrid(columns=GridCells.Adaptive(tileWidth),contentPadding=PaddingValues(start=14.dp,end=14.dp,top=8.dp,bottom=12.dp),
        horizontalArrangement=Arrangement.spacedBy(18.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
        if(catalogueUnavailable)item(key="source-retry",span={GridItemSpan(maxLineSpan)}){
            TextButton(onClick={changes.trySend(Unit)}){Text("Website list unavailable · Retry")}
        }
        item(key="websites",span={GridItemSpan(maxLineSpan)}){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                TextButton(onClick={onRoute(AcquisitionModule.Sources.route)}){Text("Manage sources")}
                TextButton(onClick={adding=true}){Text("Add website")}
            }
        }
        items(AcquisitionModule.visible(registeredAreas),key={it.name}){ module ->
            Column(Modifier.fillMaxWidth().heightIn(min=96.dp)
                .clickable(onClickLabel="Open "+module.title){onRoute(module.route)}
                .padding(top=12.dp,bottom=2.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    Icon(painterResource(module.symbol),contentDescription=null,
                        modifier=Modifier.size(24.dp),tint=NexusVisual.accent)
                    Text(module.title,color=C_TEXT,style=MaterialTheme.typography.titleMedium)
                }
                Text(module.summary,color=C_MUTED,style=MaterialTheme.typography.bodySmall,
                    modifier=Modifier.padding(bottom=6.dp))
                HorizontalDivider(color=C_BORDER)
            }
        }
    }
}

/** Restore only the original saved registration. A removed or reassigned
 * selection never falls back to another source on the same host. */
@Composable
private fun NexusFocusedIndexedCatalogue(area:String,focus:String,onLibraryRefresh:()->Unit){
    val app=LocalContext.current.applicationContext
    var retry by remember{mutableIntStateOf(0)}
    val result by produceState<Result<IndexedSource?>?>(null,area,focus,retry){
        value=null
        value=try{
            Result.success(runInterruptible(Dispatchers.IO){
                NexusWebsiteOpen.exactIndexed(SourceIndex.status(app,area),area,focus)
            })
        }catch(cancelled:CancellationException){throw cancelled}
        catch(failure:Exception){Result.failure(failure)}
    }
    val site=result?.getOrNull()
    if(site!=null){
        NexusAcquisitionCatalog(false,onLibraryRefresh,area,site.url)
    }else if(result==null)LinearProgressIndicator(Modifier.fillMaxWidth())
    else Column(Modifier.padding(16.dp)){
        Text("The selected saved website is unavailable.",color=C_MUTED)
        TextButton(onClick={retry++}){Text("Retry saved website")}
    }
}

@Composable
private fun NexusAcquisitionCatalog(suggestions:Boolean,onLibraryRefresh:()->Unit,initialArea:String="ALL",
                                    initialSource:String?=null,onRoute:((String)->Unit)?=null){
    val ctx=LocalContext.current as Activity
    val scope=rememberCoroutineScope()
    val modules=listOf("ADULT" to "Porn","HENTAI" to "Animation","ARTWORK" to "Artwork","VIDEOS" to "Videos","BOOKS" to "Books",
        "COMICS" to "Comics","GAMES" to "Games","ASSETS" to "Assets",
        "AUDIO" to "Audio","COSPLAY" to "Gallery sources","X" to "Social sources",
        "KOIKATSU" to "Character assets")
    var area by rememberSaveable(initialArea){mutableStateOf(if(suggestions)"ALL" else initialArea)}
    var message by remember{mutableStateOf("")}
    val preference=rememberSuggestionFeedback(ctx)
    val admission=rememberOriginalAdmission(ctx)
    val surface=if(suggestions)NexusOriginalAdmission.Surface.Suggestions else NexusOriginalAdmission.Surface.Catalogue
    var acquiring by remember{mutableStateOf(false)}
    var refresh by remember{mutableIntStateOf(0)}
    val querySaver=remember{androidx.compose.runtime.saveable.Saver<String,String>(
        save={it.takeIf{raw->NexusCatalogScope.queryProblem(raw)==null}},
        restore={it.takeIf{raw->NexusCatalogScope.queryProblem(raw)==null}})}
    var catalogQuery by rememberSaveable(stateSaver=querySaver){mutableStateOf("")}
    var queryProblem by rememberSaveable{mutableStateOf<String?>(null)}
    var queryFocused by remember{mutableStateOf(false)}
    var appliedQuery by rememberSaveable(stateSaver=querySaver){mutableStateOf(catalogQuery.trim())}
    val updatingQuery=queryProblem!=null||catalogQuery.trim()!=appliedQuery
    var retryLoad by remember{mutableIntStateOf(0)}
    LaunchedEffect(catalogQuery,queryProblem){
        if(queryProblem!=null)return@LaunchedEffect
        delay(300)
        appliedQuery=catalogQuery.trim()
    }
    // A focused receipt is restored by its one-way website key, not by
    // serializing the exact registered address into the Activity bundle.
    val sourceSelection=if(initialSource==null)rememberSaveable{mutableStateOf<String?>(null)}
        else remember(initialSource){mutableStateOf<String?>(initialSource)}
    var sourceFilter by sourceSelection
    var discovery by rememberSaveable{mutableStateOf(true)}
    var onlineRefresh by remember{mutableStateOf<Job?>(null)}
    var refreshingOnline by remember{mutableStateOf(false)}
    var stoppingOnline by remember{mutableStateOf(false)}
    var watchList by remember{mutableStateOf(false)}
    var onlineMessage by remember{mutableStateOf("")}
    var enrollment by remember{mutableStateOf(false)}
    var directImport by rememberSaveable{mutableStateOf(false)}
    var following by rememberSaveable{mutableStateOf(false)}
    var controls by remember{mutableStateOf(false)}
    var filtersOpen by remember{mutableStateOf(false)}
    var pendingAreaAction by remember{mutableStateOf("")}
    val feedKey=NexusCatalogScope.FeedKey(area,appliedQuery,sourceFilter,discovery,suggestions,refresh)
        .copy(preferenceRevision=if(suggestions)preference.revision else 0)
    var rows by remember(feedKey){mutableStateOf<List<NexusUnifiedEntry>>(emptyList())}
    val displayedFeed by rememberUpdatedState(feedKey)
    val displayedRows by rememberUpdatedState(rows)
    var providers by remember(feedKey){mutableStateOf<List<IndexedSource>>(emptyList())}
    var busy by remember(feedKey){mutableStateOf(true)}
    var catalogPage by remember(feedKey){mutableIntStateOf(0)}
    var catalogueNext by remember(feedKey){mutableStateOf<SourceIndex.NexusCatalogueCursor?>(null)}
    var suggestionNext by remember(feedKey){mutableStateOf<AsterionContentSuggestions.DiscoveryCursor?>(null)}
    var catalogueScanned by remember(feedKey){mutableIntStateOf(0)}
    var discoveryHasMore by remember(feedKey){mutableStateOf(false)}
    var loadFailed by remember(feedKey){mutableStateOf(false)}
    var emptyPageCount by remember(feedKey){mutableIntStateOf(0)}
    var localProfile by remember(feedKey){mutableStateOf(false)}
    var tryingLocal by remember(feedKey){mutableStateOf(false)}
    var loadStopped by remember(feedKey){mutableStateOf(false)}
    var readJob by remember(feedKey){mutableStateOf<Job?>(null)}
    data class FeedBatch(val entries:List<NexusUnifiedEntry>,val sources:List<IndexedSource>,
        val more:Boolean,val next:SourceIndex.NexusCatalogueCursor?=null,val scanned:Int=0,
        val recommendationNext:AsterionContentSuggestions.DiscoveryCursor?=null)
    val torrentFolder=when(area){"BOOKS"->"Books";"VIDEOS"->"Videos";"ASSETS","KOIKATSU"->"Assets";else->"Games"}
    val torrentPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){
            if(!NexusCloudPublication.canPublish(ctx))message="Connect TeraBox first"
            else if(!com.azrael.pixivdumpsync.AppPower.enabled(ctx))message="Resume downloads first"
            else ResourceDownloads.onTorrentPicked(ctx,uri,torrentFolder)
        }
    }
    LaunchedEffect(feedKey,catalogPage,retryLoad){
        val owner=checkNotNull(kotlin.coroutines.coroutineContext[Job])
        readJob=owner
        busy=true;loadFailed=false;loadStopped=false;tryingLocal=false
        val pageNumber=catalogPage
        val first=pageNumber==0
        val cursor=if(first)null else catalogueNext
        val recommendationCursor=if(first)null else suggestionNext
        val previousSources=providers
        val app=ctx.applicationContext
        suspend fun readPage(localOnly:Boolean,timeout:Long):FeedBatch?{
            val cancel=android.os.CancellationSignal()
            return NexusRetainedRead.await(timeout,cancel::cancel,fast=suggestions&&localOnly){
                if(suggestions){
                    val page=AsterionContentSuggestions.discoveryPage(app,feedKey.area,feedKey.query,
                        recommendationCursor,includeConnected=true,signal=cancel,localOnly=localOnly,
                        budgetMs=(timeout-500L).coerceAtLeast(500L))
                    check(page.next==null||page.next!=recommendationCursor){"Recommendation cursor did not advance"}
                    FeedBatch(page.picks.map{it.suggestionEntry()},emptyList(),page.hasMore,
                        scanned=page.scanned,recommendationNext=page.next)
                }else{
                    val page=SourceIndex.nexusCatalogueSlice(app,feedKey.query,feedKey.area,feedKey.source,cursor,signal=cancel)
                    check(page.next==null||page.next!=cursor){"Catalogue cursor did not advance"}
                    val sources=if(first||feedKey.source!=null)SourceIndex.status(app,feedKey.area) else previousSources
                    FeedBatch(page.entries.map{it.nexusEntry()},sources,page.next!=null,page.next,page.scanned)
                }
            }
        }
        try{
            // A reduced profile is safe only at the start of a new scan:
            // never splice results into an existing full-profile cursor.
            val rescue=suggestions&&first&&rows.isEmpty()
            var reduced=recommendationCursor?.localOnly==true
            val normal=readPage(reduced,if(rescue)3000L else 8000L)
            val batch=if(normal!=null)normal else if(rescue&&owner.isActive){
                tryingLocal=true
                reduced=true
                readPage(true,5000L)
            }else null
            if(!owner.isActive||readJob!==owner)return@LaunchedEffect
            if(batch==null){
                message=if(suggestions)"Saved suggestions are taking too long. Retry this page or search separately."
                    else "Saved catalogue took too long to read"
                loadFailed=true
                return@LaunchedEffect
            }
            localProfile=reduced
            val before=if(first)0 else rows.size
            val missing=!suggestions&&feedKey.source!=null&&batch.sources.none{it.url==feedKey.source}
            val combined=when{
                missing->emptyList()
                first||suggestions&&!discovery->batch.entries
                else->rows+batch.entries
            }
            rows=combined.distinctBy{if(suggestions)it.web?.let(SearchRanking::discoveryKey)?:it.title else it.web?:it.title}
            emptyPageCount=if(rows.size==before)(if(first)1 else emptyPageCount+1)else 0
            providers=batch.sources;discoveryHasMore=batch.more&&!missing
            catalogueNext=batch.next.takeUnless{missing};suggestionNext=batch.recommendationNext
            catalogueScanned=(if(first)0 else catalogueScanned)+batch.scanned
            message=""
        }catch(e:Exception){
            if(!owner.isActive)throw e
            if(readJob===owner){
                message=if(suggestions)"Saved suggestions couldn’t be read. Retry this page or search separately."
                    else "The saved catalogue couldn’t be read. Retry this page."
                loadFailed=true
            }
        }finally{
            if(readJob===owner){busy=false;tryingLocal=false;readJob=null}
        }
    }
    DisposableEffect(Unit){onDispose{onlineRefresh?.cancel()}}
    fun refreshDiscovery(){
        if(refreshingOnline){
            stoppingOnline=true
            onlineMessage="Stopping the watched search check…"
            onlineRefresh?.cancel()
            return
        }
        val selectedArea=area
        val name=modules.firstOrNull{it.first==selectedArea}?.second?:"All content"
        onlineMessage="Checking watched searches · "+name
        refreshingOnline=true
        onlineRefresh=scope.launch(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED){
            try{
                val report=NexusSearchTasks.watched.await(40_000L){
                    SourceIndex.refreshNexusDiscovery(ctx,selectedArea)
                }
                if(report==null){
                    onlineMessage="Watched search check timed out. Saved results are kept; retry explicitly."
                    return@launch
                }
                onlineMessage=name+" · "+when{
                    report.alreadyRunning->"A catalog refresh is already active"
                    report.checked==0&&report.failed==0->"No watched searches checked"
                    else->"${report.checked} topic checks · ${report.failed} unavailable"
                }
                if(!report.alreadyRunning&&area==selectedArea&&report.checked+report.failed>0)refresh++
            }catch(cancelled:CancellationException){
                onlineMessage="Check stopped. Previously saved results are still available."
                throw cancelled
            }catch(error:Exception){
                onlineMessage=if(error.message=="Resume downloads first")"Resume downloads before checking watched searches."
                    else "Couldn’t check watched searches. Review the saved searches and try again."
            }finally{refreshingOnline=false;stoppingOnline=false}
        }
    }
    val followingArea=NexusCatalogScope.followingArea(area)
    if(following&&followingArea!=null){
        NexusFollowingPane(followingArea,onBack={following=false;refresh++})
        return
    }

    var localSearch by rememberSaveable(initialSource){mutableStateOf(initialSource!=null)}
    fun toggleSearch(){
        controls=false
        localSearch=!localSearch
        if(!localSearch){catalogQuery="";queryProblem=null;queryFocused=false}
    }
    if(suggestions&&watchList)WatchedSearchesDialog{watchList=false;refresh++}
    if(suggestions)NexusInterestEditor(ctx,preference)
    var providerOptions by remember{mutableStateOf(false)}
    var chosenProvider by remember{mutableStateOf<String?>(null)}
    var assignProvider by remember{mutableStateOf<IndexedSource?>(null)}
    val scoped=providers.filter{sourceFilter==null||it.url==sourceFilter}
    val currentProvider=providers.singleOrNull{it.url==chosenProvider}
    val sourceLabels=remember(providers){com.azrael.pixivdumpsync.SourceIndexPanel.websiteLabels(providers)}
    fun sourceLabel(site:IndexedSource)=sourceLabels[site.url]?:"Selected registration"
    val liveSync=currentProvider?.let{provider->remember(provider.url,refresh){mutableStateOf(SiteControls.sync(ctx,provider.url))}}
    LaunchedEffect(message,onlineMessage){
        val detail=message.ifBlank{onlineMessage}
        if(detail.isNotBlank()&&!busy&&!acquiring&&!refreshingOnline)
            android.widget.Toast.makeText(ctx,detail,android.widget.Toast.LENGTH_SHORT).show()
    }
    val chromeVisible=LocalNexusChromeVisible.current
    LaunchedEffect(chromeVisible){
        if(!chromeVisible){controls=false;filtersOpen=false;providerOptions=false;pendingAreaAction=""}
    }
    Column(Modifier.fillMaxSize()){
        if(suggestions&&area in setOf("ALL","VIDEOS"))NexusEpisodeSuggestionCard(ctx,refresh,!acquiring){onLibraryRefresh()}
        if(chromeVisible)Surface(Modifier.fillMaxWidth(),color=C_CARD){
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
            Text(if(suggestions&&area=="ALL")"Suggestions" else modules.firstOrNull{it.first==area}?.second?:"All sources",
                color=C_TEXT,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
        Box{
            NexusFloatingAction("Filter","Content filter"){pendingAreaAction="";filtersOpen=true}
            DropdownMenu(expanded=filtersOpen,onDismissRequest={filtersOpen=false;pendingAreaAction=""}){
                val choices=if(pendingAreaAction.isNotEmpty())modules else listOf("ALL" to "All content")+modules
                choices.forEach{(id,label)->
                    DropdownMenuItem(text={Text(label)},onClick={
                        filtersOpen=false;area=id;catalogPage=0;sourceFilter=null
                        when(pendingAreaAction){
                            "register"->enrollment=true
                            "acquire"->directImport=true
                        }
                        pendingAreaAction=""
                    })
                }
            }
        }
        Box{
            NexusFloatingAction("More","Content and source options"){controls=true}
            DropdownMenu(expanded=controls,onDismissRequest={controls=false}){
                if(suggestions){
                    DropdownMenuItem(text={Text(if(localSearch)"Clear and close search" else "Search suggestions")},onClick=::toggleSearch)
                    DropdownMenuItem(text={Text("Refresh suggestions")},enabled=!busy,onClick={
                        controls=false;catalogPage=0;retryLoad++
                    })
                    if(onRoute!=null)DropdownMenuItem(text={Text("External search")},onClick={controls=false;onRoute("Search")})
                    DropdownMenuItem(text={Text("My interests")},enabled=!preference.busy,
                        onClick={controls=false;preference.loadInterests(ctx)})
                    DropdownMenuItem(text={Text("Watched searches")},onClick={controls=false;watchList=true})
                    DropdownMenuItem(text={Text(if(refreshingOnline)"Stop check" else "Check watched searches")},
                        enabled=!stoppingOnline&&(!busy||refreshingOnline),onClick={
                        controls=false;refreshDiscovery()
                    })
                }else{
                    DropdownMenuItem(text={Text(if(localSearch)"Clear and close search" else "Search indexed media")},
                        onClick=::toggleSearch)
                    if(sourceFilter!=null)DropdownMenuItem(text={Text("Clear source filter")},onClick={controls=false;sourceFilter=null;catalogPage=0})
                    if(providers.isNotEmpty())DropdownMenuItem(text={Text("Provider options")},onClick={
                        controls=false;chosenProvider=null;providerOptions=true
                    })
                    DropdownMenuItem(text={Text("Register source")},onClick={
                        controls=false
                        if(area=="ALL"||area !in AdaptiveProviderRouting.areas){
                            pendingAreaAction="register";filtersOpen=true
                        }else enrollment=true
                    })
                    DropdownMenuItem(text={Text("Acquire link")},onClick={
                        controls=false
                        if(area=="ALL"){pendingAreaAction="acquire";filtersOpen=true}else directImport=true
                    })
                    if(area in setOf("GAMES","BOOKS","VIDEOS","ASSETS","KOIKATSU"))
                        DropdownMenuItem(text={Text("Import torrent")},onClick={controls=false;torrentPicker.launch(arrayOf("application/x-bittorrent","application/octet-stream"))})
                    if(followingArea!=null)DropdownMenuItem(text={Text("Following")},onClick={controls=false;following=true})
                    DropdownMenuItem(text={Text("Refresh")},enabled=!busy,onClick={
                        // A failed manual read must not discard the last successful page.
                        controls=false;busy=true;catalogPage=0;retryLoad++
                    })
                }
                DropdownMenuItem(text={Text("Manage sources")},onClick={
                    controls=false;com.azrael.pixivdumpsync.SourceIndexPanel.showStatus(ctx,
                        if(area=="ALL")modules.map{it.first} else listOf(area),"Sources")
                })
                if(message.isNotBlank())DropdownMenuItem(text={Text(message)},enabled=false,onClick={})
                if(onlineMessage.isNotBlank())DropdownMenuItem(text={Text(onlineMessage)},enabled=false,onClick={})
            }
            DropdownMenu(expanded=providerOptions,onDismissRequest={providerOptions=false;chosenProvider=null}){
                if(currentProvider==null){
                    providers.forEach{provider->
                        DropdownMenuItem(text={Text(sourceLabel(provider)+" · "+com.azrael.pixivdumpsync.AdaptiveProviderRouting.registrationLabel(provider))},
                            onClick={chosenProvider=provider.url})
                    }
                }else{
                    val provider=currentProvider
                    DropdownMenuItem(text={Text("Back to providers")},onClick={chosenProvider=null})
                    DropdownMenuItem(text={Text(sourceLabel(provider))},enabled=false,onClick={})
                    DropdownMenuItem(text={Text("Catalogue")},onClick={providerOptions=false;sourceFilter=provider.url;catalogPage=0;localSearch=true})
                    DropdownMenuItem(text={Text("Move this registration")},onClick={
                        providerOptions=false;assignProvider=provider
                    })
                    val pending=provider.adapter==AdaptiveProviderActions.PENDING
                    if(pending&&!com.azrael.pixivdumpsync.PendingAdaptation.stopped(provider)){
                        DropdownMenuItem(text={Text("Stop adaptation")},onClick={
                            providerOptions=false
                            com.azrael.pixivdumpsync.SourceIndexPanel.stopRegistered(ctx,provider){refresh++}
                        })
                    }
                    if(AdaptiveProviderActions.canRepair(provider)&&!AdaptiveProviderActions.adaptationRunning(provider)){
                        DropdownMenuItem(text={Text(if(pending)"Retry adaptation" else "Adapt download procedure")},onClick={
                            providerOptions=false
                            com.azrael.pixivdumpsync.SourceIndexPanel.adaptRegistered(ctx,provider){
                                catalogPage=0;refresh++
                            }
                        })
                    }
                    DropdownMenuItem(text={Text("Account")},onClick={
                        providerOptions=false;ctx.startActivity(Intent(ctx,com.azrael.galleryflow.SiteLoginActivity::class.java).putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,provider.url))
                    })
                    DropdownMenuItem(text={Text(if(liveSync?.value==true)"Pause sync for this registration" else "Enable sync for this registration")},enabled=!pending,onClick={
                        providerOptions=false
                        val enabled=liveSync?.value!=true
                        scope.launch{
                            runCatching{withContext(Dispatchers.IO){
                                SiteControls.setSync(ctx,provider.url,enabled)
                                check(SiteControls.applyToEngines(ctx,provider.url))
                            }}.onSuccess{liveSync?.value=enabled;refresh++}.onFailure{refresh++;message="Sync update incomplete. Check this registration and retry."}
                        }
                    })
                    if(provider.adapter==AdaptiveProviderActions.ADAPTER){
                        DropdownMenuItem(text={Text("Backfill this registration")},onClick={
                            providerOptions=false
                            scope.launch{
                                runCatching{withContext(Dispatchers.IO){
                                    AdaptiveProviderActions.backfill(ctx,provider.url)
                                }}.onSuccess{message=it}.onFailure{message="Backfill unavailable. Check this registration and retry."}
                            }
                        })
                    }
                    val nativeCosplay=provider.area=="COSPLAY"&&!AdaptiveProviderActions.isRegistration(provider.adapter)
                    if(!pending){
                        var request by remember(provider.url,refresh){mutableStateOf<Long?>(null)}
                        LaunchedEffect(provider.url,refresh){
                            request=withContext(Dispatchers.IO){
                                runCatching{SourceIndex.catalogueRequest(ctx,provider.url)}.getOrNull()
                            }
                        }
                        request?.let{stamp->
                            DropdownMenuItem(text={Text("Stop this catalogue refresh")},onClick={
                                providerOptions=false
                                scope.launch{
                                    val stopped=withContext(Dispatchers.IO){
                                        runCatching{SourceIndex.stopCatalogue(ctx,provider.url,stamp)}.getOrDefault(false)
                                    }
                                    refresh++
                                    message=if(stopped)"Refresh stopped. Saved pages and sync settings are unchanged."
                                        else "Request changed or ended. Reopen this registration to check."
                                }
                            })
                        }
                    }
                    DropdownMenuItem(text={Text(if(nativeCosplay)"Backfill" else "Refresh catalogue")},enabled=!pending,onClick={
                        providerOptions=false
                        scope.launch{
                            runCatching{withContext(Dispatchers.IO){
                                if(nativeCosplay)ApprovedCosplayActions.backfill(ctx,provider.url)
                                else if(SourceIndex.scanSourceNow(ctx,provider.url,true))"Catalogue refresh requested"
                                else "Refresh not queued · check the registration and download status"
                            }}.onSuccess{refresh++;message=it}.onFailure{message="Source request failed"}
                        }
                    })
                    val summary=if(pending)AdaptiveProviderActions.pendingLabel(provider,com.azrael.pixivdumpsync.AppPower.enabled(ctx))
                    else provider.error?.let{
                        if(AdaptiveProviderActions.isRegistration(provider.adapter))AdaptiveProviderActions.statusLabel(it)
                        else "Check source status"
                    }?:if(provider.historyComplete)"History complete" else "History not complete"
                    DropdownMenuItem(text={Text(provider.discovered.toString()+" indexed · "+summary)},enabled=false,onClick={})
                }
            }
        }
        }
        }
        if(!suggestions&&chromeVisible){
            // Distinguish an unavailable source from an empty local search.
            // These are retained catalogue states; this screen does not probe
            // providers, disclose request URLs or assert original availability.
            val needsAttention=scoped.count{!it.error.isNullOrBlank()}
            val notYetCovered=scoped.count{it.error.isNullOrBlank()&&!it.historyComplete}
            Row(Modifier.fillMaxWidth().padding(start=12.dp,end=8.dp,top=3.dp,bottom=3.dp),
                verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                    Text(when{
                        updatingQuery->"Updating search…"
                        loadFailed&&rows.isEmpty()->"Saved catalogue unavailable"
                        loadFailed->"${rows.size} previous matches · read failed"
                        busy->"Reading saved catalogue"
                        else->"${rows.size} indexed matches"
                    },color=C_TEXT,fontSize=14.sp,fontWeight=FontWeight.Medium)
                    Text(buildList{
                        if(scoped.isNotEmpty())add("${scoped.size} registered source${if(scoped.size==1)"" else "s"}")
                        if(needsAttention>0)add("$needsAttention need attention")
                        if(notYetCovered>0)add("$notYetCovered not fully indexed")
                        if(isEmpty())add(if(busy)"Checking locally saved records" else "Saved catalogue · no live provider check")
                    }.joinToString(" · "),color=C_MUTED,fontSize=11.sp)
                }
                if(needsAttention>0||notYetCovered>0||sourceFilter!=null)TextButton(onClick={
                    providerOptions=false;chosenProvider=null
                    com.azrael.pixivdumpsync.SourceIndexPanel.showStatus(ctx,
                        if(area=="ALL")modules.map{it.first} else listOf(area),"Source status")
                }){Text("Sources")}
            }
        }
        if(suggestions&&busy&&!updatingQuery){
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                Text(when{
                    tryingLocal->"Trying saved interests and searches…"
                    catalogueScanned>0->"Checking more suggestions · $catalogueScanned checked"
                    else->"Checking saved suggestions…"
                },modifier=Modifier.weight(1f),fontSize=13.sp,color=C_MUTED)
                TextButton(enabled=readJob!=null,onClick={
                    readJob?.cancel()
                    loadStopped=true;loadFailed=true;busy=false;message="Suggestion check stopped."
                }){Text("Stop")}
            }
        }else if(suggestions&&localProfile&&!updatingQuery){
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                Text("Using saved interests, preferences and searches only.",modifier=Modifier.weight(1f),
                    fontSize=12.sp,color=C_MUTED)
                TextButton(onClick={catalogPage=0;retryLoad++}){Text("Retry full profile")}
            }
        }
        if(message.isNotBlank()&&!busy&&!acquiring)Text(message,color=C_MUTED,fontSize=12.sp,
            modifier=Modifier.padding(horizontal=12.dp,vertical=4.dp))
        NexusOriginalNotice(admission,surface,onRoute)
        if(suggestions)NexusSuggestionNotice(ctx,preference)
        if(onlineMessage.isNotBlank())Row(Modifier.fillMaxWidth().padding(start=12.dp,end=4.dp),
            verticalAlignment=Alignment.CenterVertically){
            Text(onlineMessage,color=C_MUTED,fontSize=12.sp,modifier=Modifier.weight(1f))
            if(refreshingOnline)TextButton(enabled=!stoppingOnline,onClick=::refreshDiscovery){Text("Stop")}
            else NexusFloatingAction("Close","Close watched search message"){onlineMessage=""}
        }
        if(localSearch&&(chromeVisible||queryFocused||queryProblem!=null))UnifiedField(catalogQuery,{next->
            queryProblem=NexusCatalogScope.queryProblem(next)
            if(queryProblem==null)catalogQuery=next
        },if(suggestions)"Find in retained suggestions" else "Find indexed source media",
            modifier=Modifier.onFocusChanged{queryFocused=it.hasFocus})
        queryProblem?.let{problem->
            Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
                Text(problem,color=NexusVisual.error,fontSize=12.sp,modifier=Modifier.weight(1f))
                TextButton(onClick={catalogQuery=appliedQuery;queryProblem=null}){Text("Keep previous")}
            }
        }
        val feed=key(feedKey){rememberLazyStaggeredGridState()}
        val lastFeed by remember(feed){derivedStateOf{feed.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
        LaunchedEffect(lastFeed,rows.size,discoveryHasMore,busy,feedKey,loadFailed,updatingQuery){
            if((!suggestions||discovery)&&discoveryHasMore&&!busy&&!loadFailed&&
                !updatingQuery&&emptyPageCount<3&&
                (rows.isEmpty()||lastFeed>=rows.lastIndex-4&&lastFeed>=0))catalogPage++
        }
        if(updatingQuery)Box(Modifier.weight(1f).fillMaxWidth()){
            if(queryProblem==null)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        }else LazyVerticalStaggeredGrid(state=feed,columns=StaggeredGridCells.Fixed(2),
            modifier=Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(top=4.dp,bottom=8.dp),
            horizontalArrangement=Arrangement.spacedBy(4.dp),verticalItemSpacing=4.dp){
            staggeredItems(rows,key={it.web?:it.title},span={entry->
                if(NexusOnlineFederationPolicy.video(entry))StaggeredGridItemSpan.FullLine else StaggeredGridItemSpan.SingleLane
            }){entry->
                val source=entry.web
                val dismiss:(()->Unit)?=if(suggestions&&source!=null){
                    {preference.choose(ctx,source,entry.title,false)}
                }else null
                val prefer:(()->Unit)?=if(suggestions&&source!=null){
                    {preference.choose(ctx,source,entry.title,true)}
                }else null
                NexusSearchTile(entry,onDismissRecommendation=dismiss,onPreferRecommendation=prefer){
                    if(!acquiring&&(!suggestions||!preference.busy))admission.submit(scope,ctx,surface,entry,feedKey.area,
                        stillCurrent={!suggestions||displayedFeed==feedKey&&entry in displayedRows}){
                        onLibraryRefresh()
                        if(suggestions)refresh++
                    }
                }
            }
            if(!suggestions&&rows.isEmpty()&&busy)item(span=StaggeredGridItemSpan.FullLine){
                Text("Reading the saved catalogue…",color=C_MUTED,modifier=Modifier.padding(16.dp))
            }
            if(rows.isEmpty()&&!busy)item(span=StaggeredGridItemSpan.FullLine){
                Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(when{
                        suggestions&&loadStopped->"Suggestions paused"
                        suggestions&&loadFailed->"Recommendations unavailable"
                        suggestions&&discoveryHasMore->"No matches in the scanned results"
                        suggestions&&appliedQuery.isNotBlank()->"No suggestions match this filter"
                        suggestions&&area!="ALL"->"No matches in this category"
                        suggestions&&catalogueScanned==0->"Find something you like"
                        suggestions->"No new matches yet"
                        else->NexusCatalogScope.emptyHeading(loadFailed,updatingQuery,
                            discoveryHasMore,scoped.isNotEmpty(),sourceFilter!=null,appliedQuery.isNotBlank())
                    },color=C_TEXT,fontSize=16.sp)
                    if(suggestions&&catalogQuery.isNotBlank())TextButton(onClick={
                        catalogQuery="";catalogPage=0
                    }){Text("Clear suggestion search")}
                    if(suggestions&&!loadFailed&&catalogQuery.isBlank()){
                        if(area!="ALL")TextButton(onClick={area="ALL"}){Text("Show all categories")}
                        if(!discoveryHasMore)
                            Text("Add interests to match titles from your enabled sites, or search once and choose Keep or watch → Keep in Suggestions.",
                                color=C_MUTED,fontSize=13.sp)
                    }
                    if(suggestions){
                        if(onRoute!=null)Button(onClick={onRoute("Search")}){Text("External search")}
                        TextButton(enabled=!preference.busy,onClick={preference.loadInterests(ctx)}){Text("My interests")}
                        TextButton(onClick={watchList=true}){Text("Watched searches")}
                    }
                    if(!suggestions){
                        Text("This is the saved source catalogue, not a live external search.",color=C_MUTED,fontSize=12.sp)
                        TextButton(onClick={com.azrael.pixivdumpsync.SourceIndexPanel.showStatus(ctx,
                            if(area=="ALL")modules.map{it.first} else listOf(area),"Sources")}){Text("Check sources")}
                        if(catalogQuery.isNotBlank()||sourceFilter!=null)TextButton(onClick={
                            catalogQuery="";sourceFilter=null;catalogPage=0
                        }){Text("Clear filters")}
                    }
                }
            }
            if(suggestions&&(loadFailed||discoveryHasMore))item(span=StaggeredGridItemSpan.FullLine){
                TextButton(enabled=!busy,onClick={
                    emptyPageCount=0
                    if(loadFailed)retryLoad++ else catalogPage++
                },modifier=Modifier.fillMaxWidth()){
                    Text(when{busy->"Loading more";loadStopped->"Resume suggestions";loadFailed->"Retry retained recommendations"
                        rows.isEmpty()->"Scan more saved suggestions";else->"More recommendations"})
                }
            }else if(!suggestions&&(loadFailed||discoveryHasMore))item(span=StaggeredGridItemSpan.FullLine){
                TextButton(enabled=!busy&&!updatingQuery,onClick={
                    emptyPageCount=0
                    if(loadFailed)retryLoad++ else catalogPage++
                },modifier=Modifier.fillMaxWidth()){
                    Text(when{busy->"Reading more";loadFailed->"Retry catalogue";else->"Load more indexed files"})
                }
            }
        }
        if(busy||refreshingOnline||acquiring)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
    }
    // Only an explicit website action can cross from acquisition into
    // discovery. The direct original path and Library searches never submit
    // a page automatically; the existing journal owns interrupted indexing.
    fun indexWebsite(owner:NexusPremiumHomeActivity,url:String,target:String,done:()->Unit,
                     failure:(String)->Unit){
        val app=owner.applicationContext
        scope.launch{
            try{
                require(url.length in 1..4095&&'?' !in url&&'#' !in url){"Enter a supported HTTPS website"}
                val receipt=runInterruptible(Dispatchers.IO){
                    AdaptiveProviderActions.prepareWebsite(app,url,target)
                }
                check(!owner.isFinishing&&!owner.isDestroyed){"Website registration retained"}
                done()
                owner.openAcceptedWebsite(receipt)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(problem:Exception){failure(AdaptiveProviderActions.statusLabel(problem.message))}
        }
    }
    if(directImport){
        var address by remember{mutableStateOf("")}
        var name by remember{mutableStateOf("")}
        var error by remember{mutableStateOf("")}
        var directReceipt by rememberSaveable{mutableStateOf<String?>(null)}
        var directConfirmed by rememberSaveable{mutableStateOf(false)}
        AlertDialog(onDismissRequest={if(!acquiring)directImport=false},title={Text("Acquire selected link")},
            text={Column{
                if(directReceipt!=null)Text((if(acquiring)"Confirming job " else if(directConfirmed)"Accepted job " else "Admission unconfirmed for job ")+directReceipt)
                else {
                    UnifiedField(address,{if(!acquiring)address=it},"HTTPS address or magnet")
                    UnifiedField(name,{if(!acquiring)name=it},"Title (optional)")
                    val candidate=address.trim()
                    if(ctx is NexusPremiumHomeActivity&&
                        NexusWebsiteOpen.website(candidate)!=null){
                        Text("Website indexing saves a catalogue, not a download. Choose the module first.",
                            color=C_MUTED,fontSize=12.sp)
                        TextButton(enabled=!acquiring,onClick={
                            AsterionSmartAdd.chooseProviderModule(ctx){target->
                                if(directImport&&!acquiring&&address.trim()==candidate){
                                    acquiring=true;error=""
                                    indexWebsite(ctx,candidate,target,
                                        {acquiring=false;directImport=false},
                                        {reason->acquiring=false;error=reason})
                                }
                            }
                        }){Text("Index website in a module…")}
                    }
                }
                if(error.isNotBlank())Text(error,color=C_MUTED)
            }},
            confirmButton={
                if(directReceipt!=null&&ctx is NexusPremiumHomeActivity)
                    TextButton(enabled=!acquiring,onClick={directReceipt?.let(ctx::openDirectDownload);directImport=false}){Text("Open Downloads")}
                else if(directReceipt==null)TextButton(enabled=!acquiring,onClick={
                    val url=address.trim()
                    val isMagnet=url.startsWith("magnet:?",true)
                    if(RegistrationMedia.removedGallerySource(url)){
                        error=RegistrationMedia.GALLERY_SOURCE_REMOVED;return@TextButton
                    }
                    if(!isMagnet&&!SourceIndexParser.safe(url)){error="Enter a valid HTTPS address or magnet";return@TextButton}
                    val directProblem=if(isMagnet)"" else com.asterion.videoflow.NexusDirectAcquisition.admissionProblem(url)
                    if(directProblem==null){
                        val proposed=java.util.UUID.randomUUID()
                        acquiring=true;error="";directReceipt=proposed.toString();directConfirmed=false
                        scope.launch{
                            try{
                                directReceipt=withContext(Dispatchers.IO){
                                    com.asterion.videoflow.NexusDirectAcquisitionWorker.submit(ctx.applicationContext,url,proposed).toString()
                                };directConfirmed=true
                            }catch(e:com.asterion.videoflow.NexusDirectAcquisitionWorker.Unconfirmed){
                                directReceipt=e.job.toString();directConfirmed=false
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){
                                directReceipt=null
                                error=NexusDownloadRecovery.requirement(e)?.guidance?:"Could not submit the direct download."
                            }
                            finally{acquiring=false}
                        }
                        return@TextButton
                    }
                    val kind=if(isMagnet)"torrent" else SourceIndexParser.kind(url,area)
                    val selectedArea=if(area=="ALL"&&kind=="video")"VIDEOS" else area
                    if(!isMagnet&&(kind=="video"||area in setOf("VIDEOS","ADULT","HENTAI"))&&
                        !SelectedVideoRouter.isSelectedVideo(selectedArea,url,kind)){
                        error=if(ctx is NexusPremiumHomeActivity&&NexusWebsiteOpen.website(url)!=null)
                            "This is a webpage. Choose Index website in a module to discover its catalogue."
                            else "That webpage is not a direct original or a supported provider selection. Open its registered provider to select the original."
                        return@TextButton
                    }
                    val label=name.trim().ifBlank{if(isMagnet)"Selected torrent" else Uri.parse(url).lastPathSegment.orEmpty().ifBlank{"Selected original"}}
                    val entry=NexusUnifiedEntry(label,"Selected address","Direct",web=url,area=selectedArea,kind=kind,origin=url)
                    directImport=false;acquiring=true;message="Resolving selected original"
                    scope.launch{
                        try{message=withContext(Dispatchers.IO){acquireNexusEntry(ctx,entry)};onLibraryRefresh()}
                        catch(e:CancellationException){throw e}
                        catch(e:Exception){message="Original unavailable: "+e.message.orEmpty().take(150)}
                        finally{acquiring=false}
                    }
                }){Text(if(acquiring)"Submitting…" else "Acquire")}
            },
            dismissButton={TextButton(enabled=!acquiring,onClick={directImport=false}){Text(if(directReceipt==null)"Cancel" else "Close")}})
    }
    assignProvider?.let{provider->
        AlertDialog(onDismissRequest={assignProvider=null},title={Text("Choose module for "+sourceLabel(provider))},
            text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
                modules.filter{(target,_)->
                    com.azrael.pixivdumpsync.RegistrationMedia.mayPlace(provider,target)
                }.forEach{(target,label)->
                    TextButton(onClick={
                        assignProvider=null
                        scope.launch{
                            runCatching{withContext(Dispatchers.IO){
                                SourceIndex.moveRegisteredWebsite(ctx,provider.url,target)
                            }}.onSuccess{
                                area=target;sourceFilter=provider.url;catalogPage=0;refresh++
                                message="Selected registration moved to "+label
                            }.onFailure{message=it.message?:"Module assignment failed"}
                        }
                    }){Text(label)}
                }
            }},
            confirmButton={TextButton(onClick={assignProvider=null}){Text("Cancel")}})
    }
    if(enrollment){
        var address by remember{mutableStateOf("")}
        var error by remember{mutableStateOf("")}
        var registering by remember{mutableStateOf(false)}
        AlertDialog(onDismissRequest={if(!registering)enrollment=false},title={Text("Register website")},
            text={Column{
                UnifiedField(address,{address=it},"HTTPS website URL")
                Text("Module: "+(AdaptiveProviderRouting.modules[area]?:area)+
                    ". Nexus finds the original download route in this module.",color=C_MUTED,fontSize=12.sp)
                if(error.isNotBlank())Text(error,color=C_MUTED)
            }},
            confirmButton={TextButton(enabled=!registering,onClick={
                val url=address.trim()
                if(!SourceIndexParser.safe(url)){error="Enter a valid HTTPS website";return@TextButton}
                val target=area
                if(ctx !is NexusPremiumHomeActivity||target !in AdaptiveProviderRouting.areas){
                    error="Choose a supported website module first"
                    return@TextButton
                }
                registering=true;error=""
                // Registering another page of the same host is not an
                // instruction to silently reassign every existing source.
                // Change module remains an explicit provider control.
                indexWebsite(ctx,url,target,
                    {registering=false;enrollment=false;catalogPage=0;refresh++},
                    {reason->registering=false;error=reason})
            }){Text(if(registering)"Registering…" else "Register")}},
            dismissButton={TextButton(enabled=!registering,onClick={enrollment=false}){Text("Cancel")}})
    }
}

/** Unified transfer dashboard. All statuses/actions originate from the native
 * Downloader queue aggregator, including videos, EPUB, torrents, X and cloud.
 * No module opens a second app; saved original opens through Nexus routing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NexusUnifiedTransfers(){
    val ctx=LocalContext.current as Activity
    val scope=rememberCoroutineScope()
    val host=ctx as? NexusPremiumHomeActivity
    val focusedJob=host?.focusedDirectDownload
    val openVersion=host?.downloadOpenVersion?:0L
    val transferList=androidx.compose.foundation.lazy.rememberLazyListState()
    var consumedOpen by rememberSaveable{mutableStateOf(0L)}
    var ledger by remember(ctx){mutableStateOf(NexusDownloadBoardPolicy.empty<UnifiedDownloadsUi.NexusQueueEntry>())}
    var publishedOpen by remember(ctx){mutableStateOf<Long?>(null)}
    var publishedJob by remember(ctx){mutableStateOf<String?>(null)}
    // The board is the default. History is opened deliberately by status.
    var localView by rememberSaveable{mutableStateOf("Board")}
    val filter=host?.downloadView?:localView
    var showCounts by rememberSaveable{mutableStateOf(false)}
    var readings by remember(ctx){mutableStateOf(emptyMap<String,NexusDownloadMeter.Reading>())}
    val lifecycleOwner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    var measuredAt by remember(ctx){mutableLongStateOf(0L)}
    // Even a slow or blocked provider cannot keep a stale transfer on the board.
    LaunchedEffect(readings){
        while(true){
            val now=android.os.SystemClock.elapsedRealtime()
            measuredAt=now
            val expiry=readings.values.mapNotNull{it.lastAdvance?.plus(4001L)}.filter{it>now}.minOrNull()?:break
            delay(expiry-now)
        }
    }
    val historyEvents=remember(ctx){Channel<Unit>(Channel.CONFLATED)}
    var inspectStorage by remember(ctx){mutableStateOf(false)}
    var sourceHistory by remember(ctx){mutableStateOf<UnifiedDownloadsUi.NexusLedgerRead?>(null)}
    var historyFailed by remember(ctx){mutableStateOf(false)}
    var readingHistory by remember(ctx){mutableStateOf(false)}
    LaunchedEffect(ctx,lifecycleOwner,historyEvents){
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED){
            try{
                while(true){
                    val checkStorage=inspectStorage
                    inspectStorage=false
                    readingHistory=true
                    try{
                        sourceHistory=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                            UnifiedDownloadsUi.sourceLedgerForNexus(ctx,checkStorage)
                        }
                        historyFailed=false
                    }catch(cancel:CancellationException){throw cancel}
                    catch(_:Exception){historyFailed=true}
                    finally{readingHistory=false}
                    withTimeoutOrNull(90_000L){historyEvents.receive()}
                    if(!inspectStorage)delay(1500)
                }
            }finally{
                sourceHistory=null;historyFailed=false;readingHistory=false;inspectStorage=false
                historyEvents.tryReceive()
            }
        }
    }
    var pendingPower by remember{mutableStateOf<Boolean?>(null)}
    var changingPower by remember{mutableStateOf(false)}
    val pendingCommands=remember{mutableStateMapOf<String,Long>()}
    var readNumber by remember{mutableLongStateOf(0L)}
    fun currentRecord(row:UnifiedDownloadsUi.NexusQueueEntry)=ledger.takeIf{it.fresh&&
        publishedOpen==(host?.downloadOpenVersion?:0L)&&publishedJob==host?.focusedDirectDownload}
        ?.rows("All")?.singleOrNull{it.sameSubject(row)}
    fun selectView(view:String){
        if(host!=null)host.showDownloadView(view) else localView=view
        scope.launch{transferList.scrollToItem(0)}
    }
    var issueDetails by remember{mutableStateOf<UnifiedDownloadsUi.NexusQueueEntry?>(null)}
    // Queue refreshes must not immediately replace the outcome of an action.
    var actionError by remember{mutableStateOf<String?>(null)}
    fun performDownloadAction(errorMessage:String,action:()->Unit){
        actionError=null
        try{action()}
        catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception){actionError=errorMessage}
    }

    var refreshing by remember{mutableStateOf(true)}
    var pendingRemove by remember{mutableStateOf<UnifiedDownloadsUi.NexusQueueEntry?>(null)}
    var powered by remember{mutableStateOf(com.azrael.pixivdumpsync.AppPower.enabled(ctx))}
    val requests=remember{Channel<Unit>(Channel.CONFLATED)}
    fun refresh(){requests.trySend(Unit)}
    var accountSheet by remember{mutableStateOf(false)}
    if(accountSheet)NexusDownloadAccess({accountSheet=false}){
        accountSheet=false;actionError=null;refresh();historyEvents.trySend(Unit)
    }
    var renewRequest by remember{mutableStateOf<UnifiedDownloadsUi.NexusQueueEntry?>(null)}
    renewRequest?.let{row->NexusPublicationReconnect(ctx,row){
        renewRequest=null;actionError=null;refresh();historyEvents.trySend(Unit)
    }}
    var savingTask by remember{mutableStateOf<String?>(null)}
    var displayGeneration by remember{mutableLongStateOf(0L)}
    DisposableEffect(lifecycleOwner,filter,openVersion){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_PAUSE)displayGeneration++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose{
            displayGeneration++
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    fun savingAction(row:UnifiedDownloadsUi.NexusQueueEntry,operation:NexusPublicationSelection.Operation){
        if(savingTask!=null||currentRecord(row)==null)return
        val generation=displayGeneration
        fun stillHere()=generation==displayGeneration&&
            lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        savingTask=row.key;actionError=null
        scope.launch{
            try{NexusPublicationSelection.apply(ctx,row,operation,::stillHere)}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){
                if(stillHere())actionError=if(operation==NexusPublicationSelection.Operation.OPEN)
                    "Could not verify the saved TeraBox copy. Reconnect the original account or refresh its folder."
                else "This saving request changed or could not be updated. Refresh and try again."
            }finally{savingTask=null;refresh()}
        }
    }
    DisposableEffect(ctx,requests){
        val observer=object:ContentObserver(Handler(Looper.getMainLooper())){
            override fun onChange(selfChange:Boolean){requests.trySend(Unit)}
        }
        val registered=runCatching{
            ctx.contentResolver.registerContentObserver(DownloadStateSignals.uri(ctx),true,observer)
        }.isSuccess
        onDispose{
            if(registered)runCatching{ctx.contentResolver.unregisterContentObserver(observer)}
        }
    }
    LaunchedEffect(ctx,requests,lifecycleOwner){
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED){
            try{
                // Exactly one outstanding database read; events arriving during it
                // coalesce. A missed native notification is recovered by 3s polling.
                var priorStates:Map<String,String>?=null
                while(true){
                    refreshing=true
                    val read=++readNumber
                    val readingOpen=host?.downloadOpenVersion?:0L
                    val readingJob=host?.focusedDirectDownload
                    try{
                        // One publication: a second ledger query must never race the
                        // cards or describe a different set of storage/recovery jobs.
                        val nextLedger=withContext(Dispatchers.IO){
                            NexusDownloadBoardPolicy.project(UnifiedDownloadsUi.snapshotForNexus(ctx)){row->
                                NexusDownloadBoardPolicy.Status(
                                    key=row.key,state=row.state,downloading=row.isDownloading,
                                    storageStage=row.isStorageStage,hasAction=row.perform!=null,savedUri=row.savedUri,
                                    recordedAt=row.recordedAt,downloadReceipt=row.downloadReceipt,
                                    originalLocations=row.downloadLocations(ctx.packageName),
                                    acquisitionPublication=row.acquisitionPublication)
                            }
                        }
                        // A notification can pin a different UUID during any
                        // provider read. Never report that job missing from
                        // the *previous* recent sample, or enable its buttons.
                        if(readingOpen!=(host?.downloadOpenVersion?:0L)||readingJob!=host?.focusedDirectDownload)continue
                        ledger=nextLedger
                        publishedOpen=readingOpen
                        publishedJob=readingJob
                        val currentStates=ledger.rows("All").filterNot{it.isStorageStage}.associate{it.key to it.state}
                        if(priorStates!=null&&priorStates!=currentStates)historyEvents.trySend(Unit)
                        priorStates=currentStates
                        val sampledAt=android.os.SystemClock.elapsedRealtime()
                        readings=NexusDownloadMeter.observe(readings,ledger.rows("Board").map{
                            NexusDownloadMeter.Bytes(it.key,it.transferred,it.expected,
                                listOf(it.source,it.title,it.destination,it.routeSite,it.mime))
                        },sampledAt)
                        measuredAt=sampledAt
                        pendingCommands.filterValues{it<read}.keys.forEach{pendingCommands.remove(it)}
                        if(!changingPower)powered=com.azrael.pixivdumpsync.AppPower.enabled(ctx)
                    }catch(cancel:CancellationException){throw cancel}
                    catch(error:Exception){
                        readings=emptyMap()
                        ledger=ledger.failed()
                    }finally{refreshing=false}
                    withTimeoutOrNull(3000L){requests.receive()}
                    delay(300L)
                }
            }finally{
                    // No foreground speed survives a sleep or permission change.
                    readings=emptyMap()
                    ledger=NexusDownloadBoardPolicy.empty()
                    publishedOpen=null;publishedJob=null
                    issueDetails=null;pendingRemove=null;pendingPower=null;showCounts=false
                    refreshing=true
            }
        }
    }
    LaunchedEffect(openVersion,focusedJob){
        if(consumedOpen!=openVersion){
            consumedOpen=openVersion
            issueDetails=null;pendingRemove=null;pendingPower=null;showCounts=false;actionError=null
            accountSheet=false;renewRequest=null
            refresh()
            transferList.scrollToItem(0)
        }else if(publishedOpen!=null&&focusedJob!=publishedJob)refresh()
    }
    val snapshot=ledger
    val matchingRead=publishedOpen==openVersion&&publishedJob==focusedJob
    val latestReadOk=snapshot.fresh&&matchingRead
    val partial=latestReadOk&&snapshot.unavailable.isNotEmpty()
    val loaded=snapshot.loaded
    val selectedJob=filter=="Selected job"&&focusedJob!=null
    val sourceView=NexusNoticeSource.forFilter(filter)
    fun directHistory(){
        performDownloadAction("Direct history could not be opened."){
            ctx.startActivity(com.asterion.videoflow.MainActivity.directHistory(ctx))
            showCounts=false
        }
    }
    fun savingHistory(){
        performDownloadAction("Saving history could not be opened."){
            ctx.startActivity(com.asterion.videoflow.MainActivity.savingHistory(ctx))
            showCounts=false
        }
    }
    fun primary(row:UnifiedDownloadsUi.NexusQueueEntry){
        if(row.publicationId!=null){
            savingAction(row,NexusPublicationSelection.Operation.PRIMARY)
            return
        }
        performDownloadAction("This action changed or could not start. Refresh and try again."){
            val action=currentRecord(row)?.perform?:error("Download action changed")
            if(row.key !in pendingCommands){
                action.invoke()
                pendingCommands[row.key]=readNumber
            }
        }
        refresh()
    }
    fun networkRoute(row:UnifiedDownloadsUi.NexusQueueEntry){
        performDownloadAction("Could not open this source’s network settings."){
            val current=currentRecord(row)?:error("Route selection changed")
            NexusNetworkRouteDialog.show(ctx,current.routeSite)
        }
    }
    fun moving(row:UnifiedDownloadsUi.NexusQueueEntry):Boolean=
        latestReadOk&&row.isDownloading&&readings[row.key]?.moving(measuredAt)==true
    val active=snapshot.rows("Board").filter(::moving)
    val visible=if(!matchingRead)emptyList()
        else if(selectedJob)snapshot.rows("All").filter{it.key=="nexus-direct:"+focusedJob}
        else if(sourceView!=null)snapshot.rows("All").filter{sourceView.matches(it.source,it.isStorageStage)}
        else if(filter=="Board")active
        else snapshot.rows(filter)
    val status=when{
        !matchingRead&&(refreshing||snapshot.fresh)->"Reading download records"
        partial->"Recent records unavailable for: "+snapshot.unavailable.joinToString()
        latestReadOk->"Showing "+snapshot.rows("All").size+" recent download records"
        !loaded&&refreshing->"Reading download records"
        loaded->"Refresh failed · showing previous records"
        else->"Downloads unavailable"
    }
    androidx.activity.compose.BackHandler(enabled=filter!="Board"&&issueDetails==null&&pendingRemove==null&&!showCounts){
        selectView("Board")
    }
    val activeCount=snapshot.count("Active").takeIf{latestReadOk}
    var transferOptions by remember(openVersion){mutableStateOf(false)}
    val chromeVisible=LocalNexusChromeVisible.current
    LaunchedEffect(chromeVisible){if(!chromeVisible)transferOptions=false}
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp)){
        @Composable fun DownloadOptions(){
            Box{
            NexusFloatingAction("Filter","Download options"){transferOptions=true}
            DropdownMenu(expanded=transferOptions,onDismissRequest={transferOptions=false}){
                NexusDownloadBoardPolicy.filters.forEach{option->
                    DropdownMenuItem(text={Text(option)},onClick={transferOptions=false;selectView(option)})
                }
                HorizontalDivider()
                DropdownMenuItem(text={Text(if(powered)"Pause all acquisition" else "Resume all acquisition")},
                    enabled=!changingPower,onClick={transferOptions=false;pendingPower=!powered})
                DropdownMenuItem(text={Text("Network route")},onClick={
                    transferOptions=false;NexusNetworkRouteDialog.show(ctx)
                })
                DropdownMenuItem(text={Text("TeraBox account")},onClick={
                    transferOptions=false;accountSheet=true
                })
                DropdownMenuItem(text={Text("Download destinations")},onClick={
                    transferOptions=false
                    val account=NexusCloudPublication.publicationScope(ctx)
                    if(account.isBlank())accountSheet=true
                    else NexusPublicationFolders.showMappings(ctx,account)
                })
                DropdownMenuItem(text={Text("Source ledger counts")},onClick={transferOptions=false;showCounts=true})
                DropdownMenuItem(text={Text("Refresh")},enabled=!refreshing,onClick={transferOptions=false;refresh();historyEvents.trySend(Unit)})
                if(status.isNotBlank())DropdownMenuItem(text={Text(status)},enabled=false,onClick={})
            }
            }
        }
        // Keep feedback in the viewport without jumping a scrolled history
        // back to the summary. Queue refreshes do not clear this message.
        actionError?.let{error->
            Surface(modifier=Modifier.fillMaxWidth().padding(top=8.dp),
                color=MaterialTheme.colorScheme.errorContainer,
                contentColor=MaterialTheme.colorScheme.onErrorContainer,
                shape=RoundedCornerShape(12.dp)){
                Row(Modifier.padding(start=12.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(error,modifier=Modifier.weight(1f).semantics{liveRegion=LiveRegionMode.Polite},
                        fontSize=13.sp)
                    TextButton(onClick={actionError=null}){Text("Dismiss")}
                }
            }
        }
        LazyColumn(state=transferList,modifier=Modifier.weight(1f),contentPadding=PaddingValues(top=6.dp,bottom=12.dp),
            verticalArrangement=Arrangement.spacedBy(4.dp)){
            item(key="download-summary"){
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Row(Modifier.fillMaxWidth().padding(top=7.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                            Text("Downloads",style=MaterialTheme.typography.headlineSmall,
                                fontWeight=FontWeight.SemiBold,color=C_TEXT)
                            Text(when{
                                !latestReadOk->status
                                !powered->"Acquisition paused · existing work may be stopping"
                                selectedJob&&visible.isNotEmpty()->"Tracking your selected original"
                                selectedJob->"Selected original"
                                sourceView!=null->"All-source totals · recent records below"
                                active.isNotEmpty()->"${active.size} original${if(active.size==1)"" else "s"} receiving bytes"
                                (activeCount?:0)>0->"Active work · no recent byte movement confirmed"
                                partial->"Some recent records are unavailable"
                                (snapshot.count("Queued")?:0)>0->"Waiting for a download worker"
                                else->"No originals receiving bytes"
                            },fontSize=12.sp,color=C_MUTED)
                        }
                        DownloadOptions()
                    }
                    if(partial){
                        Text(status,Modifier.fillMaxWidth().semantics{liveRegion=LiveRegionMode.Polite},
                            color=NexusVisual.error,style=MaterialTheme.typography.bodySmall)
                        TextButton(enabled=!refreshing,onClick={refresh()}){Text("Retry recent records")}
                    }
                    val full=sourceHistory?.takeIf{it.counts.isNotEmpty()&&!historyFailed}
                    val time=full?.let{android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(it.at))}
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text(when{
                            full==null&&readingHistory->"Reading source ledgers…"
                            full==null->"Retained counts unavailable"
                            full.unavailable.isNotEmpty()->"Partial source records · $time"
                            full.checkedStorage->"Stored records · checked $time"
                            else->"Retained source records · $time"
                        },Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,color=C_MUTED)
                        TextButton(onClick={showCounts=true}){Text("By source")}
                    }
                    val values=listOf(
                        Triple("Downloaded",full?.downloaded,Color(0xFF91C4AC)),
                        Triple("Failed",full?.failed,Color(0xFFE5A19A)),
                        Triple("Queued",full?.queued,C_SILVER))
                    val recent=mapOf("Downloaded" to snapshot.count("Downloaded"),"Failed" to snapshot.count("Failed"),
                        "Queued" to snapshot.count("Queued"))
                    // A single ledger strip, not a row of cards. At large type
                    // each category gets its own line rather than a clipped label.
                    val stacked=LocalDensity.current.fontScale>1.3f ||
                        androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp<360
                    @Composable fun Metric(value:Triple<String,Long?,Color>,modifier:Modifier){
                        val (label,count,tint)=value
                        val selected=filter==label
                        Column(modifier.heightIn(min=56.dp)
                            .clickable(onClickLabel="Show recent $label records"){selectView(label)}
                            .padding(vertical=4.dp)){
                            if(stacked)Row(Modifier.fillMaxWidth().padding(vertical=8.dp),
                                verticalAlignment=Alignment.CenterVertically){
                                Text(label,Modifier.weight(1f),color=C_TEXT,style=MaterialTheme.typography.bodyMedium)
                                Text(count?.toString()?:"—",color=tint,style=MaterialTheme.typography.titleLarge)
                            }else{
                                Text(count?.toString()?:"—",color=tint,style=MaterialTheme.typography.headlineSmall)
                                Text(label,color=C_TEXT,style=MaterialTheme.typography.labelMedium)
                            }
                            Text("Recent · "+(recent[label]?.toString()?:"—"),color=C_MUTED,
                                style=MaterialTheme.typography.labelSmall)
                            Spacer(Modifier.height(6.dp))
                            HorizontalDivider(color=if(selected)tint else C_BORDER,thickness=if(selected)2.dp else 1.dp)
                        }
                    }
                    if(stacked)values.forEach{Metric(it,Modifier.fillMaxWidth())}
                    else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        values.forEach{Metric(it,Modifier.weight(1f))}
                    }
                    if(filter in recent)Text("Recent records"+" · tap By source for retained counts",
                        color=C_MUTED,style=MaterialTheme.typography.bodySmall)
                    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        val needsAction=snapshot.count("Needs action")
                        TextButton(onClick={selectView("Needs action")}){
                            Text("Needs action"+(needsAction?.let{" · "+it}?:""))
                        }
                        TextButton(onClick={selectView("Active")}){Text("Active work"+(activeCount?.let{" · "+it}?:""))}
                        if(filter=="Board"||sourceView==NexusNoticeSource.UPLOADS)
                            TextButton(onClick={accountSheet=true}){Text("TeraBox access")}
                    }
                    if(filter=="Board"&&latestReadOk)snapshot.recentFailed()?.let{recentFailure->
                        val pending=recentFailure.key in pendingCommands
                        Column(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                            Text("Recent failed download · "+recentFailure.source,color=NexusVisual.error,
                                style=MaterialTheme.typography.labelMedium)
                            Text(recentFailure.title,color=C_TEXT,style=MaterialTheme.typography.titleMedium,
                                maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(recentFailure.detail.ifBlank{"No failure reason recorded."},
                                color=C_MUTED,style=MaterialTheme.typography.bodySmall,maxLines=3,overflow=TextOverflow.Ellipsis)
                            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                TextButton(onClick={issueDetails=recentFailure}){Text("Details")}
                                if(recentFailure.routeBlocked||recentFailure.routeSite!=null)
                                    TextButton(enabled=!pending,onClick={networkRoute(recentFailure)}){Text("Network route")}
                                if(!powered)TextButton(enabled=!changingPower,onClick={pendingPower=true}){Text("Resume acquisition")}
                                else if(recentFailure.perform!=null&&!recentFailure.actionLabel.isNullOrBlank())
                                    TextButton(enabled=!pending,onClick={primary(recentFailure)}){
                                        Text(if(pending)"Checking…" else recentFailure.actionLabel)
                                    }
                            }
                        }
                    }
                    HorizontalDivider(color=C_BORDER)
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text(sourceView?.label?.let{it+" · recent"}?:
                            if(filter=="Board")"Receiving originals" else if(filter=="Active")"Active work" else filter,
                            color=C_TEXT,fontSize=17.sp,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
                        if(filter!="Board")TextButton(onClick={selectView("Board")}){Text("Back to board")}
                    }
                    if(sourceView==NexusNoticeSource.UPLOADS)
                        TextButton(onClick={savingHistory()}){Text("Browse saving history")}
                    if(selectedJob&&visible.isEmpty()){
                        Text(when{
                            !latestReadOk&&(refreshing||snapshot.fresh)->"Checking the selected original…"
                            !latestReadOk||"Direct original" in snapshot.unavailable->"The direct download record could not be read."
                            else->"The selected original is not in this download history."
                        },color=C_MUTED,fontSize=12.sp)
                    }
                    if(selectedJob||sourceView==NexusNoticeSource.DIRECT)
                        TextButton(onClick=::directHistory){Text("Browse all direct originals")}
                    val pendingStorage=snapshot.storageActions
                    if(filter=="Board"&&latestReadOk&&pendingStorage>0)
                        TextButton(onClick={selectView("Needs action")}){Text("Review storage and recovery · $pendingStorage")}
                    val storageStages=visible.count{it.isStorageStage}
                    if(latestReadOk&&storageStages>0)Text("$storageStages storage or recovery records shown",
                        color=C_MUTED,fontSize=12.sp)
                    if(filter=="Board"&&latestReadOk&&active.isNotEmpty()){
                        val received=active.fold(0L){amount,row->
                            amount+row.transferred.coerceIn(0L,Long.MAX_VALUE-amount)
                        }
                        val totalBytes=active.fold(0L){amount,row->
                            amount+row.expected.coerceIn(0L,Long.MAX_VALUE-amount)
                        }
                        val completeCoverage=totalBytes<Long.MAX_VALUE && active.all{it.expected>0&&it.transferred in 0L..it.expected}
                        if(completeCoverage){
                            val fraction=(received.toDouble()/totalBytes).coerceIn(0.0,1.0).toFloat()
                            LinearProgressIndicator(progress={fraction},modifier=Modifier.fillMaxWidth(),
                                color=C_SILVER,trackColor=C_BORDER)
                            Text("${NexusDownloadMeter.size(received)} of ${NexusDownloadMeter.size(totalBytes)} · ${(fraction*100).toInt()}%",color=C_TEXT,fontSize=13.sp)
                        }else{
                            LinearProgressIndicator(modifier=Modifier.fillMaxWidth(),color=C_SILVER,trackColor=C_BORDER)
                            Text(if(received in 1L until Long.MAX_VALUE)"${NexusDownloadMeter.size(received)} reported · total size unavailable"
                                else "Waiting for download sizes",color=C_MUTED,fontSize=12.sp)
                        }
                    }
                    if(!latestReadOk&&!refreshing)
                        TextButton(onClick={refresh()}){Text("Refresh downloads")}
                }
            }
            items(visible,key={it.key}){item->
                val pending=item.key in pendingCommands||savingTask==item.key
                val enabled=latestReadOk&&!pending&&(item.publicationId==null||savingTask==null)
                val canOpen=item.canOpenPublication||(!item.exactReceipt&&!item.savedUri.isNullOrBlank()&&item.state=="DONE")
                Column(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                    HorizontalDivider(color=C_BORDER)
                    Spacer(Modifier.height(12.dp))
                    val stateLabel=when(item.state){
                        "ACTIVE"->when{
                            moving(item)->"Downloading"
                            item.isDownloading->"Waiting for byte movement"
                            else->"Preparing or verifying"
                        }
                        "DONE"->if(item.isStorageStage)"Saved to TeraBox" else "Downloaded"
                        "HELD"->"Needs action"
                        "PAUSED"->"Paused"
                        "QUEUED"->if(item.isStorageStage)"Waiting to save" else "Queued"
                        "FAILED"->if(item.isStorageStage)"Saving failed" else "Failed"
                        else->"Status unavailable"
                    }
                    val statusTint=when(item.state){
                        "DONE"->Color(0xFF91C4AC)
                        "FAILED"->NexusVisual.error
                        "ACTIVE"->NexusVisual.accent
                        else->C_SILVER
                    }
                    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Text(item.source,color=C_MUTED,style=MaterialTheme.typography.labelMedium)
                        Text(if(latestReadOk)stateLabel else "Last seen · "+stateLabel,
                            color=statusTint,style=MaterialTheme.typography.labelMedium)
                    }
                    Text(item.title,color=C_TEXT,style=MaterialTheme.typography.titleMedium,
                        maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=4.dp))
                    item.destination?.takeIf{it.isNotBlank()}?.let{
                        Text("To $it",color=C_MUTED,style=MaterialTheme.typography.bodySmall,
                            maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                    if(item.detail.isNotBlank()&&(item.state!="DONE"||item.key.startsWith("nexus-direct:")||item.perform!=null))
                        Text(when{
                            item.isDownloading&&!moving(item)->"Worker active · no recent byte movement confirmed"
                            else->item.detail
                        },
                            color=if(item.state=="FAILED")NexusVisual.error else C_MUTED,
                            style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis,
                            modifier=Modifier.padding(top=4.dp))
                    val bytePercent=if(item.expected>0&&item.transferred in 0L..item.expected)
                        (100.0*item.transferred/item.expected).toInt() else null
                    val progress=(bytePercent?:item.progress)?.takeIf{it in 0..100 && item.state=="ACTIVE"}
                    val measured=if(item.isStorageStage&&item.state!="DONE")
                        item.expected.takeIf{it>0}?.let{"Original · "+NexusDownloadMeter.size(it)}
                    else NexusDownloadMeter.describe(item.transferred,item.expected,
                        readings[item.key].takeIf{moving(item)})
                    if(measured!=null||progress!=null)FlowRow(Modifier.fillMaxWidth().padding(top=8.dp),
                        horizontalArrangement=Arrangement.SpaceBetween){
                        if(measured!=null)Text(measured,color=C_TEXT,style=MaterialTheme.typography.bodySmall)
                        if(progress!=null)Text(if(bytePercent!=null)"$progress%" else "Stage · $progress%",
                            color=C_TEXT,style=MaterialTheme.typography.bodySmall)
                    }
                    if(item.state=="ACTIVE"&&latestReadOk){
                        val line=Modifier.fillMaxWidth().padding(top=8.dp)
                        if(progress!=null)LinearProgressIndicator(progress={progress/100f},modifier=line,
                            color=NexusVisual.accent,trackColor=C_BORDER)
                        else LinearProgressIndicator(modifier=line,color=NexusVisual.accent,trackColor=C_BORDER)
                    }
                    FlowRow(Modifier.fillMaxWidth().padding(top=4.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        if(item.key.startsWith("nexus-staging:")){
                            TextButton(enabled=enabled,onClick={accountSheet=true}){Text("Download account")}
                        }
                        if(item.reconnectPublication){
                            TextButton(enabled=enabled,onClick={renewRequest=item}){Text("Check TeraBox access")}
                        }
                        if(item.canOpenPublication){
                            TextButton(enabled=enabled,onClick={savingAction(item,NexusPublicationSelection.Operation.OPEN)}){
                                Text(if(pending)"Checking…" else "Open")
                            }
                        }else if(!item.exactReceipt&&item.state=="DONE"&&!item.savedUri.isNullOrBlank()){
                            TextButton(enabled=enabled,onClick={
                                performDownloadAction("Could not open this downloaded file."){
                                    check(currentRecord(item)!=null)
                                    NexusFileOpen.openSaved(ctx,Uri.parse(item.savedUri),item.mime,item.title)
                                }
                            }){Text("Open")}
                        }
                        if(item.perform!=null&&!item.actionLabel.isNullOrBlank()&&
                            !(canOpen&&item.actionLabel.equals("open",ignoreCase=true))){
                            TextButton(enabled=enabled,onClick={primary(item)}){
                                Text(if(pending)"Checking…" else item.actionLabel)
                            }
                        }
                        if(item.routeBlocked||item.routeSite!=null){
                            TextButton(enabled=enabled,onClick={networkRoute(item)}){Text("Network route")}
                        }
                        TextButton(onClick={issueDetails=item}){Text("Details")}
                        if(item.remove!=null)TextButton(enabled=enabled,onClick={pendingRemove=item}){
                            Text(if(item.state=="DONE")"Hide" else if(item.isStorageStage)"Cancel saving" else "Remove")
                        }
                    }
                }
            }
            if(visible.isEmpty()&&!selectedJob)item{
                Text(if(!matchingRead&&(refreshing||snapshot.fresh))"Reading download records…"
                    else if(!loaded&&refreshing)"Reading download records…"
                    else if(!latestReadOk)"Download records unavailable"
                    else if(partial)"No matching records in the sources read so far. Retry the unavailable sources above."
                    else if(filter=="Board"&&(activeCount?:0)>0)"No recent byte movement confirmed. Open Active work for preparation, waiting and verification."
                    else if(filter=="Board"&&(snapshot.count("Queued")?:0)>0)
                        "No originals receiving bytes. Queued shows waiting jobs; Needs action shows blocked or interrupted work."
                    else if(filter=="Board")"No active downloads"
                    else if(sourceView!=null)"No recent records for this source. By source shows retained totals, including jobs outside this list."
                    else "No recent "+filter.lowercase()+" records",color=C_MUTED,fontSize=13.sp,
                    modifier=Modifier.fillMaxWidth().padding(top=22.dp))
            }
        }
    }

    pendingPower?.let{enable->
        AlertDialog(onDismissRequest={pendingPower=null},
            title={Text(if(enable)"Resume all acquisition?" else "Pause all acquisition?")},
            text={Text(if(enable)"Re-enable scheduled sources, background downloads and authorized cloud uploads."
                else "This changes the shared setting for scheduled sources, background downloads and uploads. Saved originals and queues stay in place.")},
            confirmButton={TextButton(enabled=!changingPower,onClick={
                pendingPower=null;changingPower=true
                scope.launch{
                    actionError=null
                    try{
                        powered=withContext(Dispatchers.IO){
                            com.azrael.pixivdumpsync.AppPower.set(ctx.applicationContext,enable)
                            com.azrael.pixivdumpsync.AppPower.enabled(ctx.applicationContext)
                        }
                        if(powered!=enable)actionError="The acquisition setting did not change."
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){actionError="Could not change the acquisition setting. Check Downloads."}
                    finally{changingPower=false;refresh()}
                }
            }){Text(if(enable)"Resume" else "Pause")}},
            dismissButton={TextButton(onClick={pendingPower=null}){Text("Cancel")}})
    }
    if(showCounts){
        val recorded=sourceHistory
        AlertDialog(onDismissRequest={showCounts=false},title={Text("Source ledger counts")},
            text={
                Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text("Acquisition records, not unique files. Pixiv counts saved pages and failed works. Galleries count media and queued requests. Other sources count retained jobs. Storage and cleanup are separate.",
                        style=MaterialTheme.typography.bodySmall)
                    if(readingHistory)LinearProgressIndicator(Modifier.fillMaxWidth())
                    if(historyFailed)Text("Refresh failed. Earlier records may be out of date.",color=NexusVisual.error)
                    if(recorded!=null){
                        Text((if(recorded.checkedStorage)"Video and Android saved-file checks · " else "Recorded states · ")+
                            java.text.DateFormat.getDateTimeInstance().format(java.util.Date(recorded.at)),
                            style=MaterialTheme.typography.bodySmall,color=C_MUTED)
                        if(recorded.unavailable.isNotEmpty())Text("Not counted · "+recorded.unavailable.joinToString(),
                            color=NexusVisual.error)
                        recorded.acquisitions.toSortedMap().forEach{(source,count)->
                            HorizontalDivider()
                            val route=NexusNoticeSource.forLedger(source)
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                Text(source,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                                if(route!=null)TextButton(onClick={showCounts=false;selectView(route.filter)}){
                                    Text("Recent records")
                                }
                            }
                            Text("Downloaded ${count.saved} · Failed ${count.failed} · Queued ${count.queued}",
                                style=MaterialTheme.typography.bodyMedium)
                            if(count.active>0||count.paused>0||count.held>0)
                                Text("Active work ${count.active} · Paused ${count.paused} · Held ${count.held}",
                                    style=MaterialTheme.typography.bodySmall,color=C_MUTED)
                        }
                    }
                    TextButton(onClick={showCounts=false;selectView(NexusNoticeSource.UPLOADS.filter)}){
                        Text("Recent saving and recovery records")
                    }
                    TextButton(onClick={savingHistory()}){Text("Browse TeraBox saving history")}
                    TextButton(onClick=::directHistory){Text("Browse all direct originals and creator files")}
                    TextButton(onClick={
                        performDownloadAction("The video ledger could not be opened."){
                            ctx.startActivity(com.asterion.videoflow.MainActivity.history(ctx))
                            showCounts=false
                        }
                    }){Text("Browse video jobs beyond recent records")}
                    TextButton(enabled=!readingHistory,onClick={historyEvents.trySend(Unit)}){Text("Refresh source counts")}
                    TextButton(enabled=!readingHistory,onClick={inspectStorage=true;historyEvents.trySend(Unit)}){Text("Check saved video and Android files")}
                }
            },confirmButton={TextButton(onClick={showCounts=false}){Text("Close")}})
    }
    issueDetails?.let{selected->
        val record=currentRecord(selected)
        AlertDialog(onDismissRequest={issueDetails=null},title={Text(selected.title,maxLines=3,overflow=TextOverflow.Ellipsis)},
            text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(record==null)Text("This record changed or is no longer available. Reopen it from Downloads.")
                else{
                    Text(record.source,style=MaterialTheme.typography.labelLarge)
                    record.destination?.takeIf{it.isNotBlank()}?.let{Text("Destination: $it")}
                    if(record.detail.isNotBlank())Text(record.detail)
                    if(!record.isStorageStage||record.state=="DONE")
                        NexusDownloadMeter.describe(record.transferred,record.expected,readings[record.key]?.takeIf{moving(record)})?.let{Text(it)}
                }
            }},
            confirmButton={TextButton(onClick={issueDetails=null}){Text("Close")}})
    }
    pendingRemove?.let{selected->
        AlertDialog(onDismissRequest={pendingRemove=null},
            title={Text(when{
                selected.state=="DONE"->"Hide downloaded record?"
                selected.isStorageStage->"Cancel saving to TeraBox?"
                else->"Remove this download?"
            })},
            text={Text(selected.title+"\n\n"+when{
                selected.state=="DONE"->"Hide this record from recent downloads. Keep the saved original."
                selected.isStorageStage->"Stop this publication request. This is not a request to delete cloud files."
                else->"Cancel or dismiss this request and stop its retries. Unfinished progress may be lost. This does not remove a saved original."
            }+if(currentRecord(selected)?.remove==null)"\n\nThe record changed. Reopen it from Downloads." else "")},
            confirmButton={
                TextButton(enabled=currentRecord(selected)?.remove!=null,onClick={
                    pendingRemove=null
                    val action=currentRecord(selected)?.remove
                    if(action==null){
                        actionError="This record changed. Refresh Downloads before removing it."
                    }else if(selected.publicationId!=null)savingAction(selected,NexusPublicationSelection.Operation.CANCEL)
                    else performDownloadAction("Could not remove this download record.",action)
                    refresh()
                }){Text("Continue")}
            },
            dismissButton={TextButton(onClick={pendingRemove=null}){Text("Cancel")}}
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NexusCloudContentTile(
    entry:NexusUnifiedEntry,cloud:FgTeraboxClient?,accountScope:String,folder:String,page:Int,
    onOpen:()->Unit,onDetails:()->Unit
){
    val ctx=LocalContext.current
    val mime=entry.mime
    val book=NexusFolderPolicy.visible("Books",entry.path?:entry.title,mime,false)
    val visual=mime.startsWith("image/")||mime.startsWith("video/")||book
    val revisionKey="${entry.account}:${entry.uri?:entry.path}:${entry.objectId}:${entry.size}:${entry.modified}"
    val uri=entry.uri
    val warm=remember(revisionKey,book){
        entry.path?.takeIf{cloud!=null}?.let{
            NexusMediaPreviews.cachedCloud(ctx,accountScope,it,entry.size,entry.modified,entry.objectId,book)
        }
    }
    val state=if(!entry.folder&&visual&&uri!=null){
        homePreview("$uri:$book:$revisionKey",warm){publish,onFailure->
            if(book){
                if(warm==null)publish(kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                    NexusBookCovers.load(ctx,uri,entry.title,entry.size,entry.modified,entry.objectId)
                })
            }else NexusMediaPreviews.observePreview(ctx,uri,revisionKey,entry.size,entry.modified,
                folder,entry.listingPage.takeIf{it>0}?:page,entry.objectId,warm,true,onFailure,publish)
        }
    }else null
    val preview=state?.image
    // Never reflow a visible grid when pixels arrive. Use previously learned
    // ratios on the next entry, and retain measurements for later sessions.
    val ratio=remember(revisionKey,visual){
        if(entry.folder)1.9f else NexusGalleryRows.known(revisionKey,
            warm?.let{it.width.toFloat()/it.height.coerceAtLeast(1)}?:if(visual).85f else 2f)
    }
    LaunchedEffect(revisionKey,preview){
        preview?.let{NexusGalleryRows.remember(ctx,revisionKey,it.width.toFloat()/it.height.coerceAtLeast(1))}
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp))
        .background(if(entry.folder)C_CARD else NexusVisual.imageBackdrop)
        .combinedClickable(onClick=onOpen,onLongClickLabel=when{entry.folder->null;entry.path==null->"File details";else->"File details"},
            onLongClick=if(entry.folder)null else onDetails)){
        Box(Modifier.fillMaxWidth().aspectRatio(ratio),contentAlignment=Alignment.Center){
            if(preview!=null)Image(preview.asImageBitmap(),entry.title,
                Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else if(state!=null)NexusPreviewRecovery(entry.title,state)
            else Text(when{
                entry.folder->"▱"
                mime.startsWith("video/")->"▶"
                mime.startsWith("audio/")->"♫"
                mime.startsWith("image/")->"Image"
                mime.contains("pdf")->"PDF"
                mime.contains("epub")->"EPUB"
                mime.contains("comic")->"CBZ"
                else->"File"
            },fontSize=if(entry.folder)30.sp else 15.sp,color=C_SILVER)
            if(preview!=null&&mime.startsWith("video/"))Text("▶",color=Color.White,
                fontSize=24.sp,modifier=Modifier.align(Alignment.BottomEnd)
                    .padding(8.dp).background(Color.Black.copy(alpha=.6f),RoundedCornerShape(7.dp))
                    .padding(horizontal=10.dp,vertical=4.dp))
        }
        Text(entry.title,color=C_TEXT,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis,
            modifier=Modifier.padding(horizontal=8.dp,vertical=6.dp))
    }
}

@Composable
private fun NexusUnifiedCloud(
    onOpen:(Uri,String,String,Int)->Unit,
    onRefresh:()->Unit,
    connectOnOpen:Boolean=false,
    onReturn:()->Unit={}
){
    val ctx=LocalContext.current
    val access=rememberNexusCloudAccess(controls=true,back=if(connectOnOpen)onReturn else null)?:return
    val saved=access.snapshot?:return
    val scope=rememberCoroutineScope()
    val registry=remember(ctx){NexusSourceRegistry(ctx)}
    val accounts=saved.accounts
    val firstAvailable=saved.uploadChoice()==NexusCloudAccess.UploadChoice.CONNECT_FIRST
    val uploadSettingsAvailable=saved.uploadSettingsAvailable
    val canAdd=uploadSettingsAvailable&&(accounts.isNotEmpty()||firstAvailable)
    // With one connected account, browse its actual isolated scope directly.
    // Multiple-account filtering remains available if ever configured.
    var accountScope by remember{mutableStateOf(accounts.singleOrNull()?.scope.orEmpty())}
    var accountLabel by remember{mutableStateOf(if(connectOnOpen)"Primary" else "")}
    val publicationScope=saved.publicationScope
    // A settings retry is a read, not another request to enroll or connect.
    var addingAccount by remember{mutableStateOf(saved.firstConnection(connectOnOpen,access.retries))}
    val initialReconnect=remember{accounts.singleOrNull()?.scope?.takeIf{
        connectOnOpen&&access.retries==0&&uploadSettingsAvailable
    }}
    var checkingSavedConnection by remember(initialReconnect){mutableStateOf(initialReconnect!=null)}
    var openingReconnect by remember(initialReconnect){mutableStateOf(false)}
    var connecting by remember{mutableStateOf(false)}
    var publicationProblem by remember{mutableStateOf(saved.attention)}
    var confirmStop by remember{mutableStateOf<Pair<String,Long>?>(null)}
    LaunchedEffect(accounts,uploadSettingsAvailable,saved.epoch,saved.publicationScope){
        if(!uploadSettingsAvailable){addingAccount=false;openingReconnect=false}
        if(accounts.none{it.scope==initialReconnect})openingReconnect=false
        confirmStop?.let{(browser,policy)->
            if(!uploadSettingsAvailable||browser!=saved.publicationScope||policy!=saved.epoch)confirmStop=null
        }
    }
    suspend fun readSavingMode()=access.refresh()?.also{publicationProblem=it.attention}
    fun reread(after:(NexusCloudAccess.Snapshot)->Unit){
        if(connecting)return
        connecting=true
        scope.launch{
            try{readSavingMode()?.let(after)}finally{connecting=false}
        }
    }
    var showSources by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("")}
    LaunchedEffect(initialReconnect){
        val id=initialReconnect?:return@LaunchedEffect
        if(!checkingSavedConnection)return@LaunchedEffect
        status="Checking saved TeraBox access…"
        try{
            runInterruptible(Dispatchers.IO){
                FgTeraboxClient.forScope(ctx,id).checkSavedBrowseRoot(id)
            }
            val current=access.snapshot?:return@LaunchedEffect
            if(current.accounts.none{it.scope==id})return@LaunchedEffect
            if(current.attention){
                status="TeraBox connected. Automatic saving needs attention."
                showSources=true
            }else{
                status=""
                onReturn()
            }
        }catch(stopped:CancellationException){throw stopped}
        catch(failed:FgTeraboxClient.MetadataFailure){
            // Opening the connection flow is not evidence that the saved
            // session needs renewal. Only a live, scoped root rejection is.
            if(failed.sessionExpired&&failed.operation=="directory listing"&&
                access.snapshot?.accounts?.any{it.scope==id}==true){
                openingReconnect=true
                status=""
            }else status="TeraBox couldn’t check the account. Retry before changing access."
        }catch(_:Exception){
            status="Couldn’t reach TeraBox. Retry without changing the saved connection."
        }finally{checkingSavedConnection=false}
    }
    var folder by remember{mutableStateOf("/")}
    var page by remember{mutableIntStateOf(1)}
    var hasNextCloudPage by remember{mutableStateOf(false)}
    var listingJob by remember{mutableStateOf<Job?>(null)}
    var cloudToken by remember{mutableStateOf(Any())}
    val cloudHistory=remember{mutableStateListOf<Triple<String,String,Int>>()}
    var rows by remember{mutableStateOf<List<NexusUnifiedEntry>>(emptyList())}
    var sourceRoots by remember{mutableStateOf<Map<Uri,String>>(emptyMap())}
    var sourceRootsState by remember{mutableStateOf("")}
    LaunchedEffect(showSources){
        if(!showSources)return@LaunchedEffect
        sourceRoots=emptyMap()
        sourceRootsState="Reading authorized folders…"
        try{
            sourceRoots=com.ailm.android.runtime.NexusMetadataRead.read{registry.connections().toMap()}
            sourceRootsState=""
        }catch(stopped:CancellationException){throw stopped}
        catch(_:Exception){sourceRootsState="Could not read the connected folders. Reopen Sources to try again."}
    }
    var selected by remember{mutableStateOf<NexusUnifiedEntry?>(null)}
    var sourcePage by remember{mutableStateOf<NexusSourceTreePage?>(null)}
    val selectedTree=sourcePage?.tree
    var sourceJob by remember{mutableStateOf<Job?>(null)}
    var sourceSignal by remember{mutableStateOf<android.os.CancellationSignal?>(null)}
    var sourceRows by remember{mutableStateOf(DevicePage(emptyList(),false))}
    val treeHistory=remember{mutableStateListOf<NexusSourceTreePage>()}
    fun cancelSource(){
        val old=sourceSignal
        sourceSignal=null
        sourceJob?.cancel()
        old?.cancel()
    }
    DisposableEffect(Unit){onDispose{sourceSignal?.cancel()}}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null)scope.launch{
            try{
                withContext(Dispatchers.IO){registry.connectReadOnly(uri)}
                status="Authorized folder connected"
            }catch(stopped:CancellationException){throw stopped}
            catch(_:Exception){status="Folder access could not be granted. Select the folder again."}
        }
    }
    fun refresh(explicit:Boolean=false){
        val path=folder;val current=page;val requestedScope=accountScope
        val directory=access.snapshot?:return
        val chosen=directory.accounts.filter{directory.canBrowse(it.scope,requestedScope)}
        val token=Any()
        cloudToken=token
        listingJob?.cancel()
        rows=emptyList();selected=null;hasNextCloudPage=false
        if(chosen.isEmpty()||sourcePage!=null)return
        fun stillSelected()=cloudToken===token&&sourcePage==null&&folder==path&&page==current&&requestedScope==accountScope&&
            access.snapshot?.accounts===directory.accounts
        listingJob=scope.launch{
            status="Reading "+NexusCloudTreeActions.literal(path)
            try{
                val result=runInterruptible(Dispatchers.IO){
                    val found=mutableListOf<NexusUnifiedEntry>()
                    val errors=mutableListOf<String>()
                    var more=false
                    var rejected=0
                    for(account in chosen){
                        if(Thread.currentThread().isInterrupted)throw CancellationException("Source changed")
                        try{
                            val client=FgTeraboxClient.forScope(ctx,account.scope)
                            val raw=if(explicit)client.refreshDirectoryPage(path,current)
                                else client.cachedDirectoryPage(path,current,true)
                                    ?:client.refreshDirectoryPage(path,current)
                            val decoded=NexusSourceCloudRows.decode(account.scope,account.label,path,current,raw)
                            client.requireScope(account.scope)
                            if(raw.length()>=FgTeraboxClient.pageSize())more=true
                            found+=decoded.rows
                            rejected+=decoded.rejected
                        }catch(stopped:CancellationException){throw stopped}
                        catch(_:Exception){errors.add(NexusCloudTreeActions.literal(account.label))}
                    }
                    val notice=buildList<String>{
                        if(errors.isNotEmpty())add("Could not read: "+errors.joinToString(", ")+". Retry or check account access.")
                        if(rejected>0)add("Could not verify $rejected entries. Refresh the folder.")
                        if(found.isEmpty()&&isEmpty())add(if(current==1)"This folder is empty." else "No more items on this page.")
                    }
                    Triple(found,notice.joinToString(" "),more)
                }
                if(stillSelected()){
                    rows=result.first;status=result.second;hasNextCloudPage=result.third
                }
            }catch(stopped:CancellationException){throw stopped}
            catch(_:Exception){
                if(stillSelected())status="TeraBox is unavailable. Check your connection and retry."
            }
        }
    }

    fun currentCloudFile(entry:NexusUnifiedEntry):Uri? {
        val uri=entry.uri
        if(uri==null||entry !in rows||entry.listingPage!=page||entry.folder||
            entry.path?.substringBeforeLast('/')?.ifEmpty{"/"}!=folder||
            access.snapshot?.canBrowse(entry.account,accountScope)!=true||!FgTeraboxClient.scopeActive(ctx,entry.account)){
            status="This selection changed. Refresh the folder."
            return null
        }
        return uri
    }
    fun browseTree(target:NexusSourceTreePage){
        cancelSource()
        sourcePage=target
        sourceRows=DevicePage(emptyList(),false)
        val request=android.os.CancellationSignal()
        sourceSignal=request
        sourceJob=scope.launch{
            status="Reading folder · page "+target.number
            try{
                val received=target.read(ctx,request)
                if(sourcePage==target&&sourceSignal===request){
                    sourceRows=received
                    status=when{
                        received.rows.isEmpty()&&target.offset>0->"No more items. Return to the previous page."
                        received.rows.isEmpty()->"This folder is empty."
                        !target.canAdvance&&received.more->"This folder may have more items than the provider can show."
                        else->"Page "+target.number+" · "+received.rows.size+" items"
                    }
                }
            }catch(stopped:CancellationException){throw stopped}
            catch(_:Exception){
                if(sourcePage==target&&sourceSignal===request)
                    status="Could not read this folder page. Reload or choose the folder again in Sources."
            }
        }
    }
    fun openSource(target:NexusSourceTreePage,row:DeviceChild,details:Boolean){
        if(target!=sourcePage||row !in sourceRows.rows)return
        cancelSource()
        val request=android.os.CancellationSignal()
        sourceSignal=request
        sourceJob=scope.launch{
            status="Checking the selected file"
            try{
                val matches=target.current(ctx,row,request)
                if(sourcePage!=target||sourceSignal!==request)return@launch
                check(matches)
                status=""
                if(row.folder){
                    check(row.id!=target.id&&treeHistory.none{it.id==row.id})
                    treeHistory.add(target)
                    browseTree(target.copy(id=row.id,offset=0))
                }else if(details)NexusFileDetails.show(ctx as Activity,row.uri,row.resolved,row.name)
                else onOpen(row.uri,row.resolved,row.name,-1)
            }catch(stopped:CancellationException){throw stopped}
            catch(_:Exception){
                if(sourcePage==target&&sourceSignal===request)
                    status="The selection changed or is unavailable. Reload the folder."
            }
        }
    }
    fun leaveSource(){
        if(treeHistory.isNotEmpty()){
            val parent=treeHistory.removeAt(treeHistory.lastIndex)
            browseTree(parent)
        }else{
            cancelSource()
            sourcePage=null
            sourceRows=DevicePage(emptyList(),false)
            status=""
        }
    }
    fun cloudUp(){
        val parent=folder.substringBeforeLast('/',"/").ifBlank{"/"}
        val prior=cloudHistory.lastOrNull()?.takeIf{it.second==parent&&
            (it.first.isEmpty()||it.first==accountScope)}
        if(prior!=null){
            cloudHistory.removeAt(cloudHistory.lastIndex)
            accountScope=prior.first;page=prior.third
        }else{cloudHistory.clear();page=1}
        folder=parent;rows=emptyList();selected=null;hasNextCloudPage=false
    }
    androidx.activity.compose.BackHandler(enabled=(sourcePage!=null||folder!="/")&&!showSources&&
        !addingAccount&&selected==null&&confirmStop==null){
        if(sourcePage!=null)leaveSource() else cloudUp()
    }
    LaunchedEffect(accounts,accountScope,folder,page,selectedTree,checkingSavedConnection,openingReconnect){
        if(!checkingSavedConnection&&!openingReconnect)refresh()
    }
    Column(Modifier.fillMaxSize().padding(horizontal=20.dp,vertical=12.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text(if(selectedTree==null)"TeraBox" else "Device folders",color=C_TEXT,
                fontSize=16.sp,modifier=Modifier.weight(1f))
            TextButton(enabled=!connecting,onClick={reread{showSources=true}}){Text("Sources")}
        }
        if(openingReconnect&&uploadSettingsAvailable)accounts.singleOrNull{it.scope==initialReconnect}?.let{current->
            BrowseReconnect(current,{openingReconnect=false;onReturn()}){
                openingReconnect=false
                reread{fresh->
                    if(fresh.attention||fresh.accounts.none{it.scope==current.scope})showSources=true else onReturn()
                }
            }
        }
        if(selectedTree==null&&!addingAccount&&!checkingSavedConnection&&!openingReconnect&&uploadSettingsAvailable&&accounts.isNotEmpty()){
            val eligible=accounts.filter{accountScope.isEmpty()||it.scope==accountScope}
            BrowseReconnectAction(eligible,enabled=!connecting){previous,verified->
                reread{fresh->
                    if(fresh.accounts.none{it.scope==verified.scope})status="Account changed. Check Sources."
                    else if(previous==verified.scope&&accountScope==previous)refresh(true)
                    else{
                        cloudHistory.clear()
                        accountScope=verified.scope
                        folder="/";page=1;rows=emptyList();selected=null;hasNextCloudPage=false
                    }
                }
            }
        }
        confirmStop?.takeIf{uploadSettingsAvailable&&it.first==saved.publicationScope&&it.second==saved.epoch}?.let{(browser,policy)->
            AlertDialog(onDismissRequest={confirmStop=null},
                title={Text("Turn off automatic saving?")},
                text={Text("This stops automatic saving for all accounts. Downloads may wait. One-time uploads in progress will also need fresh approval in Upload history. Completed copies and local files won’t be deleted.")},
                confirmButton={TextButton(enabled=!connecting,onClick={
                    confirmStop=null;connecting=true
                    scope.launch{
                        try{
                            withContext(Dispatchers.IO){NexusCloudPublication.stopAutomatic(ctx,browser,policy)}
                            val fresh=readSavingMode()?:return@launch
                            status=when{
                                !fresh.uploadSettingsAvailable->"Couldn’t confirm automatic saving. Check Sources."
                                !fresh.automatic->"Automatic saving off. You can still upload files individually."
                                else->"Automatic saving changed again. Check Sources."
                            }
                        }catch(stop:CancellationException){throw stop}
                        catch(_:Exception){
                            readSavingMode()
                            status="Couldn’t confirm the change. Check Sources before trying again."
                        }finally{connecting=false}
                    }
                }){Text("Turn off")}},
                dismissButton={TextButton(onClick={confirmStop=null}){Text("Keep on")}})
        }
        if(showSources)AlertDialog(
            onDismissRequest={showSources=false},
            title={Text("Sources and accounts")},
            text={
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    if(canAdd)UnifiedButton(if(firstAvailable)"Connect TeraBox" else "Add TeraBox account",!connecting){
                        showSources=false;accountLabel=if(firstAvailable)"Primary" else "";addingAccount=true
                    }else if(uploadSettingsAvailable)Text("Saved TeraBox access is unavailable. Refresh the account list before making changes.")
                    if(!uploadSettingsAvailable){
                        Text("Upload settings couldn’t be confirmed. No saving settings were changed.")
                        TextButton(enabled=!connecting,onClick={reread{}}){Text("Retry upload settings")}
                    }else if(accounts.isNotEmpty()){
                        Text("Automatic saving",fontWeight=FontWeight.Medium)
                        Text("Choosing an account turns on automatic saving and resumes eligible requests. Existing destinations stay unchanged.")
                        accounts.forEach{account->
                            val active=saved.activeFor(account.scope)
                            val label=NexusCloudTreeActions.literal(account.label)
                            UnifiedButton(if(active)label+" · Active" else "Use "+label+" for downloads",
                                !active&&!connecting&&account.scope in saved.available){
                                connecting=true
                                val activeAtSelection=publicationScope
                                scope.launch{
                                    try{
                                        val selectedAccount=try{
                                            check(saved.sameDownloadSettings(access.checked()))
                                            withContext(Dispatchers.IO){
                                                NexusCloudPublication.selectAccount(ctx,account.scope,activeAtSelection,saved.epoch)
                                            }
                                            true
                                        }catch(stop:CancellationException){throw stop}
                                        catch(_:Exception){false}
                                        val fresh=readSavingMode()?:return@launch
                                        val ready=selectedAccount&&fresh.activeFor(account.scope)
                                        status=if(ready)"Download destination updated"
                                            else "Couldn’t confirm automatic saving. Check account access and try again."
                                        publicationProblem=!ready
                                        showSources=false
                                    }finally{connecting=false}
                                }
                            }
                        }
                        if(saved.automatic)UnifiedButton("Turn off automatic saving",!connecting){
                            confirmStop=publicationScope to saved.epoch
                            showSources=false
                        }
                        else Text("Automatic saving off. You can still upload from your phone.")
                    }
                    UnifiedButton("Authorize device folder"){showSources=false;picker.launch(null)}
                    if(sourceRootsState.isNotEmpty())Text(sourceRootsState)
                    sourceRoots.forEach{(tree,epoch)->
                        val root=runCatching{NexusDeviceRootLabel.of(tree).full}.getOrNull()
                        UnifiedButton(root?:"Unavailable folder"){
                            showSources=false
                            val doc=runCatching{DocumentsContract.getTreeDocumentId(tree)}.getOrNull()
                            if(!doc.isNullOrBlank()&&root!=null){
                                treeHistory.clear()
                                browseTree(NexusSourceTreePage(tree,epoch,doc))
                            }
                            else status="Folder access expired. Authorize the folder again."
                        }
                    }
                }
            },
            confirmButton={TextButton(onClick={showSources=false}){Text("Done")}}
        )
        if(addingAccount&&canAdd)ConnectNexusAccount(accountLabel,false,connecting,status,
            dismiss={addingAccount=false;status="";if(connectOnOpen)onReturn()},
            offerAutomatic=publicationScope.isBlank()){label,token,automatic->
            connecting=true;status="Checking account access"
            val first=accounts.isEmpty()
            val activeAtSelection=publicationScope
            scope.launch{
                try{
                    val before=access.checked()
                    check(saved.sameDownloadSettings(before))
                    if(first)check(before.uploadChoice()==NexusCloudAccess.UploadChoice.CONNECT_FIRST)
                    val account=withContext(Dispatchers.IO){
                        NexusCloudPublication.addAccount(ctx,label,token,firstOnly=first)
                    }
                    val linked=readSavingMode()?:return@launch
                    check(linked.accounts.any{it.scope==account.scope})
                    cloudHistory.clear();accountScope=account.scope;folder="/";page=1
                    rows=emptyList();selected=null;addingAccount=false;accountLabel=""
                    status=""
                    if(automatic){
                        val ready=try{
                            // Registration may span a network round trip. An intervening
                            // pause, destination change or unavailable link cancels opt-in.
                            check(before.epoch==linked.epoch&&before.automatic==linked.automatic&&
                                before.publicationScope==linked.publicationScope&&account.scope in linked.available)
                            check(linked.sameDownloadSettings(access.checked()))
                            withContext(Dispatchers.IO){
                                NexusCloudPublication.selectAccount(ctx,account.scope,activeAtSelection,before.epoch)
                            }
                            true
                        }catch(stop:CancellationException){throw stop}
                        catch(_:Exception){false}
                        val fresh=readSavingMode()?:return@launch
                        publicationProblem=!ready||!fresh.activeFor(account.scope)
                        if(!publicationProblem&&connectOnOpen)onReturn()
                    }else{
                        if(connectOnOpen)onReturn()
                    }
                }catch(stop:CancellationException){throw stop}
                catch(_:Exception){
                    val fresh=readSavingMode()?:return@launch
                    if(!saved.sameDownloadSettings(fresh)){addingAccount=false;showSources=true}
                    status="Could not confirm TeraBox access. Check the saved accounts before retrying."
                }finally{connecting=false}
            }
        }
        if(selectedTree==null&&accounts.isNotEmpty())Row(verticalAlignment=Alignment.CenterVertically){
            Text(NexusCloudTreeActions.literal(folder),color=C_SILVER,fontSize=12.sp,modifier=Modifier.weight(1f),maxLines=1)
            TextButton(onClick={cloudUp()},enabled=folder!="/"){Text("Up")}
            TextButton(onClick={refresh(true)}){Text("Refresh")}
        }
        if(selectedTree==null&&accounts.isEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    if(firstAvailable){
                        Text("No connected accounts",color=C_TEXT,style=MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(12.dp))
                        Button(enabled=!connecting,onClick={accountLabel="Primary";addingAccount=true;status=""}){Text("Connect TeraBox")}
                    }else{
                        Text(if(uploadSettingsAvailable)"Saved TeraBox access unavailable" else "No saved browsing accounts",
                            color=C_TEXT,style=MaterialTheme.typography.titleMedium)
                        Text("Your settings and pending transfers haven’t changed.",color=C_MUTED)
                        TextButton(enabled=!connecting,onClick={reread{status=""}}){Text("Refresh accounts")}
                    }
                }
            }
        }
        val missingScope=accountScope.isNotEmpty()&&accounts.none{it.scope==accountScope}
        if(selectedTree==null&&missingScope&&accounts.isNotEmpty()){
            Text("Selected account unavailable. Choose a connected account to browse its folders.",color=C_MUTED)
        }
        if(selectedTree==null&&(accounts.size>1||missingScope&&accounts.isNotEmpty())){
            var menu by remember(accounts){mutableStateOf(false)}
            Box{
                TextButton(onClick={menu=true}){Text(accounts.firstOrNull{it.scope==accountScope}?.label?.let{NexusCloudTreeActions.literal(it)}?:if(missingScope)"Choose account" else "All accounts")}
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                    DropdownMenuItem(text={Text("All accounts")},onClick={menu=false;cloudHistory.clear();if(accountScope.isEmpty()&&folder=="/"&&page==1)refresh() else{rows=emptyList();accountScope="";folder="/";page=1}})
                    accounts.forEach{account->DropdownMenuItem(text={Text(NexusCloudTreeActions.literal(account.label))},onClick={
                        menu=false;cloudHistory.clear();if(accountScope==account.scope&&folder=="/"&&page==1)refresh() else{rows=emptyList();accountScope=account.scope;folder="/";page=1}
                    })}
                }
            }
        }
        if((!uploadSettingsAvailable||publicationProblem)&&!(addingAccount&&canAdd))Row(verticalAlignment=Alignment.CenterVertically){
            Text(if(uploadSettingsAvailable)"Upload setup needs attention. Browsing remains available."
                else if(accounts.isNotEmpty())"Upload settings unavailable. You can still browse TeraBox."
                else "Upload settings unavailable.",color=C_MUTED,fontSize=12.sp,modifier=Modifier.weight(1f))
            TextButton(enabled=!connecting,onClick={reread{showSources=true}}){Text("Retry")}
        }
        else if(!addingAccount&&selectedTree==null&&accounts.isNotEmpty()&&!saved.automatic){
            Text("Manual uploads only · automatic saving off",color=C_MUTED,fontSize=12.sp)
        }
        if(status.isNotBlank()&&!addingAccount)Text(status,color=C_MUTED,fontSize=12.sp,modifier=Modifier.padding(vertical=8.dp))
        if(selectedTree!=null||accounts.isNotEmpty())
        LazyVerticalGrid(columns=GridCells.Fixed(2),
            modifier=Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            val target=sourcePage
            if(target!=null){
                item(span={GridItemSpan(maxLineSpan)}){
                    Row(horizontalArrangement=Arrangement.spacedBy(9.dp)){
                        UnifiedButton("Back"){leaveSource()}
                        UnifiedButton("Reload"){browseTree(target)}
                    }
                }
                if(target.offset>0)item(span={GridItemSpan(maxLineSpan)}){
                    UnifiedButton("Previous page · "+(target.number-1)){browseTree(target.previous())}
                }
                items(sourceRows.rows,key={it.uri.toString()}){row->
                    val entry=NexusUnifiedEntry(row.name,if(row.size>=0)(row.size/1024).toString()+" KiB" else "Folder / file",
                        "SAF",row.uri,row.resolved,size=row.size,folder=row.folder,modified=row.modified,
                        objectId=if(target.cloud)"" else NexusFederationPolicy.folderKey(target.tree.toString(),target.epoch))
                    NexusCloudContentTile(entry,null,"","",0,
                        onDetails={openSource(target,row,true)},onOpen={openSource(target,row,false)})
                }
                if(sourceRows.more&&target.canAdvance)item(span={GridItemSpan(maxLineSpan)}){
                    UnifiedButton("Next page · "+(target.number+1)){browseTree(target.next())}
                }
            }else{
                if(page>1)item(span={GridItemSpan(maxLineSpan)}){
                    UnifiedButton("Previous page · "+(page-1)){
                        if(page>1){rows=emptyList();hasNextCloudPage=false;page--}
                    }
                }
                val visibleRows=rows
                items(visibleRows,key={it.account+":"+it.path}){entry->
                    val entryClient=remember(entry.account){runCatching{FgTeraboxClient.forScope(ctx,entry.account)}.getOrNull()}
                    NexusCloudContentTile(entry,entryClient,entry.account,folder,page,onDetails={
                        if(currentCloudFile(entry)!=null)selected=entry
                    },onOpen={
                        if(entry.folder&&entry.path!=null){
                            if(entry in rows&&entry.listingPage==page&&entryClient!=null&&
                                access.snapshot?.canBrowse(entry.account,accountScope)==true&&FgTeraboxClient.scopeActive(ctx,entry.account)){
                                cloudHistory.add(Triple(accountScope,folder,page))
                                accountScope=entry.account;folder=entry.path;page=1;rows=emptyList();hasNextCloudPage=false
                            }else status="This folder changed. Refresh its parent."
                        }else currentCloudFile(entry)?.let{onOpen(it,entry.mime,entry.title,-1)}
                    })
                }
                if(hasNextCloudPage)item(span={GridItemSpan(maxLineSpan)}){
                    UnifiedButton("Next cloud page"){
                        if(page<100000){rows=emptyList();hasNextCloudPage=false;page++}
                        else status="The provider’s last page is full. This folder may have more items."
                    }
                }
            }
        }
    }
    selected?.let{entry->
        AlertDialog(onDismissRequest={selected=null},
            title={Text(NexusCloudTreeActions.literal(entry.title))},
            text={Text("Open or view file metadata.")},
            confirmButton={
                TextButton(onClick={
                    selected=null
                    currentCloudFile(entry)?.let{onOpen(it,entry.mime,entry.title,-1)}
                }){Text("Open")}
            },
            dismissButton={
                TextButton(onClick={
                    selected=null
                    currentCloudFile(entry)?.let{NexusFileDetails.show(ctx as Activity,it,entry.mime,entry.title)}
                }){Text("Details")}
            }
        )
    }
}

@Composable
private fun NexusUnifiedOrganize(initialPage:String){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var page by remember(initialPage){mutableStateOf(initialPage)}
    var status by remember(initialPage){mutableStateOf("Loading…")}
    var rows by remember{mutableStateOf<List<String>>(emptyList())}
    var tag by remember{mutableStateOf("")}
    var family by remember{mutableStateOf("")}
    val importPicker=rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)scope.launch{
            status="Importing selected Fusion JSON"
            runCatching{withContext(Dispatchers.IO){
                val buffer=java.io.ByteArrayOutputStream()
                ctx.contentResolver.openInputStream(uri)?.use{input->
                    val block=ByteArray(32768)
                    while(true){
                        val n=input.read(block)
                        if(n<0)break
                        if(buffer.size()+n>32*1024*1024)
                            throw java.io.IOException("Fusion import exceeds 32 MiB")
                        buffer.write(block,0,n)
                    }
                }?:throw java.io.IOException("Input is not readable")
                val db=LocalDatabase(ctx)
                try{
                    FusionDatabaseRepository(db)
                        .importJson(buffer.toString("UTF-8"),false).toMap().toString()
                }finally{db.close()}
            }}.onSuccess{status=it}.onFailure{
                status="Fusion import failed: "+it.message.orEmpty().take(140)
            }
        }
    }
    val exportPicker=rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")){uri->
        if(uri!=null)scope.launch{
            status="Exporting Fusion records"
            runCatching{withContext(Dispatchers.IO){
                val db=LocalDatabase(ctx)
                val json=try{FusionDatabaseRepository(db).exportJson(true)}
                    finally{db.close()}
                if(json.length>96*1024*1024)
                    throw java.io.IOException("Export exceeds safe in-memory JSON size")
                ctx.contentResolver.openOutputStream(uri,"wt")?.use{
                    it.write(json.toByteArray(Charsets.UTF_8));it.flush()
                }?:throw java.io.IOException("Export target unavailable")
                "Fusion JSON exported to selected destination"
            }}.onSuccess{status=it}.onFailure{
                status="Fusion export failed: "+it.message.orEmpty().take(140)
            }
        }
    }
    fun run(label:String,task:()->List<String>){
        scope.launch{
            status=label
            rows=emptyList()
            runCatching{withContext(Dispatchers.IO){task()}}
                .onSuccess{rows=it;status=it.size.toString()+" entries"}
                .onFailure{status="Unavailable: "+it.message.orEmpty().take(140)}
        }
    }
    LaunchedEffect(page){
        when(page){
            "Fusion"->run("Reading Fusion",{
                val db=LocalDatabase(ctx)
                try{FusionDatabaseRepository(db).logicalContentCounts().map{
                    it.key+": "+it.value
                }}finally{db.close()}
            })
            "Tags"->run("Reading Fusion tags",{
                StandaloneRuntime.initialize(ctx)
                StandaloneRuntime.getTags().take(250)
            })
            "Reviews"->run("Reading native reviews",{
                StandaloneRuntime.initialize(ctx)
                StandaloneRuntime.getReviewQueue().take(120).map{it.toString().take(300)}
            })
            "Scanning"->run("Reading scan status",{
                StandaloneRuntime.initialize(ctx)
                StandaloneRuntime.scanStatus().map{it.key+": "+it.value}
            })
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal=20.dp,vertical=12.dp)){
        if(initialPage=="Fusion")Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            listOf("Fusion","Tags").forEach{label->
                FilterChip(selected=page==label,onClick={page=label},
                    label={Text(label,fontSize=12.sp)})
            }
        }
        if(page=="Fusion"){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                UnifiedButton("Validate"){
                    run("Validating Fusion",{
                        val db=LocalDatabase(ctx)
                        try{listOf(FusionDatabaseRepository(db).validateDatabase(false)
                            .toMap().toString().take(2500))}
                        finally{db.close()}
                    })
                }
                UnifiedButton("Import JSON"){importPicker.launch(arrayOf("application/json"))}
                UnifiedButton("Export JSON"){exportPicker.launch("nexus-fusion.json")}
            }
        }
        if(page=="Tags"){
            UnifiedField(tag,{tag=it},"Canonical tag")
            UnifiedField(family,{family=it},"Two-letter family")
            UnifiedButton("Create tag",tag.isNotBlank()&&family.trim().length==2){
                val chosen=tag.trim();val id=family.trim().uppercase()
                run("Creating tag",{
                    StandaloneRuntime.createNativeTag(chosen,id)
                    StandaloneRuntime.getTags().take(250)
                })
                tag=""
            }
        }
        if(page=="Scanning"){
            UnifiedButton("Scan authorized source"){
                val options=NexusSourceRegistry(ctx).roots()
                if(options.isEmpty())status="Connect a source folder in Library / TeraBox first"
                else android.app.AlertDialog.Builder(ctx)
                    .setTitle("Choose granted image source")
                    .setItems(options.map{it.lastPathSegment}.toTypedArray()){_,index->
                        val source=options[index].toString()
                        run("Starting Core scan",{
                            StandaloneRuntime.initialize(ctx)
                            listOf(StandaloneRuntime.startScan(source).toString())
                        })
                    }.show()
            }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                UnifiedButton("Pause"){
                    run("Pausing scan",{listOf(StandaloneRuntime.pauseScan().toString())})
                }
                UnifiedButton("Resume"){
                    run("Resuming scan",{listOf(StandaloneRuntime.resumeScan().toString())})
                }
                UnifiedButton("Stop"){
                    android.app.AlertDialog.Builder(ctx)
                        .setTitle("Cancel active scan?")
                        .setMessage("Stop indexing without deleting original files.")
                        .setNegativeButton("Keep scanning",null)
                        .setPositiveButton("Stop scan"){_,_->
                            run("Cancelling scan",{
                                listOf(StandaloneRuntime.cancelScan().toString())
                            })
                        }.show()
                }
            }
        }
        Text(status,color=C_MUTED,fontSize=12.sp,
            modifier=Modifier.padding(vertical=12.dp))
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){
            items(rows){entry->
                UnifiedEntryCard(NexusUnifiedEntry(entry,"","Fusion")){}
            }
        }
    }
}

@Composable
private fun NexusUnifiedIntelligence(){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var page by remember{mutableStateOf("Models")}
    var status by remember{mutableStateOf("Actual native Core runtime")}
    var rows by remember{mutableStateOf<List<String>>(emptyList())}
    fun run(){
        scope.launch{
            status="Loading "+page.lowercase()
            runCatching{withContext(Dispatchers.IO){
                StandaloneRuntime.initialize(ctx)
                when(page){
                    "Models"->StandaloneRuntime.listInstalledAiModels().map{
                        it.toString().take(250)}
                    "Queue"->StandaloneRuntime.listAiTasks(50).map{
                        it.toString().take(250)}
                    "Hardware"->StandaloneRuntime.detectAiHardwareProfile().map{
                        it.key+": "+it.value}
                    else->StandaloneRuntime.healthStatus().map{it.key+": "+it.value}
                }
            }}.onSuccess{rows=it;status=it.size.toString()+" native entries"}
                .onFailure{status="Native runtime unavailable: "+it.message.orEmpty().take(120)}
        }
    }
    LaunchedEffect(page){run()}
    Column(Modifier.fillMaxSize().padding(horizontal=20.dp,vertical=12.dp)){
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            listOf("Models","Queue","Hardware","Health").forEach{choice->
                FilterChip(selected=page==choice,onClick={page=choice},
                    label={Text(choice,fontSize=12.sp)})
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            UnifiedButton("Refresh"){run()}
            if(page=="Queue"){
                UnifiedButton("Pause"){scope.launch {
                    status=withContext(Dispatchers.IO){
                        StandaloneRuntime.pauseAiQueue().toString()
                    };run()
                }}
                UnifiedButton("Resume"){scope.launch {
                    status=withContext(Dispatchers.IO){
                        StandaloneRuntime.resumeAiQueue().toString()
                    };run()
                }}
            }
        }
        Text(status,color=C_MUTED,fontSize=12.sp,
            modifier=Modifier.padding(vertical=12.dp))
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){
            items(rows){entry->
                UnifiedEntryCard(NexusUnifiedEntry(entry,"","Core")){}
            }
        }
    }
}
