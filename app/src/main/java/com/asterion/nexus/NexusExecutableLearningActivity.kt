package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/** Training updates a permanent application identity. Existing source-specific
 * consent, evidence replay, signed optimizer journals and checkpoint cadence
 * are reused; no file, package signing key or issuance grant is requested. */
class NexusExecutableLearningActivity : ComponentActivity() {
    companion object {
        private const val PRODUCTION="nexus.fixed-production"
        fun production(c:Context,profile:String)=intent(c,profile).putExtra(PRODUCTION,true)
        private const val PROFILE = "nexus.integrated.learning-profile"
        private const val LIBRARY_STUDY = "nexus.integrated.library-study"
        private const val DIRECT_TRAINING = "nexus.integrated.direct-training"
        internal fun training(c:Context,profile:String,project:String?=null,account:String=""):Intent{
            require(NexusExecutableTraining.supports(profile))
            // Project restores an explicit Results view after training; it
            // never acts as acquisition authority or identifies a cloud scope.
            return intent(c,profile,account).putExtra(DIRECT_TRAINING,true).putExtra("project",project)
        }
        private const val TERABOX_ACCOUNT = "nexus.integrated.terabox-account"
        fun libraryStudy(c: Context, profile: String): Intent {
            require(NexusLibraryLearningApproval.supports(profile))
            return intent(c, profile).putExtra(LIBRARY_STUDY, true)
        }
        fun intent(c: Context, profile: String, cloudAccount: String = ""): Intent {
            require(profile in NexusIntegratedExecutables.profiles)
            return Intent(c, NexusExecutableLearningActivity::class.java)
                .putExtra(PROFILE, profile).putExtra(TERABOX_ACCOUNT, cloudAccount)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val profile = intent.getStringExtra(PROFILE)?.takeIf { it in NexusIntegratedExecutables.profiles }
            ?: run { finish(); return }
        val directTraining=intent.getBooleanExtra(DIRECT_TRAINING,false)
        if(directTraining&&!NexusExecutableTraining.supports(profile)){finish();return}
        if(directTraining&&profile !in setOf("E01","E02")){
            val account=intent.getStringExtra(TERABOX_ACCOUNT).orEmpty()
            val project=intent.getStringExtra("project").orEmpty()
            // Every ordinary first-use Train entry reaches the corresponding
            // production learning workflow, never the older fixed component
            // lesson/16-update research intake. Retained study history remains.
            setContent{NexusSkin{
                when(profile){
                    "E03","E06","E09"->NexusSelfTrainingAction(this@NexusExecutableLearningActivity,profile,account){finish()}
                    "E04"->NexusAnimationTrainAction(this@NexusExecutableLearningActivity,account){finish()}
                    "E05"->NexusSoundTrainAction(this@NexusExecutableLearningActivity,account){finish()}
                    "E07"->NexusWritingTrainAction(this@NexusExecutableLearningActivity,account){finish()}
                    "E08"->NexusE08TrainAction(this@NexusExecutableLearningActivity,project){finish()}
                }
            }}
            return
        }
        val writing = if (profile == "E07") androidx.lifecycle.ViewModelProvider(this)[NexusWritingDraft::class.java] else null
        // Learn opens the real authoring form, not a second intermediary
        // screen. A continued Activity keeps its existing editor state.
        val libraryStudy = intent.getBooleanExtra(LIBRARY_STUDY, false)
        val fixedProduction = intent.getBooleanExtra(PRODUCTION, false)
        if(savedInstanceState==null && !fixedProduction && !libraryStudy)writing?.open?.value=true
        val project = intent.getStringExtra("project")
        val cloudAccount = intent.getStringExtra(TERABOX_ACCOUNT).orEmpty()
        val libraryAvailable = NexusLibraryLearningPresentation.supports(profile, project)
        setContent {
            NexusSkin {
                val protected = remember { mutableSetOf<Uri>() }
                val protect: (Uri) -> Unit = { protected.add(it) }
                var libraryLearning by rememberSaveable(profile) { mutableStateOf(false) }
                var cloudTraining by rememberSaveable(profile, cloudAccount) { mutableStateOf(false) }
                val openCloud = { cloudTraining = true }
                if (!fixedProduction && cloudTraining && NexusExecutableTraining.supports(profile)) {
                    NexusLibraryNativeTrainingChoice(this@NexusExecutableLearningActivity, cloudAccount, profile) {
                        cloudTraining = false
                    }
                }
                var completion by remember { mutableIntStateOf(0) }
                fun completed() { completion++ }
                if(directTraining){
                    var artworkComponentStudy by rememberSaveable(profile){mutableStateOf(false)}
                    var firstTrain by rememberSaveable(profile){mutableStateOf(false)}
                    var artworkEnabled by remember(profile){mutableStateOf(profile in setOf("E01","E02")&&NexusArtworkLearning.enabled(applicationContext,profile))}
                    var trainingError by remember{mutableStateOf("")}
                    val trainScope=rememberCoroutineScope()
                    fun train(on:Boolean){
                        trainScope.launch(kotlinx.coroutines.Dispatchers.IO){
                            try{NexusArtworkLearning.set(applicationContext,on,cloudAccount.takeIf{it.isNotBlank()},profile)
                                withContext(kotlinx.coroutines.Dispatchers.Main){artworkEnabled=on;trainingError=""}}
                            catch(e:Exception){withContext(kotlinx.coroutines.Dispatchers.Main){artworkEnabled=NexusArtworkLearning.enabled(applicationContext,profile);trainingError=e.message?:"Training unavailable"}}
                        }
                    }
                    LaunchedEffect(profile){if(profile in setOf("E01","E02")&&!firstTrain){firstTrain=true;train(true)}}
                    Surface(Modifier.fillMaxSize()){
                        Column(Modifier.fillMaxSize().safeDrawingPadding()){
                            Column(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=8.dp),
                                verticalArrangement=Arrangement.spacedBy(4.dp)){
                                TextButton(onClick={finish()}){Text("Back")}
                                Text("Train · "+NexusInitialBaselines.profiles.getValue(profile),
                                    style=MaterialTheme.typography.headlineSmall)
                                if(profile in setOf("E01","E02")){
                                    Text("Artwork learns from your verified Library originals using its full native acquisition.")
                                    var trainingFolder by remember(profile){mutableStateOf(NexusArtworkTrainingFolder.title(applicationContext,profile))}
                                    Text("Training source: $trainingFolder")
                                    Row{
                                        TextButton(onClick={NexusArtworkTrainingFolder.choose(this@NexusExecutableLearningActivity,profile){trainingFolder=NexusArtworkTrainingFolder.title(applicationContext,profile);NexusArtworkLearning.kick(applicationContext,profile)}}){Text("Change folder")}
                                        TextButton(onClick={NexusArtworkTrainingFolder.reset(applicationContext,profile);trainingFolder=NexusArtworkTrainingFolder.title(applicationContext,profile);NexusArtworkLearning.kick(applicationContext,profile)}){Text("Default")}
                                    }
                                    val status by produceState("Checking Artwork learning",Unit){
                                        while(true){value=withContext(kotlinx.coroutines.Dispatchers.IO){NexusArtworkLearning.status(applicationContext,profile)};kotlinx.coroutines.delay(1500)}
                                    }
                                    Text(status,style=MaterialTheme.typography.bodySmall)
                                    if(trainingError.isNotBlank())Text(trainingError,style=MaterialTheme.typography.bodySmall)
                                    Button(onClick={train(!artworkEnabled)}){Text(if(artworkEnabled)"Pause training" else "Train")}
                                    TextButton(onClick={artworkComponentStudy=!artworkComponentStudy}){
                                        Text(if(artworkComponentStudy)"Hide advanced tools" else "Advanced tools")
                                    }
                                    if(artworkComponentStudy){
                                        TextButton(onClick=openCloud){Text("Saved training and progress")}
                                        TextButton(onClick={startActivity(Intent(this@NexusExecutableLearningActivity,NexusNativeAcquisitionActivity::class.java)
                                            .putExtra(NexusNativeAcquisitionActivity.EXTRA_PRIVATE_ARTWORK,true).putExtra(NexusNativeAcquisitionActivity.EXTRA_ARTWORK_PROFILE,profile))}){Text("Import an existing signed training approval")}
                                    }
                                }else{
                                    Text("Choose the approved originals and evidence on this phone. Reviewing files does not start training.")
                                    TextButton(onClick=openCloud){Text("Train from TeraBox")}
                                }
                            }
                            if(profile=="E07"){
                                Box(Modifier.weight(1f).fillMaxWidth()){
                                    NexusFirstWritingPage(protect,retained=checkNotNull(writing),showAdvanced=false){result->
                                        if(result!=null)startActivity(NexusExecutableResultsActivity.intent(
                                            this@NexusExecutableLearningActivity,profile,project))
                                        else finish()
                                    }
                                }
                            }else{
                                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                                    verticalArrangement=Arrangement.spacedBy(8.dp)){
                                    when(profile){
                                        "E01","E02"->{
                                            val summary by produceState<String?>(null){value=withContext(kotlinx.coroutines.Dispatchers.IO){NexusArtworkLearning.populationSummary(applicationContext,profile)}}
                                            summary?.let{Text(it)}
                                            Text("Nexus initializes and trains this executable directly from the selected Library. Learning continues in the background while enabled.")
                                        }
                                        "E03","E04"->NexusSpatialIntakeUi(profile,protect,::completed)
                                        "E05"->NexusSoundIntakeUi(protect,::completed,integrated=true)
                                        "E06"->NexusVoiceIntakeUi(protect,::completed,integrated=true)
                                        "E08"->NexusRecognitionIntakeUi(protect,::completed)
                                    }
                                    if(completion>0)TextButton(onClick={
                                        startActivity(NexusExecutableResultsActivity.intent(this@NexusExecutableLearningActivity,profile,project))
                                    }){Text("Open Results")}
                                }
                            }
                        }
                    }
                } else if (libraryStudy) {
                    if (libraryAvailable && !fixedProduction) {
                        NexusLibraryLearningPage(this@NexusExecutableLearningActivity, profile, openCloud) { finish() }
                    } else Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Train from Library", style = MaterialTheme.typography.headlineSmall)
                            Text("Study of originals already on this phone is unavailable for this tool.")
                            if(NexusExecutableTraining.supports(profile))TextButton(onClick = openCloud) { Text("Train from TeraBox") }
                            TextButton(onClick = { finish() }) { Text("Back to Library") }
                        }
                    }
                } else if(fixedProduction){
                    Surface(Modifier.fillMaxSize()){
                        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                            verticalArrangement=Arrangement.spacedBy(12.dp)){
                            TextButton(onClick={finish()}){Text("‹  Workspace")}
                            Text(NexusInitialBaselines.profiles.getValue(profile),style=MaterialTheme.typography.headlineSmall)
                            if(profile=="E07")NexusEntailmentUi() else NexusScopedOperationsUi(profile,true,intent.getStringExtra("project"))
                            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusExecutableLearningActivity,profile,intent.getStringExtra("project")))}){Text("Open Results")}
                        }
                    }
                } else if (libraryAvailable && libraryLearning) {
                    NexusLibraryLearningPage(this@NexusExecutableLearningActivity, profile, openCloud) { libraryLearning = false }
                } else if (writing != null && writing.open.value) {
                    val original: @Composable () -> Unit = {
                        NexusFirstWritingPage(protect, retained = writing) { result ->
                            writing.open.value = false
                            if (result != null) completed()
                        }
                    }
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                            TextButton(onClick = openCloud) { Text("Train from TeraBox") }
                            if (libraryAvailable) NexusLibraryLearningEntry { libraryLearning = true }
                        }
                        Box(Modifier.weight(1f)) { original() }
                    }
                } else Surface(Modifier.fillMaxSize()) {
                    var advanced by rememberSaveable(profile){mutableStateOf(false)}
                    val scroll = rememberScrollState()
                    LaunchedEffect(completion) { if (completion > 0) scroll.scrollTo(0) }
                    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(scroll)
                        .padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(onClick = { finish() }) { Text("‹  Workspace") }
                        Text("Learn · "+NexusInitialBaselines.profiles.getValue(profile),
                            style = MaterialTheme.typography.headlineSmall)
                        if(NexusExecutableTraining.supports(profile))TextButton(onClick = openCloud) { Text("Train from TeraBox") }
                        if (libraryAvailable) NexusLibraryLearningEntry { libraryLearning = true }
                        val next: @Composable () -> Unit = {
                            NexusFirstUsePanel(profile, project, idle = true, inLearning = true, completed = completion) { usable ->
                                val host = this@NexusExecutableLearningActivity
                                host.startActivity(Intent(host, NexusNativeAsterionActivity::class.java)
                                    .setData(NexusPrivateReviewSource.uri(host, usable.binding))
                                    .putExtra("project", project)
                                    .putExtra("title", NexusInitialBaselines.profiles.getValue(profile)))
                            }
                        }
                        if(completion>0)next()
                        when (profile) {
                            "E01", "E02" -> Button(onClick={
                                startActivity(training(this@NexusExecutableLearningActivity,profile,project,cloudAccount))
                            }){Text("Train from selected Library originals")}
                            "E03", "E04" -> NexusSpatialIntakeUi(profile, protect, ::completed)
                            "E05" -> NexusSoundIntakeUi(protect, ::completed, integrated = true)
                            "E06" -> NexusVoiceIntakeUi(protect, ::completed, integrated = true)
                            "E07" -> Button(onClick = { requireNotNull(writing).open.value = true }) { Text("Writing originals and resume") }
                            "E08" -> NexusRecognitionIntakeUi(protect, ::completed)
                            "E09" -> NexusCreatorIntakeUi(protect, ::completed)
                        }
                        if(completion==0)next()
                        HorizontalDivider()
                        OutlinedButton(onClick={advanced=!advanced}){
                            Text(if(advanced)"Hide advanced options" else "Advanced options")
                        }
                        if(advanced){
                            NexusEditionBudgetUi(profile)
                            if(profile!="E07"&&NexusIntegratedExecutables.scopedCapability(profile)!=null)
                                NexusScopedOperationsUi(profile)
                            NexusComponentFocus(profile)
                            NexusArchitectureGrowthUi(profile)
                            NexusLearningExperimentUi(profile)
                            NexusPortableLearningUi(profile)
                            if(profile in setOf("E01","E02"))NexusImageComparisonUi(profile)
                            else if(profile!="E07")NexusProbeUi(profile)
                        }
                    }
                }
            }
        }
    }
}
