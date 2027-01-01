package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.asterion.art.creation.DurableWorkspace
import com.asterion.art.creation.ProductionProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal object NexusAstraProfiles {
    data class Mode(val id:String,val title:String,val profile:String)
    fun modes(specialist:String)=when(specialist){
        "Executables"->NexusInitialBaselines.profiles.filterKeys{it.startsWith("E")}.map{(code,name)->Mode(code,name,code)}
        "Knowledge"->NexusInitialBaselines.profiles.filterKeys{it.startsWith("K")}.map{(code,name)->Mode(code,if(code=="K02")"Originals and methodologies" else name,code)}
        "Sound"->listOf(Mode("music","Music and sound effects","E05"),Mode("voice","Voice","E06"))
        "Writer"->listOf(Mode("writing","Writing","E07"))
        "Foundry"->listOf(Mode("geometry","3D construction","E03"),Mode("animation","Animation","E04"))
        else->listOf(Mode("anime","Artwork","E01"),Mode("realistic","Realistic artwork","E02"),
            Mode("originals","Originals and methodologies","K02"),Mode("temporal","Animated artwork and animation","E04"))
    }
}

/** The shipping Astra route is a creation workspace. Historical donor
 * keys remain solely for reopening already-inspected exact files. */
@Composable internal fun NexusAstraPane(specialist:String,modifier:Modifier=Modifier,cloudAccount:String="",
                                       chooserRequest:Int=0,onSpecialist:(String)->Unit){
    val activity=LocalContext.current as Activity
    val prefs=remember(activity){activity.getSharedPreferences("nexus_astra_workspaces",Context.MODE_PRIVATE)}
    val scope=rememberCoroutineScope()
    // Source-authored K02 files enter the ordinary private Knowledge
    // catalogue on first Astra use, verified and signed by this installation.
    // The operation is resumable and never replaces an existing revision.
    var methodologyRetry by remember{mutableIntStateOf(0)}
    var methodologyFailure by rememberSaveable{mutableStateOf<String?>(null)}
    LaunchedEffect(methodologyRetry){
        val signal=android.os.CancellationSignal()
        try{
            withContext(Dispatchers.IO){
                NexusMethodologyCharacterReplay.recover(activity.applicationContext,signal)
                NexusMethodologyCharacterRetention.recover(activity.applicationContext,signal)
                NexusBundledMethodologies.ensure(activity.applicationContext,signal)
            }
            methodologyFailure=null
        }
        catch(cancel:kotlinx.coroutines.CancellationException){signal.cancel();throw cancel}
        catch(e:Exception){signal.throwIfCanceled();methodologyFailure=e.cause?.message?:e.message?:"Saved Methodology could not be prepared."}
    }
    val creative=NexusAstraNavigation.creative
    val legacyRoute=remember(specialist){prefs.getString("legacyRoute",null)}
    // Retain already-active project identity privately. No project selection
    // or creation is required from the owner.
    val retainedProject=remember{prefs.getString("project","").orEmpty().takeIf{it.isNotBlank()}}
    val profile=remember(specialist,legacyRoute){
        val lookup=legacyRoute?:specialist
        val legacyModes=NexusAstraProfiles.modes(lookup)
        val legacy=(legacyModes.firstOrNull{it.id==prefs.getString("mode:$lookup",null)}?:legacyModes.firstOrNull())?.profile
        specialist.takeIf{it in creative}
            ?:legacy?.takeIf{legacyRoute!=null&&it in creative}
            ?:prefs.getString("activeCreative",null)?.takeIf{it in creative}
            ?:legacy?.takeIf{it in creative}?: "E01"
    }
    val states=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var chooser by rememberSaveable{mutableStateOf(false)}
    var consumedChooser by rememberSaveable{mutableIntStateOf(0)}
    var failure by rememberSaveable{mutableStateOf<String?>(null)}
    var nativeState by rememberSaveable{mutableStateOf(
        prefs.getString("activeNativeInspection",null)?.takeIf{raw->
            runCatching{org.json.JSONObject(raw).optString("ownerCreative")==profile}.getOrDefault(false)
        }
    )}
    LaunchedEffect(nativeState){
        val edit=prefs.edit()
        if(nativeState==null)edit.remove("activeNativeInspection")else edit.putString("activeNativeInspection",nativeState)
        edit.apply()
    }
    var checking by remember{mutableStateOf(false)}
    val hostIdle=!checking&&nativeState==null&&!chooser
    val nativeSelection=remember(nativeState){nativeState?.let{runCatching{org.json.JSONObject(it)}.getOrNull()}}
    // Explicit opening and an old, exact mounted file are migrated once.
    // The old names remain on disk for recovery but never open a roster.
    LaunchedEffect(specialist){
        val marker=prefs.getString("restoreSpecialist",null)
        val oldSpecialist=marker?:legacyRoute?:specialist
        val oldMode=if(marker!=null)prefs.getString("restoreMode",null)else prefs.getString("mode:$oldSpecialist",null)
        val oldProject=if(marker!=null)prefs.getString("restoreProject","").orEmpty()else prefs.getString("project","").orEmpty()
        val oldProfile=oldMode?.let{mode->NexusAstraProfiles.modes(oldSpecialist).firstOrNull{it.id==mode}?.profile}
        if(oldMode!=null&&oldProfile!=null&&oldProfile!="K07"&&oldProfile!="E08"){
            val key=NexusAstraRecents.workspaceKey(oldSpecialist,oldMode,oldProject)
            if(prefs.getBoolean("exact:$key",false)&&(marker!=null||legacyRoute!=null||specialist in setOf("Executables","Knowledge","Art","Sound","Writer","Foundry"))){
                val uri=prefs.getString("file:$key",null);val revision=prefs.getString("revision:$key",null)
                if(uri!=null&&NexusAstraRecents.validRevision(revision)&&Uri.parse(uri).scheme=="content"){
                    nativeState=org.json.JSONObject().put("uri",uri).put("profile",oldProfile)
                        .put("revision",revision).put("project",oldProject).put("ownerCreative",profile).put("legacyKey",key).toString()
                }else failure="The saved exact revision is unavailable. No different file was opened."
            }
        }
        if(marker!=null)prefs.edit().remove("restoreSpecialist").remove("restoreMode")
            .remove("restoreProject").remove("restoreFile").apply()
        prefs.edit().remove("legacyRoute").putString("activeCreative",profile).putString("mode:Executables",profile).apply()
        if(specialist !in creative&&nativeState==null)onSpecialist(profile)
    }
    LaunchedEffect(chooserRequest){if(chooserRequest>0&&chooserRequest!=consumedChooser){
        consumedChooser=chooserRequest
        if(nativeState==null)chooser=true
    }}
    fun choose(next:String){
        require(next in creative)
        chooser=false;failure=null
        if(next!=profile){
            prefs.edit().putString("activeCreative",next).putString("mode:Executables",next).apply()
            onSpecialist(next)
        }
    }
    fun closeNative(){
        val legacyKey=nativeSelection?.optString("legacyKey").orEmpty()
        if(legacyKey.isNotEmpty())prefs.edit().putBoolean("exact:$legacyKey",false).apply()
        nativeState=null;prefs.edit().remove("activeNativeInspection").apply();failure=null
        if(specialist !in creative)onSpecialist(profile)
    }
    fun inspect(){
        if(checking)return
        checking=true;chooser=false;failure=null
        scope.launch{
            val signal=android.os.CancellationSignal()
            try{
                val exact=withContext(Dispatchers.IO){
                    NexusIntegratedExecutables.current(activity.applicationContext,profile,signal)
                        ?.let{NexusIntegratedExecutables.generalUse(activity.applicationContext,it,signal)}
                }?:error("No verified active executable edition is available.")
                val uri=NexusPrivateReviewSource.uri(activity,exact.binding)
                nativeState=org.json.JSONObject().put("uri",uri.toString()).put("profile",profile)
                    .put("revision",exact.binding.revision).put("project",retainedProject.orEmpty()).put("ownerCreative",profile).toString()
            }catch(cancel:kotlinx.coroutines.CancellationException){signal.cancel();throw cancel}
            catch(problem:Exception){failure=problem.message?:"The active executable could not be opened."}
            catch(_:LinkageError){failure="The native runtime is unavailable."}
            finally{checking=false}
        }
    }
    fun training(){
        chooser=false
        try{activity.startActivity(NexusExecutableLearningActivity.training(activity,profile,retainedProject,cloudAccount))}
        catch(problem:Exception){failure=problem.message?:"Training is unavailable for this executable."}
    }
    val setContextual=LocalNexusContextualChrome.current
    var creationContextual by remember(profile){mutableStateOf(false)}
    val contextual=creationContextual||nativeState!=null||chooser
    DisposableEffect(contextual){setContextual(contextual);onDispose{setContextual(false)}}
    BackHandler(enabled=chooser||nativeState!=null){if(chooser)chooser=false else closeNative()}
    val currentChoose by rememberUpdatedState<(Int)->Unit>({direction->
        creative.getOrNull(creative.indexOf(profile)+direction)?.let(::choose)
    })
    val gestures=if(contextual)Modifier else Modifier.pointerInput(profile){
        awaitEachGesture{
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            val recognition=NexusAutomationNavigation.Swipe(maxOf(52.dp.toPx(),size.width*.15f),viewConfiguration.longPressTimeoutMillis)
            do{
                val event=awaitPointerEvent(PointerEventPass.Final)
                val point=event.changes.singleOrNull()
                if(point==null||point.id!=down.id)recognition.cancel()
                else{
                    val delta=point.position-down.position
                    val direction=recognition.observe(delta.x,delta.y,point.uptimeMillis-down.uptimeMillis,
                        point.isConsumed&&point.position!=point.previousPosition,false,!point.pressed&&event.type==PointerEventType.Release)
                    if(direction!=0)currentChoose(direction)
                }
            }while(event.changes.any{it.pressed})
        }
    }
    Box(modifier.fillMaxSize().background(NexusVisual.canvas).then(gestures)){
        if(nativeSelection!=null){
            val uri=nativeSelection.optString("uri")
            val role=nativeSelection.optString("profile")
            val revision=nativeSelection.optString("revision")
            if(Uri.parse(uri).scheme!="content"||!NexusAstraRecents.validRevision(revision)||role !in creative+NexusAstraNavigation.knowledge){
                Column(Modifier.fillMaxSize().padding(20.dp)){
                    Text("The saved native revision is unavailable. No different revision was opened.",color=NexusVisual.error)
                    TextButton(onClick=::closeNative){Text("Return to creation")}
                }
            }else key(uri,revision){
                NexusEmbeddedNativeWorkspace(Uri.parse(uri),role,revision,
                    nativeSelection.optString("project").takeIf{it.isNotBlank()},Modifier.fillMaxSize(),
                    inspected={inspection->
                        // Record the verified exact file for internal recovery;
                        // there is no visible recents or revision browser.
                        if(inspection.optString("profile")==role&&inspection.optString("revision")==revision){
                            runCatching{NexusAstraRecents.record(activity,Uri.parse(uri),
                                if(role.startsWith("K"))"Knowledge" else "Executables",role,nativeSelection.optString("project"),inspection)}
                        }
                    },onClose=::closeNative)
            }
        }else Column(Modifier.fillMaxSize()){
            if(LocalNexusChromeVisible.current){
                Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically){
                    Row(Modifier.weight(1f).clickable{chooser=true}.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("Astra",color=NexusVisual.text,fontSize=20.sp,fontWeight=FontWeight.SemiBold)
                        Spacer(Modifier.width(6.dp));NexusActionMark("Chevron",NexusVisual.muted,17,"Choose executable")
                    }
                    Text("Training",Modifier.clickable{training()}.padding(10.dp),color=NexusVisual.accent,fontSize=14.sp)
                }
            }
            methodologyFailure?.let{message->
                Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(message,Modifier.weight(1f),color=NexusVisual.error,fontSize=13.sp)
                    Text("Retry",Modifier.clickable{methodologyFailure=null;methodologyRetry++}.padding(10.dp),color=NexusVisual.accent)
                }
            }
            failure?.let{message->
                Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(message,Modifier.weight(1f),color=NexusVisual.error,fontSize=13.sp)
                    NexusFloatingAction("Close","Dismiss message"){failure=null}
                }
            }
            if(checking)LinearProgressIndicator(Modifier.fillMaxWidth().height(1.dp))
            Box(Modifier.weight(1f).fillMaxWidth()){
                states.SaveableStateProvider("astra:"+profile){
                    CompositionLocalProvider(LocalNexusContextualChrome provides { active -> creationContextual=active }) {
                        NexusAstraCreation(activity,profile,retainedProject,hostIdle,::training)
                    }
                }
            }
        }
        if(chooser){
            Box(Modifier.matchParentSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha=.45f)).clickable{chooser=false})
            Column(Modifier.align(Alignment.TopEnd).fillMaxWidth(.77f).fillMaxHeight(.94f).background(NexusVisual.canvas)
                .windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=12.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text("Astra",Modifier.weight(1f),color=NexusVisual.text,fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                    NexusFloatingAction("Close","Close executable chooser"){chooser=false}
                }
                creative.forEach{item->
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{choose(item)},verticalAlignment=Alignment.CenterVertically){
                        androidx.compose.foundation.Canvas(Modifier.size(5.dp)){if(item==profile)drawCircle(NexusVisual.accent)}
                        Text(item,Modifier.padding(horizontal=12.dp),color=NexusVisual.muted,fontSize=12.sp)
                        Text(NexusAstraNavigation.title(item),Modifier.weight(1f),color=NexusVisual.text,
                            fontWeight=if(item==profile)FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Inspect active executable",Modifier.fillMaxWidth().clickable{inspect()}.padding(vertical=12.dp),color=NexusVisual.accent,fontSize=14.sp)
            }
        }
    }
}

/** All ordinary entry points invoke the same creative surfaces, never a
 * tool chooser, candidate tournament, or a duplicate Gallery. */
@Composable internal fun NexusAstraCreation(activity:Activity,profile:String,project:String?,idle:Boolean,
                                           onTraining:()->Unit={}){
    when(profile){
        "E01","E02"->NexusArtworkStudio(activity,project,idle,profile)
        "E03"->NexusGeometryStudio(activity,project,idle)
        "E04"->NexusAnimationStudio(activity,project,idle)
        "E05","E06"->NexusAudioStudio(activity,profile,project,idle)
        "E07"->NexusAstraWriting(activity,project.orEmpty(),onTraining)
        "E09"->NexusAstraCreator(activity,project.orEmpty(),onTraining)
    }
}

@Composable private fun NexusEmbeddedNativeWorkspace(uri:Uri,profile:String,expectedRevision:String?,project:String?,modifier:Modifier,inspected:(org.json.JSONObject)->Unit,onClose:()->Unit){
    val activity=LocalContext.current as Activity
    var controller by remember{mutableStateOf<NexusNativeSurface?>(null)}
    var pendingRequest by remember{mutableIntStateOf(-1)}
    val retainedState=rememberSaveable(uri.toString(),profile){Bundle().apply{
        expectedRevision?.let{putString("nexus.inspectedRevision",it)}
    }}
    val close by rememberUpdatedState(onClose)
    val onInspection by rememberUpdatedState(inspected)
    val interaction by rememberUpdatedState(LocalNexusContentInteraction.current)
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val request=pendingRequest;pendingRequest=-1
        if(request>=0)controller?.onActivityResult(request,result.resultCode,result.data)
    }
    val surface=remember(uri,profile,project){NexusNativeSurface(activity,Intent().setData(uri),{selection,request->
        pendingRequest=request;picker.launch(selection)
    },{close()},embedded=true,expectedProfile=profile,inspected={onInspection(it)},onInteraction={interaction()},productionProject=project)}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(surface,lifecycle){
        controller=surface
        // Android saves Compose state before removing the embedded view.
        // Capture the exact native presentation while that view still exists,
        // including a background interruption rather than only composition disposal.
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_PAUSE||event==androidx.lifecycle.Lifecycle.Event.ON_STOP)
                surface.saveState(retainedState)
        }
        lifecycle.addObserver(observer)
        onDispose{
            lifecycle.removeObserver(observer)
            surface.saveState(retainedState);surface.close();if(controller===surface)controller=null
        }
    }
    AndroidView(factory={
        // rememberSaveable may restore a same-URI Bundle from an older visit.
        // An explicitly selected project revision wins over that navigation cache.
        expectedRevision?.let{retainedState.putString("nexus.inspectedRevision",it)}
        surface.create(retainedState);surface.content
    },modifier=modifier)
    BackHandler{close()}
}
