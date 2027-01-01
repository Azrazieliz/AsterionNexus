package com.asterion.nexus

import android.app.Activity
import androidx.compose.runtime.Composable

/** Old ordinary deep links reopen the same creative surface. Signed and
 * measured operator tasks retain their own explicit non-ordinary routes. */
@Composable
internal fun NexusWritingStudio(host:Activity,pin:NexusPrivateReviewSource.Binding,project:String,signedTask:()->Unit){
    NexusAstraWriting(host,project,{
        host.startActivity(NexusExecutableLearningActivity.training(host,"E07",project.takeIf{it.isNotBlank()}))
    },selectedPin=pin)
}
