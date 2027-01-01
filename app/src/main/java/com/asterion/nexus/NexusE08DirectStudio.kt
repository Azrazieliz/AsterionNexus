package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.CoreE08ReviewPriority
import com.ailm.android.runtime.StandaloneRuntime
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** Ordinary E08 consumes a real image, not a signed Character task. It runs
 * the same retained native task and current K07/K01 roster as Core. Direct
 * analysis is read-only and never automatically files or deletes originals. */
internal object NexusE08DirectEvidence {
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"e08-direct-results").also{
        require(it.canonicalFile==it.absoluteFile&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    fun save(c:Context,name:String,result:CoreOwnerArtworkAnalysis.Result):JSONObject{
        val raw=checkNotNull(result.nativeRecognition)
        val evidence=JSONObject(raw)
        require(p.digest(evidence)==result.receiptSha&&evidence.getJSONObject("original").getString("sha256")==result.sourceSha)
        val record=JSONObject().put("schema","nexus.e08-direct-receipt/1").put("name",name)
            .put("receipt",result.receiptSha).put("edition",result.edition).put("source",result.sourceSha)
            .put("savedAt",System.currentTimeMillis()).put("evidence",evidence)
        val file=AtomicFile(File(root(c),result.receiptSha+".json"))
        val out=file.startWrite()
        try{out.write(p.utf8(record.toString()));file.finishWrite(out)}catch(t:Throwable){file.failWrite(out);throw t}
        return record
    }
    fun history(c:Context,after:NexusE08ReceiptHistory.Cursor?=null):NexusE08ReceiptHistory.Page<JSONObject>{
        val dir=root(c)
        return java.nio.file.Files.newDirectoryStream(dir.toPath(),"*.json").use{paths->
            val files=paths.asSequence().map{it.toFile()}.filter{
                it.name.matches(Regex("[a-f0-9]{64}\\.json"))&&it.canonicalFile==it.absoluteFile
            }.map{NexusE08ReceiptHistory.Cursor(it.lastModified(),it.name)}
            NexusE08ReceiptHistory.page(files,after,40){entry->
                val file=File(dir,entry.name)
                runCatching{
                    require(file.canonicalFile==file.absoluteFile&&file.lastModified()==entry.modified)
                    JSONObject(file.readText()).also{r->
                        require(r.getString("schema")=="nexus.e08-direct-receipt/1"&&r.getString("receipt")+".json"==file.name&&
                            p.digest(r.getJSONObject("evidence"))==r.getString("receipt"))
                    }
                }.getOrNull()
            }
        }
    }
    fun analyze(c:Context,uri:Uri,name:String,signal:CancellationSignal):JSONObject{
        val engine=NexusCoreRecognitionNative(c)
        if(!engine.hasAcquiredContinuation(signal)){
            val evidence=NexusE08RawApertures.analyze(c,uri,signal)
            val receipt=p.digest(evidence)
            val row=JSONObject().put("schema","nexus.e08-direct-receipt/1").put("name",name).put("receipt",receipt)
                .put("edition",evidence.getJSONObject("rawReview").getString("edition")).put("source",evidence.getJSONObject("original").getString("sha256"))
                .put("savedAt",System.currentTimeMillis()).put("evidence",evidence)
            val f=AtomicFile(File(root(c),receipt+".json"));val out=f.startWrite()
            try{out.write(p.utf8(row.toString()));f.finishWrite(out)}catch(t:Throwable){f.failWrite(out);throw t}
            return row
        }
        val selected=engine.selection() as? CoreOwnerArtworkAnalysis.Selection.Selected
            ?:error("No acquired Identification edition is available. Train or install the current E08.")
        fun current(){signal.throwIfCanceled();require(engine.selection()==selected){"Identification edition changed."}}
        val maximum=engine.verify(selected.ref,signal,::current)
        return NexusIdentificationEvidence.capture(c,uri,c.cacheDir.canonicalFile,maximum,signal){file,row->
            current()
            val snapshot=StandaloneRuntime.reviewedE08ConceptSnapshot(selected.ref)
            val result=engine.analyze(selected.ref,CoreOwnerArtworkAnalysis.Original(file,row.getString("sha256"),
                row.getLong("size"),row.getString("mime"),reviewedConceptSnapshot=snapshot),signal,::current)
            current();save(c,name,result)
        }
    }

    fun train(c:Context,signal:CancellationSignal):String{
        val engine=NexusCoreRecognitionNative(c)
        val selected=engine.selection() as? CoreOwnerArtworkAnalysis.Selection.Selected
            ?:return NexusE08RawApertures.train(c,signal)
        if(!engine.hasAcquiredContinuation(signal))return NexusE08RawApertures.train(c,signal)
        val examples=StandaloneRuntime.reviewedE08ConceptExamples(selected.ref)
            ?:return "Ordinary Library visual learning can continue without Review labels. Explicit Review corrections add separate named semantic evidence; none are retained for this edition yet."
        fun current(){signal.throwIfCanceled();require(engine.selection()==selected){"Identification edition changed."}}
        val model=engine.trainReviewed(selected.ref,examples,signal,::current)
        val rows=model.getJSONArray("concepts")
        val discriminative=(0 until rows.length()).count{!rows.getJSONObject(it).isNull("positive")&&!rows.getJSONObject(it).isNull("negative")}
        val teaching=org.json.JSONTokener(examples).nextValue()
        val count=if(teaching is JSONObject)teaching.getJSONArray("examples").length() else (teaching as JSONArray).length()
        return "Retained Library Review examples: "+count+". Learned concepts: "+rows.length()+
            ". With positive and negative evidence: "+discriminative+". Independent calibration is still separate."
    }

    fun lines(record:JSONObject):List<String> = buildList{
        val body=record.getJSONObject("evidence")
        CoreE08ReviewPriority.publicationHint(body)?.let{add(it)}
        CoreE08ReviewPriority.cosplayerHint(body)?.let{add(it)}
        if(body.optString("interpretation")=="review-only-raw-ordinary-motifs"){
            val result=body.getJSONObject("rawReview")
            val motifs=result.getJSONArray("ordinaryMotifs")
            add("First-use ordinary visual vocabulary · "+result.getInt("ordinaryRegionCount")+" actual learned feature apertures")
            for(i in 0 until motifs.length()){
                val row=motifs.getJSONObject(i);val b=row.getJSONArray("sourceBounds")
                add("Recurring visual pattern · "+row.getString("id").take(12)+" · "+b.getLong(0)+", "+b.getLong(1)+" · "+b.getLong(2)+" × "+b.getLong(3))
            }
            if(motifs.length()==0)add("No independently source-held recurring visual match yet.")
            val candidates=body.optJSONObject("ordinaryIdentityCandidates")?.optJSONArray("candidates")?:JSONArray()
            for(i in 0 until candidates.length()){
                val candidate=candidates.getJSONObject(i)
                val basis=if(candidate.optString("basis")=="owner-confirmed-single-identity-contrast")
                    "held owner identity contrasts" else "held weak publication associations"
                add("Whole-original candidate · "+candidate.getString("name")+" ("+candidate.getString("identity")+") · "+basis+" · compare, not identified")
            }
            add("These are recurring visual matches and source-level candidate associations on the acquired raw encoder. No calibrated identity, local semantic label, or filing decision.")
            return@buildList
        }
        if(body.optString("interpretation")=="review-only-raw-aperture"){
            val spatial=body.getJSONObject("rawReview").optJSONArray("tentativeSpatialReview")
            val local=if(spatial==null)emptyList() else (0 until spatial.length()).flatMap{i->
                val region=spatial.getJSONObject(i).getJSONArray("regions")
                (0 until region.length()).map(region::getJSONObject)
            }
            add(if(local.isNotEmpty())"Raw visual concepts and tentative regional contrasts for Review only."
                else "Whole selected image · raw visual concepts for Review only; no qualified local contrast.")
            local.forEach{region->
                val bounds=region.getJSONArray("sourceBounds")
                add("Possible regional term: "+region.getString("term")+" · original "+bounds.getLong(0)+", "+bounds.getLong(1)+
                    " · "+bounds.getLong(2)+" × "+bounds.getLong(3))
            }
            val rows=body.getJSONObject("rawReview").getJSONArray("evaluated")
            val terms=linkedSetOf<String>()
            for(i in 0 until rows.length()){
                val proposals=rows.getJSONObject(i).getJSONArray("proposals")
                for(j in 0 until proposals.length())terms.add(proposals.getJSONObject(j).getString("term"))
            }
            terms.forEach{add("Possible observed term: "+it)}
            if(terms.isEmpty())add("No applicable learned aperture suggestion.")
            add("No calibrated identity or filing decision; original retained.")
            return@buildList
        }
        add(when(body.optString("interpretation")){
            "grounded-interpretation"->"Subjects separated"
            "ambiguous-interpretation"->"Multiple plausible readings"
            else->"Unresolved visual evidence"
        })
        val accepted=body.optJSONArray("acceptedTags")?:JSONArray()
        val tagNames=(0 until accepted.length()).map{accepted.getJSONObject(it)}.associate{it.getString("term") to it.optString("name",it.getString("term"))}
        val names=body.optJSONArray("filingSubjects")
        if(body.optBoolean("originalCharacter"))add("Original Character · independently supported no known match")
        if(names!=null)for(i in 0 until names.length()){
            val row=names.getJSONObject(i);add(row.getString("name")+" · "+row.getString("series"))
        }
        fun tags(label:String,record:JSONObject?){
            val rows=record?.optJSONArray("rows")?:return
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val value=row.getJSONObject("observation")
                if(value.optString("status")=="accepted"){
                    val ids=value.getJSONArray("values")
                    add(label+" · "+row.getString("family")+": "+(0 until ids.length()).joinToString(", "){tagNames[ids.getString(it)]?:ids.getString(it)})
                }
            }
        }
        val subjects=body.optJSONArray("subjects")?:JSONArray()
        for(i in 0 until subjects.length()){
            val subject=subjects.getJSONObject(i);val label="Subject "+(i+1)
            CoreE08ReviewPriority.calibratedComparisonHint(body,i)?.let{add(label+" · "+it)}
            val members=subject.optJSONArray("members")?:continue
            if(subject.isNull("identity")){
                val hint=CoreE08ReviewPriority.consensus(members)
                val context=CoreE08ReviewPriority.contextHint(body,i)
                if(context!=null)add(label+" · review first (held scene context, not identified): "+context)
                else hint?.let{add(label+" · review first ("+it.explanation()+"): "+it.identity)}
                val candidates=(0 until members.length()).mapNotNull{j->members.getJSONObject(j)
                    .optJSONObject("rankSummary")?.optJSONObject("best")?.optString("identity")?.takeIf{it.isNotBlank()}}.distinct()
                    .filter{it!=(context?:hint?.identity)}
                if(candidates.isNotEmpty())add(label+" · possible: "+candidates.joinToString(", "))
                else if(hint==null&&context==null)add(label+" · unknown identity")
            }
            for(j in 0 until members.length())tags(label,members.getJSONObject(j).optJSONObject("characterization"))
        }
        tags("Illustration",body.optJSONObject("scene"))
        val learned=body.optJSONArray("learnedConceptProposals")?:JSONArray()
        for(i in 0 until learned.length()){
            val row=learned.getJSONObject(i)
            val contrast=row.optJSONObject("identityContrastEvidence")
            if(contrast!=null&&contrast.optBoolean("sourceDisjoint")&&contrast.opt("confidenceCalibrated")==false&&
                contrast.opt("exclusionAuthority")==false&&contrast.optDouble("margin",0.0)<0.0)continue
            val at=if(row.getString("scope")=="image")"Illustration" else "Subject "+(row.optInt("subjectIndex")+1)
            add(at+" · learned suggestion: "+row.getString("term"))
        }
        val ordinaryAttributes=body.optJSONObject("ordinaryAttributeCandidates")?.optJSONArray("candidates")?:JSONArray()
        for(i in 0 until ordinaryAttributes.length()){
            val row=ordinaryAttributes.getJSONObject(i)
            if(row.opt("candidateOnly")!=true||row.opt("semanticLabelEstablished")!=false||row.opt("heldUsedByFit")!=false)continue
            val subject=row.optString("scope")=="subject"
            val subjectIndex=row.optInt("subjectIndex",-1)
            if(subject&&(row.opt("identityDisjointHeld")!=true||subjectIndex<0||
                    CoreE08ReviewPriority.subjectRegionMap(body)[row.optInt("matchedRegion",-1)]!=subjectIndex))continue
            add((if(subject)"Subject "+(subjectIndex+1) else "Illustration")+" · held "+(if(subject)"cross-Character" else "source")+" visual contrast · "+
                row.getString("name")+" ("+row.getString("term")+") · Review only")
        }
        val ordinaryCandidates=body.optJSONObject("ordinaryIdentityCandidates")?.optJSONArray("candidates")?:JSONArray()
        for(i in 0 until ordinaryCandidates.length()){
            val row=ordinaryCandidates.getJSONObject(i)
            val basis=if(row.optString("basis")=="owner-confirmed-single-identity-contrast")"held owner identity contrasts" else "held weak publication associations"
            add("Whole-original candidate · "+row.getString("name")+" ("+row.getString("identity")+") · "+basis+" · compare, not identified")
        }
        val motifs=body.optJSONObject("ordinaryVisualMotifs")?.optJSONArray("observations")?:JSONArray()
        for(i in 0 until motifs.length()){
            val row=motifs.getJSONObject(i)
            val topics=row.optJSONArray("associatedPublicationTopics")?.let{a->(0 until a.length()).mapNotNull{j->
                a.optJSONObject(j)?.takeIf{it.opt("sourceLevelOnly")==true}?.optString("topic")?.takeIf(String::isNotBlank)}
            }.orEmpty()
            add("Recurring visual pattern · region "+(row.optInt("region")+1)+" · "+row.getString("id").take(12)+
                if(topics.isEmpty())" · unnamed"else " · source-topic associations (not local labels): "+topics.joinToString(", "))
            val contexts=row.optJSONArray("openObservationContexts")?:JSONArray()
            for(j in 0 until contexts.length()){
                val context=contexts.getJSONObject(j);val state=when(context.optString("state")){
                    "supported-no-known-match"->"completed comparisons found no known identity"
                    "supported-outside-perceptual-domain"->"outside the calibrated perceptual domain"
                    "retained-uncertain"->"identity remains uncertain"
                    "visible-applicable-deferred-review"->"visible "+context.optString("family")+" observation remains unresolved"
                    else->continue
                }
                add("Recurring observation context · "+state+" · held source contrast, not a local label")
            }
        }
        if(names==null)add("No verified automatic filing decision. Original retained.")
    }
}

@Composable
internal fun NexusE08DirectStudio(host:Activity,project:String,onSigned:()->Unit){
    val scope=rememberCoroutineScope()
    var selected by remember{mutableStateOf<Uri?>(null)}
    var name by remember{mutableStateOf("Selected image")}
    var signal by remember{mutableStateOf<CancellationSignal?>(null)}
    var message by remember{mutableStateOf("")}
    var history by remember{mutableStateOf(NexusE08ReceiptHistory.Page<JSONObject>(emptyList(),null))}
    var older by remember{mutableStateOf(false)}
    var historyBusy by remember{mutableStateOf(false)}
    fun loadHistory(after:NexusE08ReceiptHistory.Cursor?){
        historyBusy=true
        scope.launch{
            try{
                history=withContext(Dispatchers.IO){NexusE08DirectEvidence.history(host.applicationContext,after)}
                older=after!=null
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.message?:"Saved analyses could not be opened."}
            finally{historyBusy=false}
        }
    }
    var opened by remember{mutableStateOf<JSONObject?>(null)}
    var library by remember{mutableStateOf(false)}
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){
        if(it!=null){selected=it;name="Selected image";message="";opened=null}
    }
    LaunchedEffect(Unit){loadHistory(null)}
    DisposableEffect(Unit){onDispose{signal?.cancel()}}
    BackHandler(enabled=signal!=null){signal?.cancel()}
    if(library)NexusVisualLessonLibraryPicker({library=false}){uri,label->
        selected=uri;name=label;opened=null;message="";library=false
    }
    Surface{Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        TextButton(onClick={host.finish()}){Text("‹ Back")}
        Text("Identification",style=MaterialTheme.typography.headlineSmall)
        Text("Analyze an original with the current Character and Identification Taxonomy knowledge.")
        OutlinedButton(enabled=signal==null,onClick={library=true}){Text("Choose from Library")}
        TextButton(enabled=signal==null,onClick={launcher.launch(arrayOf("image/png","image/jpeg","image/webp"))}){Text("Choose device image")}
        selected?.let{Text(name)}
        Button(enabled=selected!=null&&signal==null&&!historyBusy,onClick={
            val uri=checkNotNull(selected);val label=name;val active=CancellationSignal();signal=active
            message="Analyzing the exact original…"
            scope.launch{
                try{
                    opened=withContext(Dispatchers.IO){NexusE08DirectEvidence.analyze(host.applicationContext,uri,label,active)}
                    history=withContext(Dispatchers.IO){NexusE08DirectEvidence.history(host.applicationContext)}
                    older=false
                    message="Analysis saved."
                }catch(e:CancellationException){active.cancel();throw e}
                catch(_:OperationCanceledException){message="Analysis stopped."}
                catch(e:Exception){message=e.message?.take(240)?:"Identification is unavailable."}
                finally{signal=null}
            }
        }){Text("Analyze")}
        if(signal!=null)TextButton(onClick={signal?.cancel()}){Text("Stop")}
        if(message.isNotBlank())Text(message)
        opened?.let{result->
            Text(result.getString("name"),style=MaterialTheme.typography.titleMedium)
            NexusE08DirectEvidence.lines(result).forEach{Text(it)}
        }
        if(history.rows.isNotEmpty()||history.next!=null||older||historyBusy){
            Text("Saved analyses",style=MaterialTheme.typography.titleMedium)
            history.rows.forEach{item->TextButton(enabled=signal==null,onClick={opened=item}){Text(item.getString("name"))}}
            if(historyBusy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(history.next!=null)TextButton(enabled=signal==null&&!historyBusy,onClick={loadHistory(checkNotNull(history.next))}){Text("Older analyses")}
            if(older)TextButton(enabled=signal==null&&!historyBusy,onClick={loadHistory(null)}){Text("Newest analyses")}
        }
        TextButton(enabled=signal==null,onClick=onSigned){Text("Open existing signed identification task")}
        TextButton(enabled=signal==null,onClick={host.startActivity(NexusExecutableResultsActivity.intent(host,"E08",project))}){Text("Other saved native evidence")}
    }}
}

@Composable
internal fun NexusE08TrainAction(host:Activity,project:String,onClose:()->Unit){
    var message by remember{mutableStateOf("Learning from verified Library Review corrections…")}
    val signal=remember{CancellationSignal()}
    var finished by remember{mutableStateOf(false)}
    var reference by remember{mutableStateOf<CoreOwnerArtworkAnalysis.Ref?>(null)}
    var visualScope by remember{mutableStateOf<String?>(null)}
    var libraryStudy by remember{mutableStateOf(false)}
    val close by rememberUpdatedState(onClose)
    DisposableEffect(Unit){onDispose{signal.cancel()}}
    LaunchedEffect(libraryStudy){
        try{
            if(!libraryStudy){
                message=withContext(Dispatchers.IO){NexusE08DirectEvidence.train(host.applicationContext,signal)}
                message+="\nNormal automation continues learning from verified recognition and Review corrections."
                if(withContext(Dispatchers.IO){!NexusCoreRecognitionNative(host.applicationContext).hasAcquiredContinuation(signal)}||NexusE08SemanticBootstrap.pending(host.applicationContext)){
                    val survey=withContext(Dispatchers.IO){NexusE08SemanticBootstrap.survey(host.applicationContext,signal)}
                    message+="\n"+survey.message()
                }
                return@LaunchedEffect
            }
            finished=false
            reference=withContext(Dispatchers.IO){if(NexusE08SemanticBootstrap.pending(host.applicationContext))null else NexusE08LibraryTraining.begin(host.applicationContext,signal)}
            val ref=reference
            if(ref==null){
                val key=withContext(Dispatchers.IO){
                    val scope=NexusE08VisualTraining.begin(host.applicationContext)
                    // Optional complete owner lessons are a distinct route;
                    // a failed or empty survey must not block ordinary raw
                    // learning and its publisher-positive local qualification.
                    try{
                        val survey=NexusE08SemanticBootstrap.survey(host.applicationContext,signal)
                        NexusE08SemanticBootstrap.approve(host.applicationContext,survey,signal)
                    }catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(_:Exception){signal.throwIfCanceled()}
                    scope
                }
                visualScope=key
                message=NexusE08VisualTraining.status(host.applicationContext,key).message
                while(NexusE08VisualTraining.status(host.applicationContext,key).running){
                    delay(1500)
                    message=NexusE08VisualTraining.status(host.applicationContext,key).message
                }
                val semantic=NexusE08SemanticBootstrap.status(host.applicationContext)
                val missing=withContext(Dispatchers.IO){
                    if(NexusIntegratedExecutables.acquisition(host.applicationContext,"E08")!=null)
                        "An existing private semantic checkpoint must complete its retained preparation/review; it will not be silently replaced."
                    else NexusE08SemanticBootstrap.survey(host.applicationContext,signal).message()
                }
                message+="\n"+(semantic?:missing)
                NexusE08RawApertures.status(host.applicationContext)?.let{message+="\n"+it}
                while(NexusE08SemanticBootstrap.running(host.applicationContext)){
                    delay(1500)
                    message=NexusE08SemanticBootstrap.status(host.applicationContext)?:message
                }
            }else{
                val initial=withContext(Dispatchers.IO){NexusE08DirectEvidence.train(host.applicationContext,signal)}
                message=initial+"\n"+NexusE08LibraryTraining.status(host.applicationContext,ref).message
                while(NexusE08LibraryTraining.status(host.applicationContext,ref).running){
                    delay(1500)
                    message=NexusE08LibraryTraining.status(host.applicationContext,ref).message
                }
            }
        }
        catch(e:CancellationException){signal.cancel();throw e}
        catch(_:OperationCanceledException){message="Training stopped."}
        catch(e:Exception){message=e.message?.take(240)?:"Learning is temporarily unavailable."}
        finally{finished=true}
    }
    AlertDialog(onDismissRequest=close,title={Text("Train Identification")},
        text={Text(message)},confirmButton={
            TextButton(onClick=close){Text(if(finished)"Close" else "Continue in background")}
        },dismissButton={if(!finished&&(reference!=null||visualScope!=null))TextButton(onClick={
            reference?.let{NexusE08LibraryTraining.stop(host.applicationContext,it)}
            visualScope?.let{NexusE08VisualTraining.stop(host.applicationContext,it)}
            NexusE08SemanticBootstrap.pause(host.applicationContext)
            close()
        }){Text("Pause")} else if(finished)TextButton(onClick={
            if(!libraryStudy)libraryStudy=true else{
                host.startActivity(NexusExecutableLearningActivity.training(host,"E08",project.takeIf{it.isNotBlank()},""))
                close()
            }
        }){Text(if(libraryStudy)"Add missing observations" else "Train from Library")}})
}
