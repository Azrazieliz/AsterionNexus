package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun NexusVisualStudyScreen(activity:ComponentActivity,type:String,
                                    producer:NexusPrivateReviewSource.Binding,permit:String?,other:()->Unit){
    val c=activity.applicationContext
    val studies=NexusVisualKnowledge
    val restricted=permit!=null
    val independent=producer.kind=="knowledge"
    val simpleTask=!restricted&&activity.intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)
    var studyDetails by remember { mutableStateOf(false) }
    val showStudyDetails=!simpleTask||studyDetails
    val scope=rememberCoroutineScope()
    val draft = remember(activity, type, producer, permit) {
        val id="study:$type:${producer.sha}:${permit.orEmpty()}"
        androidx.lifecycle.ViewModelProvider(activity)[id, NexusKnowledgeDraft::class.java]
    }
    var artist by draft.artist
    var fps by draft.fps
    var brief by draft.purpose
    var uris by draft.originals
    var documents by draft.documents
    var shapes by draft.shapes
    var base by draft.previous
    var links by draft.links
    var picking by draft.picker
    var lastStudy by draft.completed
    var interrupted by draft.interrupted
    var regionPin by draft.regions
    val first = uris.firstOrNull()
    val restore = regionPin?.takeIf { it.document == first?.toString() && base == null }
    SideEffect { if (base != null || regionPin?.document != uris.firstOrNull()?.toString()) regionPin = null }
    var motionAreas by remember(first, base) { mutableStateOf<NexusMotionAreas?>(null) }
    var openingAreas by remember(first, base) { mutableStateOf(false) }
    val checkRegions = restore != null && motionAreas == null
    var available by remember{mutableStateOf(emptyList<JSONObject>())}
    val heads = remember(available) { available.associateBy { NexusStudyChoice.from(it) } }
    val prior = base?.let { heads[it] }
    val reuse = links.mapNotNull { heads[it] }
    var result by remember{mutableStateOf<JSONObject?>(null)}
    var message by remember{mutableStateOf("")}
    var queuedStudy by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf<String?>(null)}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    val enabled=active==null&&picking==null&&queuedStudy==null
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    var catalogIssue by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(restricted) }
    LaunchedEffect(producer){
        if(independent&&queuedStudy==null)queuedStudy=withContext(Dispatchers.IO){
            NexusKnowledgeStudyQueue.active(c,producer.namespace)
        }
    }
    LaunchedEffect(queuedStudy){
        val id=queuedStudy?:return@LaunchedEffect
        while(true){
            val state=withContext(Dispatchers.IO){NexusKnowledgeStudyQueue.read(c,id)}?:break
            message=state.optString("detail")
            if(state.optString("state") in setOf("complete","comparison-retained","failed")){
                if(state.optString("state")!="failed"){
                    base=null;reload++
                }
                queuedStudy=null;break
            }
            delay(1000)
        }
    }
    LaunchedEffect(result, reload){
        if (restricted) return@LaunchedEffect
        try {
            val (items, omitted) = withContext(Dispatchers.IO) {
                var incomplete = false
                val saved=if(independent)listOf(checkNotNull(NexusKnowledgeFiles.current(c,producer.namespace)))
                    else studies.list(c, unavailable = { incomplete = true })
                saved to incomplete
            }
            available = items
            if(independent&&base==null&&items.size==1){
                val row=items.single()
                require(row.getString("profile")==type)
                base=NexusStudyChoice.from(row);brief=row.optString("title")
                artist=row.optString("artist").ifBlank{if(type=="K05")row.optString("title")else ""}
                fps=row.optInt("clockHz").takeIf{it>0}?.toString().orEmpty()
            }
            catalogIssue = if (omitted) "Some retained revisions are unavailable. Check Results before continuing." else ""
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            available = emptyList()
            catalogIssue = "The selected Knowledge list could not be opened."
        }
        loaded = true
    }
    val staleBase = base != null && prior == null
    val staleReuse = links.size != reuse.size
    val currentChoices = !staleBase && !staleReuse
    fun accept(slot: NexusKnowledgeDraft.Picker, more: List<Uri>): Boolean {
        if (picking != slot || active != null) return false
        picking = null
        if (more.isEmpty()) return false
        if (more.any { it.scheme != "content" || it.authority.isNullOrBlank() }) {
            message = "Choose readable documents. No files were added."
            return false
        }
        return true
    }
    val geometry=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){more->
        if (!accept(NexusKnowledgeDraft.Picker.GEOMETRY, more)) return@rememberLauncherForActivityResult
        val requested=shapes+more
        if(requested.toSet().size==requested.size)shapes=requested
        else message="One or more OBJ files were already selected. No pair order was changed."
    }
    val writings=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){more->
        if (!accept(NexusKnowledgeDraft.Picker.WRITING, more)) return@rememberLauncherForActivityResult
        val merged=(documents+more).distinct()
        if(merged.size-documents.size<more.size)message="Repeated selections were not added twice."
        documents=merged
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){more->
        if (!accept(NexusKnowledgeDraft.Picker.ORIGINAL, more)) return@rememberLauncherForActivityResult
        if(type=="K06")uris=uris+more
        else if(type=="K05"){
            val next=uris+more
            if(next.toSet().size==next.size)uris=next else message="Repeated recordings were not added. The pair order is unchanged."
        }else{
            val next=uris+more
            if(next.toSet().size==next.size)uris=next
            else message="Repeated selections were not added. The original order is unchanged."
        }
    }
    fun choose(slot: NexusKnowledgeDraft.Picker) {
        if (picking != null || active != null) return
        picking = slot
        try {
            when (slot) {
                NexusKnowledgeDraft.Picker.ORIGINAL -> picker.launch(arrayOf(if (type == "K05") "audio/*" else "image/*"))
                NexusKnowledgeDraft.Picker.WRITING -> writings.launch(arrayOf("text/plain"))
                NexusKnowledgeDraft.Picker.GEOMETRY -> geometry.launch(arrayOf("*/*"))
            }
        } catch (_: Exception) {
            picking = null
            message = "The document picker is unavailable. Your selection has not changed."
        }
    }
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
            TextButton(onClick={activity.finish()}){Text("‹  Workspace")}
            Text(NexusAstraExecutables.knowledge.getValue(type),style=MaterialTheme.typography.headlineSmall)
            Text(when(type){
                "K01"->"Select an existing Character and start with two or more opaque alternate views. Original pixels stay on this device. Identification compares regional variation across distinct views. File Creator anchors the comparison to its signed canonical illustration. Use the full workspace to construct a new Character."
                "K05"->"Use complete WAV recordings you have permission to keep in this study. Pair each control with an attributed performance of comparable material. Start with two teaching pairs and one comparison pair. New pairs teach the next revision without changing the comparison."
                "K06"->if(simpleTask)"Add at least four consecutive frames in time order. Include the first image again at the end only if that is how the capture loops."
                    else "Add at least four consecutive frames in time order. File Creator checks the full span against available resources. If the capture returns to its starting image, include that same original again at the end. Open captures play once. Tracking and the saved study preview use 32 × 32 samples, not the original frames or the size of an Animation export."
                "K02"->"Learn colour and local detail corrections. Add three or more aligned before and after pairs, in alternating order."
                "K03"->"Learn spatial hierarchy, light and colour relationships from at least three compositions."
                else->"Learn edge, shading and tonal behaviour from at least three examples of the same rendering style."
            })
            if(simpleTask)TextButton(onClick={studyDetails=!studyDetails},enabled=enabled){
                Text(if(studyDetails)"Hide study options" else "Study options")
            }
            if(type=="K05")OutlinedTextField(value=artist,onValueChange={artist=it.take(256)},
                label={Text("Artist credited by the supplied source")},enabled=enabled&&(base==null||independent&&prior?.optBoolean("visual")!=true))
            else if(type=="K06")OutlinedTextField(value=fps,onValueChange={fps=it.filter(Char::isDigit).take(3)},
                label={Text(if(simpleTask)"Recorded frames per second" else "Source frames per second (1–240)")},
                enabled=enabled&&(base==null||independent&&prior?.optInt("clockHz",0)==0))
            else if(type!="K01")Text(if(showStudyDetails)
                "Use opaque images. Full-resolution originals stay on this device. File Creator studies overlapping regions and retains every distinct admitted whole view for its visual study. The regional study compares against the last distinct work or pair."
            else "Use opaque images you have permission to learn from. Originals stay on this phone.")
            if(type=="K03"||type=="K04")Text("Use six or more distinct, complete views to compare how colour changes with light. Two views stay separate for that comparison on later revisions.")
            if(restricted)Text("Reviewed File Creator · new Composition only. This edition was compared through a fixed Illustration edition, not other consumers. New work is not independently qualified.")
            else if(independent)Text("This selected Knowledge file learns directly from its new evidence and retains its previous revision.")
            else if(showStudyDetails)TextButton(enabled=enabled,onClick=other){Text("Open the full File Creator workspace")}
            if (interrupted && active == null) {
                Text("The last attempt was not confirmed. Check Results before repeating it. Nothing resumes automatically.")
                OutlinedButton(enabled = enabled, onClick = {
                    activity.startActivity(if(independent)NexusExecutableResultsActivity.knowledgeHistory(activity,activity.intent.getStringExtra("project"))
                        else NexusExecutableResultsActivity.intent(activity,"E09",activity.intent.getStringExtra("project")))
                }) { Text("Check retained results") }
            }
            if (result == null) lastStudy?.let { exact ->
                OutlinedButton(enabled = enabled, onClick = {
                    if (active != null || picking != null || lastStudy != exact) return@OutlinedButton
                    val project = activity.intent.getStringExtra("project").orEmpty()
                    val signal = CancellationSignal()
                    active = signal
                    message = "Checking the saved study…"
                    scope.launch {
                        try {
                            val next = withContext(Dispatchers.IO) {
                                require(exact.pin.profile == type && exact.project == project)
                                val row = NexusKnowledgeFiles.metadata(c, exact.pin)
                                require(NexusStudyChoice.from(row) == exact)
                                NexusKnowledgeCreationActivity.review(c, row)
                            }
                            signal.throwIfCanceled()
                            message = ""
                            activity.startActivity(next)
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) {
                            message = if (signal.isCanceled) "Inspection cancelled."
                                else "The exact saved study is unavailable. No other revision was substituted."
                        } finally { active = null }
                    }
                }) { Text("Review last saved study · " + exact.label) }
            }
            if (catalogIssue.isNotEmpty()) {
                Text(catalogIssue, color = MaterialTheme.colorScheme.error)
            }
            if (!restricted) {
                TextButton(enabled = enabled, onClick = { reload++ }) { Text("Refresh saved revisions") }
                if (!loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (!currentChoices) {
                    Text("A selected file is no longer current. Refresh or reselect before constructing.",
                        color = MaterialTheme.colorScheme.error)
                    if (staleBase) Text("Previous choice · " + checkNotNull(base).label)
                    if (staleReuse) for (choice in links.filterNot { it in heads })
                        Text("Dependency · " + choice.label)
                    OutlinedButton(enabled = enabled, onClick = {
                        links = emptyList()
                        if (staleBase) {
                            base = null
                            brief = ""
                            fps = ""
                            artist = ""
                            if(independent)reload++
                        }
                    }) { Text(if (staleBase) "Clear revision and dependency choices" else "Clear dependency choices") }
                }
            }
            for(row in available.filter{!independent&&it.getString("profile")==type}){
                OutlinedButton(enabled=enabled,onClick={
                    result=null
                    message=""
                    val picked=if(prior===row)null else row
                    base=picked?.let { NexusStudyChoice.from(it) }
                    brief=picked?.optString("title").orEmpty()
                    if(type=="K05")artist=picked?.optString("artist").orEmpty()
                    if(type=="K06")fps=picked?.let{item->
                        item.optInt("clockHz").takeIf{it>0}?:item.optJSONObject("comparison")?.optJSONObject("motion")?.optInt("clockHz")
                    }?.toString().orEmpty()
                    links=emptyList()
                }){Text((if(prior===row)"Adding to " else "Improve ")+studies.label(row))}
            }
            if(!independent&&base==null&&type in setOf("K02","K04"))for(row in available.filter{
                it.getString("profile")=="K03"||(type=="K02"&&it.getString("profile")=="K04")
            }){
                Row{
                    Checkbox(checked=row in reuse,enabled=enabled,onCheckedChange={on->
                        val picked = NexusStudyChoice.from(row)
                        links = if (on) links.filter { it.pin.profile != picked.pin.profile } + picked else links - picked
                    })
                    Text("Apply first · "+studies.label(row))
                }
            }
            prior?.optJSONArray("pins")?.let{pins->
                if(pins.length()>0)Text("Pinned dependencies · a replacement creates a separate revision")
                for(i in 0 until pins.length()){
                    val old=pins.getJSONObject(i)
                    val role=old.getString("profile")
                    val name=old.getString("namespace")
                    Text("$role · "+old.getString("revision").take(12))
                    available.singleOrNull{it.getString("namespace")==name&&it.getString("profile")==role&&
                        it.getString("revision")!=old.getString("revision")}?.let{replacement->
                        Row{
                            Checkbox(checked=replacement in reuse,enabled=enabled,
                                onCheckedChange={on->
                                    links = links.filter { it.pin.namespace != name } +
                                        if (on) listOf(NexusStudyChoice.from(replacement)) else emptyList()
                                })
                            Text("Compare with selected version · "+studies.label(replacement))
                        }
                    }
                }
                if(reuse.isNotEmpty())Text("Shared dependencies must agree. Update an affected Art Style before selecting it with a revised Theme.")
            }
            OutlinedTextField(value=brief,onValueChange={brief=it},label={Text("Purpose and intended result")},enabled=enabled)
            if(type=="K05"){
                val earlier=prior?.optInt("artistPairs",0)?:0
                if(prior!=null)Text(if(earlier>0)"$earlier earlier pairs · comparison stays separate" else "Your saved comparison pair stays separate.")
                if(uris.isNotEmpty())MeshOrder(uris,earlier,enabled,artist=true,continuing=prior!=null){uris=it}
            }else if(type=="K06"){
                val replay=prior?.optString("motionEvidence")==NexusOriginalMotionRasters.TRANSPORT
                if(base!=null){
                    Text(if(replay)"Select the saved original frames in order, then add the next frames. Keep the same rate."
                        else "These frames follow the saved sequence. Its frame order, rate and selected regions stay fixed.")
                }else{
                    Text("The study tracks movement in the original frames. The small preview is just for choosing regions.")
                    first?.let{uri->
                        key(uri){
                            MotionRegionPicker(c,uri,motionAreas,enabled,restore,{openingAreas=it}){selection->
                                motionAreas=selection
                                regionPin=selection?.let {
                                    NexusKnowledgeDraft.Regions(uri.toString(),it.sha,NexusCorpusProtocol.digest(it.rgba),it.mask)
                                }
                            }
                        }
                    }
                }
                val oldCount=if(replay)0 else prior?.optInt("motionFrames")?:0
                var page by remember(prior){mutableStateOf(0)}
                val start=page.coerceAtMost(uris.lastIndex.coerceAtLeast(0)/6)*6
                val end=minOf(start+6,uris.size)
                if(uris.isNotEmpty())Text("${uris.size} frames added"+if(oldCount>0)" after $oldCount saved frames" else "")
                if(uris.size>6)Row{
                    TextButton(enabled=start>0,onClick={page=start/6-1}){Text("Earlier frames")}
                    TextButton(enabled=end<uris.size,onClick={page=start/6+1}){Text("Next frames")}
                }
                for(i in start until end){
                    val uri=uris[i]
                    Text("Frame ${oldCount+i+1} · "+uri.lastPathSegment.orEmpty().takeLast(60))
                    fun move(step:Int){
                        val next=uris.toMutableList()
                        next.add(i+step,next.removeAt(i))
                        page=(i+step)/6
                        uris=next
                    }
                    Row{
                        TextButton(enabled=enabled&&i>0,onClick={move(-1)}){Text("Earlier")}
                        TextButton(enabled=enabled&&i<uris.lastIndex,onClick={move(1)}){Text("Later")}
                        TextButton(enabled=enabled,onClick={uris=uris.toMutableList().apply{removeAt(i)}}){Text("Remove")}
                    }
                }
            }else if(uris.isNotEmpty()){
                Text("${uris.size} new originals · complete regional evidence is checked against available resources")
                if(type=="K02"&&uris.size%2!=0)Text("Complete the last before and after pair.")
                var page by remember(prior){mutableIntStateOf(0)}
                val start=page.coerceIn(0,uris.lastIndex/8)*8
                val end=minOf(start+8,uris.size)
                for(i in start until end){
                    val role=if(type!="K02")"Example ${i+1}" else "Pair ${i/2+1} · "+if(i%2==0)"Before" else "After"
                    Text("$role · "+uris[i].lastPathSegment.orEmpty().takeLast(60))
                    fun move(to:Int){
                        uris=uris.toMutableList().apply{add(to,removeAt(i))}
                        page=to/8
                    }
                    Row{
                        TextButton(enabled=enabled&&i>0,onClick={move(i-1)}){Text("Earlier")}
                        TextButton(enabled=enabled&&i<uris.lastIndex,onClick={move(i+1)}){Text("Later")}
                        TextButton(enabled=enabled,onClick={uris=uris.toMutableList().apply{removeAt(i)}}){Text("Remove")}
                    }
                }
                if(uris.size>8)Row{
                    TextButton(enabled=start>0,onClick={page=start/8-1}){Text("Earlier files")}
                    TextButton(enabled=end<uris.size,onClick={page=start/8+1}){Text("Next files")}
                }
            }
            Row{
                OutlinedButton(onClick={choose(NexusKnowledgeDraft.Picker.ORIGINAL)},enabled=enabled){Text("Add originals")}
                TextButton(onClick={uris=uris.dropLast(1)},enabled=enabled&&uris.isNotEmpty()){Text("Remove last")}
            }
            if(showStudyDetails&&!restricted&&type in setOf("K01","K02","K03")){
                if(type=="K01")Text("Add scenes about this Character. File Creator keeps narrative associations separate from identity and voice.")
                Text("Optional written examples · one UTF-8 document per observation. File Creator checks complete texts against available memory and your study limits, including earlier originals. Recurring associations can guide Writing. Ordinary captions can also carry simple spatial relationships, such as ‘The moon is inside the arch.’ Recurring observations can guide canvas composition where those same parts are identified.")
                val retained=prior?.let{row->row.optInt("writtenCount",
                    row.optJSONObject("comparison")?.optJSONObject("relations")?.optJSONArray("originals")?.length()?:0)}?:0
                if(retained>0)Text("$retained earlier observations will stay in the study.")
                Row{
                    OutlinedButton(enabled=enabled,onClick={choose(NexusKnowledgeDraft.Picker.WRITING)}){Text("Add texts · ${documents.size}")}
                    TextButton(enabled=enabled&&documents.isNotEmpty(),onClick={documents=documents.dropLast(1)}){Text("Remove last")}
                }
            }
            if(showStudyDetails&&type=="K02"){
                Text("Optional E03 proportions · add three or more before and after OBJ pairs. Match vertex order, faces and aligned XYZ axes. The final pair in your first set stays outside fitting, even when you add more pairs.")
                val priorShape=prior?.optJSONObject("comparison")?.optJSONObject("proportions")
                val oldPairs=prior?.optInt("meshPairs",priorShape?.optInt("pairCount")?:0)?:0
                val held=prior?.optInt("meshSelector",priorShape?.optInt("selectorOrdinal",oldPairs)?:oldPairs)?:0
                if(oldPairs>0)Text("$oldPairs retained pairs · comparison pair $held")
                if(shapes.isNotEmpty())MeshOrder(shapes,oldPairs,enabled){shapes=it}
                Row{
                    OutlinedButton(enabled=enabled,onClick={choose(NexusKnowledgeDraft.Picker.GEOMETRY)}){Text("Add OBJ files")}
                    TextButton(enabled=enabled&&shapes.isNotEmpty(),onClick={shapes=shapes.dropLast(1)}){Text("Remove last")}
                }
            }
            if(active==null){
                val inputProblem = NexusKnowledgeIntake.problem(type, brief, prior, uris.size, documents.size,
                    shapes.size, reuse.size, artist, fps.toIntOrNull() ?: 0)
                if (inputProblem != null) Text(inputProblem, style = MaterialTheme.typography.bodySmall)
                Button(enabled = enabled && (!independent||prior!=null) && currentChoices && !openingAreas && !checkRegions && inputProblem == null && (!restricted || type == "K03" && prior == null), onClick = {
                    if (active != null || picking != null || openingAreas || checkRegions || !currentChoices ||
                        base != prior?.let { NexusStudyChoice.from(it) } ||
                        links != reuse.map { NexusStudyChoice.from(it) }) return@Button
                    // Freeze precisely what is visible on the tap. Clearing
                    // result triggers a catalog reload; never read evolving
                    // Compose selections or an Activity from the IO worker.
                    val purpose = brief
                    val originals = uris.toList()
                    val previous = prior
                    val chosen = reuse.toList()
                    val clock = fps.toIntOrNull() ?: 0
                    val credit = artist
                    val writing = documents.toList()
                    val meshes = shapes.toList()
                    val regions = motionAreas
                    val project = activity.intent.getStringExtra("project")
                    val signal=CancellationSignal()
                    active=signal
                    message=""
                    result=null
                    interrupted=true
                    scope.launch{
                        try{
                            if(independent&&previous!=null){
                                val queued=withContext(Dispatchers.IO){
                                    NexusKnowledgeStudyQueue.enqueue(c,previous,purpose,originals,writing,meshes,clock,credit,project,signal)
                                }
                                queuedStudy=queued;uris=emptyList();documents=emptyList();shapes=emptyList();interrupted=false
                                message="Exact source evidence retained. Learning can continue after this screen closes."
                                return@launch
                            }
                            val row=withContext(Dispatchers.IO){
                                val route=if(independent)null else NexusMeasuredProduction.current(c,producer,permit)
                                studies.create(c,type,purpose,originals,previous,chosen,signal,clock,credit,writing,meshes,
                                    producer=producer,project=project,reviewed=route,motion=regions){step->
                                    scope.launch(Dispatchers.Main){if(active===signal&&!signal.isCanceled)message=step}
                                }
                            }
                            result=row
                            lastStudy=NexusStudyChoice.from(row)
                            interrupted=false
                            if(!restricted&&row.getBoolean("selected"))base=lastStudy
                            uris=emptyList()
                            documents=emptyList()
                            shapes=emptyList()
                            links=emptyList()
                            message=when(type){
                                "K01"->"Alternate views saved. The original Character and canonical identity are unchanged."
                                "K05"->"Study saved with the credit you entered. Authorship has not been verified."
                                "K06"->"Digital motion saved. Timing transfer has not been independently evaluated."
                                else->"Saved and reopened. Compare the result on another image before using it."
                            }
                        }catch(cancel:CancellationException){throw cancel}
                        catch(_:LinkageError){message="The native runtime is unavailable."}
                        catch(problem:Exception){message=if(signal.isCanceled)"Cancelled" else problem.message?:"Construction incomplete"}
                        finally{active=null}
                    }
                }){Text(if(independent)"Learn from new evidence" else if(simpleTask&&base==null)"Create Knowledge" else if(base==null)"Construct Knowledge" else "Construct next revision")}
            }else{
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick={active?.cancel()}){Text("Cancel")}
            }
            if(message.isNotEmpty())Text(message)
            if(type in setOf("K02","K03","K04"))(result?:prior)?.let{row->
                key(row.getString("sha256")){
                    KnowledgePreview(activity,row,enabled)
                }
            }
            val visible=result?:prior
            var reopened by remember(visible?.optString("sha256")){mutableStateOf<JSONObject?>(null)}
            val reportView=visible?.optJSONObject("comparison")?:reopened
            if(visible!=null&&visible.optBoolean("visual")&&reportView==null){
                OutlinedButton(enabled=enabled,onClick={
                    val signal=CancellationSignal()
                    active=signal
                    message="Opening this signed study…"
                    scope.launch{
                        try{
                            val report=withContext(Dispatchers.IO){studies.evaluation(c,visible,signal)}
                            signal.throwIfCanceled()
                            reopened=report
                            message=""
                        }catch(cancel:CancellationException){throw cancel}
                        catch(_:LinkageError){message="The native runtime is unavailable."}
                        catch(e:Exception){message=if(signal.isCanceled)"Cancelled" else e.message?:"Comparison unavailable"}
                        finally{active=null}
                    }
                }){Text("Open signed comparison")}
            }
            if (reportView != null) {
                if (type=="K06" && visible!=null) reportView.optJSONObject("motion")?.optJSONObject("drivers")?.let { paths ->
                    key(visible.getString("sha256")) { MotionPreviewPane(c,visible,paths,enabled) { active=it } }
                }
                var details by remember(visible?.optString("sha256")) { mutableStateOf(false) }
                TextButton(enabled=enabled,onClick={details=!details}) {
                    Text(if(details)"Hide comparison details" else "Show comparison details")
                }
                if(details) SignedStudyReport(type, visible, reportView)
            }
            result?.takeIf{!it.optBoolean("selected")}?.let{row->
                Text("This revision is retained for review. The previous revision remains selected. Switching does not change pinned dependents.")
                OutlinedButton(enabled=enabled,onClick={
                    val signal=CancellationSignal()
                    active=signal
                    scope.launch{
                        try{
                            withContext(Dispatchers.IO){NexusKnowledgeFiles.select(c,row,row.getString("previousSha"),signal)}
                            result=JSONObject().apply{
                                for(name in row.keys())put(name,row.get(name))
                                put("selected",true)
                            }
                            base=NexusStudyChoice.from(row)
                            message="Revision selected. Independent quality remains unevaluated."
                        }catch(cancel:CancellationException){throw cancel}
                        catch(e:Exception){message=e.message?:"Revision unavailable"}
                        catch(_:LinkageError){message="Native runtime unavailable"}
                        finally{active=null}
                    }
                }){Text("Use this revision")}
            }
            result?.let { row ->
                Button(enabled = enabled, onClick = {
                    val signal = CancellationSignal()
                    active = signal
                    scope.launch {
                        try {
                            val next = withContext(Dispatchers.IO) {
                                NexusKnowledgeFiles.opening(c, row)
                            }
                            signal.throwIfCanceled()
                            activity.startActivity(next.putExtra("project", row.opt("project") as? String))
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) {
                            message = if (signal.isCanceled) "Inspection cancelled."
                                else "This Knowledge revision is unavailable. Reopen its exact entry in Results."
                        } finally { active = null }
                    }
                }) { Text("Inspect Knowledge") }
            }
        }
    }
}

/** Historical comparisons do not need to become the selected revision.
 * No mutable head, preview input, approval or construction goes through
 * this path, even if a newer study exists in the same namespace. */
@Composable
internal fun NexusKnowledgeStudyReview(pin: NexusPrivateReviewSource.Binding, manifest: String,
                                      project: String?, close: () -> Unit) {
    val c = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var retry by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<JSONObject?>(null) }
    var failure by remember { mutableStateOf("") }
    DisposableEffect(pin, manifest, project, retry) {
        val signal = CancellationSignal()
        val work = scope.launch {
            failure = ""
            report = null
            try {
                report = withContext(Dispatchers.IO) {
                    val row = NexusKnowledgeFiles.metadata(c, pin)
                    require(row.getBoolean("visual") && row.getString("manifestChunk") == manifest &&
                        (row.opt("project") as? String) == project)
                    NexusVisualKnowledge.evaluation(c, row, signal).also { signal.throwIfCanceled() }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: LinkageError) { failure = "The native runtime is unavailable." }
            catch (_: Exception) { failure = "This exact signed comparison could not be reopened. No other revision was substituted." }
        }
        onDispose { signal.cancel(); work.cancel() }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(onClick = close) { Text("‹  Results") }
            Text(NexusAstraExecutables.knowledge.getValue(pin.profile), style = MaterialTheme.typography.headlineSmall)
            Text("Review only · revision " + pin.revision.take(12))
            Text("These comparisons informed the study. They do not establish independent quality or change your selection.",
                style = MaterialTheme.typography.bodySmall)
            when {
                failure.isNotBlank() -> {
                    Text(failure, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = { retry++ }) { Text("Retry this revision") }
                }
                report == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> SignedStudyReport(pin.profile, null, report)
            }
        }
    }
}

@Composable
private fun SignedStudyReport(type: String, visible: JSONObject?, reportView: JSONObject?) {
    reportView?.let { report ->
        if (type in setOf("K02", "K03", "K04") && !report.has("composedChannelMAE") &&
            !report.has("previousChannelMAE")) {
            report.optJSONArray("alternatives")?.optJSONObject(report.optInt("selected", -1))
                ?.optJSONArray("channelMAE")?.takeIf { it.length() == 3 }?.let { errors ->
                    Text("Mean absolute error on the selection example", style = MaterialTheme.typography.titleMedium)
                    listOf("Red", "Green", "Blue").forEachIndexed { index, name ->
                        Text(name + String.format(" · %.4f", errors.getDouble(index)))
                    }
                }
        }
                report.optJSONObject("relations")?.optJSONObject("geometry")?.let{g->
                    Text("Canvas relationships · "+g.getJSONArray("active").length()+" supported · "+
                        g.getJSONArray("unresolved").length()+" unresolved")
                }
                if(type=="K01")report.optJSONObject("canonicalSource")?.let{source->
                    Text("Canonical illustration",style=MaterialTheme.typography.titleMedium)
                    Text("${source.getLong("width")} × ${source.getLong("height")} · ${source.getString("mime")} · ${source.getLong("bytes")} bytes")
                    Text("The 32 × 32 appearance comparison covers the entire illustration. It does not replace the original or count as an extra regional view.")
                }
                report.optJSONObject("survey")?.let{bank->
                    Text("Original-resolution evidence",style=MaterialTheme.typography.titleMedium)
                    if(bank.has("distinct")){
                        Text("${bank.getInt("distinct")} distinct Character views · ${bank.getInt("redundant")} redundant")
                        if(bank.has("landmarks"))Text("${bank.getInt("landmarks")} recurring local details supported by at least three views")
                        if(bank.has("shapeLinks"))Text("${bank.getInt("shapeLinks")} multiview distance constraints")
                        Text("Use Identification to inspect regions against another Character. Canonical identity is unchanged.")
                    }else{
                        Text("${bank.getInt("originals")} sources · ${bank.getLong("pixels")} pixels · ${bank.getInt("independentGroups")} distinct groups")
                        Text("${bank.getJSONArray("nearDuplicates").length()} redundant observations · ${bank.getJSONArray("conflicts").length()} conflicting groups")
                        Text(if(bank.optBoolean("rejectedOnPreservation"))"Regional correction withheld after comparison" else
                            "${bank.getInt("supported")} supported detail relationships")
                        bank.optJSONObject("illumination")?.let{light->
                            key(visible?.optString("sha256")){IlluminationComparison(type,light)}
                        }
                        bank.optJSONObject("induction")?.let{program->
                            Text("Conditional detail · "+program.getString("decision"))
                            program.optJSONArray("selection")?.let{items->
                                for(i in 0 until items.length()){
                                    val item=items.getJSONObject(i)
                                    Text(item.getString("source").take(12)+String.format(" · prior %.4f, proposed %.4f",
                                        item.getDouble("priorLoss"),item.getDouble("proposalLoss")))
                                }
                            }
                        }
                        bank.optJSONObject("lift")?.let{lift->
                            Text("Direction-specific detail prediction · ${lift.optInt("active")} of 4 active")
                            val rows=lift.getJSONArray("directions")
                            for(i in 0 until rows.length()){
                                val entry=rows.getJSONObject(i)
                                Text(listOf("Horizontal","Vertical","Falling diagonal","Rising diagonal")[i]+" · "+
                                    entry.getString("decision")+String.format(" · squared residual %.7f → %.7f",
                                        entry.getDouble("priorMse"),entry.getDouble("selectedMse")))
                            }
                        }
                    }
                }
                report.optJSONArray("contextWindows")?.let{windows->
                    if(windows.length()>1)Text("Purpose examined in ${windows.length()} context windows. Long-distance relationships may be missed.")
                }
                report.optJSONArray("dependencyChanges")?.let{changes->
                    for(i in 0 until changes.length()){
                        val delta=changes.getJSONObject(i)
                        Text(delta.getString("profile")+" · "+delta.getString("from").take(12)+" → "+delta.getString("to").take(12))
                    }
                    report.optJSONArray("previousJointToneDeviation")?.let{errors->
                        val next=report.getJSONArray("jointToneDeviation")
                        Text("Tonal deviation of the composition on the same source")
                        listOf("Red","Green","Blue").forEachIndexed{i,name->
                            Text(name+String.format(" · %.4f → %.4f",errors.getDouble(i),next.getDouble(i)))
                        }
                    }
                }
                report.optJSONObject("proportions")?.let{assessment->
                    Text("E03 rest vertices and joint centres",style=MaterialTheme.typography.titleMedium)
                    if(assessment.has("selectorOrdinal")){
                        Text("${assessment.getLong("fitPositions")} matched positions in ${assessment.getInt("fitPairs")} fitting pairs")
                        Text("Compared on pair ${assessment.getInt("selectorOrdinal")} · ${assessment.getLong("selectorPositions")} positions. This checks selection, not independent qualification.")
                        assessment.optJSONObject("selectorSources")?.let{refs->
                            Text("Comparison fingerprints · "+refs.getString("before").take(12)+" → "+refs.getString("after").take(12))
                        }
                    }
                    val scale=assessment.getJSONArray("scale")
                    val errors=assessment.getJSONArray("relativeSquaredErrors")
                    val measured=errors.getJSONArray(assessment.getInt("selected"))
                    listOf("X","Y","Z").forEachIndexed{i,axis->
                        Text(axis+String.format(" ×%.3f · relative squared error %.4f → %.4f",
                            scale.getDouble(i),errors.getJSONArray(0).getDouble(i),measured.getDouble(i)))
                        val bend=assessment.optJSONArray("bend")?.getDouble(i)?:0.0
                        val slope=assessment.optJSONArray("taper")?.getDouble(i)?:0.0
                        if(slope!=0.0){
                            val driver=listOf("X","Y","Z")[assessment.getInt("driver")]
                            Text(String.format("%s scale changes with %s · %+.3f at −2σ, %+.3f at +2σ",
                                axis,driver,-slope,slope))
                            Text(String.format("Compared without → with this interaction · %.5f → %.5f",
                                errors.getJSONArray(3).getDouble(i),measured.getDouble(i)))
                        }
                        if(bend!=0.0||slope!=0.0){
                            val spread=4.0*kotlin.math.abs(bend)+kotlin.math.abs(slope)
                            Text(String.format("Local scale bounds %.3f to %.3f along %s",
                                scale.getDouble(i)-spread,scale.getDouble(i)+spread,axis))
                        }
                    }
                    Text("The correction preserves existing face incidence. Joint limits and anatomical correspondence remain unknown.")
                }
                report.optJSONObject("artist")?.let{assessment->
                    Text("Repeatable differences from the controls",style=MaterialTheme.typography.titleMedium)
                    assessment.optJSONArray("recordings")?.let{items->
                        Text("${items.length()/2-1} teaching pairs · one comparison pair · complete recordings retained")
                        var first by remember(assessment){mutableIntStateOf(0)}
                        val last=minOf(first+6,items.length())
                        for(i in first until last){
                            val track=items.getJSONObject(i)
                            val role=if(track.getBoolean("control"))"Control" else "Attributed"
                            val duration=track.getLong("frames").toDouble()/track.getLong("sampleRate")
                            val pair=if(track.getBoolean("selection"))"Comparison" else "Pair ${i/2+1}"
                            Text("$pair · $role · "+String.format("%.2f s",duration)+" · "+track.getString("sha256").take(10))
                        }
                        if(items.length()>6)Row{
                            TextButton(enabled=first>0,onClick={first-=6}){Text("Earlier")}
                            TextButton(enabled=last<items.length(),onClick={first=last}){Text("Next recordings")}
                        }
                        Text("Every frame contributes to the acoustic comparison in mono. The learned brief match uses a shorter projection.")
                        if(assessment.optJSONObject("audition")?.optBoolean("excerpt")==true)Text("The applied audition is an excerpt. The comparison uses the entire control.")
                    }
                    val shift=assessment.getJSONArray("offset")
                    listOf("Below 200 Hz","200–900 Hz","900–3000 Hz","Above 3000 Hz").forEachIndexed{i,band->
                        val d=shift.getDouble(i)
                        Text(band+" · "+if(d==0.0)"unchanged" else String.format("%+.2f dB",d*20/kotlin.math.ln(10.0)))
                    }
                    assessment.optJSONArray("alternatives")?.let{choices->
                        val attacks=assessment.has("attackRanges")
                        val tails=assessment.has("releaseRanges")
                        val chosen=assessment.getInt("selected")
                        val response=choices.getJSONObject(chosen)
                        Text("Rendered control · lower errors are closer to the attributed recording",style=MaterialTheme.typography.titleSmall)
                        if(attacks)Text("Attack compares strong rises in loudness across 10 ms windows. It changes the response to new onsets, not their timing.")
                        if(tails)Text("Release compares how far audible tails fall below a fading peak. A positive setting deepens the fall. This needs four separate sustained tails.")
                        fun metric(choice:JSONObject):String=buildString{
                            append(String.format("bands %.4f",choice.getDouble("bandMAE")))
                            fun appendMetric(key:String,name:String){
                                if(choice.isNull(key))append(" · $name unavailable")
                                else append(String.format(" · %s %.4f",name,choice.getDouble(key)))
                            }
                            appendMetric("levelSpreadError","spread")
                            if(attacks)appendMetric("attackError","attack")
                            if(tails)appendMetric("releaseError","release")
                        }
                        fun settings(choice:JSONObject)=buildString{
                            append(String.format("Spectrum %.0f%% · dynamics %+.2f",
                                100*choice.getDouble("spectralStrength"),choice.getDouble("levelExponent")))
                            if(!choice.isNull("attackExponent"))append(String.format(" · onset %+.2f",choice.getDouble("attackExponent")))
                            if(!choice.isNull("releaseExponent"))append(String.format(" · release %+.2f",choice.getDouble("releaseExponent")))
                        }
                        Text("Unchanged · "+metric(choices.getJSONObject(0)))
                        assessment.optJSONObject("previous")?.let{old->Text("Previous · "+metric(old))}
                        Text("Selected · "+settings(response),style=MaterialTheme.typography.titleSmall)
                        Text(metric(response))
                        if(response.has("improvesPrevious"))Text(if(response.getBoolean("improvesPrevious"))
                            "Closer than the previous law on at least one measured feature, with no measured regression."
                            else "Preserves the previous measurements. No further improvement was established.")
                        Text("Errors use log amplitude. This pair helped choose the response, so it is not an independent quality check.")
                        var page by remember(assessment){mutableIntStateOf(-1)}
                        TextButton(onClick={page=if(page<0)0 else -1}){
                            Text(if(page<0)"Compare all settings" else "Hide settings")
                        }
                        if(page>=0){
                            val end=minOf(page+4,choices.length())
                            for(i in page until end){
                                val item=choices.getJSONObject(i)
                                val status=when{
                                    i==chosen->"Selected"
                                    i==0->"Unchanged"
                                    item.has("preservesPrevious")&&!item.optBoolean("preservesPrevious")->"Previous measurements not preserved"
                                    item.optBoolean("admissible")->"Eligible"
                                    else->"No gain without regression"
                                }
                                Text(if(i==0)status else status+" · "+settings(item))
                                Text(metric(item),style=MaterialTheme.typography.bodySmall)
                            }
                            if(choices.length()>4)Row{
                                TextButton(enabled=page>0,onClick={page-=4}){Text("Earlier")}
                                Text("${page+1}–$end of ${choices.length()}")
                                TextButton(enabled=end<choices.length(),onClick={page=end}){Text("Next")}
                            }
                        }
                    }
                    Text("The difference may include recording conditions and genre conventions.")
                }
                report.optJSONObject("appearance")?.let{study->
                    study.optJSONArray("contrasts")?.let{links->
                        Text("${links.length()} recurring colour relationships guide generation and comparison.")
                    }
                    Text("Recurring appearance · ${study.getInt("supported")} of ${study.getInt("regions")} regions")
                    Text("${study.getJSONArray("contacts").length()} contacts in the canonical image. Body part labels and hidden surfaces remain unresolved.")
                }
                report.optJSONObject("relations")?.let{graph->
                    val rules=graph.getJSONArray("rules")
                    graph.optJSONObject("grounding")?.let{data->
                        Text("Semantic evidence · "+data.getInt("observations")+" measurements · "+data.getInt("hypotheses")+" hypotheses")
                        val patterns=data.optJSONObject("spatial")?.optJSONArray("patterns")
                        if(patterns!=null)for(i in 0 until patterns.length()){
                            val row=patterns.getJSONObject(i)
                            Text("Region "+row.getInt("from")+" · "+row.getString("relation")+" · region "+row.getInt("to")+
                                " · "+row.getJSONArray("examples").length()+" supporting · "+row.getJSONArray("opposingExamples").length()+" opposing")
                        }
                        data.optJSONObject("contextCoverage")?.let{coverage->
                            Text("${coverage.getLong("documents")} texts · ${coverage.getLong("measuredWindows")} windows · ${coverage.getLong("observedUtf8Bytes")} UTF-8 bytes compared")
                            Text("${coverage.getLong("unresolved")} ambiguous · ${coverage.getLong("noProse")} without prose. Blank fragments and @ directives do not vote for image matches.")
                        }
                        val links=data.getJSONArray("contextCandidates")
                        var start by remember(report){mutableIntStateOf(0)}
                        val stop=minOf(start+8,links.length())
                        for(i in start until stop){
                            val link=links.getJSONObject(i)
                            Text("Text "+link.getString("document").take(10)+" · closest projection "+link.getString("image").take(10)+
                                " · alternative "+link.getString("alternative").take(10)+" · identity unresolved")
                            if(link.has("supportingBytes"))Text("UTF-8 bytes · ${link.getLong("supportingBytes")} for · ${link.getLong("competingBytes")} competing · ${link.getLong("unresolvedBytes")} inconclusive")
                        }
                        if(links.length()>8)Row{
                            TextButton(enabled=start>0,onClick={start-=8}){Text("Earlier")}
                            Text("${start+1}–$stop of ${links.length()}")
                            TextButton(enabled=stop<links.length(),onClick={start=stop}){Text("Next")}
                        }
                    }
                    if(!graph.optBoolean("semanticOnly"))Text("Written associations · ${rules.length()} retained",style=MaterialTheme.typography.titleMedium)
                    if(!graph.optBoolean("semanticOnly")&&rules.length()==0)Text("No recurring distinction yet. Include examples where the cue is absent.")
                    if(graph.getInt("omittedTerms")>0)Text("${graph.getInt("omittedTerms")} terms outside this search")
                    for(i in 0 until rules.length()){
                        val rule=rules.getJSONObject(i)
                        val whenTerms=rule.getJSONArray("when")
                        Text((0 until whenTerms.length()).joinToString(" + "){whenTerms.getString(it)}+" → "+
                            rule.getString("associate")+" · ${rule.getInt("recurrent")} supporting, ${rule.getInt("exceptions")} exceptions")
                    }
                }
                val composed=report.optJSONArray("composedChannelMAE")
                if(composed!=null){
                    val original=report.getJSONArray("unmodifiedChannelMAE")
                    val previous=report.optJSONArray("previousComposedChannelMAE")
                    Text("Mean absolute error on the selection pair",style=MaterialTheme.typography.titleMedium)
                    listOf("Red","Green","Blue").forEachIndexed{i,name->
                        Text(name+String.format(" · before correction %.4f",original.getDouble(i))+
                            (previous?.let{String.format(" · prior %.4f",it.getDouble(i))}?:"")+
                            String.format(" · proposed %.4f",composed.getDouble(i)))
                    }
                }else report.optJSONArray("previousChannelMAE")?.let{errors->
                    val next=report.getJSONArray("alternatives").getJSONObject(report.getInt("selected")).getJSONArray("channelMAE")
                    Text("Colour comparison on the same incoming example")
                    listOf("Red","Green","Blue").forEachIndexed{i,name->
                        Text(name+String.format(" · %.4f → %.4f absolute error",errors.getDouble(i),next.getDouble(i)))
                    }
                }
                report.optJSONObject("motion")?.let{motion->
                    Text("Dynamics · ${motion.getInt("clockHz")} fps",style=MaterialTheme.typography.titleMedium)
                    motion.optJSONObject("cycle")?.let{cycle->
                        val count=cycle.getInt("playedFrames")
                        if(cycle.getBoolean("sameSourceEndpoint")||cycle.optBoolean("identicalOriginalRasterEndpoint")){
                            Text("Closed playback · $count frames. The repeated endpoint confirms the return and does not add a pause.")
                            Text("${cycle.getInt("periodicDrivers")} paths close with matching position and speed. Any drifting path stays finite.")
                        }else if(cycle.optBoolean("regionalClosureOnly")){
                            Text("Finite source playback · $count frames. Selected regional motion repeats with an exact observed local seam.")
                        }else Text("Open playback · $count frames. Motion ends at the last observed position.")
                    }
                    val regions=motion.optInt("regionMask",65535)
                    val extent=NexusMotionObservationGeometry.extent(motion)
                    val selectedRegions=Integer.bitCount(regions)
                    motion.optJSONObject("drivers")?.let{drivers->
                        Text("${drivers.length()} of $selectedRegions selected regions tracked across every frame")
                        if(drivers.length()>0){
                            val pathColor=MaterialTheme.colorScheme.primary
                            val endColor=MaterialTheme.colorScheme.tertiary
                            val grid=MaterialTheme.colorScheme.outlineVariant
                            Canvas(Modifier.widthIn(max=360.dp).fillMaxWidth().aspectRatio(1f)){
                                for(k in 0..15)if((regions and (1 shl k))==0){
                                    drawRect(grid.copy(alpha=0.35f),Offset((k%4)*size.width/4f,(k/4)*size.height/4f),
                                        androidx.compose.ui.geometry.Size(size.width/4f,size.height/4f))
                                }
                                for(k in 0..4){
                                    val x=k*size.width/4f
                                    val y=k*size.height/4f
                                    drawLine(grid,Offset(x,0f),Offset(x,size.height))
                                    drawLine(grid,Offset(0f,y),Offset(size.width,y))
                                }
                                for(key in drivers.keys()){
                                    val track=drivers.getJSONObject(key)
                                    val origin=extent.origin(track)
                                    val path=track.getJSONArray("controls")
                                    var last=Offset.Zero
                                    for(i in 0 until path.length()){
                                        val delta=path.getJSONArray(i)
                                        val p=Offset(size.width*(origin.first+delta.getDouble(0).toFloat()),
                                            size.height*(origin.second+delta.getDouble(1).toFloat()))
                                        if(i==0)drawCircle(pathColor,4.dp.toPx(),p)
                                        else drawLine(pathColor,last,p,2.dp.toPx())
                                        last=p
                                    }
                                    drawCircle(endColor,3.dp.toPx(),last)
                                }
                            }
                            Text("Paths show measured screen positions. Small dots mark final positions.")
                        }
                    }
                    Text("Interactions",style=MaterialTheme.typography.titleMedium)
                    val phase=motion.getJSONArray("phase")
                    var interval by remember(motion){mutableStateOf(1)}
                    val last=minOf(interval+8,phase.length())
                    if(phase.length()>9)Row{
                        TextButton(enabled=interval>1,onClick={interval-=8}){Text("Earlier intervals")}
                        TextButton(enabled=last<phase.length(),onClick={interval=last}){Text("Next intervals")}
                    }
                    for(i in interval until last){
                        motion.optJSONArray("coordination")?.optJSONObject(i-1)?.let{record->
                            val drift=record.getJSONArray("medianDisplacement")
                            Text(String.format("Median shift %.2f, %.2f px · %d connected movement groups",
                                extent.width*drift.getDouble(0),extent.height*drift.getDouble(1),record.getJSONArray("adjacentGroups").length()))
                        }
                        motion.optJSONArray("activity")?.optJSONObject(i-1)?.let{event->
                            if(event.optBoolean("moving"))Text(String.format("Activity centre %.2f, %.2f · directional agreement %.2f",
                                event.getJSONArray("centre").getDouble(0),event.getJSONArray("centre").getDouble(1),event.getDouble("directionalAgreement")))
                            else Text("No travel on supported regions")
                            if(event.optInt("sharedMotion")>=2)Text("${event.optInt("opposingDirections")} of ${event.optInt("sharedMotion")} moving regions reverse direction")
                        }
                        Text("Interval $i · ${motion.getJSONArray("unresolvedTiles").getInt(i-1)} of $selectedRegions selected regions uncertain")
                        LinearProgressIndicator(progress={phase.getDouble(i).toFloat()},modifier=Modifier.fillMaxWidth())
                    }
                    Text("Animation uses regional and overall timing. Joint identities and physical contact remain unresolved.")
                    Text("Variation",style=MaterialTheme.typography.titleMedium)
                    Text("Only full paths can move matching screen regions. A stationary or unmatched region does not establish contact.")
                }
                report.optJSONObject("structure")?.let{structure->
                    Text(structure.getString("method")+" · "+report.getInt("detailExtent")+" px",style=MaterialTheme.typography.titleMedium)
                    if(structure.has("supported")){
                        if(structure.has("disabled"))Text("Since previous · ${structure.getJSONArray("added").length()} added, "+
                            "${structure.getJSONArray("carried").length()} retained from prior evidence, "+
                            "${structure.getJSONArray("disabled").length()} disabled by contradictions")
                        Text("${structure.getInt("supported")} of 48 detail groups supported · "+
                            "${structure.getJSONArray("contradictions").length()} conflicting · "+
                            "${structure.getJSONArray("unobserved").length()} insufficiently observed")
                        structure.optJSONArray("scaleComparison")?.let{choices->
                            val groups=(0 until choices.length()).map{choices.getJSONObject(it)}
                            val joint=groups.filter{it.getInt("selected")==2}
                            val additive=groups.count{it.getInt("selected")==1}
                            Text("Fine detail across scales · ${joint.size} interacting, $additive additive, ${groups.size-joint.size-additive} constant")
                            if(groups.isEmpty())Text("No groups with enough samples to compare cross-scale behaviour.")
                            for(g in joint){
                                val e=g.getJSONArray("logContrastMSE")
                                val i=g.getInt("group")
                                val label=if(type=="K03")"Row ${i/4+1}, column ${i%4+1}" else
                                    listOf("Horizontal gradient","Vertical gradient","Rising diagonal","Falling diagonal")[i%4]+
                                        (if(i%8>=4)" · light edge" else " · dark edge")+
                                        (if(i>=8)" in light areas" else " in dark areas")
                                Text(label+String.format(" · log contrast MSE %.4f constant, %.4f additive, %.4f interacting",
                                    e.getDouble(0),e.getDouble(1),e.getDouble(2)))
                            }
                        }
                        val values=structure.getJSONArray("detailRms")
                        listOf("Fine","Intermediate","Broad").forEachIndexed{i,name->
                            val energy=(0..15).map{values.getDouble(i*16+it)}.average()
                            Text("$name · RMS contrast "+String.format("%.4f",energy))
                        }
                    }else{
                        val choices=structure.getJSONArray("alternatives")
                        Text(if(structure.getBoolean("active"))"Local correction selected" else "Colour fit retained without detail changes")
                        for(i in 0 until choices.length()){
                            val choice=choices.getJSONObject(i)
                            val errors=choice.getJSONArray("channelMAE")
                            Text((if(i==structure.getInt("selected"))"✓ " else "")+
                                (if(i==0)"Colour only" else "Regularization "+choice.getDouble("ridge"))+
                                " · mean absolute error "+String.format("%.4f",(0..2).map{errors.getDouble(it)}.average())+
                                if(choice.optBoolean("preservesChannels",true))"" else " · rejected on channel comparison")
                        }
                    }
                    Text("Comparison used for selection. Semantic meaning and independent quality remain unverified.")
                }
    }
}

@Composable
private fun KnowledgePreview(activity:ComponentActivity,row:JSONObject,enabled:Boolean){
    var frames by remember{mutableStateOf(emptyList<NexusVisualKnowledge.Preview>())}
    var detail by remember{mutableStateOf("")}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    val scope=rememberCoroutineScope()
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&active==null&&enabled){
            val signal=CancellationSignal()
            active=signal
            frames=emptyList()
            detail="Applying the signed revision and its dependencies"
            scope.launch{
                try{
                    frames=withContext(Dispatchers.IO){
                        NexusVisualKnowledge.preview(activity.applicationContext,row,uri,signal)
                    }
                    detail="64 × 64 preview. This image was not added to the study."
                }catch(cancel:CancellationException){throw cancel}
                catch(_:LinkageError){detail="Native runtime unavailable"}
                catch(e:Exception){detail=if(signal.isCanceled)"Preview cancelled" else e.message?:"Application incomplete"}
                finally{active=null}
            }
        }
    }
    if(active==null)OutlinedButton(enabled=enabled,onClick={
        try { pick.launch(arrayOf("image/*")) }
        catch (_: Exception) { detail = "The document picker is unavailable." }
    }){
        Text("Compare on another image")
    }else TextButton(onClick={active?.cancel()}){Text("Cancel preview")}
    if(detail.isNotEmpty())Text(detail)
    if(frames.isNotEmpty())Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        for(frame in frames)Column(Modifier.weight(1f)){
            Image(frame.bitmap.asImageBitmap(),frame.label,Modifier.fillMaxWidth().aspectRatio(1f))
            Text(frame.label,style=MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun MeshOrder(items:List<Uri>,retained:Int,enabled:Boolean,artist:Boolean=false,
                      continuing:Boolean=retained>0,change:(List<Uri>)->Unit){
    var offset by remember{mutableIntStateOf(0)}
    val start=minOf(offset,(items.lastIndex/8)*8)
    val end=minOf(start+8,items.size)
    Text("${items.size} new files"+if(items.size%2==0)"" else if(artist)" · missing an attributed recording" else " · missing an after file")
    for(i in start until end){
        val role=if(artist){if(i%2==0)"Control" else "Attributed"}else if(i%2==0)"Before" else "After"
        val compare=if(!continuing&&items.size%2==0&&i>=items.size-2)" · comparison" else ""
        val label=if(artist&&continuing)"New pair ${1+i/2}" else "Pair ${retained+1+i/2}"
        Text("$label · $role$compare · "+items[i].lastPathSegment.orEmpty().takeLast(48))
        Row{
            fun move(to:Int){
                val revised=items.toMutableList()
                revised.add(to,revised.removeAt(i))
                change(revised)
                offset=to/8*8
            }
            TextButton(enabled=enabled&&i>0,onClick={move(i-1)}){Text("Earlier")}
            TextButton(enabled=enabled&&i<items.lastIndex,onClick={move(i+1)}){Text("Later")}
            TextButton(enabled=enabled,onClick={change(items.toMutableList().apply{removeAt(i)})}){Text("Remove")}
        }
    }
    if(items.size>8)Row{
        TextButton(enabled=start>0,onClick={offset=start-8}){Text("Previous files")}
        TextButton(enabled=end<items.size,onClick={offset=end}){Text("Next files")}
    }
}

@Composable
private fun IlluminationComparison(type:String,light:JSONObject){
    fun family(terms:Int)=when(terms){
        1->"light and dark"
        4->if(type=="K03")"direction and opposing regions" else "shade and texture"
        6->if(type=="K03")"direction and local contrast" else "texture under changing light"
        else->"no active adjustment"
    }
    val status=when(light.optString("decision")){
        "updated"->"Selected: "+family(light.optInt("terms"))
        "retained"->"Kept the earlier response: "+family(light.optInt("terms"))
        "withheld"->"No response improved both comparisons enough. No extra tint applied."
        else->"Not enough complete views yet. Four teach this relationship and two check it."
    }
    Text(if(type=="K03")"Theme · light across the scene" else "Art Style · light and surface colour",
        style=MaterialTheme.typography.titleSmall)
    Text(status)
    val count=light.optInt("groups")
    val incomplete=light.optInt("incomplete")
    Text("$count teaching views"+if(incomplete==0)"" else " · $incomplete without full regional coverage")
    val alternatives=light.optJSONArray("alternatives")?:return
    if(alternatives.length()==0)return
    var details by remember{mutableStateOf(false)}
    TextButton(onClick={details=!details}){Text(if(details)"Hide light comparisons" else "Compare responses")}
    if(!details)return
    Text("Squared colour error across 16 regions, lower is better. Each view checks the response against no tint, the same tint layout on every work and your earlier response. This checks one relationship, not independent quality.")
    for(i in 0 until alternatives.length()){
        val row=alternatives.getJSONObject(i)
        Text(family(row.getInt("terms")).replaceFirstChar{it.uppercase()}+
            if(row.optBoolean("admissible"))" · eligible" else " · withheld",
            style=MaterialTheme.typography.labelLarge)
        val controls=row.getJSONArray("observations")
        for(j in 0 until controls.length()){
            val observation=controls.getJSONObject(j)
            fun error(name:String):Double{
                val pair=observation.getJSONArray(name)
                return pair.getDouble(0)+pair.getDouble(1)
            }
            Text("View "+observation.getString("source").take(10)+
                " · "+observation.getInt("supportedCells")+" of 16 regions in range")
            Text(String.format("No tint %.6f · fixed %.6f\nEarlier %.6f · proposed %.6f",
                error("neutral"),error("fixedLayout"),error("prior"),error("candidate")))
        }
    }
}
