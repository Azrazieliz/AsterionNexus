package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** A single Train action uses the actual inherited Library connection.
 * Source preparation is not numerical acquisition; only an independently
 * approved, prepared full E03 run can enter the actual optimizer. */
internal object NexusGeometryTraining {
    data class Status(val account:String?,val message:String,val job:String?=null,val needsChoice:Boolean=false)
    fun advance(c:Context,selectedAccount:String,signal:CancellationSignal):Status{
        signal.throwIfCanceled()
        val source=NexusLibraryNativeTraining.exactSource(selectedAccount,
            NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
            ?:return Status(null,"No single readable original-model Library connection is available.",needsChoice=true)
        val available=NexusLibraryNativeTraining.available(c,source.account,signal,"E03")
        val prepared=available.prepared
        if(prepared.size==1&&available.choices.isEmpty()&&available.started.isEmpty()){
            val job=NexusLibraryPreparedTraining.dispatch(c,prepared.single(),signal)
            return Status(source.account,"Full Geometry training queued",job)
        }
        if(available.started.isNotEmpty()){
            return Status(source.account,"A retained Geometry training run is available.",needsChoice=true)
        }
        if(prepared.isNotEmpty()||available.choices.isNotEmpty()||available.saved.isNotEmpty()){
            return Status(source.account,"Choose the retained full Geometry training run.",needsChoice=true)
        }
        val preparation=available.preparation
        if(preparation!=null){
            NexusLibraryNativeTraining.prepare(c,preparation)
            return Status(source.account,"Preparing the retained Library catalogue")
        }
        val review=NexusNativePreparation.review(c,source)
        val prior=NexusNativePreparation.records(c).firstOrNull{row->
            row.optBoolean("geometryOriginalPreparation")&&row.optString("collection")==source.id&&
                row.optString("inventoryKey")==review.observation?.key&&row.optString("state") in setOf("queued","running","prepared","paused","blocked")
        }
        if(prior!=null){
            val state=prior.optString("state")
            return Status(source.account,when(state){
                "prepared"->"Original GLB population retained. A full signed Geometry learning architecture is still needed."
                "blocked"->"Model preparation waiting: "+prior.optString("error")
                "paused"->"Model preparation is paused."
                else->"Preparing genuine Library model originals"
            },needsChoice=state in setOf("paused","blocked"))
        }
        val job=NexusNativePreparation.startGeometry(c,review)
        return Status(source.account,if(job!=null)"Preparing genuine Library model originals"
            else "No supported original GLB models were found in this retained catalogue.")
    }
}

@Composable
internal fun NexusGeometryTrainAction(activity:Activity,account:String,onClose:()->Unit){
    val app=activity.applicationContext
    var status by remember(account){mutableStateOf<NexusGeometryTraining.Status?>(null)}
    var follow by remember(account){mutableStateOf(false)}
    var epoch by remember(account){mutableIntStateOf(0)}
    val signal=remember(account,epoch){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        try{
            status=withContext(Dispatchers.IO){NexusGeometryTraining.advance(app,account,signal)}
        }catch(cancel:CancellationException){throw cancel}
        catch(e:Exception){status=NexusGeometryTraining.Status(account.takeIf{it.isNotBlank()},e.message?:"Geometry training unavailable",needsChoice=true)}
    }
    if(follow){
        NexusLibraryNativeTrainingChoice(activity,status?.account?:account,"E03",onClose)
    }else AlertDialog(onDismissRequest=onClose,title={Text("Train Geometry")},
        text={Text(status?.message?:"Checking your Library for genuine 3D model originals…")},
        confirmButton={
            if(status?.needsChoice==true)TextButton(onClick={follow=true}){Text("Open training")}
            else if(status!=null)TextButton(onClick=onClose){Text("Done")}
        },
        dismissButton={if(status!=null&&status?.job==null)TextButton(onClick={status=null;epoch++}){Text("Refresh")}})
}
