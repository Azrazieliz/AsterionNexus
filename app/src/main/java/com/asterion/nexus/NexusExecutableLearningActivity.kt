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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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
        setContent {
            NexusSkin {
                val protected = remember { mutableSetOf<Uri>() }
                val protect: (Uri) -> Unit = { protected.add(it) }
                var writing by remember { mutableStateOf(profile == "E07") }
                if(intent.getBooleanExtra(PRODUCTION,false)){
                    Surface(Modifier.fillMaxSize()){
                        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                            verticalArrangement=Arrangement.spacedBy(12.dp)){
                            TextButton(onClick={finish()}){Text("‹  Workspace")}
                            Text(NexusInitialBaselines.profiles.getValue(profile),style=MaterialTheme.typography.headlineSmall)
                            if(profile=="E07")NexusEntailmentUi() else NexusScopedOperationsUi(profile,true,intent.getStringExtra("project"))
                            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusExecutableLearningActivity,profile,intent.getStringExtra("project")))}){Text("Open Results")}
                        }
                    }
                } else if (writing) {
                    NexusFirstWritingPage(protect) { writing = false }
                } else Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
                        .padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(onClick = { finish() }) { Text("‹  Workspace") }
                        Text("Train " + NexusInitialBaselines.profiles.getValue(profile),
                            style = MaterialTheme.typography.headlineSmall)
                        Text("Approve originals and learning limits. Nexus retains the intelligence’s identity and the last usable learned state while saving progress.")
                        if(profile!="E07"&&NexusIntegratedExecutables.scopedCapability(profile)!=null)
                            NexusScopedOperationsUi(profile)
                        NexusComponentFocus(profile)
                        NexusArchitectureGrowthUi(profile)
                        NexusEditionBudgetUi(profile)
                        NexusLearningExperimentUi(profile)
                        NexusPortableLearningUi(profile)
                        if(profile in setOf("E01","E02"))NexusImageComparisonUi(profile)
                        else if(profile!="E07")NexusProbeUi(profile)
                        when (profile) {
                            "E01", "E02" -> NexusVisualIntakeUi(profile, protect) { }
                            "E03", "E04" -> NexusSpatialIntakeUi(profile, protect) { }
                            "E05" -> NexusSoundIntakeUi(protect) { }
                            "E06" -> NexusVoiceIntakeUi(protect) { }
                            "E07" -> Button(onClick = { writing = true }) { Text("Writing originals and resume") }
                            "E08" -> NexusRecognitionIntakeUi(protect) { }
                            "E09" -> NexusCreatorIntakeUi(protect)
                        }
                        Text("Interrupted runs resume from their signed checkpoints after the same originals are approved again.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
