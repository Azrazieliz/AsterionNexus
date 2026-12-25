package com.asterion.nexus

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel
import java.io.File
import org.json.JSONObject

/** The owner can resume the actual E09 native journal, not a second Nexus
 * acquisition model. Preparation alone never starts learning. */
class NexusNativeAcquisitionActivity:ComponentActivity(){
    companion object {
        const val EXTRA_RESEARCH_ONLY="nexus.native.research-only"
        internal const val EXTRA_PRIVATE_CHARACTER="nexus.native.private-character"
        internal const val EXTRA_PRIVATE_METHODOLOGY="nexus.native.private-methodology"
        internal const val EXTRA_PRIVATE_THEME="nexus.native.private-theme"
        internal const val EXTRA_PRIVATE_STYLE="nexus.native.private-style"
        internal const val EXTRA_PRIVATE_ARTIST="nexus.native.private-artist"
        internal const val EXTRA_PRIVATE_MOTION="nexus.native.private-motion"
        internal const val EXTRA_PRIVATE_ARTWORK="nexus.native.private-artwork"
        internal const val EXTRA_ARTWORK_PROFILE="nexus.native.artwork-profile"
        const val EXTRA_FOCUS_JOB="nexus.native.focus-job"
        internal const val EXTRA_LIBRARY_TRAINING_PROGRESS="nexus.native.library-training-progress"
    }
    private var running:CancellationSignal?=null
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);setContent{NexusSkin{AcquisitionPane()}}
    }
    override fun onStop(){running?.cancel();super.onStop()}
    override fun onDestroy(){running?.cancel();super.onDestroy()}
    @OptIn(ExperimentalLayoutApi::class)
    @Composable private fun AcquisitionPane(){
        val scope=rememberCoroutineScope()
        val researchOnly=intent.getBooleanExtra(EXTRA_RESEARCH_ONLY,false)
        val privateCharacter=intent.getBooleanExtra(EXTRA_PRIVATE_CHARACTER,false)&&!researchOnly
        val privateMethodology=intent.getBooleanExtra(EXTRA_PRIVATE_METHODOLOGY,false)&&!researchOnly
        val privateTheme=intent.getBooleanExtra(EXTRA_PRIVATE_THEME,false)&&!researchOnly
        val privateStyle=intent.getBooleanExtra(EXTRA_PRIVATE_STYLE,false)&&!researchOnly
        val privateArtist=intent.getBooleanExtra(EXTRA_PRIVATE_ARTIST,false)&&!researchOnly
        val privateMotion=intent.getBooleanExtra(EXTRA_PRIVATE_MOTION,false)&&!researchOnly
        val privateArtwork=intent.getBooleanExtra(EXTRA_PRIVATE_ARTWORK,false)&&!researchOnly
        val privateProfile=when{privateArtwork->(intent.getStringExtra(EXTRA_ARTWORK_PROFILE)?.takeIf{it in setOf("E01","E02")}?:"E01");privateCharacter->"K01";privateMethodology->"K02";privateTheme->"K03";privateStyle->"K04";privateArtist->"K05";privateMotion->"K06";else->null}
        var grant by remember{mutableStateOf<NexusNativeAcquisition.Grant?>(null)}
        var sourceGrantUri by remember{mutableStateOf<Uri?>(null)}
        var sourcePackageUri by remember{mutableStateOf<Uri?>(null)}
        var targetGrantUri by remember{mutableStateOf<Uri?>(null)}
        var targetGrant by remember{mutableStateOf<NexusPrivateAcquiredCandidate.Grant?>(null)}
        var targetKey by remember{mutableStateOf<Uri?>(null)}
        var exportReceipt by remember{mutableStateOf<JSONObject?>(null)}
        var creatorExportReceipt by remember{mutableStateOf<JSONObject?>(null)}
        var creatorGrant by remember{mutableStateOf<NexusNativeCreator.Grant?>(null)}
        var creatorKey by remember{mutableStateOf<Uri?>(null)}
        var reviewerFile by remember{mutableStateOf<Uri?>(null)}
        var creatorGrantUri by remember{mutableStateOf<Uri?>(null)}
        var baselineUri by remember{mutableStateOf<Uri?>(null)}
        var creatorReceipt by remember{mutableStateOf<JSONObject?>(null)}
        var creatorHistory by remember{mutableStateOf<JSONObject?>(null)}
        var key by remember{mutableStateOf<Uri?>(null)}
        var dependencies by remember{mutableStateOf<List<Uri>>(emptyList())}
        var local by remember{mutableStateOf<File?>(null)}
        var files by remember{mutableStateOf<List<File>>(emptyList())}
        var authorized by remember{mutableStateOf(false)}
        var confirming by remember{mutableStateOf<String?>(null)}
        var confirmedRoster by remember{mutableStateOf<NexusNativeRosterReview.Review?>(null)}
        var roster by remember(grant,sourceGrantUri){mutableStateOf<NexusNativeRosterReview.Review?>(null)}
        var rosterProblem by remember(grant,sourceGrantUri){mutableStateOf("")}
        var rosterRefresh by remember{mutableIntStateOf(0)}
        var preparationNotice by remember(grant,sourceGrantUri){mutableStateOf("")}
        data class PreparationSelection(val grant:NexusNativeAcquisition.Grant,val working:File,val approval:Uri,
                                        val key:Uri,val dependencies:List<Uri>,val candidateGrant:Uri?=null,val candidateKey:Uri?=null)
        var confirmedPreparation by remember{mutableStateOf<PreparationSelection?>(null)}
        fun preparationSelection():PreparationSelection?{
            if(creatorGrant!=null)return null
            val selected=grant?:return null
            val artwork=selected.request.optString("derivative") in setOf("E01","E02")&&selected.request.optString("mode")=="original"
            val targetPair=artwork&&targetGrant!=null&&targetGrantUri!=null&&targetKey!=null
            return PreparationSelection(selected,local?:return null,sourceGrantUri?:return null,
                key?:return null,dependencies.toList(),if(targetPair)targetGrantUri else null,if(targetPair)targetKey else null)
        }
        fun askRoster(operation:String){
            val exact=roster?:return
            confirmedPreparation=if(operation=="prepare-library")preparationSelection()?:return else null
            confirmedRoster=exact
            confirming=operation
        }
        var foregroundBusy by remember{mutableStateOf(false)}
        var backgroundJobs by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var pane by rememberSaveable{mutableStateOf(if(privateProfile!=null)"configure" else "jobs")}
        val libraryProgress=intent.getBooleanExtra(EXTRA_LIBRARY_TRAINING_PROGRESS,false)&&!researchOnly
        val showingTraining=libraryProgress&&pane=="jobs"
        var retainedSetupId by rememberSaveable{mutableStateOf<String?>(null)}
        var showSetup by rememberSaveable{mutableStateOf(false)}
        var chooseSetup by remember{mutableStateOf(false)}
        var writtenSource by remember{mutableStateOf<NexusWrittenMethodologySource.Selection?>(null)}
        var writtenMatches by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var jobsLoaded by remember{mutableStateOf(false)}
        // Selection only: an incoming row ID cannot authorize opening keys,
        // executing, resuming a task or substituting another operation.
        var focusedJob by rememberSaveable{mutableStateOf(intent.getStringExtra(EXTRA_FOCUS_JOB)
            ?.takeIf{it.matches(Regex("[a-f0-9]{64}"))})}
        var jobFilter by rememberSaveable{mutableStateOf(NexusNativeJobPresentation.CURRENT)}
        var jobLimit by rememberSaveable{mutableIntStateOf(12)}
        var stopJobId by remember{mutableStateOf<String?>(null)}
        var reviewedResearch by remember{mutableStateOf<NexusNativeResearchContinuation.ReviewedRequest?>(null)}
        var accessRepair by remember{mutableStateOf<NexusNativeAcquisitionJobs.AccessRepair?>(null)}
        var pendingRepairId by rememberSaveable{mutableStateOf<String?>(null)}
        var pendingRepairGeneration by rememberSaveable{mutableLongStateOf(-1L)}
        var accessMessage by remember{mutableStateOf("")}
        var jobReadError by remember{mutableStateOf("")}
        val jobChanges=remember{Channel<Unit>(Channel.CONFLATED)}
        val ownerLifecycle=this@NexusNativeAcquisitionActivity.lifecycle
        var screenStarted by remember{mutableStateOf(ownerLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))}
        var batchSelection by remember{mutableStateOf<Set<String>>(emptySet())}
        var batchConfirm by remember{mutableStateOf<String?>(null)}
        var batchBusy by remember{mutableStateOf(false)}
        var batchResult by remember{mutableStateOf<JSONObject?>(null)}
        var receipt by remember{mutableStateOf<JSONObject?>(null)}
        var retained by remember{mutableStateOf<JSONObject?>(null)}
        var error by remember{mutableStateOf("")}
        val selectedFamily=grant?.let{g->local?.let{f->NexusAcquisitionReceipts.identity(g.namespace,g.revision,g.job,f.name)}}
        val backgroundActive=backgroundJobs.any{it.optString("family")==selectedFamily&&
            it.optString("state") in setOf("queued","running","waiting")}
        val busy=foregroundBusy||backgroundActive||batchBusy
        fun run(allowDuringBackground:Boolean=false,action:suspend(CancellationSignal)->Unit){
            if(foregroundBusy||batchBusy||(!allowDuringBackground&&backgroundActive))return
            foregroundBusy=true;error=""
            val signal=CancellationSignal();running=signal
            scope.launch{
                try{action(signal)}
                catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){error=e.message?:"Native acquisition interrupted"}
                finally{if(running===signal)running=null;foregroundBusy=false}
            }
        }
        fun refresh(){run(allowDuringBackground=true){_->files=withContext(Dispatchers.IO){NexusNativeMigration.workingPackages(applicationContext)}}}
        fun resetConfiguration(){
            if(foregroundBusy||batchBusy)return
            grant=null;sourceGrantUri=null;sourcePackageUri=null;local=null;key=null;dependencies=emptyList()
            writtenSource=null;writtenMatches=emptyList()
            targetGrant=null;targetGrantUri=null;targetKey=null
            creatorGrant=null;creatorGrantUri=null;creatorKey=null;reviewerFile=null;baselineUri=null
            receipt=null;retained=null;creatorReceipt=null;creatorHistory=null;exportReceipt=null;creatorExportReceipt=null
            confirming=null;confirmedRoster=null;confirmedPreparation=null;authorized=false;error="";retainedSetupId=null;showSetup=true;pane="configure"
        }
        fun changeJob(action:()->Unit){
            if(batchBusy||foregroundBusy)return
            batchBusy=true;error=""
            scope.launch{
                try{
                    withContext(Dispatchers.IO){action()}
                    jobChanges.trySend(Unit)
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){error=e.message?:"Background operation unavailable";jobChanges.trySend(Unit)}
                finally{batchBusy=false}
            }
        }
        fun prepareForLibrary(exact:PreparationSelection?,approved:NexusNativeRosterReview.Review?){
            if(exact==null||exact!=preparationSelection()||approved==null||approved!=roster)return
            preparationNotice=""
            run{signal->
                withContext(Dispatchers.IO){
                    val target=exact.candidateGrant?.let{NexusLibraryPreparedTraining.materialization(applicationContext,
                        exact.grant,it,checkNotNull(exact.candidateKey),signal)}
                    NexusLibraryPreparedTraining.save(applicationContext,exact.working,exact.grant,exact.approval,
                        exact.key,exact.dependencies,approved,signal,target)
                }
                preparationNotice=if(exact.candidateGrant!=null)"Saved for Library Train. The completed run will stage a private Artwork candidate for review."
                    else "Saved for Train in the matching TeraBox Library. No training was started."
            }
        }
        fun execute(operation:String,materialize:Boolean=false,continuous:Boolean=false,
                    approvedRoster:NexusNativeRosterReview.Review?=null){
            val g=grant?:return;val f=local?:return;val k=key?:return
            if(!authorized)return
            val selected=dependencies.toList()
            val reviewed=if(continuous||operation=="start"){
                approvedRoster?.takeIf{it==roster}?:return
            }else null
            if(continuous){
                val plan=sourceGrantUri?:return
                run{signal->withContext(Dispatchers.IO){
                    NexusNativeAcquisitionJobs.enqueue(applicationContext,f,g,plan,k,selected,
                        startInBackground=operation=="start",reviewed=checkNotNull(reviewed),signal=signal)
                };jobChanges.trySend(Unit);jobFilter=NexusNativeJobPresentation.CURRENT;pane="jobs"}
                return
            }
            val materialization=if(materialize)NexusPrivateAcquiredCandidate.Authorization(targetGrant?:return,targetKey?:return)else null
            run{signal->receipt=withContext(Dispatchers.IO){
                reviewed?.requireSame(NexusNativeAcquisition.reviewRoster(applicationContext,g,signal))
                NexusNativeAcquisition.operation(applicationContext,f,g,k,selected,operation,signal,materialization,continuous){progress->
                    runOnUiThread{if(running===signal&&!isDestroyed)receipt=progress}
                }
            }}
        }
        fun executeCreator(operation:String,continuous:Boolean=false,approvedRoster:NexusNativeRosterReview.Review?=null){
            val g=grant?:return;val f=local?:return;val sourceKey=key?:return
            val selected=NexusNativeCreator.Selection(creatorGrant?:return,creatorKey?:return,reviewerFile?:return)
            if(!authorized)return
            val cooperating=dependencies.toList()
            val reviewed=if(continuous||operation=="start"){
                approvedRoster?.takeIf{it==roster}?:return
            }else null
            if(continuous){
                val plan=sourceGrantUri?:return;val creatorPlan=creatorGrantUri?:return
                run{signal->withContext(Dispatchers.IO){
                    NexusNativeAcquisitionJobs.enqueue(applicationContext,f,g,plan,sourceKey,cooperating,creatorPlan,selected,
                        startInBackground=operation=="start",reviewed=checkNotNull(reviewed),signal=signal)
                };jobChanges.trySend(Unit);jobFilter=NexusNativeJobPresentation.CURRENT;pane="jobs"}
                return
            }
            creatorReceipt=null
            run{signal->creatorReceipt=withContext(Dispatchers.IO){
                reviewed?.requireSame(NexusNativeAcquisition.reviewRoster(applicationContext,g,signal))
                NexusNativeAcquisition.creatorOperation(applicationContext,f,g,sourceKey,cooperating,selected,operation,signal,continuous){progress->
                    runOnUiThread{if(running===signal&&!isDestroyed)creatorReceipt=progress}
                }
            }}
        }
        fun restore(id:String){run(allowDuringBackground=true){signal->
            val (fresh,opening)=withContext(Dispatchers.IO){
                val record=checkNotNull(NexusNativeAcquisitionJobs.read(applicationContext,id)){"Retained job unavailable"}
                val opening=NexusNativeAcquisitionJobs.opening(applicationContext,record,signal,requireLive=false)
                if(privateProfile!=null)require(opening.grant.request.getString("derivative")==privateProfile){"Select the matching independent acquisition"}
                writtenSource?.let{NexusWrittenMethodologySource.requireExact(opening.grant,it)}
                record to opening
            }
            grant=opening.grant;sourceGrantUri=Uri.parse(fresh.getString("grantUri"));sourcePackageUri=null
            local=opening.file;key=opening.key;dependencies=opening.dependencies
            creatorGrant=opening.creator?.grant;creatorKey=opening.creator?.targetKey;reviewerFile=opening.creator?.reviewerFile
            creatorGrantUri=fresh.optString("creatorGrantUri").takeIf{it.isNotBlank()}?.let(Uri::parse)
            targetGrant=null;targetGrantUri=null;targetKey=null;baselineUri=null
            creatorReceipt=null;receipt=null;retained=null;creatorHistory=null;exportReceipt=null;creatorExportReceipt=null
            authorized=false;retainedSetupId=id;showSetup=false;pane="configure"
        }}
        fun inspectAccess(id:String){run(allowDuringBackground=true){_->
            accessMessage=""
            accessRepair=withContext(Dispatchers.IO){NexusNativeAcquisitionJobs.accessRepair(applicationContext,id)}
        }}
        fun finishAccessRepair(selected:List<Uri>,treeSelection:Boolean){
            val id=pendingRepairId;val generation=pendingRepairGeneration
            pendingRepairId=null;pendingRepairGeneration=-1
            if(id==null||selected.isEmpty())return
            run(allowDuringBackground=true){_->
                val repaired=withContext(Dispatchers.IO){
                    NexusNativeAcquisitionJobs.repairAccess(applicationContext,id,generation,selected,treeSelection)
                }
                accessRepair=repaired
                accessMessage=if(repaired.missing.isEmpty())
                    "Document access restored. Resume separately to verify the unchanged grant, signatures and native journal."
                    else "Some original references still need access."
                jobChanges.trySend(Unit)
            }
        }
        val repairDocuments=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
            finishAccessRepair(uris,false)
        }
        val repairTree=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
            finishAccessRepair(listOfNotNull(uri),true)
        }
        val writingPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null&&privateMethodology)run{signal->
                // The selected prose is evidence identity, not a synthetic
                // acquisition grant. Reopen the already reviewed setup(s)
                // for this exact original instead of asking for JSON first.
                val (source,matches)=withContext(Dispatchers.IO){
                    val selected=NexusWrittenMethodologySource.select(applicationContext,uri,signal)
                    selected to NexusWrittenMethodologySource.retainedMatches(applicationContext,selected,signal)
                }
                kotlin.run {
                    grant=null;sourceGrantUri=null;sourcePackageUri=null;local=null;key=null;dependencies=emptyList()
                    targetGrant=null;targetGrantUri=null;targetKey=null
                    creatorGrant=null;creatorGrantUri=null;creatorKey=null;reviewerFile=null;baselineUri=null
                    receipt=null;retained=null;creatorReceipt=null;creatorHistory=null;exportReceipt=null;creatorExportReceipt=null
                    confirming=null;confirmedRoster=null;confirmedPreparation=null;authorized=false;retainedSetupId=null
                    showSetup=matches.isEmpty();writtenSource=source;writtenMatches=matches
                }
                if(matches.isNotEmpty())chooseSetup=true
            }
        }
        val planPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null)run{signal->
                // Retained grant/receipt inspection must not require a live
                // Library scope or a newly admitted acquisition population.
                val g=withContext(Dispatchers.IO){NexusNativeAcquisition.parse(NexusNativeMigration.readText(applicationContext,uri,signal))}
                if(privateProfile!=null)require(g.request.getString("derivative")==privateProfile){"Select the matching independent creation configuration"}
                writtenSource?.let{NexusWrittenMethodologySource.requireExact(g,it)}
                val restored=withContext(Dispatchers.IO){
                    NexusNativeAcquisitionJobs.retainedOpening(applicationContext,g,signal)
                }
                val matching=withContext(Dispatchers.IO){
                    try{NexusNativeMigration.retainedBaseline(applicationContext,"E09",g.namespace,g.revision,g.trust,signal)}
                    catch(e:android.os.OperationCanceledException){throw e}
                    catch(e:Exception){signal.throwIfCanceled();null}
                }
                retainedSetupId=null;showSetup=true;grant=g;sourceGrantUri=uri;local=matching
                // Repeated use of the same exact owner configuration does
                // not require repicking public files and key references.
                key=restored?.takeIf{matching!=null&&it.file==matching}?.key
                dependencies=if(key!=null)restored?.dependencies.orEmpty() else emptyList()
                sourcePackageUri=null
                retained=null;creatorHistory=null;exportReceipt=null;creatorExportReceipt=null
                targetGrant=null;targetGrantUri=null;targetKey=null
                creatorGrant=null;creatorGrantUri=null;creatorKey=null;reviewerFile=null;baselineUri=null;creatorReceipt=null
                authorized=false;receipt=null
            }
        }
        val packagePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            val g=grant
            if(uri!=null&&g!=null)run{signal->
                local=withContext(Dispatchers.IO){NexusNativeAcquisition.importWorking(applicationContext,uri,g,signal)}
                retainedSetupId=null;sourcePackageUri=uri
                files=withContext(Dispatchers.IO){NexusNativeMigration.workingPackages(applicationContext)}
                authorized=false;receipt=null;creatorReceipt=null;retained=null;creatorHistory=null
            }
        }
        var checkedOriginal by remember(grant,local){mutableStateOf("")}
        val originalPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            val target=local;val g=grant
            checkedOriginal=""
            if(uri!=null&&target!=null&&g!=null)run{signal->
                val hash=withContext(Dispatchers.IO){
                    NexusNativeWorkingSource.verify(applicationContext,target,g.namespace,g.revision,uri,signal)
                }
                sourcePackageUri=uri
                checkedOriginal="Original bytes verified · SHA-256 "+hash
            }
        }
        val keyPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null){retainedSetupId=null;key=uri;authorized=false;receipt=null}
        }
        val depsPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
            if(uris.size<=256){retainedSetupId=null;dependencies=uris.distinct();authorized=false;receipt=null;creatorReceipt=null;retained=null;creatorHistory=null}
            else error="Select at most 256 exact cooperating native files per session."
        }
        val targetGrantPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            val g=grant
            if(uri!=null&&g!=null)run{signal->
                targetGrant=withContext(Dispatchers.IO){
                    NexusPrivateAcquiredCandidate.parse(NexusNativeMigration.readText(applicationContext,uri,signal),g)
                }
                retainedSetupId=null;targetGrantUri=uri;targetKey=null
            }
        }
        val targetKeyPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null){retainedSetupId=null;targetKey=uri}}
        val creatorGrantPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            val g=grant
            if(uri!=null&&g!=null)run{signal->
                creatorGrant=withContext(Dispatchers.IO){
                    NexusNativeCreator.parse(NexusNativeMigration.readText(applicationContext,uri,signal),g)
                }
                retainedSetupId=null;creatorGrantUri=uri;creatorKey=null;reviewerFile=null;baselineUri=null;creatorReceipt=null
            }
        }
        val creatorKeyPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null){retainedSetupId=null;creatorKey=uri;creatorReceipt=null}
        }
        val reviewerPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null){retainedSetupId=null;reviewerFile=uri;creatorReceipt=null}
        }
        val baselinePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            val g=grant;val target=creatorGrant
            if(uri!=null&&g!=null&&target!=null)run{signal->
                withContext(Dispatchers.IO){NexusNativeCreator.adoptBaseline(applicationContext,g,target,uri,signal)}
                retainedSetupId=null;baselineUri=uri
            }
        }
        fun exportReview(uri:Uri?,resume:Boolean){
            val selected=exportReceipt;exportReceipt=null
            if(uri!=null&&selected!=null)run{signal->
                val protected=listOfNotNull(sourceGrantUri,sourcePackageUri,targetGrantUri,key,targetKey,
                    creatorGrantUri,creatorKey,reviewerFile,baselineUri)+dependencies
                val f=checkNotNull(local);val g=checkNotNull(grant)
                withContext(Dispatchers.IO){
                    val original=NexusNativeWorkingSource.source(applicationContext,f,g.namespace,g.revision)
                    NexusPrivateAcquiredCandidate.export(applicationContext,selected,uri,protected+listOfNotNull(original),signal,resume)
                }
                receipt=JSONObject(selected.toString()).put("reviewCopyReadbackVerified",true)
            }
        }
        fun exportCreator(uri:Uri?,resume:Boolean){
            val selected=creatorExportReceipt;creatorExportReceipt=null
            val g=grant;val target=creatorGrant
            if(uri!=null&&selected!=null&&g!=null&&target!=null)run{signal->
                val protected=listOfNotNull(sourceGrantUri,sourcePackageUri,targetGrantUri,key,targetKey,
                    creatorGrantUri,creatorKey,reviewerFile,baselineUri)+dependencies
                val f=checkNotNull(local)
                withContext(Dispatchers.IO){
                    val original=NexusNativeWorkingSource.source(applicationContext,f,g.namespace,g.revision)
                    NexusNativeCreator.exportPublished(applicationContext,g,target,dependencies,selected,uri,protected+listOfNotNull(original),signal,resume)
                }
                creatorReceipt=JSONObject(selected.toString()).put("portableExportReadbackVerified",true)
            }
        }
        val exportPicker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->exportReview(uri,false)}
        val reviewResumePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->exportReview(uri,true)}
        val creatorExportPicker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->exportCreator(uri,false)}
        val creatorResumePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->exportCreator(uri,true)}
        LaunchedEffect(Unit){
            val id=retainedSetupId
            if(!researchOnly&&pane=="configure"&&id!=null)restore(id) else refresh()
        }
        DisposableEffect(jobChanges,ownerLifecycle){
            val observer=object:ContentObserver(Handler(Looper.getMainLooper())){
                override fun onChange(selfChange:Boolean){jobChanges.trySend(Unit)}
            }
            val subscribed=runCatching{
                applicationContext.contentResolver.registerContentObserver(NexusNativeAcquisitionJobs.changes(applicationContext),false,observer)
            }.isSuccess
            val lifeObserver=LifecycleEventObserver{_,_->
                screenStarted=ownerLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                if(screenStarted)jobChanges.trySend(Unit)
            }
            ownerLifecycle.addObserver(lifeObserver)
            onDispose{
                if(subscribed)applicationContext.contentResolver.unregisterContentObserver(observer)
                ownerLifecycle.removeObserver(lifeObserver)
            }
        }
        LaunchedEffect(screenStarted){
            if(!screenStarted)return@LaunchedEffect
            while(true){
                try{
                    backgroundJobs=withContext(Dispatchers.IO){NexusNativeAcquisitionJobs.displayRecords(applicationContext)}
                    if(!libraryProgress&&!researchOnly&&!jobsLoaded&&backgroundJobs.isEmpty()&&grant==null&&focusedJob==null)pane="configure"
                    jobsLoaded=true;jobReadError=""
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){jobReadError=e.message?:"Background native work unavailable"}
                // Durable writes notify immediately; the slow fallback also
                // covers missed provider notifications and process recovery.
                withTimeoutOrNull(15000L){jobChanges.receive()}
            }
        }
        LaunchedEffect(grant,sourceGrantUri,screenStarted,rosterRefresh){
            roster=null
            rosterProblem=""
            val selected=grant?:return@LaunchedEffect
            val plan=sourceGrantUri?:return@LaunchedEffect
            if(!screenStarted||selected.evaluationBindings.length()==0)return@LaunchedEffect
            val signal=CancellationSignal()
            try{
                val actual=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                    val latest=NexusNativeAcquisition.parse(NexusNativeMigration.readText(applicationContext,plan,signal))
                    require(NexusNativeAcquisitionJobs.grantPin(latest)==NexusNativeAcquisitionJobs.grantPin(selected)){
                        "The selected owner plan changed"
                    }
                    NexusNativeAcquisition.reviewRoster(applicationContext,latest,signal)
                }
                if(grant===selected&&sourceGrantUri==plan&&screenStarted)roster=actual
            }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(_:Exception){if(grant===selected&&sourceGrantUri==plan&&screenStarted)
                rosterProblem="The exact prepared originals or independent review sources could not be verified. No training was started."}
            finally{signal.cancel()}
        }
        LaunchedEffect(grant,local,dependencies,foregroundBusy,backgroundActive){
            retained=null
            val g=grant;val f=local
            if(!foregroundBusy&&g!=null&&f!=null){
                try{retained=withContext(Dispatchers.IO){
                    NexusAcquisitionReceipts.retained(applicationContext,f,g,dependencies)
                }}catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){error=e.message?:"Retained native receipt unavailable"}
            }
        }
        LaunchedEffect(grant,creatorGrant,dependencies,busy){
            creatorHistory=null
            val g=grant;val target=creatorGrant
            if(!busy&&g!=null&&target!=null)try{
                creatorHistory=withContext(Dispatchers.IO){
                    NexusNativeCreator.retained(applicationContext,g,target,dependencies)
                }
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){error=e.message?:"Retained Creator receipt unavailable"}
        }
        if(chooseSetup){
            val setups=if(writtenSource!=null)writtenMatches else
                NexusNativeAcquisitionSetups.distinct(backgroundJobs).filter{privateProfile==null||it.optString("targetDerivative")==privateProfile}
            AlertDialog(onDismissRequest={chooseSetup=false},title={Text("Retained operations")},
                text={Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())){
                    if(setups.isEmpty())Text(if(writtenSource!=null)"No retained E09 setup names this exact writing." else "No reusable acquisition or Creator authorization is retained.")
                    for(row in setups){
                        TextButton(onClick={chooseSetup=false;restore(row.getString("id"))}){
                            Column{
                                Text((if(row.optString("kind")=="creator")"Construct / refine" else "Acquire / learn")+" · "+row.optString("targetDerivative"))
                                Text(row.optString("targetNamespace")+" · "+row.optString("job"),style=MaterialTheme.typography.bodySmall)
                                Text("Exact configuration "+row.optString("id").take(12),style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }},confirmButton={TextButton(onClick={chooseSetup=false}){Text("Close")}})
        }
        batchConfirm?.let{operation->
            val selected=batchSelection.toList()
            AlertDialog(onDismissRequest={batchConfirm=null},
                title={Text(if(operation=="resume")"Resume selected native work?" else "Pause selected native work?")},
                text={Text(if(operation=="resume")
                    "Continue "+selected.size+" selected retained job(s) with their existing targets, evidence, authority and numerical controls. Each reopens its own native signed journal. No new learning rights or publication."
                    else "Pause "+selected.size+" selected job(s). Already committed native progress is preserved.")},
                confirmButton={TextButton(enabled=!batchBusy,onClick={
                    batchConfirm=null;batchBusy=true;error=""
                    scope.launch{
                        try{
                            batchResult=withContext(Dispatchers.IO){NexusNativeAcquisitionJobs.applyBatch(applicationContext,selected,operation)}
                            batchSelection=emptySet();jobChanges.trySend(Unit)
                        }catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){error=e.message?:"Selected work unavailable"}
                        finally{batchBusy=false}
                    }
                }){Text("Confirm")}},
                dismissButton={TextButton(onClick={batchConfirm=null}){Text("Cancel")}})
        }
        accessRepair?.let{repair->
            AlertDialog(onDismissRequest={accessRepair=null},title={Text("Restore original document access")},
                text={
                    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                        if(repair.missing.isEmpty())Text("All retained document references have read access. Resume still requires the live original authority.")
                        else{
                            Text(repair.missing.size.toString()+" original reference(s) need read access. Select the same documents or their recorded folder; another file is not a substitute.")
                            Column(Modifier.heightIn(max=180.dp).verticalScroll(rememberScrollState())){
                                repair.missing.forEach{uri->Text(uri.toString(),style=MaterialTheme.typography.bodySmall)}
                            }
                            TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={
                                pendingRepairId=repair.id;pendingRepairGeneration=repair.generation;accessRepair=null
                                repairDocuments.launch(arrayOf("*/*"))
                            }){Text("Select original documents")}
                            TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={
                                pendingRepairId=repair.id;pendingRepairGeneration=repair.generation;accessRepair=null
                                repairTree.launch(null)
                            }){Text("Select original folder")}
                        }
                    }
                },confirmButton={TextButton(onClick={accessRepair=null}){Text("Close")}})
        }
        reviewedResearch?.let{choice->
            val operation=choice.action
            val checkpoint=choice.scope.objective.reference.take(70)+" · "+choice.phase+" · checkpoint "+
                choice.sequence+" · submission "+choice.submissionPin.take(12)+"\n\n"
            AlertDialog(onDismissRequest={reviewedResearch=null},title={Text(if(operation=="learn")"Learn the signed owner submission?" else "Admit the reviewed identities through K07?")},
                text={Text(checkpoint+if(operation=="learn")
                    "Continue the exact frozen owner-reviewed roster. The native runtime verifies its signed submission and learns only that selection. No canonical write or Character construction is authorized."
                    else "Continue the actual signed roster's native K07 admission. This requires the existing separate canonical admission grant and actual K07 owner signer. Canonical identities may be allocated; no new roster decision or construction authority is inferred.")},
                confirmButton={TextButton(enabled=!batchBusy&&!foregroundBusy,onClick={
                    reviewedResearch=null;changeJob{NexusNativeAcquisitionJobs.continueReviewedResearch(applicationContext,choice)}
                }){Text("Continue")}},dismissButton={TextButton(onClick={reviewedResearch=null}){Text("Cancel")}})
        }
        stopJobId?.let{id->
            AlertDialog(onDismissRequest={stopJobId=null},title={Text("Stop this native job?")},
                text={Text("Stop further scheduling for this exact job and request native cancellation. Committed work remains retained; a cancellation receipt is required before reporting success.")},
                confirmButton={TextButton(enabled=!batchBusy&&!foregroundBusy,onClick={
                    stopJobId=null;changeJob{NexusNativeAcquisitionJobs.stop(applicationContext,id)}
                }){Text("Stop job")}},
                dismissButton={TextButton(onClick={stopJobId=null}){Text("Keep job")}})
        }
        confirming?.let{operation->
            val reviewed=confirmedRoster
            val needsRoster=operation in setOf("prepare-library","start-acquisition-background","start-creator-background",
                "continue-acquisition","continue-creator","creator-start")
            val reviewedPreparation=confirmedPreparation
            val currentReview=(!needsRoster||reviewed!=null&&reviewed==roster)&&
                (operation!="prepare-library"||reviewedPreparation!=null&&reviewedPreparation==preparationSelection())
            fun dismiss(){confirming=null;confirmedRoster=null;confirmedPreparation=null}
            AlertDialog(onDismissRequest=::dismiss,title={Text(when(operation){
                "prepare-library"->"Save this setup for Library Train?"
                "authorize"->"Authorize native E09 acquisition?"
                "materialize"->"Materialize independent private candidate?"
                "start-acquisition-background"->"Start authorized acquisition?"
                 "start-creator-background"->"Start independent native Creator?"
                 "continue-acquisition"->"Continue authorized acquisition?"
                "continue-creator"->"Continue independent native Creator?"
                "creator-start"->"Start independent native Creator?"
                "creator-publish"->"Publish independently reviewed native target?"
                "creator-cancel"->"Cancel native Creator?"
                else->"Cancel retained native acquisition?"
            })},
                text={Text(if(!currentReview)"The reviewed setup changed. Close this and check its saved originals again."
                    else if(operation=="prepare-library")
                        "Retain the selected approval, signer and source references for this exact TeraBox catalogue. No training or scheduling will occur until you review and start it in Library."+
                            (if(reviewedPreparation?.candidateGrant!=null)" After learning, stage the private signed Artwork candidate using the separately selected target approval. Independent review and publication remain separate." else "")
                    else if(operation=="authorize")
                    "The exact signed E09 file, separately granted learning rights, admitted evidence populations, resource ceilings and native job will be used. No training runs merely by authorizing. Advance runs a bounded native slice on this phone; all results remain unaccepted."
                    else if(operation=="start-acquisition-background")"Start the exact signed acquisition on this phone using the admitted evidence and selected authority. The background job retains its request before starting, then inspects and advances the native journal. No publication or acceptance is granted."
                     else if(operation=="start-creator-background")"Start the independently authorized Creator using completed native acquisition. Work continues on this phone and stops at the publication or review boundary. Publication requires separate confirmation."
                     else if(operation=="continue-acquisition")"Continue this exact signed job in the background, including after leaving this screen. Retain read access to the selected documents. Each bounded activation inspects the signed journal, backs off while waiting, and stops on changed authority. Pause and stop remain available. No candidate publication."
                    else if(operation=="continue-creator")"Continue this exact native Creator in the background using retained document permissions. Stop before a new publication, at a terminal result or changed authority; back off when no progress is made. Publication still requires separate confirmation."
                    else if(operation=="materialize")"Use the separately selected target key and public trust to sign the actual native closure into a private file. No publication, canonical write or acceptance is granted."
                    else if(operation=="creator-start")"Use the exact completed acquisition, separately owned target and frozen independent reviewer. Each advance is bounded; publication is a separate confirmation."
                    else if(operation=="creator-publish")"Publish only the exact independently accepted candidate to the private working target. The original selected parent document remains unchanged. This is not a K07 authority transfer."
                    else if(operation=="creator-cancel")"Cancel pending native Creator work. An already committed publication is not rolled back by cancellation."
                    else "Cancel only the selected native job. No canonical authority or Library originals will be changed.")},
                confirmButton={TextButton(enabled=currentReview,onClick={dismiss();when(operation){
                    "prepare-library"->prepareForLibrary(reviewedPreparation,reviewed)
                    "authorize"->authorized=true
                    "start-acquisition-background"->{authorized=true;execute("start",continuous=true,approvedRoster=reviewed)}
                    "start-creator-background"->{authorized=true;executeCreator("start",continuous=true,approvedRoster=reviewed)}
                    "continue-acquisition"->execute("advance",continuous=true,approvedRoster=reviewed)
                    "continue-creator"->executeCreator("advance",continuous=true,approvedRoster=reviewed)
                    "materialize"->execute("candidate",true)
                    "creator-start"->executeCreator("start",approvedRoster=reviewed)
                    "creator-publish"->executeCreator("publish")
                    "creator-cancel"->executeCreator("cancel")
                    else->execute(operation)
                }}){Text("Confirm")}},
                dismissButton={TextButton(onClick=::dismiss){Text("Cancel")}})
        }
        val scroll=rememberScrollState()
        LaunchedEffect(pane){scroll.scrollTo(0)}
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(scroll).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(if(showingTraining)"Training progress" else if(privateArtwork)"Artwork acquisition" else "Native work",modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                TextButton(onClick={finish()}){Text("Done")}
            }
            if(!showingTraining)FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(selected=pane=="jobs",onClick={pane="jobs"},label={Text(if(libraryProgress)"Training progress"
                    else "Jobs ("+backgroundJobs.count{!researchOnly||it.optString("kind") in setOf("research","collection")}+")")})
                if(!researchOnly)FilterChip(selected=pane=="configure",onClick={pane="configure"},label={Text("Configure")})
            }
            if(pane=="jobs"||researchOnly){
                if(!showingTraining)Button(enabled=!foregroundBusy&&!batchBusy,onClick={
                    if(researchOnly)startActivity(android.content.Intent(this@NexusNativeAcquisitionActivity,NexusNativeResearchActivity::class.java))
                    else resetConfiguration()
                }){Text(if(researchOnly)"New investigation" else "New operation")}
                if(!jobsLoaded&&jobReadError.isBlank())LinearProgressIndicator(Modifier.fillMaxWidth())
                if(jobReadError.isNotBlank()){
                    Text(jobReadError,color=MaterialTheme.colorScheme.error)
                    TextButton(onClick={jobChanges.trySend(Unit)}){Text("Retry")}
                }
                if(!showingTraining&&jobsLoaded&&backgroundJobs.isEmpty())Text("No retained native jobs. Configure an authorized operation to begin.")
                val visibleJobs=backgroundJobs.filter{
                    (!researchOnly||it.optString("kind") in setOf("research","collection"))&&
                    (privateProfile==null||it.optString("targetDerivative")==privateProfile)
                }
                val observations=remember(backgroundJobs){
                    backgroundJobs.filter{it.optString("kind")=="research"}.associateWith{
                        NexusNativeResearchContinuation.retainedSummary(it)
                    }
                }
                fun matches(filter:String,job:JSONObject)=NexusNativeJobPresentation.matches(filter,job.optString("state"),
                    job.optBoolean("unreadable"),job.optString("state")=="boundary"&&
                        NexusNativeJobPresentation.followUp(observations[job])!=null)
                val focus=focusedJob
                val filtered=visibleJobs.filter{job->
                    if(showingTraining)focus!=null&&job.optString("id")==focus&&job.optString("kind") in setOf("acquisition","creator")
                    else if(focus!=null)job.optString("id")==focus else matches(jobFilter,job)
                }
                if(showingTraining){
                    if(jobsLoaded&&filtered.isEmpty())Text("This saved training is no longer available. Open Train again.")
                }else if(focus!=null){
                    Text("Selected operation · "+focus.take(12))
                    if(jobsLoaded&&filtered.isEmpty())Text("This retained operation is no longer available.")
                    TextButton(onClick={focusedJob=null;jobFilter=NexusNativeJobPresentation.ALL;jobLimit=12}){Text("All operations")}
                }
                if(researchOnly&&jobsLoaded&&visibleJobs.isEmpty())Text("No retained research investigations.")
                if(!showingTraining)FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    for(filter in NexusNativeJobPresentation.filters){
                        val count=visibleJobs.count{matches(filter,it)}
                        FilterChip(selected=focus==null&&jobFilter==filter,onClick={focusedJob=null;jobFilter=filter;jobLimit=12},
                            label={Text(filter+" "+count)})
                    }
                }
                if(!showingTraining&&backgroundJobs.isNotEmpty()&&filtered.isEmpty())Text("No jobs in this view.")
                if(!showingTraining&&backgroundJobs.isNotEmpty()){
                val selected=backgroundJobs.filter{it.optString("id") in batchSelection}
                val resumeSelected=selected.isNotEmpty()&&selected.size==batchSelection.size&&
                    selected.all{NexusNativeAcquisitionJobs.batchEligible(it,"resume")}&&
                    selected.map{it.optString("family")}.distinct().size==selected.size
                val pauseSelected=selected.isNotEmpty()&&selected.size==batchSelection.size&&
                    selected.all{NexusNativeAcquisitionJobs.batchEligible(it,"pause")}
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    TextButton(enabled=!foregroundBusy&&!batchBusy&&resumeSelected,onClick={batchConfirm="resume"}){Text("Resume selected ("+selected.size+")")}
                    TextButton(enabled=!foregroundBusy&&!batchBusy&&pauseSelected,onClick={batchConfirm="pause"}){Text("Pause selected")}
                    if(batchSelection.isNotEmpty())TextButton(enabled=!batchBusy,onClick={batchSelection=emptySet()}){Text("Clear")}
                }
                batchResult?.let{result->
                    for(id in result.keys()){
                        val row=result.getJSONObject(id)
                        val target=backgroundJobs.firstOrNull{it.optString("id")==id}
                        Text((target?.optString("targetNamespace")?.takeIf{it.isNotBlank()}?:id.take(12))+
                            ": "+row.optString("error",row.optString("state")),
                            color=if(row.has("error"))MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    }
                }
                Text("Actual signed journals own progress. Pausing interrupts the current slice; resuming inspects it before advancing. Stopping is confirmed only by a native cancellation receipt.")
                if(!showingTraining)TextButton(enabled=!foregroundBusy,onClick={
                    scope.launch{
                        try{
                            val failures=withContext(Dispatchers.IO){NexusNativeAcquisitionJobs.recover(applicationContext)}
                            backgroundJobs=withContext(Dispatchers.IO){NexusNativeAcquisitionJobs.displayRecords(applicationContext)}
                            error=failures.joinToString("\n")
                        }catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){error=e.message?:"Continuation scheduling recovery unavailable"}
                    }
                }){Text("Recover queued work")}
                filtered.take(jobLimit).forEach{job->
                    val id=job.getString("id");val state=job.getString("state")
                    ElevatedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                                if(!showingTraining&&(NexusNativeAcquisitionJobs.batchEligible(job,"resume")||NexusNativeAcquisitionJobs.batchEligible(job,"pause")))
                                    Checkbox(checked=id in batchSelection,enabled=!batchBusy&&(id in batchSelection||batchSelection.size<16),onCheckedChange={
                                        batchSelection=if(it)batchSelection+id else batchSelection-id
                                    })
                                Column(Modifier.weight(1f)){
                                    Text(NexusNativeJobPresentation.title(job),style=MaterialTheme.typography.titleMedium)
                                    Text(job.optString("targetNamespace").ifBlank{job.getString("namespace")})
                                    job.optString("targetDerivative").takeIf{it.isNotBlank()}?.let{Text(it+" · exact retained target")}
                                    job.optJSONObject("evidenceSummary")?.let{evidence->
                                        Text("Evidence locations: "+evidence.optLong("construction")+" construction · "+
                                            evidence.optLong("development")+" development · "+evidence.optLong("sealed")+" sealed")
                                    }
                                }
                            }
                            Text(when{
                                 state=="withdrawn"->"Start request withdrawn before dispatch; no native cancellation attempted"
                                 job.optString("mode")=="cancel"&&state!="cancelled"->"Cancellation requested · "+state
                                 job.optString("mode")=="start"->"Start pending · "+state
                                 else->state
                             })
                            val observation=if(job.optString("kind")=="research")observations[job] else job.optJSONObject("receipt")
                            observation?.let{NexusNativeReceiptCard(it)}
                            if(job.optString("kind")=="research"&&job.has("receipt")&&observation==null)
                                Text("This summary doesn’t match the investigation. Reopen its native journal to refresh.")
                            if(state=="boundary")Text(if(observations[job]?.opt("reviewReady")==true)
                                "Last observation: roster ready for review. Reopen signed state before deciding."
                                else "Reached the native stage boundary. No new publication or acceptance is implied.")
                            job.optString("error").takeIf{it.isNotBlank()}?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                            if(!job.optBoolean("unreadable")&&!batchBusy)FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                if(state in setOf("queued","running","waiting"))
                                    TextButton(enabled=!foregroundBusy,onClick={changeJob{NexusNativeAcquisitionJobs.pause(applicationContext,id)}}){Text("Pause")}
                                if(state in setOf("paused","blocked","waiting"))
                                    TextButton(enabled=!foregroundBusy,onClick={changeJob{NexusNativeAcquisitionJobs.resume(applicationContext,id)}}){Text("Resume")}
                                if(state !in setOf("cancelled","withdrawn")&&!(job.optString("kind")=="production"&&state=="boundary")&&
                                    !(job.optString("kind")=="research"&&(job.has("researchReviewedAction")||job.optJSONObject("receipt")?.has("submissionPin")==true)))TextButton(enabled=!foregroundBusy,onClick={stopJobId=id}){Text("Stop job")}
                            }
                            if(!job.optBoolean("unreadable")&&state in setOf("paused","blocked","waiting")&&
                                (!showingTraining||state=="blocked"))
                                TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={inspectAccess(id)}){
                                    Text(if(showingTraining)"Check access for this training" else "Repair document access")
                                }
                            if(!job.optBoolean("unreadable")){
                                if(job.optString("kind")=="research"){
                                    val choice=remember(job){NexusNativeResearchContinuation.reviewRequest(job)}
                                    if(choice!=null){
                                        val next=choice.action
                                        TextButton(enabled=!foregroundBusy&&!batchBusy&&(next!="admit"||job.optBoolean("canonicalAdmissionGranted")),onClick={
                                            reviewedResearch=choice
                                        }){Text(if(next=="learn")"Continue signed submission" else "Continue authorized K07 admission")}
                                        if(next=="admit"&&!job.optBoolean("canonicalAdmissionGranted"))
                                            Text("Separate canonical admission authority required.")
                                    }
                                    TextButton(enabled=!foregroundBusy&&!batchBusy&&state !in setOf("queued","running","waiting"),onClick={
                                        startActivity(android.content.Intent(this@NexusNativeAcquisitionActivity,NexusNativeResearchActivity::class.java)
                                            .putExtra(NexusNativeResearchActivity.EXTRA_JOB,id))
                                    }){Text("Open retained native research")}
                                }else if(job.optString("kind")=="collection"){
                                    job.optJSONObject("receipt")?.let{result->
                                        Text("Native roster entries: "+result.optLong("entries"))
                                        val counts=result.optJSONObject("counts")
                                        if(counts!=null)Text(counts.keys().asSequence().map{it+": "+counts.optLong(it)}.joinToString(" · "))
                                        Text(if(result.optBoolean("approvedSubsetComplete"))"Approved subset independently verified"
                                            else "Approved subset not yet independently verified")
                                        if(result.optBoolean("approvedSubsetComplete")){
                                            if(result.optBoolean("publishedKnowledgeRetained")){
                                                Text(result.optLong("retainedCharacterFiles").toString()+" saved Character files are available in File Creator and Knowledge selection.")
                                                val exact=result.optJSONObject("retainedCharacterFile")
                                                if(exact!=null&&result.optLong("retainedCharacterFiles")==1L)Button(enabled=!foregroundBusy&&!batchBusy,onClick={
                                                    run{signal->
                                                        val opening=withContext(Dispatchers.IO){
                                                            signal.throwIfCanceled()
                                                            val row=NexusKnowledgeFiles.resolve(applicationContext,exact.getString("namespace"),exact.getString("sha256"))
                                                            require(row.getString("profile")=="K01"&&row.getString("revision")==exact.getString("revision")&&
                                                                NexusCharacterReceipt.identity(row)==exact.getString("identity"))
                                                            NexusKnowledgeFiles.opening(applicationContext,row)
                                                        }
                                                        signal.throwIfCanceled();startActivity(opening)
                                                    }
                                                }){Text("Open saved Character")}
                                                else TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={
                                                    startActivity(NexusExecutableResultsActivity.characterHistory(this@NexusNativeAcquisitionActivity))
                                                }){Text("Open Character library")}
                                            }
                                            else if(state=="boundary")TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={
                                                changeJob{NexusNativeAcquisitionJobs.retainCompletedCollection(applicationContext,id)}
                                            }){Text("Retain saved Characters in File Creator")}
                                            else Text("Retaining the independently verified Character files in the Knowledge library.")
                                        }
                                        val reviewedPage=if(state=="blocked"&&result.has("entryPage"))
                                            remember(job){runCatching{NexusNativeCollectionContinuation.reviewedPage(job)}.getOrNull()} else null
                                        val reviewedGeneration=job.optLong("generation")
                                        if(state=="blocked"&&result.has("entryPage")&&reviewedPage==null)
                                            Text("The saved entries are unavailable. Resume to inspect the exact native journal again.")
                                        reviewedPage?.raw?.optJSONArray("entries")?.let{entries->
                                            for(i in 0 until entries.length()){
                                                val item=entries.optJSONObject(i)
                                                val identity=item?.opt("identity") as? String
                                                val itemState=item?.opt("status") as? String
                                                if(item==null||identity.isNullOrBlank()||itemState.isNullOrBlank()){
                                                    Text("Entry "+(i+1)+" is unavailable. Reopen the retained journal.")
                                                    continue
                                                }
                                                if(itemState !in setOf("associated","unchanged","retired")){
                                                    Text(identity+" · "+itemState)
                                                    item.optString("reason").takeIf{it.isNotBlank()&&it!="null"}?.let{Text(it)}
                                                    if(state=="blocked"&&itemState in setOf("unavailable","conflict","paused"))
                                                        TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={
                                                            run(allowDuringBackground=true){_->withContext(Dispatchers.IO){
                                                                NexusNativeAcquisitionJobs.retryCollectionEntry(applicationContext,id,
                                                                    reviewedGeneration,reviewedPage.pin,identity)
                                                            }}
                                                        }){Text("Retry "+identity)}
                                                }
                                            }
                                            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                                if(reviewedPage.start!=null)TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={
                                                    run(allowDuringBackground=true){signal->withContext(Dispatchers.IO){
                                                        NexusNativeAcquisitionJobs.collectionEntryPage(applicationContext,id,
                                                            reviewedGeneration,reviewedPage.pin,true,signal)
                                                    }}
                                                }){Text("First entries")}
                                                if(reviewedPage.next!=null)TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={
                                                    run(allowDuringBackground=true){signal->withContext(Dispatchers.IO){
                                                        NexusNativeAcquisitionJobs.collectionEntryPage(applicationContext,id,
                                                            reviewedGeneration,reviewedPage.pin,false,signal)
                                                    }}
                                                }){Text("Next entries")}
                                            }
                                        }
                                    }
                                    TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={
                                        startActivity(android.content.Intent(this@NexusNativeAcquisitionActivity,NexusNativeResearchActivity::class.java)
                                            .putExtra(NexusNativeResearchActivity.EXTRA_JOB,job.getString("parentResearchId")))
                                    }){Text("Inspect original research")}
                                }else if(job.optString("kind")=="production"){
                                    Text(job.optString("job"),style=MaterialTheme.typography.bodySmall)
                                    TextButton(enabled=!foregroundBusy&&!batchBusy&&state !in setOf("queued","running","waiting"),onClick={
                                        startActivity(android.content.Intent(this@NexusNativeAcquisitionActivity,NexusNativeAsterionActivity::class.java)
                                            .putExtra(NexusNativeAsterionActivity.EXTRA_PRODUCTION_JOB,id))
                                    }){Text("Open exact production journal")}
                                }else if(!showingTraining||state=="boundary")
                                    TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={restore(id)}){
                                        Text(if(showingTraining)"Review this saved outcome" else "Open exact file controls")
                                    }
                            }
                        }
                    }
                }
                if(filtered.size>jobLimit)TextButton(onClick={jobLimit+=12}){Text("Show more jobs")}
                }
            }
            if(pane=="configure"&&!researchOnly){
            if(backgroundActive){
                Text("This exact native family is already active. Its signed progress is retained in Jobs.")
                TextButton(onClick={pane="jobs"}){Text("View active work")}
                TextButton(enabled=!foregroundBusy&&!batchBusy,onClick={resetConfiguration()}){Text("Configure a different operation")}
            }
            Text(when(privateProfile){
                "E01","E02"->"Prepare the complete Artwork generator from the actual verified Library, with independent development and review. A component study is not a production Artwork generator."
                "K01"->"Create a Character directly with E09. Save the independently reviewed file first; Identification registration follows separately."
                "K02"->"Create a Methodology directly with E09. Written documents and comparative originals are different acquisition paths; written Methodology does not need image pairs."
                "K03"->"Create a complete Theme directly with E09, from its approved original references and construction objective. No earlier Theme is required."
                "K04"->"Create a complete Art Style directly with E09 from its approved illustration corpus and visual grammar acquisition objective. No earlier Theme, Character or Art Style is required."
                "K05"->"Create independent Artist musical grammar, audible studies, creative eras and the attributed vocal package from approved source works."
                "K06"->"Create an independent Motion from its actual observable sequence or response law, cyclic, finite or responsive. No character or second cycle is required."
                else->"Configure native work once, then start or resume the retained operation. Ordinary Library reading remains independent."
            })
            if(privateMethodology){
                Button(enabled=!busy,onClick={writingPicker.launch(arrayOf("text/plain","text/markdown"))}){
                    Text(if(writtenSource==null)"Choose written Methodology" else "Choose another written Methodology")
                }
                writtenSource?.let{source->
                    Text(source.name+" · "+source.bytes.toString()+" bytes")
                    Text("Original SHA-256 "+source.sha256.take(16)+"…",style=MaterialTheme.typography.bodySmall)
                    if(writtenMatches.isEmpty()&&grant==null)Text("No approved E09 setup currently names this exact document. Select its existing acquisition approval below, or prepare its evidence and Creator setup first.")
                    TextButton(enabled=!busy,onClick={writtenSource=null;writtenMatches=emptyList()}){Text("Return to all Methodology creation methods")}
                }
            }
            Button(enabled=!foregroundBusy&&!batchBusy&&(if(writtenSource!=null)writtenMatches.isNotEmpty() else
                NexusNativeAcquisitionSetups.distinct(backgroundJobs).any{
                    privateProfile==null||it.optString("targetDerivative")==privateProfile
                }),onClick={chooseSetup=true}){Text(when(privateProfile){"E01","E02"->"Use existing Artwork setup";"K01"->"Use existing Character setup";"K02"->"Use existing Methodology setup";"K03"->"Use existing Theme setup";"K04"->"Use existing Art Style setup";"K05"->"Use existing Artist setup";"K06"->"Use existing Motion setup";else->"Choose retained operation"})}
            if(grant==null||showSetup){
                Button(enabled=!busy,onClick={planPicker.launch(arrayOf("application/json","text/plain"))}){Text("Select exact owner acquisition grant")}
            }else TextButton(enabled=!busy,onClick={showSetup=true;refresh()}){Text("Change advanced configuration")}
            grant?.let{g->
                Text(if(creatorGrant!=null)"Operation: construct / refine" else "Operation: acquisition",style=MaterialTheme.typography.titleMedium)
                Text("Target: "+(creatorGrant?.namespace?:g.request.optString("namespace","Not specified"))+" · "+(creatorGrant?.profile?:g.request.optString("derivative","Not specified")))
                Text("Evidence",style=MaterialTheme.typography.titleMedium)
                NexusNativeReceiptDetails(JSONObject().put("job",g.job).put("namespace",g.namespace).put("revision",g.revision),"Grant identity")
                val reviewed=roster
                when{
                    g.evaluationBindings.length()==0->
                        Text("Separate development and sealed evidence must be approved before training.",color=MaterialTheme.colorScheme.error)
                    rosterProblem.isNotBlank()->{
                        Text(rosterProblem,color=MaterialTheme.colorScheme.error)
                        TextButton(enabled=!busy,onClick={rosterRefresh++}){Text("Check the saved originals again")}
                    }
                    reviewed==null->Text("Checking the retained original and independent review references…")
                    else->{
                        Text("${reviewed.construction} construction · ${reviewed.development} development · ${reviewed.sealed} sealed locations")
                        Text("These references match the reviewed setup. Native authority and the independent source-overlap audit still apply.")
                    }
                }
            }
            if(showSetup||grant==null||local==null||key==null){
            Text("Native working package",style=MaterialTheme.typography.titleMedium)
            val expectedName=grant?.let{NexusNativeMigration.exactWorkingName("E09",it.revision)}
            files.filter{it.name==expectedName}.forEach{f->Row{
                RadioButton(selected=local==f,enabled=!busy,onClick={retainedSetupId=null;local=f;sourcePackageUri=null;authorized=false;receipt=null;creatorReceipt=null;retained=null;creatorHistory=null})
                Text(f.name,Modifier.padding(top=14.dp))
            }}
            TextButton(enabled=!busy,onClick={refresh()}){Text("Refresh working packages")}
            TextButton(enabled=!busy&&grant!=null,onClick={packagePicker.launch(arrayOf("*/*"))}){Text("Adopt verified portable E09 as working package")}
            if(grant!=null&&local!=null)TextButton(enabled=!busy,onClick={originalPicker.launch(arrayOf("*/*"))}){
                Text("Verify linked E09 original · read only")
            }
            if(checkedOriginal.isNotBlank())Text(checkedOriginal)
            Button(enabled=!busy,onClick={keyPicker.launch(arrayOf("*/*"))}){Text(if(key==null)"Select owner signing key" else "Change selected signing key")}
            TextButton(enabled=!busy,onClick={depsPicker.launch(arrayOf("*/*"))}){Text("Cooperating native files ("+dependencies.size+")")}
            if(grant!=null&&local!=null&&key!=null)TextButton(onClick={showSetup=false}){Text("Hide advanced configuration")}
            }
            if(roster!=null&&local!=null&&key!=null)Text("Start confirms only this producer and the checked original populations.")
            val readyToStart=roster!=null&&local!=null&&key!=null&&sourceGrantUri!=null
            if(readyToStart&&!busy&&creatorGrant==null&&retained==null){
                if(privateArtwork&&grant?.request?.optString("mode")=="original"){
                    Text("After training",style=MaterialTheme.typography.titleMedium)
                    Text(if(targetGrant!=null&&targetKey!=null)"Stage the private signed Artwork for independent review automatically."
                        else "Select the target's existing approval to prepare its private Artwork file when training finishes.",style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={targetGrantPicker.launch(arrayOf("application/json","text/plain"))}){Text(if(targetGrant==null)"Choose candidate approval" else "Change candidate approval")}
                    if(targetGrant!=null)TextButton(onClick={targetKeyPicker.launch(arrayOf("*/*"))}){Text(if(targetKey==null)"Choose its signing key" else "Change its signing key")}
                }
                TextButton(onClick={askRoster("prepare-library")}){Text(if(targetGrant!=null&&targetKey!=null&&privateArtwork)"Save automatic Artwork training setup" else "Save for Library Train")}
            }
            if(preparationNotice.isNotBlank())Text(preparationNotice)
            if(!authorized){
                if(creatorGrant!=null&&creatorKey!=null&&reviewerFile!=null&&creatorGrantUri!=null){
                    Button(enabled=!busy&&readyToStart&&retained?.optBoolean("exactNativeStartConfirmed")==true,onClick={askRoster("start-creator-background")}){Text("Start Creator")}
                    if(retained?.optBoolean("exactNativeStartConfirmed")!=true)Text("Complete or reopen the exact acquisition first.")
                    TextButton(enabled=!busy&&readyToStart,onClick={askRoster("start-acquisition-background")}){Text("Start acquisition prerequisite")}
                }else Button(enabled=!busy&&readyToStart,onClick={askRoster("start-acquisition-background")}){Text("Start acquisition")}
            }
            TextButton(enabled=!busy&&!authorized&&grant!=null&&local!=null&&key!=null,onClick={confirming="authorize"}){Text("Open advanced controls")}
            if(authorized){
                Button(enabled=!busy,onClick={execute("inspect")}){Text("Inspect retained native job")}
                TextButton(enabled=!busy&&roster!=null,onClick={execute("start",approvedRoster=roster)}){Text("Start or reopen one native step")}
                val exactStart=retained?.optBoolean("exactNativeStartConfirmed")==true
                val recovered=retained?.optString("state")!="pending-native-inspection"
                val independent=grant?.evaluationBindings?.length()?.let{it>0}==true
                Button(enabled=!busy&&independent&&sourceGrantUri!=null&&roster!=null,
                    onClick={askRoster(if(exactStart&&recovered)"continue-acquisition" else "start-acquisition-background")}){Text(if(exactStart&&recovered)"Continue acquisition in background" else "Start acquisition in background")}
                TextButton(enabled=!busy&&exactStart&&recovered&&independent,onClick={execute("advance")}){Text("Advance one slice")}
                TextButton(enabled=!busy&&exactStart&&recovered&&independent,onClick={execute("candidate")}){Text("Inspect unaccepted candidate receipt")}
                TextButton(enabled=!busy&&independent,onClick={targetGrantPicker.launch(arrayOf("application/json","text/plain"))}){Text("Select independent private candidate grant")}
                targetGrant?.let{target->
                    Text(target.profile+" · "+target.namespace+" · maximum "+target.maximumBytes+" bytes")
                    TextButton(enabled=!busy,onClick={targetKeyPicker.launch(arrayOf("*/*"))}){Text(if(targetKey==null)"Select target-owner signing key" else "Change target-owner signing key")}
                    Button(enabled=!busy&&exactStart&&recovered&&independent&&targetKey!=null,onClick={confirming="materialize"}){Text("Materialize private signed candidate")}
                }
                TextButton(enabled=!busy&&exactStart,onClick={confirming="cancel"}){Text("Cancel native job")}
                Text("Independent native Creator",style=MaterialTheme.typography.titleMedium)
                TextButton(enabled=!busy&&exactStart&&independent,onClick={creatorGrantPicker.launch(arrayOf("application/json","text/plain"))}){Text("Select frozen Creator and independent review grant")}
                creatorGrant?.let{review->
                    Text(review.profile+" · target "+review.namespace)
                    NexusNativeReceiptDetails(review.reviewer,"Independent reviewer identity")
                    review.raw.optJSONObject("downstream")?.let{downstream->
                        Text("Downstream qualification · ${downstream.getJSONObject("consumers").length()} consuming Executables · ${downstream.getJSONObject("mechanisms").length()} retained mechanisms")
                        NexusNativeReceiptDetails(downstream,"Frozen downstream source identities")
                    }
                    TextButton(enabled=!busy,onClick={creatorKeyPicker.launch(arrayOf("*/*"))}){Text(if(creatorKey==null)"Select target-owner signing key" else "Change target-owner signing key")}
                    TextButton(enabled=!busy,onClick={reviewerPicker.launch(arrayOf("*/*"))}){Text(if(reviewerFile==null)"Select signed independent evaluator" else "Change selected evaluator")}
                    if(review.expectedRevision!=null)TextButton(enabled=!busy,onClick={baselinePicker.launch(arrayOf("*/*"))}){Text("Adopt exact parent into private working target")}
                    val ready=!busy&&creatorKey!=null&&reviewerFile!=null&&exactStart&&independent
                    TextButton(enabled=ready&&roster!=null,onClick={askRoster("creator-start")}){Text("Start or reopen one Creator step")}
                    TextButton(enabled=ready,onClick={executeCreator("inspect")}){Text("Inspect actual signed Creator job")}
                    val canContinue=creatorReceipt?.let{NexusNativeAdvancePolicy.creatorContinues(it)}==true
                     Button(enabled=ready&&sourceGrantUri!=null&&creatorGrantUri!=null&&roster!=null,
                        onClick={askRoster(if(canContinue)"continue-creator" else "start-creator-background")}){Text(if(canContinue)"Continue Creator in background" else "Start Creator in background")}
                    TextButton(enabled=ready&&creatorReceipt?.let{NexusNativeAdvancePolicy.creatorContinues(it)}==true,onClick={executeCreator("advance")}){Text("Advance one Creator slice")}
                    if(creatorReceipt?.optString("phase")=="publication"&&review.target.optBoolean("publicationGrant"))
                        Button(enabled=ready,onClick={confirming="creator-publish"}){Text("Publish exact independently reviewed target")}
                    TextButton(enabled=ready&&creatorReceipt!=null,onClick={confirming="creator-cancel"}){Text("Cancel native Creator")}
                    creatorHistory?.takeIf{creatorReceipt==null}?.let{history->
                        Text(if(history.isNull("pending"))"Historical receipt — inspect current signed state before acting."
                            else "Interrupted "+history.optString("pending")+" — inspect signed journal before retrying.")
                        history.optJSONObject("receipt")?.let{NexusNativeReceiptCard(it)}
                    }
                    creatorReceipt?.let{actual->
                        NexusNativeReceiptCard(actual)
                        actual.optJSONObject("mechanismDiscovery")?.optJSONObject("latestReceipt")
                            ?.optJSONObject("segmentedResponse")?.let{report->
                            Text("Conditional response · ${report.optLong("splitFits")} splits fitted · ${report.optLong("fitAlternatives")} retained for comparison · ${report.optLong("missingBranchCoverage")} missing selection coverage")
                            Text("Cuts use the interval between observed inputs. The true boundary remains unknown."+
                                if(report.optBoolean("boundedEarly"))" The search reached its resource limit." else "")
                        }
                        actual.optJSONObject("pending")?.optJSONObject("failure")?.optJSONObject("representationDiagnosis")
                            ?.takeIf{it.optString("schema")=="asterion.representation-deficiency/1"}?.let{report->
                            val measurements=report.optJSONArray("measurementPriority")
                            val conflicts=report.optJSONArray("conflicts")
                            Text("Unresolved observations · ${conflicts?.length()?:0} pairs agree on declared inputs but disagree on outputs.")
                            if(measurements!=null&&conflicts!=null){
                                for(i in 0 until minOf(8,measurements.length())){
                                    val item=measurements.optJSONObject(i)?:continue
                                    Text("Measure "+item.optString("path").take(160)+" · distinguishes "+item.optInt("additionalContrasts")+" additional pairs")
                                    val witnesses=item.optJSONArray("witnessIndices")?:continue
                                    for(j in 0 until minOf(3,witnesses.length())){
                                        val pair=conflicts.optJSONObject(witnesses.optInt(j,-1))?:continue
                                        val left=pair.optJSONObject("left")?:continue
                                        val right=pair.optJSONObject("right")?:continue
                                        Text(left.optString("id").take(60)+" ("+left.optString("root").take(12)+") and "+
                                            right.optString("id").take(60)+" ("+right.optString("root").take(12)+")")
                                    }
                                }
                            }
                            Text("Still indistinguishable · ${report.optJSONArray("remainingContrastIndices")?.length()?:0}. These measurements need typed evidence and controlled comparison before use.")
                            if(report.optBoolean("prioritySearchInterrupted"))Text("Evidence prioritization stopped at the work limit.")
                            NexusNativeReceiptDetails(report,"All observed distinctions")
                        }
                        actual.optJSONObject("verification")?.optJSONObject("downstream")?.takeIf{it.has("matchedComparisons")}?.let{result->
                            Text("Consumer output changed in "+result.getLong("changedOutputs")+" of "+result.getLong("matchedComparisons")+
                                " matched comparisons. Unmatched attempts · "+result.getLong("unmatchedAttempts"))
                            result.optJSONObject("referenceCases")?.let { measures ->
                                Text("Independent reference floor met in "+measures.getInt("metFloor")+" of "+
                                    measures.getInt("required")+" consumer cases · "+measures.getInt("incomplete")+" incomplete")
                                Text("Each measured case must preserve every labelled outcome and meet its minimum mean gain against every control.")
                            }
                            Text("A changed output alone establishes no improvement. The independent utility verdict still applies.")
                            NexusNativeReceiptDetails(result,"Observed consumer contrasts")
                        }
                        if(actual.optBoolean("published")&&actual.optBoolean("publicationReadbackVerified")&&actual.optString("phase")=="complete"){
                            val g=grant
                            Button(enabled=!busy&&g!=null,onClick={
                                if(g!=null)runCatching{NexusNativeCreator.inspectPublished(this@NexusNativeAcquisitionActivity,g,review,dependencies,actual)}
                                    .onFailure{error=it.message?:"Published file unavailable"}
                            }){Text("Inspect constructed file")}
                            if(review.profile in setOf("K01","K02","K03","K04","K05","K06")){
                                val character=review.profile=="K01"
                                val theme=review.profile=="K03"
                                val style=review.profile=="K04"
                                val artist=review.profile=="K05"
                                val motion=review.profile=="K06"
                                val kind=when{character->"Character";theme->"Theme";style->"Art Style";artist->"Artist";motion->"Motion";else->"Methodology"}
                                val exact=actual.optJSONObject("knowledgeFile")
                                if(exact!=null){
                                    Text(if(character)"Character saved independently. Identification registration is separate."
                                        else if(theme)"Theme saved independently. Open its native systems and complete versions."
                                        else if(style)"Art Style saved independently. Open its visual grammar, studies and variation."
                                        else if(artist)"Artist saved independently. Open musical grammar, playable studies and the vocal package."
                                        else if(motion)"Motion saved independently. Open its native dynamics, interactions and temporal studies."
                                        else "Methodology saved independently. Open its owned rules and Laboratory.")
                                    Button(enabled=!busy,onClick={
                                        run{signal->
                                            val opening=withContext(Dispatchers.IO){
                                                signal.throwIfCanceled()
                                                val row=NexusKnowledgeFiles.resolve(applicationContext,exact.getString("namespace"),exact.getString("sha256"))
                                                require(row.getString("revision")==exact.getString("revision")&&row.getString("profile")==review.profile)
                                                NexusKnowledgeFiles.opening(applicationContext,row)
                                            }
                                            signal.throwIfCanceled();startActivity(opening)
                                        }
                                    }){Text("Open saved "+kind)}
                                }else if(g!=null){
                                    Text(actual.optString(when{character->"characterRetentionPending";theme->"themeRetentionPending";style->"styleRetentionPending";artist->"artistRetentionPending";motion->"motionRetentionPending";else->"methodologyRetentionPending"},
                                        "Save the independently reviewed Knowledge into the ordinary library."))
                                    TextButton(enabled=!busy,onClick={
                                        run{signal->
                                            val row=withContext(Dispatchers.IO){NexusNativeCreator.retainPublishedKnowledge(
                                                applicationContext,g,review,dependencies,actual,signal)}
                                            creatorKey?.let{ownKey->withContext(Dispatchers.IO){
                                                runCatching{NexusKnowledgeEvolution.rememberSigner(applicationContext,row,ownKey)}
                                            }}
                                            creatorReceipt=JSONObject(actual.toString()).put("knowledgeFile",JSONObject()
                                                .put("namespace",row.getString("namespace")).put("revision",row.getString("revision")).put("sha256",row.getString("sha256")))
                                        }
                                    }){Text("Save "+kind+" in File Creator")}
                                }
                            }
                            if(review.profile in setOf("E01","E02","E03","E04","E05")&&g!=null){
                                val kind=when(review.profile){"E03"->"Geometry";"E04"->"Animation";"E05"->"Sound";else->"Artwork"}
                                Text("Independently reviewed "+kind+" file. Use it as the ordinary edition when ready.",style=MaterialTheme.typography.bodySmall)
                                Button(enabled=!busy,onClick={
                                    run{signal->
                                        val edition=withContext(Dispatchers.IO){NexusNativeCreator.retainPublishedArtwork(applicationContext,g,review,dependencies,actual,signal)}
                                        preparationNotice="Reviewed "+kind+" edition available · "+edition.binding.revision.take(12)
                                        startActivity(NexusExecutableLearningActivity.production(this@NexusNativeAcquisitionActivity,review.profile))
                                    }
                                }){Text("Use independently reviewed "+kind)}
                            }
                            TextButton(enabled=!busy,onClick={
                                creatorExportReceipt=actual
                                creatorExportPicker.launch(review.profile+"-"+actual.getString("revision").take(16)+".asterion")
                            }){Text("Export independently reviewed published file")}
                            TextButton(enabled=!busy,onClick={
                                creatorExportReceipt=actual
                                creatorResumePicker.launch(arrayOf("*/*"))
                            }){Text("Resume or verify previous published export")}
                        }
                    }
                }
                if(!exactStart)Text("Start or reopen the exact request to bind this owner grant to the signed native job. Inspect alone does not establish its objective.")
            }
            retained?.let{r->
                Text("Retained host recovery receipt",style=MaterialTheme.typography.titleMedium)
                Text(if(r.optBoolean("selectedScopeMatches"))
                    "Historical receipt for this exact selection; inspect the signed native job to recover live state."
                    else "Historical receipt belongs to a different grant or dependency selection. Reauthorize and inspect; it does not establish current progress.")
                if(r.optString("state")=="pending-native-inspection")
                    Text("Previous operation may have been interrupted. Inspect the native journal before resuming; do not infer its outcome.",color=MaterialTheme.colorScheme.error)
                NexusNativeReceiptCard(r)
            }
            val candidate=receipt?.optJSONObject("privateCandidate")?:retained?.takeIf{it.optBoolean("selectedScopeMatches")}?.optJSONObject("privateCandidate")
            candidate?.let{privateCandidate->
                Text("Private signed candidate · "+privateCandidate.optString("profile"))
                Text("Independent review pending")
                NexusNativeReceiptDetails(privateCandidate,"Candidate identity and evidence")
                val selectedGrant=targetGrant
                Button(enabled=!busy&&selectedGrant!=null,onClick={
                    if(selectedGrant!=null)runCatching{NexusPrivateAcquiredCandidate.inspect(this@NexusNativeAcquisitionActivity,privateCandidate,selectedGrant)}
                        .onFailure{error=it.message?:"Private candidate unavailable"}
                }){Text("Inspect constructed candidate")}
                TextButton(enabled=!busy,onClick={
                    exportReceipt=privateCandidate
                    exportPicker.launch(privateCandidate.getString("profile")+"-"+privateCandidate.getString("id").take(16)+".asterion")
                }){Text("Export new unaccepted review copy")}
                TextButton(enabled=!busy,onClick={
                    exportReceipt=privateCandidate
                    reviewResumePicker.launch(arrayOf("*/*"))
                }){Text("Resume or verify previous review copy")}
                Text("For recovery, select the same previously authorized destination. Different or changed bytes are never overwritten.")
            }
            receipt?.let{r->
                Text("Native result",style=MaterialTheme.typography.titleMedium)
                NexusNativeReceiptCard(r)
            }
            }
            if(foregroundBusy){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={running?.cancel()}){Text("Interrupt current slice")}}
            if(accessMessage.isNotBlank())Text(accessMessage)
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        }
    }
}
