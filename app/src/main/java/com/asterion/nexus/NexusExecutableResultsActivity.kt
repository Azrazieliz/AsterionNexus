package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NexusExecutableResultsActivity:ComponentActivity(){
    companion object{
        private const val PROFILE="nexus.results.profile"
        internal fun focus(c:Context,ref:NexusResultIndex.Ref):Intent=intent(c,ref.producer,ref.project)
            .putExtra("result.key",ref.key).putExtra("result.sha",ref.sha)
            .putExtra("result.id",ref.id).putExtra("result.asset",ref.asset)
            .putExtra("result.revision",ref.revision)
            .putExtra("result.knowledge",ref.knowledge)
        internal fun similar(c:Context,saved:NexusIntegratedResults.Saved):Intent{
            require(saved.profile=="E08"&&saved.mime=="application/json")
            return focus(c,NexusResultIndex.media(saved)).putExtra("result.openSimilarity",true)
        }
        fun intent(c:Context,profile:String,project:String?=null):Intent{
            require(profile in NexusIntegratedExecutables.profiles)
            return Intent(c,NexusExecutableResultsActivity::class.java).putExtra(PROFILE,profile).putExtra("project",project)
        }
        /** Retained work is readable without choosing, recovering or running an edition. */
        internal fun creatorHistory(c:Context,project:String?)=intent(c,"E09",project)
        internal fun knowledgeHistory(c:Context,project:String?)=creatorHistory(c,project).putExtra("result.knowledge",true)
        internal fun characterHistory(c:Context)=knowledgeHistory(c,null).putExtra("result.knowledgeProfile","K01")
        internal fun learning(c:Context,profile:String,project:String?) =
            intent(c,profile,project).putExtra("result.learning",true)
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        NexusPhoneUploadActions.attach(this)
        val profile=intent.getStringExtra(PROFILE)?.takeIf{it in NexusIntegratedExecutables.profiles}?:run{finish();return}
        val selectedProject=intent.getStringExtra("project")
        setContent{NexusSkin{
            var allProjects by rememberSaveable{mutableStateOf(selectedProject==null)}
            val project=if(allProjects)null else selectedProject
            var focus by rememberSaveable{mutableStateOf(intent.getStringExtra("result.key"))}
            val openedKnowledge=intent.getBooleanExtra("result.knowledge",false)
            var tab by rememberSaveable { mutableStateOf(when {
                openedKnowledge -> "Knowledge"
                intent.getBooleanExtra("result.learning",false) -> "Learning"
                else -> "Outputs"
            }) }
            val list=androidx.compose.foundation.lazy.rememberLazyListState()
            val viewingKnowledge=tab=="Knowledge"
            val knowledgeProfile=intent.getStringExtra("result.knowledgeProfile")?.takeIf{it=="K01"}
            var characterSearch by rememberSaveable{mutableStateOf("")}
            val filter=remember(project,profile,viewingKnowledge,knowledgeProfile,characterSearch){NexusResultIndex.Filter(
                project=project,profile=if(viewingKnowledge)knowledgeProfile else profile,
                mediaOnly=!viewingKnowledge,knowledgeOnly=viewingKnowledge,
                query=if(viewingKnowledge&&knowledgeProfile=="K01")characterSearch else "")}
            var anchor by rememberResultCursor(filter)
            val after=anchor
            val focused=focus.takeIf{viewingKnowledge==openedKnowledge}
            var page by remember(filter,after,focused,tab){mutableStateOf<NexusResultIndex.Page?>(null)}
            val next=page?.next
            val previous=page?.previous
            val incomplete=page?.incomplete==true
            var projects by remember{mutableStateOf(emptyMap<String,String>())}
            var retry by remember{mutableIntStateOf(0)}
            var loadError by remember(filter,after,focused,tab){mutableStateOf("")}
            var projectError by remember{mutableStateOf(false)}
            fun projectTitle(id:String?)=when(id){
                null->"No recorded project"
                ""->"Independent work"
                else->projects[id]?:"Retained project · "+id.take(10)
            }
            var reference by rememberSaveable(profile){mutableStateOf<String?>(null)}
            var comparison by rememberSaveable(profile){mutableStateOf<String?>(null)}
            val a=reference
            val b=comparison
            if(a!=null&&b!=null)NexusResultComparison(this@NexusExecutableResultsActivity,profile,a,b,::projectTitle){
                comparison=null
            }
            val scope=rememberCoroutineScope()
            val files=page?.items?.mapNotNull{it.media}
            var candidates by remember{mutableStateOf<List<NexusIntegratedExecutables.Revision>>(emptyList())}
            var candidateLoading by remember{mutableStateOf(true)}
            var visibleKnowledge by remember(filter,after,focused,tab){mutableStateOf<List<org.json.JSONObject>>(emptyList())}
            // The picker can outlive the composition. Persist only an exact
            // reference and identity digest, never large native receipt bytes.
            var pending by rememberSaveable{mutableStateOf<String?>(null)}
            var busy by remember{mutableStateOf(false)}
            var exportSignal by remember{mutableStateOf<android.os.CancellationSignal?>(null)}
            var selectionSignal by remember{mutableStateOf<android.os.CancellationSignal?>(null)}
            DisposableEffect(profile){onDispose{exportSignal?.cancel();selectionSignal?.cancel()}}
            var message by remember{mutableStateOf("")}
            val lifecycle=LocalLifecycleOwner.current.lifecycle
            var mediaOpen by remember{mutableStateOf<Job?>(null)}
            DisposableEffect(lifecycle){
                val observer=LifecycleEventObserver{_,event->
                    if(event==Lifecycle.Event.ON_PAUSE)mediaOpen?.cancel()
                }
                lifecycle.addObserver(observer)
                onDispose{mediaOpen?.cancel();lifecycle.removeObserver(observer)}
            }
            fun canOpenRetained()=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)&&
                !isFinishing&&!isDestroyed
            fun openRetained(file:NexusIntegratedResults.Saved){
                if(busy||pending!=null||mediaOpen!=null||!canOpenRetained())return
                message="";busy=true
                mediaOpen=scope.launch(start=CoroutineStart.UNDISPATCHED){
                    try{
                        val (uri,director)=runInterruptible(Dispatchers.IO){
                            val exact=NexusIntegratedResults.uri(applicationContext,file)
                            val current=NexusGeneratedCloudResult.metadata(applicationContext,exact)
                            require(current==file)
                            // Director opens native editable state, not an
                            // interchangeable remotely saved APNG poster.
                            val director=if(file.profile=="E04")
                                NexusDirectorResultOpen.resolve(applicationContext,file,
                                    NexusIntegratedResults.localFile(applicationContext,current))
                            else null
                            NexusGeneratedAudioPlayback.openUri(applicationContext,current) to director
                        }
                        if(!canOpenRetained())return@launch
                        if(director!=null){
                            startActivity(director.intent(this@NexusExecutableResultsActivity))
                            return@launch
                        }
                        val title=file.name+"."+file.file.substringAfterLast('.')
                        val mime=if(file.mime=="application/json")"text/plain" else file.mime
                        val resolved=NexusFileOpen.resolveMime(mime,title)
                        val playback=NexusFileOpen.PlaybackItem(uri,resolved,title,uri.toString())
                        if((resolved.startsWith("audio/")||resolved.startsWith("video/"))&&!NexusQueueParcel.inline(playback)){
                            val request=checkNotNull(coroutineContext[Job])
                            val opened=awaitPlaybackDispatch{finished->
                                NexusFileOpen.openPlaybackQueue(this@NexusExecutableResultsActivity,listOf(playback),
                                    0,-1L,null,{request.isActive&&canOpenRetained()},finished)
                            }
                            check(opened)
                        }else if(file.profile=="E07"&&file.mime=="text/plain"){
                            startActivity(Intent(this@NexusExecutableResultsActivity,NexusReaderActivity::class.java)
                                .setDataAndType(uri,mime).putExtra("title",title)
                                .putExtra("reader_selected_identity",file.writingReaderBinding().identity()))
                        }else NexusFileOpen.open(this@NexusExecutableResultsActivity,uri,mime,title)
                    }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                    catch(_:Exception){if(canOpenRetained())message="The selected original is unavailable. Refresh Results."}
                    finally{mediaOpen=null;busy=false}
                }
            }
            LaunchedEffect(filter,retry,after,focused,tab){
                loadError=""
                if(tab=="Learning"){
                    candidateLoading=true
                    try{
                        candidates=withContext(Dispatchers.IO){NexusIntegratedExecutables.candidates(applicationContext,profile)}
                    }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                    catch(_:Exception){loadError="Some learning history could not be opened."}
                    catch(_:LinkageError){loadError="Native review is unavailable. Saved media remains separate."}
                    finally{candidateLoading=false}
                    return@LaunchedEffect
                }
                page=null;visibleKnowledge=emptyList()
                try{
                    val (loaded,rows)=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                        val found=if(focused!=null){
                            val id=requireNotNull(intent.getStringExtra("result.id"))
                            val asset=requireNotNull(intent.getStringExtra("result.asset"))
                            val ref=if(viewingKnowledge)NexusResultIndex.knowledge(
                                NexusKnowledgeFiles.resolve(applicationContext,id,asset))
                            else{
                                val uri=android.net.Uri.Builder().scheme("content")
                                    .authority(packageName+".generated-content")
                                    .appendPath(profile).appendPath(id).appendPath(asset).build()
                                NexusResultIndex.media(NexusGeneratedCloudResult.metadata(applicationContext,uri))
                            }
                            require(ref.key==focused&&ref.sha==intent.getStringExtra("result.sha")&&
                                ref.revision==intent.getStringExtra("result.revision")&&ref.project==selectedProject)
                            NexusResultIndex.Page(listOf(NexusResultIndex.resolve(applicationContext,ref,readOnlyResults=true)),null,false)
                        }else NexusResultIndex.page(applicationContext,filter,after,if(viewingKnowledge)8 else 16,readOnlyResults=true)
                        var partial=found.incomplete
                        val knowledge=if(viewingKnowledge)found.items.mapNotNull{item->
                            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                            try{NexusKnowledgeFiles.reviewRow(applicationContext,item.ref)}
                            catch(cancel:java.io.InterruptedIOException){throw cancel}
                            catch(_:Exception){partial=true;null}
                        }else emptyList()
                        found.copy(incomplete=partial) to knowledge
                    }
                    page=loaded;visibleKnowledge=rows
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){loadError=if(focused==null)"Result references unavailable. Refresh to recheck."
                    else "The selected revision is unavailable. No other result was opened."}
            }
            LaunchedEffect(profile,retry){
                projectError=false
                try{
                    projects=withContext(Dispatchers.IO){
                        com.asterion.art.creation.DurableWorkspace(java.io.File(filesDir,"art-reconstruction-v1"))
                            .projects().associate{it.id to it.name}
                    }
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){projectError=true}
            }
            val destination=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
                val selection=pending;pending=null
                val uri=result.data?.data
                if(result.resultCode==RESULT_OK&&selection!=null&&uri!=null){
                    val signal=android.os.CancellationSignal()
                    exportSignal=signal
                    busy=true
                    message="Checking export…"
                    scope.launch{
                        try{withContext(Dispatchers.IO){
                            val required=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            require(NexusNativeOutputGrant.admitted(result.data?.flags?:0,required,
                                NexusNativeOutputGrant.identity(applicationContext,uri),emptyList())){
                                "Select a new readable and writable document"
                            }
                            fun progress(text:String){
                                scope.launch(Dispatchers.Main){
                                    if(exportSignal===signal&&!signal.isCanceled)message=text
                                }
                            }
                            val ref=org.json.JSONObject(selection)
                            if(ref.has("knowledge")){
                                val row=NexusKnowledgeFiles.resolve(applicationContext,ref.getString("knowledge"),ref.getString("sha"))
                                require(row.getString("revision")==ref.getString("revision"))
                                NexusKnowledgeFiles.export(applicationContext,row,uri,signal,::progress)
                            }else{
                                val expected=NexusResultReference.reopen(applicationContext,profile,selection)
                                val (media,source)=NexusIntegratedResults.resolve(applicationContext,android.net.Uri.parse(ref.getString("uri")))
                                require(media==expected) {
                                    "The selected result changed. Reopen it before exporting."
                                }
                                NexusNativeOutputGrant.export(applicationContext,source,media.bytes,media.sha,uri,signal,::progress)
                            }
                        };message="Exported and read back"}
                        catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                        catch(problem:Exception){
                            message=if(signal.isCanceled)"Stopped. The original is safe. The destination may be incomplete."
                                else "Export could not be verified: "+problem.message
                        }
                        finally{exportSignal=null;busy=false}
                    }
                }
            }
            fun requestExport(reference:org.json.JSONObject,mime:String,title:String){
                if(busy||pending!=null)return
                pending=reference.toString()
                try{
                    destination.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(mime).putExtra(Intent.EXTRA_TITLE,title)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
                }catch(_:Exception){pending=null;message="No document picker is available."}
            }
            Column(Modifier.fillMaxSize().safeDrawingPadding()){
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                    verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    TextButton(onClick={finish()}){Text("‹  Back")}
                    Text(NexusInitialBaselines.profiles.getValue(profile),style=MaterialTheme.typography.titleMedium,
                        maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                    TextButton(enabled=!busy&&pending==null,onClick={anchor=null;retry++;scope.launch{list.scrollToItem(0)}}){Text("Refresh")}
                }
                if(message.isNotEmpty())Text(message,Modifier.padding(horizontal=16.dp),style=MaterialTheme.typography.bodyMedium)
                if(loadError.isNotEmpty())Text(loadError,Modifier.padding(horizontal=16.dp),color=NexusVisual.error)
                if(busy||loadError.isEmpty()&&(if(tab=="Learning")candidateLoading else page==null))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                mediaOpen?.let{request->TextButton(onClick={
                    request.cancel()
                    message="Opening stopped. The saved result is unchanged."
                }){Text("Stop opening")}}
                selectionSignal?.let{signal->TextButton(onClick={signal.cancel()}){Text("Stop revision check")}}
                exportSignal?.let{signal->TextButton(onClick={signal.cancel()}){Text("Stop export")}}
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),
                    horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    val choices=if(profile=="E09")listOf("Outputs","Knowledge","Learning") else listOf("Outputs","Learning")
                    for(label in choices)FilterChip(selected=label==tab,enabled=!busy&&pending==null,
                        onClick={tab=label;scope.launch{list.scrollToItem(0)}},label={Text(label)})
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=list,contentPadding=PaddingValues(16.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)){
                    item(key="scope"){
                        if(projectError)Text("Project names unavailable. Refresh to recheck.",color=NexusVisual.error)
                        if(tab=="Learning")Text("Revisions of the permanent intelligence, shared across projects.",
                            style=MaterialTheme.typography.bodySmall)
                        else{
                            Text(if(project==null)"All retained projects" else projectTitle(project),style=MaterialTheme.typography.titleLarge)
                            if(viewingKnowledge&&knowledgeProfile=="K01"&&focus==null){
                                OutlinedTextField(value=characterSearch,onValueChange={characterSearch=it},
                                    modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Character name, alias, series or ID")})
                            }
                            if(focus!=null)TextButton(enabled=!busy&&pending==null,onClick={focus=null;anchor=null}){
                                Text("Browse other results")
                            }
                            if(selectedProject!=null&&focus==null)TextButton(enabled=!busy&&pending==null,onClick={allProjects=!allProjects}){
                                Text(if(allProjects)"Return to "+projectTitle(selectedProject) else "Show all projects and earlier work")
                            }
                            if(tab=="Outputs"&&a!=null){
                                Text("A selected · choose another output to compare",style=MaterialTheme.typography.labelLarge,
                                    color=NexusVisual.accent)
                                TextButton(onClick={reference=null;comparison=null}){Text("Clear reference")}
                            }
                            if(incomplete)Text("Some retained references could not be verified.",color=NexusVisual.error)
                            if(previous!=null)TextButton(onClick={anchor=previous;scope.launch{list.scrollToItem(0)}}){
                                Text("Newer results")
                            }
                            if(files!=null&&!incomplete&&loadError.isBlank()&&tab=="Outputs"&&files.isEmpty())
                                Text("No retained outputs here yet.")
                            if(page!=null&&!incomplete&&loadError.isBlank()&&tab=="Knowledge"&&visibleKnowledge.isEmpty())
                                Text(if(focus!=null)"The selected Knowledge revision is unavailable."
                                    else if(knowledgeProfile=="K01"&&characterSearch.isNotBlank())"No matching Character revisions."
                                    else "No Knowledge revisions here yet.")
                        }
                    }
                    if(tab=="Learning"&&!candidateLoading&&loadError.isBlank()&&candidates.isEmpty())item{NexusEditionHistory(profile,candidates.size)}
                    if(tab=="Learning"&&!candidateLoading&&loadError.isBlank())
                    items(candidates,key={it.binding.sha}){candidate->
                        HorizontalDivider()
                        Text("Learned candidate",style=MaterialTheme.typography.titleMedium)
                        NexusTrialDecision(candidate){
                            candidates=withContext(Dispatchers.IO){NexusIntegratedExecutables.candidates(applicationContext,profile)}
                        }
                        Text("The operational revision remains selected. Trial outputs do not establish improvement.",style=MaterialTheme.typography.bodySmall)
                        TextButton(enabled=!busy,onClick={
                            startActivity(Intent(this@NexusExecutableResultsActivity,NexusNativeAsterionActivity::class.java)
                                .setData(NexusPrivateReviewSource.uri(this@NexusExecutableResultsActivity,candidate.binding))
                                .putExtra("title","Trial "+NexusInitialBaselines.profiles.getValue(profile)))
                        }){Text("Try learned candidate")}
                    }
                    if(tab=="Knowledge")items(visibleKnowledge,key={it.getString("namespace")+it.getString("sha256")}){row->
                        HorizontalDivider()
                        Text(NexusInitialBaselines.profiles.getValue(row.getString("profile"))+" Knowledge",
                            style=MaterialTheme.typography.titleMedium)
                        Text(NexusVisualKnowledge.label(row))
                        if(row.getString("profile")=="K01"){
                            NexusCharacterReceipt.seriesLabel(row)?.let{Text("Series $it",style=MaterialTheme.typography.bodySmall)}
                            NexusCharacterReceipt.identity(row)?.let{Text("Identity $it",style=MaterialTheme.typography.bodySmall)}
                            NexusCharacterReceipt.aliasPreview(row)?.let{Text(it,maxLines=2,style=MaterialTheme.typography.bodySmall)}
                            Text(NexusCharacterReceipt.status(row).description)
                            NexusCharacterReceipt.missingCount(row)?.takeIf{it>0}?.let{Text("$it outstanding evidence obligations",style=MaterialTheme.typography.bodySmall)}
                            TextButton(enabled=!busy&&pending==null,onClick={
                                startActivity(NexusCharacterFactsActivity.intent(this@NexusExecutableResultsActivity,row))
                            }){Text("Inspect identity facts")}
                        }
                        if(row.getString("profile")=="K05"){
                            Text(NexusArtistKnowledgeStatus.label(row),style=MaterialTheme.typography.bodySmall)
                        }
                        Text(projectTitle(row.opt("project") as? String),style=MaterialTheme.typography.bodySmall)
                        val digest=row.getString("sha256")
                        KnowledgeRevisionLinks(row,enabled=!busy&&pending==null)
                        val machine=row.getString("profile")=="K07"
                        NexusKnowledgeRatingButton(applicationContext,
                            if(row.optBoolean("workingK07"))NexusFirstFiles.binding(row) else NexusKnowledgeFiles.binding(row),!busy&&pending==null)
                        TextButton(enabled=!busy&&pending==null,onClick={
                            startActivity(NexusKnowledgeQuestionsActivity.intent(this@NexusExecutableResultsActivity,
                                if(row.optBoolean("workingK07"))NexusFirstFiles.binding(row) else NexusKnowledgeFiles.binding(row)))
                        }){Text("Ask Knowledge")}
                        if(machine){
                            Text("Machine-only reference. Selecting it here never transfers or restores writer authority.",
                                style=MaterialTheme.typography.bodySmall)
                            TextButton(enabled=!busy&&pending==null,onClick={
                                startActivity(Intent(this@NexusExecutableResultsActivity,NexusNativeMigrationActivity::class.java))
                            }){Text("Review K07 authority")}
                        }
                        if(row.optBoolean("workingK07"))return@items
                        if(!machine&&row.optBoolean("selected")&&!row.optBoolean("selectionUnavailable")){
                            OutlinedButton(enabled=!busy&&pending==null,onClick={
                                startActivity(NexusKnowledgeEvolutionActivity.intent(this@NexusExecutableResultsActivity,row))
                            }){Text("Develop Knowledge")}
                        }
                        if (!machine && row.optBoolean("visual") && row.has("manifestChunk")) {
                            OutlinedButton(enabled = !busy && pending == null, onClick = {
                                try {
                                    startActivity(NexusKnowledgeCreationActivity.review(this@NexusExecutableResultsActivity, row))
                                } catch (_: Exception) {
                                    message = "Could not open this comparison. Refresh to check the retained revision."
                                }
                            }) { Text("Review signed comparison") }
                        }
                        if (row.optBoolean("selectionUnavailable")) {
                            Text("The current selection could not be verified. You can inspect this exact revision, but cannot switch to it.",
                                color = MaterialTheme.colorScheme.error)
                            TextButton(enabled = !busy && pending == null, onClick = { retry++ }) { Text("Recheck selection") }
                        } else if(row.getBoolean("selected"))Text(if(machine)"Selected reference · not an authority grant"
                            else "Selected · quality pending review")
                        else{
                            val successor=row.optString("previousSha").isNotEmpty()&&row.optString("previousSha")==row.getString("activeSha")
                            Text(if(successor)"Successor awaiting selection" else "Retained revision")
                            Text("Switching preserves other revisions and their exact dependencies.")
                            OutlinedButton(enabled=!busy,onClick={
                                busy=true
                                val signal=android.os.CancellationSignal()
                                selectionSignal=signal
                                scope.launch{
                                    try{
                                        withContext(Dispatchers.IO){
                                            NexusKnowledgeFiles.select(applicationContext,row,row.getString("activeSha"),signal)
                                        }
                                        message="Selected revision "+row.getString("revision").take(12)
                                        retry++
                                    }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                                    catch(_:Exception){message=if(signal.isCanceled)"Revision check stopped. Refresh to confirm the selected edition."
                                        else "Could not select this revision. Refresh and inspect its dependencies."}
                                    catch(_:LinkageError){message="Native runtime unavailable"}
                                    finally{selectionSignal=null;busy=false}
                                }
                            }){Text(if(machine)"Select this reference" else if(successor)"Use successor" else "Restore this revision")}
                        }
                        if(!machine)TextButton(enabled=!busy&&pending==null,onClick={
                            busy=true
                            scope.launch{
                                try{
                                    val next=withContext(Dispatchers.IO){NexusKnowledgeFiles.opening(this@NexusExecutableResultsActivity,row)}
                                    startActivity(next.putExtra("project",row.opt("project") as? String))
                                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                                catch(_:Exception){message="The selected Knowledge revision could not be opened."}
                                finally{busy=false}
                            }
                        }){Text("Open and operate Knowledge")}
                        TextButton(enabled=!busy&&pending==null,onClick={
                            requestExport(org.json.JSONObject().put("knowledge",row.getString("namespace"))
                                .put("sha",digest).put("revision",row.getString("revision")),"application/octet-stream",
                                row.getString("profile")+"-"+row.getString("namespace")+".asterion")
                        }){Text(if(machine)"Export machine reference" else "Export native Knowledge")}
                    }
                    if(tab=="Outputs")items(files.orEmpty(),key={it.locator}){file->
                        HorizontalDivider()
                        Text(file.name,style=MaterialTheme.typography.titleMedium)
                        Text(projectTitle(file.project)+" · "+android.text.format.DateUtils.formatDateTime(
                            this@NexusExecutableResultsActivity,file.created,android.text.format.DateUtils.FORMAT_SHOW_DATE or
                                android.text.format.DateUtils.FORMAT_SHOW_TIME),style=MaterialTheme.typography.bodySmall)
                        Text(file.mime+" · "+NexusDownloadMeter.size(file.bytes)+" · "+file.revision.take(12),style=MaterialTheme.typography.bodySmall)
                        val opensCreator=NexusCreatorRetained.openReview(intent.getBooleanExtra(NexusCreatorRetained.OPEN_REVIEW,false),
                            focused,file.locator,file.profile,file.mime)
                        // The explicit action already opens the full verified record.
                        if(!opensCreator)NexusResultPreview(file)
                        val token=remember(file){NexusResultReference.save(applicationContext,file)}
                        TextButton(enabled=!busy&&pending==null,onClick={
                            when(a){
                                token->reference=null
                                null->reference=token
                                else->comparison=token
                            }
                        }){Text(when(a){token->"Reference A · clear";null->"Use as comparison A";else->"Compare with A"})}
                        if(profile in setOf("E05","E06")&&file.mime=="audio/wav")NexusSoundResultReview(file)
                        if(profile=="E06"&&file.mime=="audio/wav"&&file.name.startsWith("Voice · "))NexusVoiceReview(applicationContext,file)
                        if(profile=="E07"&&file.mime=="text/plain"){
                            WritingEvidence(applicationContext,file)
                            NexusWritingEditorialReview(file)
                        }
                        if(profile in setOf("E08","E09")&&file.mime=="application/json")NexusObservationReview(file,
                            openSimilarity=profile=="E08"&&focused=="m:"+file.locator&&intent.getBooleanExtra("result.openSimilarity",false),
                            openCreatorProposal=opensCreator)
                        Row{
                            TextButton(enabled=!busy&&pending==null,onClick={openRetained(file)}){Text(when(file.mime){
                                "audio/wav","audio/x-wav","audio/flac","audio/x-flac"->"Listen"
                                "text/plain"->"Read"
                                "model/gltf-binary"->"Inspect in 3D"
                                else->"Open"
                            })}
                            TextButton(enabled=!busy&&pending==null,onClick={
                                requestExport(org.json.JSONObject(token),
                                    file.mime,file.name+"."+file.file.substringAfterLast('.'))
                            }){Text("Export")}
                        }
                        if(profile=="E05"&&NexusSoundLibrary.audioMime(file.mime)!=null) TextButton(enabled=!busy&&pending==null,onClick={
                            busy=true
                            val signal=android.os.CancellationSignal();exportSignal=signal
                            scope.launch{
                                try{
                                    val delivery=withContext(Dispatchers.IO){
                                        NexusSoundLibrary.publish(applicationContext,file,signal)
                                    }
                                    message=if(delivery.cloudQueued)"Saved in Library; TeraBox publication queued."
                                        else "Saved in Library on this device."
                                }catch(cancel:kotlinx.coroutines.CancellationException){signal.cancel();throw cancel}
                                catch(e:Exception){message=if(signal.isCanceled)"Stopped. The exact result is retained."
                                    else e.message?:"Library save unavailable. The exact result is retained."}
                                finally{if(exportSignal===signal)exportSignal=null;busy=false}
                            }
                        }){Text("Save in Library")}
                        val uploadName=NexusGeneratedPublication.name(file)
                        if(uploadName!=null)TextButton(enabled=!busy&&pending==null,onClick={
                            busy=true
                            scope.launch{
                                try{
                                    val uri=NexusIntegratedResults.uri(applicationContext,file)
                                    withContext(Dispatchers.IO){
                                        require(NexusIntegratedResults.resolve(applicationContext,uri).first==file)
                                    }
                                    NexusPhoneUploadActions.offerVerified(this@NexusExecutableResultsActivity,uri,
                                        uploadName,file.mime,file.bytes,file.sha)
                                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                                catch(_:Exception){message="The selected output changed or is no longer available. Refresh Results."}
                                finally{busy=false}
                            }
                        }){Text("Upload this output to TeraBox")}
                    }
                    val further=next
                    if(tab!="Learning"&&further!=null)item(key="more-results"){
                        TextButton(onClick={anchor=further;scope.launch{list.scrollToItem(0)}}){Text("Earlier results")}
                    }
                }
            }
        }}
    }
}

@Composable
private fun WritingEvidence(c:Context,f:NexusIntegratedResults.Saved){
    var show by remember(f){mutableStateOf(false)}
    var detail by remember(f){mutableStateOf("")}
    TextButton(onClick={show=!show}){Text(if(show)"Hide writing evidence" else "Review memory and claims")}
    if(!show)return
    val signal=remember(f){android.os.CancellationSignal()}
    DisposableEffect(f){onDispose{signal.cancel()}}
    LaunchedEffect(f){
        try{
            detail=withContext(Dispatchers.IO){
                val store=NexusIntegratedResults
                val (actual,file)=store.resolve(c,store.uri(c,f))
                require(actual==f)
                store.verify(file,f,signal)
                val receipt=java.io.File(file.parentFile,"receipt.json")
                require(receipt.canonicalFile==receipt&&receipt.length() in 1..8L*1024*1024)
                val data=org.json.JSONObject(receipt.readText()).getJSONObject("nativeResult")
                val semantic=data.optJSONObject("semanticProduction")
                    ?:return@withContext "This output has no retained semantic comparison."
                val values=data.getJSONArray("values")
                val matched=(0 until values.length()).mapNotNull{values.getJSONObject(it).optJSONObject("semanticReadback")}
                    .filter{it.optString("literalSha256")==f.sha}
                require(matched.isNotEmpty()){"No semantic reading matches the retained text bytes"}
                val reasoning=semantic.getJSONObject("sourceReasoning")
                val conclusions=reasoning.getJSONArray("conclusions")
                val retrieval=semantic.optJSONObject("retrieval")
                buildString{
                    appendLine("Memory "+reasoning.getJSONObject("memory").getString("revision").take(12)+
                        " · ${reasoning.getJSONArray("sourcePins").length()} sources · ${reasoning.getJSONArray("contradictions").length()} source conflicts")
                    semantic.optJSONObject("revisionAttempt")?.let{attempt->
                        val edits=attempt.getJSONObject("requirements").getJSONArray("edits")
                        appendLine("Checked revision of "+attempt.getString("parentLiteral").take(12)+
                            " · "+edits.length()+" corrections · "+attempt.getInt("accepted")+" retained alternatives")
                        appendLine("The same writer checked claim order, speakers and preserved passages against the full selected memory.")
                    }
                    if(retrieval==null)appendLine("Entire memory supplied to the encoder.")
                    else{
                        appendLine("Focused context · ${retrieval.getInt("included")} of ${retrieval.getInt("available")} conclusions. Omitted groups remain available for checking.")
                        if(retrieval.has("tokenCount")){
                            appendLine("Encoder · ${retrieval.getLong("tokenCount")} of ${retrieval.getLong("capacity")} tokens with the selected edition’s tokenizer.")
                            if(retrieval.optBoolean("probeLimitReached"))appendLine("Retrieval stopped after eight extra checks for complete groups that might fit after tokenization.")
                        }
                        val indices=retrieval.getJSONArray("indices")
                        for(i in 0 until minOf(12,indices.length())){
                            val row=conclusions.getJSONObject(indices.getInt(i))
                            val atom=row.getJSONObject("atom")
                            val tier=when(row.getInt("evidenceTier")){0->"observed or authoritative";1->"attributed";else->"hypothesis"}
                            appendLine(tier+" · "+(if(atom.getBoolean("negative"))"denies " else "")+atom.getString("predicate").take(100)+" · "+atom.getString("scope").take(16))
                        }
                        if(indices.length()>12)appendLine("${indices.length()-12} more included.")
                    }
                    if(!reasoning.getBoolean("complete"))appendLine("Reasoning stopped before closure.")
                    for(obs in matched){
                        val readings=obs.getJSONArray("readings")
                        appendLine("Readings ${readings.length()} · full consistency check complete ${obs.getBoolean("sourceConsistencyComplete")}")
                        if(!obs.getBoolean("observerExecuted"))appendLine("Literal exceeded the parser window.")
                        for(i in 0 until readings.length()){
                            val check=readings.getJSONObject(i).getJSONObject("check")
                            if(check.has("error"))appendLine("Reading ${i+1} incomplete")
                            else appendLine("${check.getJSONArray("claims").length()} claims · ${check.getInt("unresolvedFragments")} unresolved fragments · ${check.getInt("contradictedClaims")} contradictions")
                        }
                    }
                    append("The same Writing edition parsed its output. Independent accuracy is unverified.")
                }
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){detail=e.message?:"Could not inspect writing evidence"}
    }
    Text(detail)
}
