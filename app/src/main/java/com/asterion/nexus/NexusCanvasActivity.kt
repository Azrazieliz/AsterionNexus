package com.asterion.nexus

import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

/** Keep owner directions and selected Knowledge in memory during rotation,
 * not in a potentially large Android state parcel or an exported Intent. */
internal class NexusCanvasDraft:androidx.lifecycle.ViewModel(){
    val brief=mutableStateOf("")
    val selected=mutableStateOf(emptyList<JSONObject>())
    val privateEdit=mutableStateOf<String?>(null)
    val signedCrop=mutableStateOf<NexusCanvasCrop?>(null)
    val output=mutableStateOf<NexusIntegratedResults.Saved?>(null)
}

private data class CanvasKnowledgeListing(val rows:List<JSONObject>,val complete:Boolean)

class NexusCanvasActivity:ComponentActivity(){
    private val draft by lazy{androidx.lifecycle.ViewModelProvider(this)[NexusCanvasDraft::class.java]}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}
            .getOrNull()?.takeIf{it.kind=="integrated"&&NexusImageEntry.applies(it.profile)}
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        val route=NexusImageEntry.from(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false),
            intent.hasExtra(NexusMeasuredProduction.EXTRA),permit!=null&&NexusCorpusProtocol.sha.matches(permit))
        val project=intent.getStringExtra("project")
        setContent{NexusSkin{
            val unavailable="This image route could not be reopened. No image was started."
            if(pin==null)CanvasUnavailable(unavailable)
            else when(route){
                NexusImageEntry.SIGNED_TASK->SignedCanvas(pin,project.orEmpty())
                NexusImageEntry.MANUAL,NexusImageEntry.REVIEWED->CanvasForm(pin,permit)
                NexusImageEntry.INVALID->CanvasUnavailable(unavailable)
            }
        }}
    }
    @Composable private fun SignedCanvas(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        var reload by remember(pin,project){mutableIntStateOf(0)}
        var choices by remember(pin,project){mutableStateOf<NexusSignedCanvas.Choices?>(null)}
        var selection by remember(pin,project,reload){mutableStateOf<NexusSignedCanvas.Task?>(null)}
        var saved by remember(pin,project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        var status by remember(pin,project){mutableStateOf("")}
        var active by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
        DisposableEffect(pin,project){onDispose{active?.cancel()}}
        LaunchedEffect(pin,project,reload){
            val scan=CancellationSignal()
            choices=null
            try{choices=runInterruptible(Dispatchers.IO){NexusSignedCanvas.choices(applicationContext,pin.profile,project,scan)}}
            catch(stop:CancellationException){throw stop}
            catch(_:Exception){status="Could not open the retained Knowledge list."}
            catch(_:LinkageError){status="The admitted native runtime is not available."}
            finally{scan.cancel()}
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Workspace")}
            Text(if(pin.profile=="E01")"Create an anime image" else "Create a realistic image",style=MaterialTheme.typography.headlineSmall)
            val listing=choices
            if(listing==null&&status.isBlank())Text("Checking signed Knowledge…")
            else if(listing!=null && listing.tasks.isEmpty())Text("No compatible signed creation instruction for this edition was found.")
            if((listing?.unavailable?:0)>0)Text("Some retained files could not be used. Check the original, edit region and approval for the selected task.")
            for(task in listing?.tasks.orEmpty()){
                val label=task.title+(if(task.edit==null)" · New image" else " · Edit exact original")+" · "+task.pin.revision.take(10)+" · "+task.width+" × "+task.height
                OutlinedButton(enabled=active==null,onClick={selection=task;saved=null;status=""}){
                    Text(if(selection==task)"Selected: "+label else label)
                }
            }
            val chosen=selection
            Button(enabled=chosen!=null && active==null,onClick={
                if(chosen==null || active!=null)return@Button
                val signal=CancellationSignal();active=signal;saved=null;status="Opening the signed task and image edition…"
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){NexusSignedCanvas.run(applicationContext,pin,project,chosen,signal)}
                        signal.throwIfCanceled();saved=result;status="Image saved."
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed windows are retained." else e.message?:"Could not create this image."}
                    catch(_:LinkageError){status="The admitted native runtime is not available."}
                    finally{if(active===signal)active=null}
                }
            }){Text("Run")}
            if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
            if(status.isNotBlank())Text(status)
            saved?.let{result->
                Button(onClick={startActivity(NexusExecutableResultsActivity.focus(this@NexusCanvasActivity,NexusResultIndex.media(result)))}){Text("Open saved image")}
            }
            TextButton(enabled=active==null,onClick={status="";reload++}){Text("Refresh Knowledge")}
            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusCanvasActivity,pin.profile,project))}){Text("Saved images")}
        }
    }

    @Composable private fun CanvasUnavailable(message:String,profile:String?=null,project:String?=null){
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Workspace")}
            Text(message)
            if(profile!=null)TextButton(onClick={
                startActivity(NexusExecutableResultsActivity.intent(this@NexusCanvasActivity,profile,project))
            }){Text("Saved images")}
        }
    }
    @Composable private fun CanvasForm(pin:NexusPrivateReviewSource.Binding,permit:String?){
        val scope=rememberCoroutineScope()
        var brief by draft.brief
        var seed by rememberSaveable(pin.sha){mutableStateOf(if(permit==null)"1" else "0")}
        var width by rememberSaveable(pin.sha){mutableStateOf(if(permit==null)"512" else "1536")}
        var height by rememberSaveable(pin.sha){mutableStateOf(if(permit==null)"512" else "1024")}
        val ordinaryKey=rememberSaveable(pin.sha){mutableStateOf<String?>(null)}
        var sourceKey by (if(intent.hasExtra(NexusControlAssetWork.EXTRA))draft.privateEdit else ordinaryKey)
        var source by remember{mutableStateOf<NexusCanvasOriginal?>(null)}
        var pending by remember{mutableStateOf<Uri?>(null)}
        var earlierOutput by remember{mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        var signedCrop by draft.signedCrop
        var requestedCrop by remember{mutableStateOf<Pair<NexusCanvasCrop,String>?>(null)}
        var box by rememberSaveable(pin.sha){mutableStateOf("")}
        var options by rememberSaveable(pin.sha){mutableStateOf(false)}
        var knowledgeRetry by remember(pin.sha){mutableIntStateOf(0)}
        var knowledge by remember(pin.sha,knowledgeRetry){mutableStateOf<CanvasKnowledgeListing?>(null)}
        val editing=sourceKey!=null
        val area=source?.let{NexusCanvasCrop.parse(box,it.width,it.height)}
        val pixels=source?.let{it.width.toLong()*it.height}
        val validArea=!editing||area!=null&&(permit==null||area.area!=pixels)
        var status by remember{mutableStateOf("")}
        var selected by draft.selected
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        var grid by remember(pin.sha){mutableStateOf<NexusCanvasCapacity.Grid?>(null)}
        var intake by remember{mutableStateOf<CancellationSignal?>(null)}
        var openingOutput by remember{mutableStateOf<CancellationSignal?>(null)}
        var savedImage by draft.output
        val project=intent.getStringExtra("project")
        val idle=job==null&&intake==null&&openingOutput==null
        val oneCopy=remember{NexusCanvasCapacity.samePrivateVolume(applicationContext)}
        val extended=(width.toIntOrNull()?:0)>4096||(height.toIntOrNull()?:0)>4096
        val validDimensions=runCatching{NexusCanvasCapacity.pixels(width.toInt(),height.toInt())}.getOrNull()
        val enoughPixels=permit==null||(validDimensions?:0L)>=1048576L
        val plan=if(extended)grid?.let{tile->runCatching{
            NexusCanvasCapacity.Plan(tile,width.toInt(),height.toInt(),editing)
        }.getOrNull()}else null
        DisposableEffect(Unit){onDispose{intake?.cancel();job?.cancel();openingOutput?.cancel()}}
        LaunchedEffect(pin.sha,permit,knowledgeRetry){
            if(permit==null)try{
                knowledge=withContext(Dispatchers.IO){
                    var complete=true
                    val rows=NexusVisualKnowledge.list(applicationContext,pin.profile,unavailable={complete=false})
                    CanvasKnowledgeListing(rows,complete)
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){knowledge=CanvasKnowledgeListing(emptyList(),false)}
        }
        fun bind(uri:Uri?,key:String?,limit:Long=0L,requested:Pair<NexusCanvasCrop,String>?=null,
                 earlier:NexusIntegratedResults.Saved?=null){
            if(!idle)return
            val signal=CancellationSignal()
            intake=signal
            status=if(uri!=null)"Retaining the chosen original…" else "Checking the saved original…"
            scope.launch{
                try{
                    val original=withContext(Dispatchers.IO){
                        if(earlier!=null)NexusCanvasOriginal.reuse(applicationContext,earlier,signal)
                        else if(uri!=null)NexusCanvasOriginal.retain(applicationContext,uri,limit,signal)
                        else NexusCanvasOriginal.restore(applicationContext,checkNotNull(key),signal)
                    }
                    signal.throwIfCanceled()
                    if(uri!=null){
                        val crop=requested?.first
                        require(crop==null||NexusCanvasCrop.parse(crop.coordinates,original.width,original.height)==crop)
                        signedCrop=crop
                        box=crop?.coordinates.orEmpty()
                        if(brief.isBlank()&&requested!=null)brief=requested.second
                    }else signedCrop?.let{box=it.coordinates}
                    source=original;sourceKey=original.sha
                    width=original.width.toString();height=original.height.toString()
                    status=""
                }catch(e:CancellationException){throw e}
                catch(_:Exception){
                    status=if(signal.isCanceled)"Image opening stopped. No edit started."
                        else if(uri==null)"The retained original did not reopen. Retry or choose another image."
                        else "Could not retain this original. Check access, available storage and native still-image support."
                }catch(_:OutOfMemoryError){status="Not enough space in memory to open the image. Try again later."}
                finally{intake=null}
            }
        }
        fun openThisImage(image:NexusIntegratedResults.Saved){
            if(!idle||openingOutput!=null||savedImage!=image)return
            val signal=CancellationSignal()
            openingOutput=signal
            scope.launch{
                try{
                    val uri=withContext(Dispatchers.IO){
                        val app=applicationContext
                        val address=NexusIntegratedResults.uri(app,image)
                        val (retained,file)=NexusIntegratedResults.resolve(app,address)
                        require(retained==image&&image.profile==pin.profile&&image.revision==pin.revision&&
                            image.namespace==pin.namespace&&image.producer==pin.sha&&
                            image.project==project.orEmpty()&&image.mime=="image/png")
                        NexusIntegratedResults.verify(file,retained,signal)
                        address
                    }
                    signal.throwIfCanceled()
                    if(openingOutput===signal&&savedImage==image&&
                        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                        NexusFileOpen.open(this@NexusCanvasActivity,uri,image.mime,image.name+".png")
                }catch(cancel:CancellationException){throw cancel}
                catch(_:Exception){status=if(signal.isCanceled)"Stopped opening the image. Your saved work is unchanged."
                    else "This exact image could not be opened. Check Saved images; no other output was opened."}
                finally{if(openingOutput===signal)openingOutput=null}
            }
        }
        LaunchedEffect(Unit){sourceKey?.let{bind(null,it)}}
        val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){if(idle){requestedCrop=null;earlierOutput=null;pending=it}}
        pending?.let{uri->
            val capacity by produceState<Long?>(null,uri){
                value=withContext(Dispatchers.IO){NexusPhoneBudget.spendable(noBackupFilesDir)}
            }
            val room=capacity
            val retained=earlierOutput
            AlertDialog(onDismissRequest={pending=null;earlierOutput=null;requestedCrop=null},title={Text("Keep this original for editing?")},
                text={Text((if(retained==null)"Nexus will keep a private copy on this phone. " else "Nexus will reuse the retained image when supported by this volume. ")+
                    "The preview and edit use the same pixels. Nothing is trained or shared. Clearing selection does not delete the original. "+
                    when{room==null->"Checking storage…";room<=0->"No room beyond the storage reserve."
                        else->NexusDownloadMeter.size(room)+" available beyond the storage reserve."})},
                confirmButton={TextButton(enabled=retained!=null||room!=null&&room>0,onClick={
                    val edit=requestedCrop;requestedCrop=null;earlierOutput=null;pending=null
                    bind(uri,null,room?:0L,edit,retained)
                }){Text("Retain and open")}},
                dismissButton={TextButton(onClick={pending=null;earlierOutput=null;requestedCrop=null}){Text("Cancel")}})
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                TextButton(onClick={finish()}){Text("‹  Workspace")}
                Text(if(pin.profile=="E01")"Anime canvas" else "Realistic canvas",style=MaterialTheme.typography.headlineSmall)
                Text(if(editing)"Edit the original" else "Progressive generation",
                    color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.labelLarge)
                if(permit==null)NexusAssetBriefPanel(this@NexusCanvasActivity,pin,idle,
                    useDirection=if(brief.isBlank())({text:String->brief=text})else null,
                    useSize=if(!editing)({w:Int,h:Int->width=w.toString();height=h.toString()})else null,
                    usePrevious=if(!editing)({prior:NexusControlAssets.Selected->
                        requestedCrop=null;earlierOutput=prior.saved
                        pending=NexusIntegratedResults.uri(this@NexusCanvasActivity,prior.saved)
                    })else null,
                    reviseImage=if(!editing)({prior:NexusControlAssets.Selected,crop:NexusCanvasCrop,direction:String->
                        requestedCrop=crop to direction;earlierOutput=prior.saved
                        pending=NexusIntegratedResults.uri(this@NexusCanvasActivity,prior.saved)
                    })else null)
                OutlinedTextField(brief,{brief=it},Modifier.fillMaxWidth(),enabled=idle,
                    minLines=2,maxLines=8,label={Text(if(editing)"Describe the change" else "Visual brief")})
                if(permit!=null)Text("Reviewed canvas · plain instructions, opaque images of at least one megapixel and partial rectangular edits only. Seed 0 and pinned Knowledge. No scene markup or calibrated reference work.")
                if(!editing)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedTextField(width,{width=it.take(8)},Modifier.weight(1f),singleLine=true,enabled=idle,label={Text("Width")})
                    OutlinedTextField(height,{height=it.take(8)},Modifier.weight(1f),singleLine=true,enabled=idle,label={Text("Height")})
                }
                val visible=source
                if(visible!=null){
                    Text(visible.width.toString()+" × "+visible.height+" px · "+NexusDownloadMeter.size(visible.bytes)+" · private original")
                    NexusCanvasSelection(visible,area,box,idle,permit==null,locked=signedCrop!=null,
                        technical=true){box=it}
                    if(area!=null&&!validArea)Text("This edition requires a partial edit. Leave some pixels protected.")
                }
                if(signedCrop==null)OutlinedButton(enabled=idle,onClick={pick.launch(arrayOf("image/*"))}){
                    Text(if(editing)"Choose a different original" else "Edit an original at its own dimensions")
                }
                if(editing){
                    if(visible==null&&idle)TextButton(onClick={bind(null,sourceKey)}){Text("Retry opening original")}
                    TextButton(enabled=idle,onClick={source=null;sourceKey=null;signedCrop=null;box="";status=""}){Text("Return to generation")}
                }
                if(intake!=null){
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick={intake?.cancel()}){Text("Stop opening image")}
                }
                if(permit==null){
                    TextButton(onClick={options=!options}){
                        Text(if(options)"Hide scene controls" else "Seed and scene controls")
                    }
                    if(options){
                        OutlinedTextField(seed,{seed=it.take(128)},Modifier.fillMaxWidth(),enabled=idle,label={Text("Seed")})
                        Text(NexusSceneGoals.help,style=MaterialTheme.typography.bodySmall)
                    }
                    val currentKnowledge=knowledge
                    val rows=currentKnowledge?.rows.orEmpty().filter{
                        NexusCanvasKnowledgeScope.applies(it.getString("profile"),editing)
                    }
                    val choices=selected.filter{NexusCanvasKnowledgeScope.applies(it.getString("profile"),editing)}
                    Text("Knowledge files",style=MaterialTheme.typography.titleMedium)
                    when{
                        currentKnowledge==null->Text("Checking retained Knowledge…")
                        !currentKnowledge.complete->{
                            Text("Some Knowledge could not be checked. Retrying won’t change your choices.")
                            TextButton(enabled=idle,onClick={knowledgeRetry++}){Text("Check Knowledge again")}
                        }
                        rows.isEmpty()->Text("No compatible Knowledge files are retained for this canvas.")
                    }
                    if(editing&&choices.size<selected.size)
                        Text("Character and layout choices are kept for generation. Only regional Knowledge applies to this edit.")
                    fun id(row:JSONObject)=listOf("profile","namespace","revision","sha256","manifestChunk")
                        .map{row.optString(it)}
                    for(row in rows){
                        val checked=choices.any{id(it)==id(row)}
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(checked,enabled=idle,role=Role.Checkbox,
                            onValueChange={on->
                                selected=if(on)selected.filter{it.getString("profile")!=row.getString("profile")}+row
                                    else selected.filterNot{id(it)==id(row)}
                            }),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                            Checkbox(checked,onCheckedChange=null,enabled=idle)
                            Text(NexusVisualKnowledge.label(row))
                        }
                    }
                    val unlisted=if(currentKnowledge==null)emptyList()
                        else choices.filter{old->rows.none{id(it)==id(old)}}
                    if(unlisted.isNotEmpty()){
                        Text("Previously selected revisions, not replaced:")
                        unlisted.forEach{Text(NexusVisualKnowledge.label(it))}
                        if(currentKnowledge?.complete==true)
                            TextButton(enabled=idle,onClick={selected=selected.filterNot{old->unlisted.any{id(it)==id(old)}}}){
                                Text("Clear unlisted selections")
                            }
                    }
                }
                if(extended&&grid==null){
                    OutlinedButton(enabled=idle,onClick={
                        val signal=CancellationSignal()
                        job=signal
                        status="Reading the signed window dimensions"
                        scope.launch{
                            try{
                                grid=withContext(Dispatchers.IO){NexusCanvasCapacity.inspect(applicationContext,pin,signal)}
                                status=""
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){status=e.message?:"Window dimensions unavailable"}
                            catch(_:LinkageError){status="Native runtime unavailable"}
                            finally{job=null}
                        }
                    }){Text("Calculate large canvas requirements")}
                }
                if(validDimensions==null)Text("Use at least 16 pixels per side and no more than 536,870,911 pixels in total.")
                else if(!enoughPixels)Text("This reviewed edition needs at least 1,048,576 pixels.")
                if(seed.isBlank())Text("Choose a seed under Seed and scene controls.")
                if(plan!=null){
                    fun mib(bytes:Long)=(bytes+1048575)/1048576
                    Text("Up to ${plan.windows} windows of ${plan.grid.w} × ${plan.grid.h} pixels. Allow ${mib(plan.peakFor(oneCopy))} MiB for layers, journal and the verified PNG${if(oneCopy)"" else " plus its retained copy"}. Up to ${mib(plan.output)} MiB per PNG. Scanline workspace estimate · ${mib(plan.band)} MiB.")
                    if(plan.edit)Text("The private original is already retained. No additional original copy is needed.")
                    Text("The phone may pause between windows for heat, power or memory. A larger frame does not establish finer learned detail.")
                }
                Text("Use the same inputs and settings to resume interrupted windows.",style=MaterialTheme.typography.bodySmall)
                if(idle)Button(enabled=validArea&&validDimensions!=null&&enoughPixels&&brief.isNotBlank()&&seed.isNotBlank()&&(!extended||plan!=null),onClick={
                    val signal=CancellationSignal()
                    job=signal;status="Opening the signed image intelligence"
                    savedImage=null
                    val original=source
                    val captured=area
                    val direction=brief
                    // Keep the owner's whole-image choices in the draft;
                    // a regional run only gets the applicable explicit roots.
                    val chosen=selected.filter{NexusCanvasKnowledgeScope.applies(it.getString("profile"),editing)}
                    val fixedSeed=seed
                    var findings=""
                    var produced:NexusIntegratedResults.Saved?=null
                    scope.launch{
                        try{
                            val rect=captured?.let{Rect(it.left,it.top,it.right,it.bottom)}
                            require((rect==null)==(original==null))
                            val w=width.toInt();val h=height.toInt()
                            NexusCanvasCapacity.pixels(w,h)
                            withContext(Dispatchers.IO){
                                NexusProgressiveCanvas.run(applicationContext,pin,direction,w,h,fixedSeed,chosen,null,rect,signal,
                                    review={findings=NexusSceneGoals.summary(it)},approved=plan,project=project,permit=permit,
                                    retainedEdit=original,onSaved={produced=it}){step->
                                    scope.launch(Dispatchers.Main){if(job===signal)status=step}
                                }
                            }
                            signal.throwIfCanceled()
                            savedImage=checkNotNull(produced){"The image receipt was not reopened"}
                            status="PNG retained. $findings"
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed windows retained." else e.message?:"Canvas incomplete"}
                        catch(_:LinkageError){status="Native runtime unavailable"}
                        finally{job=null}
                    }
                }){Text(when{
                    extended&&editing->"Authorize and apply this edit"
                    extended->"Authorize this canvas and generate or resume"
                    editing->"Apply or resume edit"
                    else->"Generate or resume"
                })}
                else if(job!=null){
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick={job?.cancel()}){Text("Stop and keep progress")}
                }
                if(openingOutput!=null){
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick={openingOutput?.cancel()}){Text("Stop opening image")}
                }
                if(status.isNotBlank())Text(status)
                savedImage?.let{image->
                    Button(enabled=idle,onClick={openThisImage(image)}){Text("Open this image")}
                    NexusResultPreview(image)
                    TextButton(enabled=idle,onClick={startActivity(NexusExecutableResultsActivity.focus(
                        this@NexusCanvasActivity,NexusResultIndex.media(image)))}){Text("Export or review this image")}
                }
                TextButton(enabled=idle,onClick={startActivity(NexusExecutableResultsActivity.intent(
                    this@NexusCanvasActivity,pin.profile,project.orEmpty()))}){Text("Saved images")}
            }
        }
    }
}
