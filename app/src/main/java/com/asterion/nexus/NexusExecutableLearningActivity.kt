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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Training updates a permanent application identity. Existing source-specific
 * consent, evidence replay, signed optimizer journals and checkpoint cadence
 * are reused; no file, package signing key or issuance grant is requested. */
class NexusExecutableLearningActivity : ComponentActivity() {
    companion object {
        private const val PRODUCTION="nexus.fixed-production"
        fun production(c:Context,profile:String)=intent(c,profile).putExtra(PRODUCTION,true)
        private const val PROFILE = "nexus.integrated.learning-profile"
        fun intent(c: Context, profile: String): Intent {
            require(profile in NexusIntegratedExecutables.profiles)
            return Intent(c, NexusExecutableLearningActivity::class.java).putExtra(PROFILE, profile)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val profile = intent.getStringExtra(PROFILE)?.takeIf { it in NexusIntegratedExecutables.profiles }
            ?: run { finish(); return }
        val writing = if (profile == "E07") androidx.lifecycle.ViewModelProvider(this)[NexusWritingDraft::class.java] else null
        // Learn opens the real authoring form, not a second intermediary
        // screen. A continued Activity keeps its existing editor state.
        if(savedInstanceState==null && !intent.getBooleanExtra(PRODUCTION,false))writing?.open?.value=true
        val project = intent.getStringExtra("project")
        val privateStudyAvailable=NexusLibraryLearningPresentation.supports(profile,project)
        val productionOnly = intent.getBooleanExtra(PRODUCTION,false)
        setContent {
            NexusSkin {
                // Initial composition is deliberately silent. Only the matching
                // native linkage proof, obtained off main, can reveal the entry.
                val wholeLibraryAvailable by produceState<Boolean?>(null,profile,project,productionOnly) {
                    value = if (!productionOnly && project.isNullOrEmpty() && NexusLibraryLearningApproval.supports(profile)) {
                        withContext(Dispatchers.IO) {
                            NexusWholeLibraryLearningDriver.primeAvailability(profile) &&
                                NexusWholeLibraryReviewPresentation.supported(profile,project)
                        }
                    } else false
                }
                val protected = remember { mutableSetOf<Uri>() }
                val protect: (Uri) -> Unit = { protected.add(it) }
                var privateStudy by rememberSaveable(profile) { mutableStateOf(false) }
                var wholeLibraryReview by rememberSaveable(profile) { mutableStateOf(false) }
                var completeImageLesson by rememberSaveable(profile) { mutableStateOf(false) }
                var completion by remember { mutableIntStateOf(0) }
                fun completed() { completion++ }
                if(productionOnly){
                    Surface(Modifier.fillMaxSize()){
                        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                            verticalArrangement=Arrangement.spacedBy(12.dp)){
                            TextButton(onClick={finish()}){Text("‹  Workspace")}
                            Text(NexusInitialBaselines.profiles.getValue(profile),style=MaterialTheme.typography.headlineSmall)
                            if(profile=="E07")NexusEntailmentUi() else NexusScopedOperationsUi(profile,true,intent.getStringExtra("project"))
                            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusExecutableLearningActivity,profile,intent.getStringExtra("project")))}){Text("Open Results")}
                        }
                    }
                } else if (wholeLibraryReview && wholeLibraryAvailable == null) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(18.dp),
                            verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            TextButton(onClick={wholeLibraryReview=false}) { Text("‹  Learn") }
                            Text("Checking Library learning support…")
                        }
                    }
                } else if (wholeLibraryAvailable == true && wholeLibraryReview) {
                    NexusWholeLibraryReviewPage(this@NexusExecutableLearningActivity,profile,
                        onFullVisualLesson={wholeLibraryReview=false;completeImageLesson=true},
                        onExit={wholeLibraryReview=false})
                } else if (privateStudyAvailable && privateStudy) {
                    NexusLibraryLearningPage(this@NexusExecutableLearningActivity,profile) { privateStudy=false }
                } else if (writing != null && writing.open.value) {
                    NexusFirstWritingPage(protect,retained=writing) { result ->
                        writing.open.value=false
                        if(result!=null)completed()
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
                        if(wholeLibraryAvailable == true && !completeImageLesson) {
                            Button(onClick={wholeLibraryReview=true},modifier=Modifier.fillMaxWidth()) {
                                Text("Train from Library")
                            }
                        }
                        if(completeImageLesson) {
                            TextButton(onClick={completeImageLesson=false}) { Text("Show all learning options") }
                        }
                        val next: @Composable () -> Unit = {
                            NexusFirstUsePanel(profile, project, idle = true, inLearning = true, completed = completion) { usable ->
                                val host = this@NexusExecutableLearningActivity
                                host.startActivity(Intent(host, NexusNativeAsterionActivity::class.java)
                                    .setData(NexusPrivateReviewSource.uri(host, usable.binding))
                                    .putExtra("project", project)
                                    .putExtra("title", NexusInitialBaselines.profiles.getValue(profile)))
                            }
                        }
                        // A completed component is not a completed full-lesson state.
                        // Present the existing exact edition/reopening action first if one exists.
                        val nextFirst=completion>0 || completeImageLesson
                        if(nextFirst)next()
                        when (profile) {
                            "E01", "E02" -> NexusVisualIntakeUi(profile, protect, ::completed)
                            "E03", "E04" -> NexusSpatialIntakeUi(profile, protect, ::completed)
                            "E05" -> NexusSoundIntakeUi(protect, ::completed, integrated = true)
                            "E06" -> NexusVoiceIntakeUi(protect, ::completed, integrated = true)
                            "E07" -> Button(onClick = { requireNotNull(writing).open.value = true }) { Text("Writing originals and resume") }
                            "E08" -> NexusRecognitionIntakeUi(protect, ::completed)
                            "E09" -> NexusCreatorIntakeUi(protect, ::completed)
                        }
                        if(!nextFirst)next()
                        HorizontalDivider()
                        OutlinedButton(onClick={advanced=!advanced}){
                            Text(if(advanced)"Hide advanced options" else "Advanced options")
                        }
                        if(advanced){
                            if(privateStudyAvailable) {
                                OutlinedButton(onClick={privateStudy=true}) { Text("Private visual study") }
                            }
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
