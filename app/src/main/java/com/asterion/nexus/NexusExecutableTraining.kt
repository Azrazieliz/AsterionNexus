package com.asterion.nexus

import android.app.Activity
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue

/** Ordinary entry follows actual foreground native recipes, not names in the
 * pack. Creator issuance and its special acquisition path are not a Train tab. */
internal object NexusExecutableTraining {
    fun supports(profile:String):Boolean=when(profile){
        "E07","E09"->true // Independent local learning routes.
        "E01","E02","E03","E04","E05","E06","E08"->NexusFullAcquisition.route(profile)!=null
        else->false
    }

    internal fun useCloudIntake(profile:String,account:String)=profile in setOf("E03","E04","E05")||account.isNotBlank()&&profile !in setOf("E01","E02","E09")

    fun matches(profile:String?,derivative:String):Boolean=
        profile==null||profile!="E09"&&supports(profile)&&profile==derivative

    fun title(profile:String?):String=
        if(profile==null)"Train from TeraBox"
        else "Train from TeraBox · "+NexusInitialBaselines.profiles.getValue(profile)
}

/** A selected cloud context goes straight to its exact profile scopes; without
 * one, go straight to the executable's input form, never the Learn dashboard. */
@Composable
internal fun NexusExecutableTrainingChoice(host:Activity,profile:String,account:String="",project:String="",onClose:()->Unit){
    if(!NexusExecutableTraining.supports(profile))return
    if(profile=="E08"){
        NexusE08TrainAction(host,project,onClose)
        return
    }
    if(profile=="E07"){
        NexusWritingTrainAction(host,account,onClose)
        return
    }
    if(profile=="E06"||profile=="E09"){
        NexusSelfTrainingAction(host,profile,account,onClose)
        return
    }
    if(profile=="E05"){
        NexusSoundTrainAction(host,account,onClose)
        return
    }
    if(profile=="E04"){
        NexusAnimationTrainAction(host,account,onClose)
        return
    }
    if(profile=="E03"){
        NexusSelfTrainingAction(host,profile,account,onClose)
        return
    }
    if(NexusExecutableTraining.useCloudIntake(profile,account)){
        // The small legacy Geometry lesson is not general-model training.
        // Reopen the actual native corpus-learning scope instead.
        NexusLibraryNativeTrainingChoice(host,account,profile,onClose)
        return
    }
    val close by rememberUpdatedState(onClose)
    var failed by remember(host,profile,project){mutableStateOf(false)}
    LaunchedEffect(host,profile,project,account){
        if(!host.isFinishing&&!host.isDestroyed){
            try{
                host.startActivity(NexusExecutableLearningActivity.training(host,profile,project.takeIf{it.isNotBlank()},account))
                close()
            }catch(_:Exception){failed=true}
        }
    }
    if(failed)AlertDialog(onDismissRequest=onClose,title={Text("Couldn’t open Train")},
        text={Text("Reopen the selected executable and try again. Training did not start.")},
        confirmButton={TextButton(onClick=onClose){Text("Close")}})
}
