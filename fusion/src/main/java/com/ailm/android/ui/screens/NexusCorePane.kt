package com.ailm.android.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ailm.android.startup.AppBootstrap
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.AutomationStartPolicy
import com.ailm.android.runtime.AutomationSourcePolicy
import com.ailm.android.runtime.NexusAutomationPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import com.ailm.android.ui.navigation.AppDestination
import com.ailm.android.ui.viewmodel.AppViewModel

/** Directly reuse the complete Core ViewModel and native content screens.
 * Nexus owns the only permanent navigation; no donor Activity or NavHost.
 */
@Composable
fun NexusCorePane(section:String,onRoute:(String)->Unit){
    NexusCorePane(section,onRoute,{})
}

@Composable
fun NexusCorePane(section:String,onRoute:(String)->Unit,activityExtras:@Composable ()->Unit){
    val context=LocalContext.current
    if(section in setOf("Collections","Core:Collections")){
        LaunchedEffect(section){onRoute("ReturnLibrary")}
        return
    }
    val root=when(section){
        "CoreGallery"->AppDestination.LibraryBrowser
        "Preference suggestions"->AppDestination.Collections
        "Taxonomy"->AppDestination.Tags
        "Review"->AppDestination.ReviewQueue
        "Intelligence"->AppDestination.PluginManager
        else->if(section.startsWith("Core:"))AppDestination.entries.firstOrNull{it.name==section.substringAfter(":")} else AppDestination.Automation
    }
    if(root==null){
        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){TextButton(onClick={onRoute("Activity")}){Text("Destination unavailable · Return to activity")}}
        return
    }
    var trail by rememberSaveable(section){mutableStateOf(arrayListOf(root.name))}
    var attempt by remember { mutableIntStateOf(0) }
    var bootReady by remember{mutableStateOf(AppBootstrap.isInitializationCompleted())}
    LaunchedEffect(attempt){
        AppBootstrap.initializeApplication(context.applicationContext)
        AppBootstrap.awaitInitialization()
        bootReady=true
    }
    if(!bootReady||!AppBootstrap.isRuntimeInitialized()){
        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if(!bootReady) {
                    CircularProgressIndicator()
                    Text("Opening Library automation", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text("Library automation could not be opened", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = {
                        bootReady = false
                        AppBootstrap.retryInitialization(context.applicationContext)
                        attempt++
                    }) { Text("Retry") }
                }
            }
        }
        return
    }
    val vm:AppViewModel=viewModel()
    if(section=="Activity"){
        NexusAutomationActivity(vm,onRoute,activityExtras)
        return
    }
    val screen=AppDestination.valueOf(trail.last())
    if(screen==AppDestination.Collections&&section!="Preference suggestions"){
        LaunchedEffect(section){onRoute("ReturnLibrary")}
        return
    }
    fun returnFromScreen(){
        if(trail.size>1)trail=ArrayList(trail.dropLast(1)) else onRoute("Back")
    }
    BackHandler(enabled=trail.size>1){returnFromScreen()}
    fun openGallery(route:String){
        // Re-selecting the same shell section is a no-op. Pop an existing
        // embedded artwork index instead, without crossing host account scopes.
        val index=trail.lastIndexOf(AppDestination.LibraryBrowser.name)
        if(route=="Core:LibraryBrowser"&&index>=0)trail=ArrayList(trail.take(index+1))
        else onRoute(route)
    }
    fun push(next:AppDestination){if(next!=screen)trail=ArrayList(trail+next.name)}
    fun navigate(next:AppDestination){
        when(next){
            AppDestination.Dashboard->when(screen){
                AppDestination.ImageViewer->returnFromScreen()
                AppDestination.FolderBrowser,AppDestination.BulkOperations->onRoute("CoreGallery")
                AppDestination.Search,AppDestination.AdvancedSearch,AppDestination.SemanticSearch->onRoute("CoreGallery")
                else->openGallery("Core:LibraryBrowser")
            }
            // Review's Gallery action opens the host's registered Library,
            // not the separate Core artwork index. Keep explicit Core routes intact.
            AppDestination.LibraryBrowser->openGallery(
                if(section=="Review"&&screen==AppDestination.ReviewQueue) "CoreGallery" else "Core:LibraryBrowser"
            )
            AppDestination.Collections->onRoute("ReturnLibrary")
            AppDestination.Automation->onRoute("Activity")
            AppDestination.ReviewQueue->onRoute("Review")
            AppDestination.Tags->onRoute("Taxonomy")
            AppDestination.KnowledgePacks->push(AppDestination.FusionDatabase)
            AppDestination.Downloads->onRoute("Transfers")
            // Existing Core specialist views are contextual, not new global tabs.
            else->push(next)
        }
    }
    CompositionLocalProvider(LocalEmbeddedCore provides true,
        LocalNexusReviewScope provides if(section=="Core:ReviewQueue")"processing" else "decisions"){
        ScreenScaffold(destination=screen,onNavigate=::navigate,appViewModel=vm,
            artworkSuggestionsOnly=section=="Preference suggestions"&&screen==root)
    }
}
internal val LocalEmbeddedCore=staticCompositionLocalOf{false}
internal val LocalNexusReviewScope=staticCompositionLocalOf<String?>{null}

/** Host-supplied original image renderer. Fusion remains independently
 * buildable; Nexus uses its single original-resolution image surface. */
fun interface NexusArtworkOpener {
    fun open(uri:String,title:String):Boolean
}
val LocalNexusArtworkOpener=staticCompositionLocalOf<NexusArtworkOpener?>{null}
/** Reuse Nexus's selected-image viewers. An image ID by itself never
 * authorizes a comparison or supplies an input to a numeric model. */
fun interface NexusArtworkComparison {
    fun open(imageId:Int,source:StandaloneRuntime.NexusRatingSource,exact:Boolean)
}
val LocalNexusArtworkComparison=staticCompositionLocalOf<NexusArtworkComparison?>{null}
typealias NexusArtworkRenderer = @Composable (String,String,Modifier,()->Unit,(Boolean)->Unit)->Unit
val LocalNexusArtworkRenderer=staticCompositionLocalOf<NexusArtworkRenderer?>{null}
typealias NexusArtworkPreviewRenderer = @Composable (String,String,Modifier,androidx.compose.ui.layout.ContentScale,Boolean,((Float)->Unit)?)->Boolean
val LocalNexusArtworkPreviewRenderer=staticCompositionLocalOf<NexusArtworkPreviewRenderer?>{null}

/** Media processing activity uses the existing Core job and checkpoint APIs.
 * Specialist settings remain contextual; no separate scheduler or review state. */
@Composable
private fun NexusAutomationActivity(vm:AppViewModel,onRoute:(String)->Unit,activityExtras:@Composable ()->Unit){
    val context=LocalContext.current
    val state by vm.uiState.collectAsState()
    val info=state.aiOverview
    val controlScope=rememberCoroutineScope()
    var controls by remember(context){mutableStateOf(NexusAutomationPolicy.state(context))}
    var changingControl by remember{mutableStateOf(false)}
    var controlError by remember{mutableStateOf("")}
    fun updateControl(feature:NexusAutomationPolicy.Feature?,enabled:Boolean){
        if(changingControl)return
        changingControl=true;controlError=""
        controlScope.launch{
            try{
                controls=withContext(Dispatchers.IO){
                    if(feature==null)NexusAutomationPolicy.setMaster(context,enabled)
                    else NexusAutomationPolicy.setFeature(context,feature,enabled)
                }
                // Compatibility: a saved explicit hold from an older UI
                // can resume only through exact displayed-generation
                // admission. Turning the new master on is that intention.
                if(feature==null&&enabled){
                    val oldStatus=info["automation_status"]?.toString()
                    val oldGeneration=(info["automation_generation"] as? Number)?.toLong()
                    if(oldGeneration!=null&&oldStatus in setOf("paused","stopped")&&
                        withContext(Dispatchers.IO){StandaloneRuntime.automationOwnerHeld()})
                        vm.resumeDisplayedLibraryAutomation(context,oldGeneration,checkNotNull(oldStatus))
                }
            }
            catch(e:CancellationException){throw e}
            catch(_:Exception){controlError="Automation control could not be saved."}
            finally{changingControl=false}
        }
    }
    val status=info["automation_status"]?.toString()
    val running=status in setOf("queued","running","pausing")
    val paused=AutomationStartPolicy.allowsDisplayedResume(status)
    val generation=info["automation_generation"] as? Long
    val waitingSource=AutomationSourcePolicy.waitingReason(info)
    val observedUpdate=info["automation_updated_at_ms"] as? Long
    var restoreWorker by remember(status,generation){mutableStateOf(false)}
    val latestInfo by rememberUpdatedState(info)
    LaunchedEffect(vm,status,generation,controls.master){
        if(!controls.master){restoreWorker=false;return@LaunchedEffect}
        if(generation==null || status !in setOf("queued","running"))return@LaunchedEffect
        while(true){
            val observed=latestInfo
            restoreWorker=withContext(Dispatchers.IO){
                val active=vm.automationWorkActive(context)
                active==false && runCatching {
                    AutomationStartPolicy.canRestoreWorker(generation,observed,
                        StandaloneRuntime.automationCheckpoint(),StandaloneRuntime.automationPauseRequested(),active)
                }.getOrDefault(false)
            }
            delay(3500L)
        }
    }
    val ready=info["automation_readiness_ready"]==true
    fun count(key:String)=(info["automation_"+key] as? Number)?.toInt()?.coerceAtLeast(0)?:0
    val total=count("total")
    val processed=count("processed")
    val failed=count("failed")
    val deferred=count("skipped")
    val completed=AutomationStartPolicy.completed(processed,failed,deferred,count("review"))
    val current=count("current_image_id")
    val reviews=(info["automation_pending_decision_count"] as? Number)?.toInt()?.takeIf{it>=0}
    var menu by remember{mutableStateOf(false)}
    var resumeConfirm by remember{mutableStateOf<Pair<Long,String>?>(null)}
    val notifications=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun start(failedOnly:Boolean=false){
        // Submit the exact scope at tap time. Android can delay or discard a
        // permission callback, especially after navigating away from Activity.
        vm.startLibraryAutomation(context, failedOnly=failedOnly)
        if(android.os.Build.VERSION.SDK_INT>=33&&
            androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            runCatching { notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
    }
    LaunchedEffect(vm){
        while(true){
            vm.refreshAutomationHeartbeat()
            if(!changingControl)controls=withContext(Dispatchers.IO){NexusAutomationPolicy.state(context)}
            delay(3500L)
        }
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(start=14.dp,end=14.dp,top=10.dp,bottom=78.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)){
        item{
          Surface(color=MaterialTheme.colorScheme.surfaceVariant,shape=MaterialTheme.shapes.large){
           Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("Automation",style=MaterialTheme.typography.titleLarge)
                    Text(if(controls.master)"Enabled across Library" else "Off · all saved progress retained",
                        style=MaterialTheme.typography.bodySmall)
                }
                Switch(checked=controls.master,enabled=!changingControl,onCheckedChange={updateControl(null,it)})
            }
            val features=listOf(
                NexusAutomationPolicy.Feature.RECOGNITION to "Recognition and learning",
                NexusAutomationPolicy.Feature.ORGANIZATION to "Organization",
                NexusAutomationPolicy.Feature.DUPLICATES to "Duplicate cleanup",
                NexusAutomationPolicy.Feature.JUNK to "Junk cleanup",
                NexusAutomationPolicy.Feature.LOW_RATING to "Low-rating deletion"
            )
            for((feature,label)in features)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(label,modifier=Modifier.weight(1f))
                Switch(checked=controls.selected(feature),enabled=!changingControl,onCheckedChange={updateControl(feature,it)})
            }
            if(controlError.isNotBlank())Text(controlError,color=MaterialTheme.colorScheme.error)
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(if(!controls.master)"Automation off" else if(restoreWorker)"Automation interrupted" else AutomationStartPolicy.terminalTitle(info) ?: when(status){
                        null->"Checking Library automation"
                        "running"->"Organising Library"
                        "queued"->when(waitingSource){
                            AutomationSourcePolicy.DNS,AutomationSourcePolicy.CONNECTION->"Waiting for TeraBox"
                            AutomationSourcePolicy.COOLDOWN->"Waiting for TeraBox’s retry window"
                            AutomationSourcePolicy.ACCOUNT_DIRECTORY->"Waiting for account settings"
                            AutomationSourcePolicy.ACCOUNT_SESSION->"Waiting for restored TeraBox access"
                            AutomationSourcePolicy.READS->"Waiting for originals"
                            else->"Processing queued"
                        }
                        "pausing"->"Finishing current file"
                        "paused"->"Processing paused"
                        "failed","blocked"->"Needs attention"
                        "stopped"->"Processing stopped"
                        "interrupted"->if(info["automation_catalog_prepared"]==false)
                            "Catalogue reconciliation pending" else "Processing interrupted"
                        else->"Automatic organisation"
                    },style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Medium)
                    if(total>0)Text(if(processed in 0..total) "$processed of $total attempted · ${total-processed} remaining in this pass"
                        else "Checking pass counts",style=MaterialTheme.typography.bodySmall,
                        color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box{
                    TextButton(onClick={menu=true}){Text("Options")}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        if(controls.master&&!running&&!paused&&(failed>0||deferred>0))
                            DropdownMenuItem(text={Text("Retry failed or unavailable files")},onClick={menu=false;start(true)})
                        DropdownMenuItem(text={Text("Processing notices")},onClick={menu=false;onRoute("Core:ReviewQueue")})
                        DropdownMenuItem(text={Text("Processing history")},onClick={menu=false;onRoute("Core:Logs")})
                    }
                }
            }
            if(total>0){
                LinearProgressIndicator(progress={(processed.toFloat()/total).coerceIn(0f,1f)},
                    modifier=Modifier.fillMaxWidth().height(4.dp))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    if(completed!=null)AutomationMetric("Completed",completed)
                    AutomationMetric("Referred",count("review"))
                    AutomationMetric("Failed",failed)
                    AutomationMetric("Deferred",deferred)
                }
            }else if(controls.master&&((running&&!restoreWorker)||status==null))LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
            if(restoreWorker)Text("Android no longer has this job. Resume keeps your selection and saved progress.",
                style=MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                if(controls.master&&restoreWorker&&generation!=null)Button(onClick={vm.restoreAutomationWorker(context,generation)}){Text("Resume")}
                else if(controls.master&&(status==null || (paused&&generation==null)))
                    TextButton(onClick={vm.refreshAutomationHeartbeat()}){Text("Refresh status")}
                else if(controls.master&&!running)Button(onClick={
                    if(paused&&generation!=null) {
                        if(status=="paused")vm.resumeDisplayedLibraryAutomation(context,generation,status)
                        else if(status!=null)resumeConfirm=generation to status
                    } else start()
                }){Text(if(paused)"Resume" else "Run pending work")}
                TextButton(onClick={onRoute("Review")}){
                    Text(if(reviews==null||reviews==0)"Review" else "Review · $reviews")
                }
            }
            if(controls.master&&AutomationSourcePolicy.ownerRetryAvailable(info)&&!restoreWorker&&generation!=null&&observedUpdate!=null){
                TextButton(onClick={vm.retryAutomationSource(context,generation,observedUpdate)}){
                    Text("Retry source access now")
                }
            }
            if(controls.permits(NexusAutomationPolicy.Feature.RECOGNITION)){
                if(ready)Text("Asterion E08 · signed K07",style=MaterialTheme.typography.bodySmall)
                else Text("Waiting for native recognition or Knowledge readiness. Saved progress retained.",style=MaterialTheme.typography.bodySmall)
            }
           }
          }
        }
        if(controls.permits(NexusAutomationPolicy.Feature.RECOGNITION)&&current>0&&running&&!restoreWorker&&waitingSource==null)item{
            val row by produceState<Map<String,Any>?>(null,current){
                value=withContext(Dispatchers.IO){runCatching{StandaloneRuntime.searchByImageId(current)}.getOrNull()}
            }
            Surface(shape=RoundedCornerShape(12.dp),color=MaterialTheme.colorScheme.surfaceVariant,
                modifier=Modifier.fillMaxWidth().clickable{
                    vm.openImageById(current){onRoute("Core:ImageViewer")}
                }){
                Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text("Current file",style=MaterialTheme.typography.labelMedium,
                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(row?.get("filename")?.toString()?.takeIf{it.isNotBlank()}?:"Artwork #$current",
                            maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyLarge)
                    }
                    Text("Open",style=MaterialTheme.typography.labelLarge)
                }
            }
        }
        val message=info["automation_message"]?.toString().orEmpty()
        val latest=if(restoreWorker)"" else message
        if(latest.isNotBlank())item{
            Text(latest,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if(!ready&&!running&&status!=null)item{
            val reason=info["automation_readiness_message"]?.toString().orEmpty()
            if(reason.isNotBlank())Text(reason,style=MaterialTheme.typography.bodyMedium)
        }
        if(!state.errorMessage.isNullOrBlank())item{
            Text(state.errorMessage.orEmpty(),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
        }
        item{activityExtras()}
    }
    resumeConfirm?.let{(expected,heldStatus)->
        AlertDialog(onDismissRequest={resumeConfirm=null},title={Text("Resume saved processing?")},
            text={Text(if(info["automation_held_between_passes"]==true)
                "Turn automatic discovery back on for new or changed originals?"
                else if(heldStatus=="stopped")
                "Processing was stopped. Resume the same Library work from its saved progress?"
                else "Resume the same Library work from its saved progress?")},
            confirmButton={TextButton(onClick={
                resumeConfirm=null;vm.resumeDisplayedLibraryAutomation(context,expected,heldStatus)
            }){Text("Resume")}},
            dismissButton={TextButton(onClick={resumeConfirm=null}){Text("Not now")}})
    }

}

@Composable
private fun AutomationMetric(label:String,value:Int){
    Column(verticalArrangement=Arrangement.spacedBy(2.dp)){
        Text(value.toString(),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
        Text(label,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Native Core metadata, corrections and learned ratings for the exact opened
 * original. No new taxonomy, recognizer, rating store or donor Activity. */
@Composable
fun NexusCoreArtworkMetadata(imageId:Int,revision:Int,onClose:()->Unit){
    NexusCoreArtworkMetadata(imageId,revision,0,onClose=onClose)
}

@Composable
fun NexusCoreArtworkMetadata(imageId:Int,revision:Int,geometryRevision:Int,
                             expected:StandaloneRuntime.NexusRatingSource?=null,onClose:()->Unit){
    val vm:AppViewModel=viewModel()
    // Analysis and geometry updates refresh the same image, not a new
    // viewer. Keep the existing controls mounted and avoid losing scroll
    // and editing context while refreshing that selected artwork.
    var ready by remember(imageId,expected){mutableStateOf(false)}
    var refreshing by remember(imageId,expected){mutableStateOf(true)}
    var error by remember(imageId,expected){mutableStateOf<String?>(null)}
    var retry by remember(imageId,expected){mutableIntStateOf(0)}
    var loadedRevision by remember(imageId,expected){mutableStateOf<Int?>(null)}
    LaunchedEffect(imageId,revision,geometryRevision,retry,expected){
        refreshing=true;error=null
        try{
            val row=com.ailm.android.runtime.NexusMetadataRead.read{
                val current=StandaloneRuntime.searchByImageId(imageId)
                if(expected!=null&&(current?.get("uri")!=expected.uri||
                    !expected.matchesRevision(StandaloneRuntime.nexusRatingSource(imageId))))
                    throw ArtworkSourceChanged()
                current
            }?:throw IllegalStateException("The selected artwork is not indexed")
            if(loadedRevision==revision){
                // Late bounds are not new analysis. Do not clear the visible
                // rating or start a second concurrent viewer/score lookup.
                vm.refreshArtworkGeometry(imageId,row)
            }else{
                vm.setActiveViewerContext(listOf(row))
                vm.selectImage(row)
                loadedRevision=revision
            }
            ready=true
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:ArtworkSourceChanged){
            ready=false;loadedRevision=null
            error="Original changed or is no longer available. Reopen metadata."
        }
        catch(failure:Exception){error=failure.message?:"Artwork metadata unavailable"}
        finally{refreshing=false}
    }
    if(ready){
        Column(Modifier.fillMaxSize()){
            if(refreshing)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            if(error!=null)Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text("Metadata refresh failed · showing last loaded values",
                    Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,
                    color=MaterialTheme.colorScheme.error)
                TextButton(onClick={retry++}){Text("Retry")}
            }
            Box(Modifier.weight(1f).fillMaxWidth()){
                ScreenScaffold(AppDestination.ImageViewer,{onClose()},vm,artworkMetadataOnly=true)
            }
        }
    }else Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
        if(error==null)CircularProgressIndicator()
        else Column(horizontalAlignment=Alignment.CenterHorizontally){
            Text(error.orEmpty())
            TextButton(onClick={retry++}){Text("Retry")}
        }
    }
}

private class ArtworkSourceChanged:IllegalStateException()
