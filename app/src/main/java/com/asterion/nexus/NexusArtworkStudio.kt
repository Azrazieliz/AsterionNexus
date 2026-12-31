package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating

import android.app.Activity
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID

/** Artwork is a real specialist workspace. It does not expose a JSON editor,
 * require a signed task carrier or ask the owner to author an internal prompt.
 * The signed executable and selected Knowledge still undergo the same native
 * admission/closure checks as the existing general visual canvas. */
@Composable
internal fun NexusArtworkStudio(activity:Activity,project:String?,hostIdle:Boolean,profile:String="E01"){
    require(profile in setOf("E01","E02"))
    val realistic=profile=="E02"
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    var rows by remember(project,profile){mutableStateOf<List<JSONObject>?>(null)}
    var selected by remember(project,profile){mutableStateOf<Map<String,JSONObject>>(emptyMap())}
    var variation by remember(project,profile){mutableStateOf<NexusArtworkJobs.Variation?>(null)}
    var versions by remember{mutableStateOf<List<NexusArtworkKnowledge.Version>>(emptyList())}
    var versionId by remember{mutableStateOf<String?>(null)}
    var scoreValues by remember{mutableStateOf<Map<String,String>>(emptyMap())}
    var view by rememberSaveable(project,profile){mutableStateOf("Create")}
    var picker by remember{mutableStateOf<String?>(null)}
    var query by remember{mutableStateOf("")}
    var refresh by remember{mutableIntStateOf(0)}
    var busy by remember{mutableStateOf<CancellationSignal?>(null)}
    var currentJob by rememberSaveable(project,profile){mutableStateOf<String?>(null)}
    var jobState by remember{mutableStateOf("")}
    var jobEpoch by remember{mutableIntStateOf(0)}
    var discovered by rememberSaveable(project,profile){mutableStateOf(false)}
    val running=jobState in setOf("queued","running")
    var status by remember{mutableStateOf("")}
    var output by remember{mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var privateReviewJob by rememberSaveable(project,profile){mutableStateOf<String?>(null)}
    var privateOutput by remember{mutableStateOf<NexusArtworkPrivateReview.Result?>(null)}
    var automatic by remember{mutableStateOf(NexusArtworkLearning.enabled(app,profile))}
    var options by rememberSaveable{mutableStateOf(false)}
    var direction by rememberSaveable(project,profile){mutableStateOf("")}
    var references by remember(project,profile){mutableStateOf<List<E04Original>>(emptyList())}
    var referenceLayout by rememberSaveable(project,profile){mutableStateOf(false)}
    var width by rememberSaveable{mutableStateOf("1536")}
    var height by rememberSaveable{mutableStateOf("2048")}
    var steps by rememberSaveable{mutableStateOf("")}
    var format by rememberSaveable{mutableStateOf("png")}
    // Same exact inputs/seed resume the interrupted native window journal.
    var seed by rememberSaveable{mutableStateOf(UUID.randomUUID().toString())}
    val idle=busy==null&&!running&&hostIdle
    val profileLabels=linkedMapOf("K01" to "Character", "K03" to "Theme", "K04" to if(realistic)"Art style (optional)" else "Art style")
    val access=remember(project,refresh){CancellationSignal()}
    DisposableEffect(access){onDispose{access.cancel();busy?.cancel()}}
    LaunchedEffect(access){
        rows=try{withContext(Dispatchers.IO){NexusKnowledgeFiles.entries(app,access).filter(NexusArtworkKnowledge::compatible).filter{it.optString("profile") in profileLabels.keys}
            .filter{it.optString("project").let{p->p.isEmpty()||p==project.orEmpty()}}
            .sortedBy{it.optString("title").lowercase(java.util.Locale.ROOT)}}} catch (cancel:CancellationException){throw cancel}catch(_:Exception){emptyList()}
    }
    val imagePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(!idle||uris.isEmpty())return@rememberLauncherForActivityResult
        val signal=CancellationSignal();busy=signal;status="Retaining selected original references"
        scope.launch{try{
            val actual=withContext(Dispatchers.IO){uris.map{E04Original.capture(app,it,signal)}}
            signal.throwIfCanceled();references=(references+actual).distinctBy{it.sha};status="Selected ${references.size} exact original references"
        }catch(cancel:CancellationException){signal.cancel();throw cancel}catch(e:Exception){status=e.message?:"Original unavailable"}finally{if(busy===signal)busy=null}}
    }
    val theme=selected["K03"]
    LaunchedEffect(theme?.optString("sha256")){
        versions=emptyList();versionId=null;scoreValues=emptyMap()
        if(theme!=null){
            val signal=CancellationSignal()
            try{
                versions=withContext(Dispatchers.IO){NexusArtworkKnowledge.versions(app,theme,signal)}
                val previous=variation?.takeIf{v->v.knowledge.any{it.optString("profile")=="K03"&&it.optString("sha256")==theme.optString("sha256")}}
                versionId=previous?.plan?.themeVersion?.takeIf{id->versions.any{it.id==id}}?:versions.firstOrNull{it.default}?.id
                if(previous!=null&&versionId==previous.plan.themeVersion)scoreValues=previous.plan.themeScores.mapValues{it.value.toString()}
            }catch(cancel:CancellationException){signal.cancel();throw cancel}catch(_:Exception){versions=emptyList()}
        }
    }
    LaunchedEffect(project,currentJob,jobEpoch){
        if(currentJob==null&&!discovered){discovered=true;currentJob=withContext(Dispatchers.IO){NexusArtworkJobs.latest(app,project,profile)?.getString("id")}}
        val id=currentJob?:return@LaunchedEffect
        while(true){
            val row=withContext(Dispatchers.IO){NexusArtworkJobs.read(app,id)}?:break
            jobState=row.getString("state");status=row.optString("message")
            privateReviewJob=row.getJSONObject("request").optString("privateReviewJob").takeIf{it.isNotBlank()}
            if(jobState=="complete"||jobState in setOf("paused","blocked")){
                if(privateReviewJob==null){
                    privateOutput=null;output=withContext(Dispatchers.IO){runCatching{NexusArtworkJobs.result(app,row)}.getOrNull()}
                }else{
                    output=null
                    try{privateOutput=withContext(Dispatchers.IO){NexusArtworkJobs.privateResult(app,row,access)}}
                    catch(cancel:CancellationException){throw cancel}catch(e:Exception){status=e.message?:"Private review result unavailable"}
                }
                break
            }
            delay(700)
        }
    }
    fun title(row:JSONObject)=row.optString("title").ifBlank{NexusInitialBaselines.profiles.getValue(row.getString("profile"))}
    fun run(){
        if(!idle)return
        val w=width.toIntOrNull()?:return;val h=height.toIntOrNull()?:return
        val n=1
        val count=steps.takeIf{it.isNotBlank()}?.toIntOrNull()
        if(steps.isNotBlank()&&count==null)return
        val exact=selected.values.toList()
        val chosenVersion=versionId
        val reviewTarget=privateReviewJob
        val selectedFormat=if(reviewTarget==null)NexusArtworkPlan.Format.fromWire(format)else NexusArtworkPlan.Format.PNG
        if(jobState=="complete"){if(variation==null)seed=UUID.randomUUID().toString();currentJob=null;jobState=""}
        val exactSeed=seed
        val authoredDirection=direction.takeIf{it.isNotBlank()}
        val authoredReferences=references;val useReferenceLayout=referenceLayout&&authoredReferences.isNotEmpty()
        val controlled=variation
        val chosenScores=scoreValues.filterValues{it.isNotBlank()}.mapValues{it.value.toDoubleOrNull()?:return}
        val signal=CancellationSignal();busy=signal;output=null;privateOutput=null;status=if(reviewTarget==null)"Preparing artwork" else "Preparing private Artwork review"
        scope.launch{
            try{
                val result=withContext(Dispatchers.IO){
                    val plan=NexusArtworkPlan(n,count,chosenVersion,chosenScores,renderingProtocol=if(authoredReferences.isNotEmpty())"coverage-native/2" else controlled?.plan?.renderingProtocol?:"coverage-native/2",outputFormat=selectedFormat,frameFit=controlled?.plan?.frameFit?:"aspect-native/1",subjectReconciliation=controlled?.plan?.subjectReconciliation?:true,observeLatentPreference=controlled?.plan?.observeLatentPreference?:true,globalContextFusion=controlled?.plan?.globalContextFusion?:true,overlapEvidence=controlled?.plan?.overlapEvidence?:true,textureCodecAlternative=controlled?.plan?.textureCodecAlternative?:true,sharedFoundationLattice=controlled?.plan?.sharedFoundationLattice?:true,analyticFoundation=controlled?.plan?.analyticFoundation?:!realistic,activeSpecialists=controlled?.plan?.activeSpecialists,foundationGlobalBand=controlled?.plan?.foundationGlobalBand?:true,latentDetailDecode=controlled?.plan?.latentDetailDecode?:true,independentDetailFlow=controlled?.plan?.independentDetailFlow?:true,sharedIndependentDetail=controlled?.plan?.sharedIndependentDetail?:true,parentSharedDetail=controlled?.plan?.parentSharedDetail?:true,hybridSubjectContext=controlled?.plan?.hybridSubjectContext?:true,localizerAreaProjection=controlled?.plan?.localizerAreaProjection?:true,sharedStructuralRefinement=controlled?.plan?.sharedStructuralRefinement?:true,completeDirection=controlled?.plan?.completeDirection?:true,regionalFineEvidence=controlled?.plan?.regionalFineEvidence?:true)
                    val review=reviewTarget?.let{NexusArtworkPrivateReview.open(app,it,signal)}
                    val pin=review?.pin?:controlled?.producer?:NexusOrdinaryVisualEdition.open(app,profile,signal)
                    exact.forEach{NexusKnowledgeFiles.requireStudySelection(app,it)}
                    NexusArtworkJobs.enqueue(app,pin,exact,w,h,exactSeed,project,plan,signal,controlled,review,authoredDirection=authoredDirection,originals=authoredReferences,referenceLayout=useReferenceLayout)
                }
                signal.throwIfCanceled()
                currentJob=result;jobEpoch++;jobState="queued";status="Artwork queued"
            }catch(cancel:CancellationException){signal.cancel();throw cancel} catch (stopped:android.os.OperationCanceledException){status="Paused. Run again to resume the same artwork."} catch (e:NexusOrdinaryVisualEdition.Unavailable){status=e.message.orEmpty()} catch (e:Exception){status=if(signal.isCanceled)"Paused. Run again to resume." else e.message?:"Artwork could not finish."} catch (failure:LinkageError){status="The native Artwork runtime is unavailable."} finally {if(busy===signal)busy=null}
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text(if(realistic)"Realistic artwork" else "Artwork",style=MaterialTheme.typography.headlineSmall)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            for(tab in listOf("Create","Laboratory","Intelligence","Evolution"))FilterChip(selected=view==tab,onClick={view=tab},label={Text(tab)})
        }
        if(view!="Create"){
            when(view){
                "Laboratory"->NexusArtworkLaboratory(activity,project,output,profile=profile){saved->
                    if(!idle)return@NexusArtworkLaboratory
                    val signal=CancellationSignal();busy=signal
                    scope.launch{
                        try{val original=withContext(Dispatchers.IO){NexusArtworkJobs.variation(app,saved,signal)}
                            privateReviewJob=null;privateOutput=null;variation=original;direction=original.direction.orEmpty();references=original.originals;referenceLayout=original.referenceLayout;seed=original.seed;width=original.width.toString();height=original.height.toString()
                            steps=original.plan.steps?.toString().orEmpty();format=original.plan.outputFormat.wire
                            selected=original.knowledge.associateBy{row->if(row.getString("profile")=="K01")row.getString("namespace") else row.getString("profile")}
                            versionId=original.plan.themeVersion;scoreValues=original.plan.themeScores.mapValues{it.value.toString()}
                            currentJob=null;jobState="";output=null;status="Change the desired Knowledge or Theme control. The original seed and producer are retained.";view="Create"
                        }catch(cancel:CancellationException){signal.cancel();throw cancel}catch(e:Exception){status=e.message?:"Original variation is unavailable";view="Create"}
                        finally{if(busy===signal)busy=null}
                    }
                }
                "Intelligence"->NexusArtworkIntelligence(activity,profile)
                "Evolution"->{
                    var trainingFolder by remember(profile){mutableStateOf(NexusArtworkTrainingFolder.title(app,profile))}
                    Text("Training source: $trainingFolder",style=MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        TextButton(onClick={NexusArtworkTrainingFolder.choose(activity,profile){trainingFolder=NexusArtworkTrainingFolder.title(app,profile);NexusArtworkLearning.kick(app,profile)}}){Text("Change folder")}
                        TextButton(onClick={NexusArtworkTrainingFolder.reset(app,profile);trainingFolder=NexusArtworkTrainingFolder.title(app,profile);NexusArtworkLearning.kick(app,profile)}){Text("Default")}
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text("Automatic Library training",style=MaterialTheme.typography.titleMedium)
                            val currentTraining by produceState(if(automatic)NexusArtworkLearning.status(app,profile) else "Off",automatic){
                                while(automatic){value=withContext(Dispatchers.IO){NexusArtworkLearning.status(app,profile)};delay(1500)}
                            }
                            Text(currentTraining,style=MaterialTheme.typography.bodySmall)
                            val population by produceState<String?>(null,currentTraining){value=withContext(Dispatchers.IO){NexusArtworkLearning.populationSummary(app,profile)}}
                            population?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
                        }
                        Switch(checked=automatic,onCheckedChange={on->scope.launch{
                            try{withContext(Dispatchers.IO){NexusArtworkLearning.set(app,on,profile=profile)};automatic=NexusArtworkLearning.enabled(app,profile)}
                            catch(e:Exception){status=e.message?:"Training unavailable";automatic=NexusArtworkLearning.enabled(app,profile)}
                        }})
                    }
                    val pendingCandidate by produceState<NexusArtworkLearning.PendingCandidate?>(null,automatic){
                        while(true){value=withContext(Dispatchers.IO){NexusArtworkLearning.pendingCandidate(app,profile)};delay(1500)}
                    }
                    pendingCandidate?.let{candidate->
                        Surface(Modifier.fillMaxWidth(),color=MaterialTheme.colorScheme.surfaceVariant,shape=MaterialTheme.shapes.medium){
                            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                Text("Learned Artwork candidate",style=MaterialTheme.typography.titleMedium)
                                Text("Private file ready for independent review · ${candidate.bytes/1048576} MiB",style=MaterialTheme.typography.bodySmall)
                                val detail by produceState<String?>(null,candidate.job){
                                    while(true){value=withContext(Dispatchers.IO){NexusArtworkPackedHeldoutTrial.status(app,candidate.job)?.optString("message")};delay(2000)}
                                }
                                detail?.takeIf{it.isNotBlank()}?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
                                Button(enabled=idle,onClick={
                                    val signal=CancellationSignal();busy=signal
                                    scope.launch{try{
                                        val reviewed=withContext(Dispatchers.IO){NexusArtworkLearning.reviewCandidate(app,candidate,signal,profile)}
                                        signal.throwIfCanceled();NexusPrivateAcquiredCandidate.inspect(activity,reviewed.first,reviewed.second)
                                    }catch(cancel:CancellationException){signal.cancel();throw cancel}
                                    catch(e:Exception){status=e.message?:"Artwork candidate review unavailable"}
                                    finally{if(busy===signal)busy=null}}
                                }){Text("Inspect learned Artwork file")}
                                TextButton(enabled=idle,onClick={
                                    privateReviewJob=candidate.job;privateOutput=null;output=null;variation=null
                                    currentJob=null;jobState="";seed=UUID.randomUUID().toString();status="Choose Knowledge for the private full-resolution review.";view="Create"
                                }){Text("Generate review artwork")}
                            }
                        }
                    }
                    Text("Artistic preference",style=MaterialTheme.typography.titleMedium)
                    val learned by produceState("Checking rated works",automatic){value=withContext(Dispatchers.IO){NexusArtworkPreference.summary(app)}}
                    Text(learned,style=MaterialTheme.typography.bodyMedium)
                    val collection by produceState<String?>(null,automatic){
                        while(true){value=withContext(Dispatchers.IO){NexusArtworkPreference.collectionStatus(app)};delay(1500)}
                    }
                    collection?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
                    Button(onClick={activity.startActivity(NexusExecutableLearningActivity.training(activity,profile,project))}){Text("Train")}
                }
            }
            if(running||view=="Evolution"&&status.isNotBlank())Text(status,style=MaterialTheme.typography.bodySmall)
            return@Column
        }
        if(privateReviewJob!=null){
            Surface(Modifier.fillMaxWidth(),color=MaterialTheme.colorScheme.surfaceVariant,shape=MaterialTheme.shapes.medium){
                Column(Modifier.padding(12.dp)){
                    Text("Private candidate review",style=MaterialTheme.typography.titleMedium)
                    Text("The same five-pass Artwork pipeline runs the actual learned file. PNGs stay private and are not added to the Library or accepted automatically.",style=MaterialTheme.typography.bodySmall)
                    TextButton(enabled=idle,onClick={privateReviewJob=null;privateOutput=null;currentJob=null;jobState="";seed=UUID.randomUUID().toString();status=""}){Text("Return to ordinary creation")}
                }
            }
        }
        if(variation!=null)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Controlled variation · same acquired model and seed",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
            TextButton(enabled=idle,onClick={variation=null;seed=UUID.randomUUID().toString();jobState="";currentJob=null;output=null}){Text("New artwork")}
        }
        OutlinedTextField(direction,{direction=it},Modifier.fillMaxWidth(),enabled=idle,label={Text("Direction (optional)")},minLines=2)
        OutlinedButton(enabled=idle,onClick={imagePicker.launch(arrayOf("image/*"))},modifier=Modifier.fillMaxWidth()){Text("Choose image references · ${references.size}")}
        if(references.isNotEmpty()){
            references.forEachIndexed{i,source->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text("${i+1} · ${source.width} × ${source.height} · ${source.sha.take(8)}")
                TextButton(enabled=idle,onClick={references=references.filterIndexed{j,_->j!=i};if(references.isEmpty())referenceLayout=false}){Text("Remove")}
            }}
            Row(verticalAlignment=Alignment.CenterVertically){Checkbox(referenceLayout,{referenceLayout=it},enabled=idle);Text("Use first reference for composition")}
            Text("All selected images inform material and appearance through the acquired image encoder.",style=MaterialTheme.typography.bodySmall)
        }
        Text("Select Knowledge to direct the illustration.",style=MaterialTheme.typography.bodyMedium)
        for((role,label) in profileLabels){
            val subjects=selected.values.filter{it.getString("profile")==role}
            Surface(Modifier.fillMaxWidth().clickable(enabled=idle){picker=role;query=""},shape=MaterialTheme.shapes.medium,
                color=MaterialTheme.colorScheme.surfaceVariant){
                Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(label,style=MaterialTheme.typography.labelLarge)
                        Text(if(subjects.isEmpty())"Choose" else subjects.joinToString(", ",transform=::title),style=MaterialTheme.typography.titleMedium)
                    }
                    Text("›",style=MaterialTheme.typography.headlineSmall)
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            for((label,dimensions) in listOf("Portrait" to (1536 to 2048),"Square" to (2048 to 2048),"Landscape" to (2048 to 1536))){
                FilterChip(selected=width==dimensions.first.toString()&&height==dimensions.second.toString(),enabled=idle,
                    onClick={width=dimensions.first.toString();height=dimensions.second.toString()},label={Text(label)})
            }
        }
        Text("${width} × ${height} · ${NexusArtworkPlan.Format.fromWire(format).title}",style=MaterialTheme.typography.labelLarge)
        TextButton(enabled=idle,onClick={options=!options}){Text(if(options)"Hide settings" else "Settings")}
        if(options){
            val numeric=KeyboardOptions(keyboardType=KeyboardType.Number)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(width,{width=it},Modifier.weight(1f),singleLine=true,enabled=idle,label={Text("Width")},keyboardOptions=numeric)
                OutlinedTextField(height,{height=it},Modifier.weight(1f),singleLine=true,enabled=idle,label={Text("Height")},keyboardOptions=numeric)
            }
            if(privateReviewJob==null)Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for(option in NexusArtworkPlan.Format.entries)FilterChip(selected=format==option.wire,enabled=idle,onClick={format=option.wire},label={Text(option.title)})
            }
            OutlinedTextField(steps,{steps=it},Modifier.fillMaxWidth(),singleLine=true,enabled=idle,label={Text("Integration steps (auto if empty)")},keyboardOptions=numeric)
            if(versions.size>1){
                Text("Theme version",style=MaterialTheme.typography.labelLarge)
                for(version in versions){
                    Row(Modifier.fillMaxWidth().clickable(enabled=idle){versionId=version.id;scoreValues=emptyMap()},verticalAlignment=Alignment.CenterVertically){
                        RadioButton(selected=versionId==version.id,onClick=null,enabled=idle);Text(version.title)
                    }
                }
            }
            for(score in versions.firstOrNull{it.id==versionId}?.scores.orEmpty()){
                OutlinedTextField(scoreValues[score.path].orEmpty(),{scoreValues=scoreValues+(score.path to it)},Modifier.fillMaxWidth(),
                    label={Text(score.label)},placeholder={Text(score.default.toString())},singleLine=true,enabled=idle,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
            }
            Text(if(privateReviewJob==null)"One continuous creation with five internal phases. The chosen format is saved to Library."
                else "One continuous creation; the full-resolution result is retained privately.",style=MaterialTheme.typography.bodySmall)
            TextButton(enabled=idle,onClick={variation=null;seed=UUID.randomUUID().toString();currentJob=null;jobState="";output=null;status="New variation ready"}){Text("New variation")}
        }
        val valid=runCatching{NexusCanvasCapacity.pixels(width.toInt(),height.toInt());NexusArtworkPlan(1,steps.takeIf{it.isNotBlank()}?.toInt(),versionId,scoreValues.filterValues{it.isNotBlank()}.mapValues{it.value.toDouble()});true}.getOrDefault(false)
        if(currentJob!=null&&jobState in setOf("paused","blocked")){
            Button(enabled=idle,onClick={
                val id=checkNotNull(currentJob)
                scope.launch{withContext(Dispatchers.IO){NexusArtworkJobs.resume(app,id)};jobState="queued";jobEpoch++}
            },modifier=Modifier.fillMaxWidth()){Text("Resume")}
            TextButton(enabled=idle,onClick={variation=null;currentJob=null;jobState="";seed=UUID.randomUUID().toString();status=""}){Text("New artwork")}
        }else Button(onClick=::run,enabled=idle&&valid&&rows!=null,modifier=Modifier.fillMaxWidth()){Text(if(privateReviewJob!=null)"Generate private review" else if(variation!=null)"Create variation" else if(jobState=="complete")"Generate another" else "Create Artwork")}
        if(privateReviewJob==null)TextButton(enabled=idle,onClick={
            val signal=CancellationSignal();busy=signal
            scope.launch{
                try{val original=withContext(Dispatchers.IO){NexusOrdinaryVisualEdition.open(app,profile,signal)}
                    activity.startActivity(android.content.Intent(activity,NexusCanvasActivity::class.java).setData(NexusPrivateReviewSource.uri(app,original))
                        .putExtra("project",project).putExtra(NexusCanvasActivity.ARTWORK_REFERENCE,true))
                }catch(cancel:CancellationException){signal.cancel();throw cancel}catch(e:Exception){status=e.message?:"Reference editing unavailable"}
                finally{if(busy===signal)busy=null}
            }
        }){Text("Edit or transform an original")}
        if(busy!=null||running){
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick={
                busy?.cancel()
                currentJob?.let{id->scope.launch(Dispatchers.IO){NexusArtworkJobs.pause(app,id)}}
            }){Text("Pause")}
        }
        if(status.isNotBlank())Text(status,style=MaterialTheme.typography.bodyMedium)
        privateOutput?.let{result->
            val job=privateReviewJob?:return@let
            Text("Review · ${result.receipt.getInt("width")} × ${result.receipt.getInt("height")}",style=MaterialTheme.typography.titleMedium)
            Text("Actual candidate output. Artistic acceptance remains unreviewed.",style=MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for(raw in listOf(false)){
                    val uri=NexusArtworkPrivateReview.uri(app,job,result,raw)
                    val label="Artwork"
                    Column(Modifier.weight(1f)){
                        Text(label,style=MaterialTheme.typography.labelLarge)
                        NexusSharedArtworkPreview(uri.toString(),label,Modifier.fillMaxWidth().height(220.dp).clickable(enabled=idle){
                            activity.startActivity(android.content.Intent(activity,NexusArtworkPrivateReviewImageActivity::class.java).setData(uri))
                        },ContentScale.Fit,true,null)
                    }
                }
            }
            var rating by remember(result.work){mutableFloatStateOf(PersonalRating.UNRATED.toFloat())}
            LaunchedEffect(result.work){try{rating=withContext(Dispatchers.IO){NexusArtworkPrivateReview.ownerRating(app,result)?.toFloat()?:PersonalRating.UNRATED.toFloat()}}
                catch(cancel:CancellationException){throw cancel}catch(e:Exception){status=e.message?:"Private review score unavailable"}}
            Text(if(!PersonalRating.isScore(rating.toInt()))"Owner artistic review: not rated" else "Your rating: ${rating.toInt()}/100",style=MaterialTheme.typography.bodyMedium)
            Slider(value=if(!PersonalRating.isScore(rating.toInt()))0f else rating,onValueChange={rating=it},valueRange=PersonalRating.MIN.toFloat()..PersonalRating.MAX.toFloat(),enabled=idle)
            OutlinedButton(enabled=idle&&PersonalRating.isScore(rating.toInt()),onClick={
                val score=rating.toInt();val signal=CancellationSignal();busy=signal
                scope.launch{try{withContext(Dispatchers.IO){NexusArtworkPrivateReview.saveOwnerRating(app,job,result,score,signal)};status="Your artistic review was saved privately."}
                    catch(cancel:CancellationException){signal.cancel();throw cancel}catch(e:Exception){status=e.message?:"Private review could not be saved"}
                    finally{if(busy===signal)busy=null}}
            }){Text("Save artistic review")}
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                TextButton(enabled=idle,onClick={rating=0f}){Text("Neutral 0")}
                TextButton(enabled=idle&&PersonalRating.isScore(rating.toInt()),onClick={
                    val signal=CancellationSignal();busy=signal
                    scope.launch{try{withContext(Dispatchers.IO){NexusArtworkPrivateReview.saveOwnerRating(app,job,result,PersonalRating.UNRATED,signal)}
                        rating=PersonalRating.UNRATED.toFloat();status="Your artistic review was cleared."}
                        catch(cancel:CancellationException){signal.cancel();throw cancel}
                        catch(e:Exception){status=e.message?:"Private review could not be cleared"}
                        finally{if(busy===signal)busy=null}}
                }){Text("Clear rating")}
            }
        }
        output?.let{result->
            val uri=NexusIntegratedResults.uri(app,result)
            fun open(){
                if(!NexusFileOpen.openNative(activity,uri,result.mime,result.name+".png",-1L))
                    activity.startActivity(NexusExecutableResultsActivity.focus(activity,NexusResultIndex.media(result)))
            }
            NexusSharedArtworkPreview(uri.toString(),result.name,Modifier.fillMaxWidth().height(280.dp).clickable(enabled=idle,onClick=::open),ContentScale.Fit,true,null)
            OutlinedButton(enabled=idle,onClick=::open){Text("Open artwork")}
        }

    }
    picker?.let{role->
        AlertDialog(onDismissRequest={picker=null},title={Text(profileLabels.getValue(role))},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(query,{query=it},singleLine=true,label={Text("Search Knowledge")})
                LazyColumn(Modifier.heightIn(max=360.dp)){
                    item{TextButton(onClick={selected=selected.filterValues{it.getString("profile")!=role};picker=null}){Text("None")}}
                    items(rows.orEmpty().filter{it.getString("profile")==role&&title(it).contains(query,true)},key={it.getString("sha256")}){row->
                        val key=if(role=="K01")row.getString("namespace") else role
                        val chosen=selected[key]?.getString("sha256")==row.getString("sha256")
                        ListItem(headlineContent={Text(title(row))},trailingContent={Checkbox(chosen,onCheckedChange=null)},
                            modifier=Modifier.clickable{
                                selected=if(chosen)selected-key else selected+(key to row)
                                if(role!="K01")picker=null
                            })
                    }
                }
                if(rows==null)Text("Finding compatible Knowledge…")
                else if(rows.orEmpty().none{it.getString("profile")==role})Text("No compatible files saved yet.")
            }
        },confirmButton={TextButton(onClick={picker=null}){Text("Done")}},dismissButton={TextButton(onClick={refresh++;picker=null}){Text("Refresh")}})
    }
}
