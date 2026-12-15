package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

/** Preparing the checked local derivative is explicitly separate from
 * choosing a new Android document. Neither action grants Control access. */
@Composable internal fun AnimationRigExport(
    pin:NexusPrivateReviewSource.Binding,plan:String,shot:String,enabled:Boolean,morph:Boolean
){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val service=NexusAnimationRigClip
    var chosen by rememberSaveable(pin.sha,plan,shot){mutableStateOf<String?>(null)}
    var pending by rememberSaveable(pin.sha,plan,shot){mutableStateOf<String?>(null)}
    fun selection(sha:String)=NexusCorpusProtocol.digest(
        "rig/1:"+pin.namespace+":"+pin.revision+":"+pin.sha+":"+plan+":"+shot+":"+sha)
    var job by remember(pin,plan,shot){mutableStateOf<CancellationSignal?>(null)}
    var message by remember(pin,plan,shot){mutableStateOf("")}
    DisposableEffect(pin,plan,shot){onDispose{job?.cancel()}}
    fun run(action:(CancellationSignal,(String)->Unit)->String){
        val signal=CancellationSignal()
        job=signal
        scope.launch{
            try{
                val report:(String)->Unit={step->scope.launch{if(job===signal)message=step}}
                message=withContext(Dispatchers.IO){action(signal,report)}
            }catch(e:CancellationException){throw e}
            catch(_:OutOfMemoryError){message="Free memory before continuing this rig export. The saved shot is unchanged."}
            catch(_:LinkageError){message="The matching native runtime is unavailable."}
            catch(e:Exception){message=if(signal.isCanceled)"Stopped. A destination you selected may be incomplete." else
                e.message?:"Rig export unavailable. The saved shot is unchanged."}
            finally{job=null}
        }
    }
    val target=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){reply->
        val exact=pending;pending=null
        val destination=reply.data?.data
        if(reply.resultCode==Activity.RESULT_OK&&destination!=null){
            val accepted=chosen
            if(!enabled||job!=null||accepted==null||exact!=selection(accepted))message="The shot changed. Choose a new document from the exact revision."
            else run{signal,report->
                val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                val grant=NexusNativeOutputGrant
                require(grant.admitted(reply.data?.flags?:0,flags,grant.identity(app,destination),emptyList())&&
                    app.contentResolver.getType(destination)==service.MIME){"Choose a new readable, writable binary glTF document."}
                report("Rechecking the exact project and rig clip…")
                val clip=service.open(app,pin,plan,shot,signal)
                require(clip.sha==accepted&&selection(clip.sha)==exact)
                NexusPhoneBudget.ready(app,signal)
                grant.export(app,clip.file,clip.bytes,clip.sha,destination,signal,report)
                require(app.contentResolver.getType(destination)==service.MIME){"The destination changed its reported file type."}
                "Exported and rechecked the animated GLB · "+clip.sha.take(16)
            }
        }
    }
    val idle=enabled&&pending==null&&job==null
    Text("Animated GLB · current shot",style=MaterialTheme.typography.titleSmall)
    Text("Shot "+shot,style=MaterialTheme.typography.bodySmall)
    Text("Includes the entire project model, generated texture, material, weights and local joint rotations. STEP samples follow this shot. No world transform, ground correction, camera, lighting or audio. Check the importer before use.",
        style=MaterialTheme.typography.bodySmall)
    if(morph)Text("Includes one editable blend shape with position and normal deltas. Keep the target, all joint influences and the STEP weight track when importing. Any linked cue response is included in the weights, not as an audio file.")
    if(chosen==null)OutlinedButton(enabled=idle,onClick={
        run{signal,report->
            val clip=service.prepare(app,pin,plan,shot,signal,report)
            signal.throwIfCanceled()
            scope.launch{if(!signal.isCanceled)chosen=clip.sha}
            "Checked "+clip.receipt.getInt("samples")+" samples per track · "+clip.bytes+" bytes"
        }
    }){Text("Prepare or resume rig clip")}
    else OutlinedButton(enabled=idle,onClick={
        pending=selection(checkNotNull(chosen))
        try{
            target.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(service.MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                .putExtra(Intent.EXTRA_TITLE,"joint-"+plan.take(10)+"-"+shot.take(8)+".glb"))
        }catch(_:Exception){pending=null;message="No GLB document destination available."}
    }){Text("Export rig animation · GLB")}
    if(job!=null)TextButton(onClick={job?.cancel()}){Text("Stop")}
    if(message.isNotBlank())Text(message)
}
