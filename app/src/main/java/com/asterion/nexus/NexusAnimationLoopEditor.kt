package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

/** A loop is an optional derivative of one retained shot, never an edit
 * to the timeline or a claim that an action is cyclic. */
@Composable internal fun AnimationLoopEditor(
    pin:NexusPrivateReviewSource.Binding,plan:String,shot:E04Shot,index:Int,fps:Int,enabled:Boolean
){
    var open by rememberSaveable(pin.sha,plan,shot.id){mutableStateOf(false)}
    TextButton(enabled=enabled,onClick={open=!open}){
        Text(if(open)"Close repeat tools" else "Make a loop · shot "+(index+1))
    }
    if(!open)return
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val service=NexusAnimationLoop
    val maximum=(shot.frames-1)/2
    var kind by rememberSaveable(pin.sha,plan,shot.id){mutableIntStateOf(0)}
    var input by rememberSaveable(pin.sha,plan,shot.id){mutableStateOf(minOf(maximum,maxOf(3,fps/4)).toString())}
    val overlap=when(kind){0->0;1->1;else->input.toIntOrNull()?.takeIf{it in 3..maximum}}
    val edit=overlap?.let{NexusAnimationLoop.Edit(plan,shot.id,it)}
    var ready by remember(edit){mutableStateOf<NexusAnimationLoop.Artifact?>(null)}
    var job by remember{mutableStateOf<CancellationSignal?>(null)}
    var message by remember(edit){mutableStateOf("")}
    // Keep only the exact pending selection across a document picker
    // recreation. Reopen its verified private receipt, never prepare or
    // substitute another loop on behalf of a delayed Android result.
    var pending by rememberSaveable(pin.sha,plan,shot.id){mutableStateOf<String?>(null)}
    fun selection(artifact:NexusAnimationLoop.Artifact)=NexusCorpusProtocol.digest(
        "repeat/1:"+pin.namespace+":"+pin.revision+":"+pin.sha+":"+artifact.edit.plan+":"+
            artifact.edit.shot+":"+artifact.edit.overlap+":"+artifact.sha)
    DisposableEffect(Unit){onDispose{job?.cancel()}}
    fun <T> run(work:(CancellationSignal,(String)->Unit)->T,accept:(T)->Unit){
        val signal=CancellationSignal()
        job=signal
        scope.launch{
            try{
                val report:(String)->Unit={text->scope.launch{if(job===signal)message=text}}
                val value=withContext(Dispatchers.IO){work(signal,report)}
                if(!signal.isCanceled)accept(value)
            }catch(e:CancellationException){throw e}
            catch(_:OutOfMemoryError){message="Free memory before continuing this loop. The original is unchanged."}
            catch(_:LinkageError){message="This loop needs the matching native runtime."}
            catch(e:Exception){message=if(signal.isCanceled)"Stopped. A new destination may be incomplete."
                else e.message?:"Could not prepare the loop. The original take is unchanged."}
            finally{if(job===signal)job=null}
        }
    }
    val destination=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){reply->
        val uri=reply.data?.data
        val requested=pending
        pending=null
        if(reply.resultCode==Activity.RESULT_OK&&uri!=null){
            val selected=edit
            if(selected==null||!enabled||job!=null||requested==null)
                message="The repeat changed. Choose a destination from the exact checked cut."
            else run({signal,report->
                val grant=NexusNativeOutputGrant
                val rights=Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
                require(grant.admitted(reply.data?.flags?:0,rights,grant.identity(app,uri),emptyList())&&
                    app.contentResolver.getType(uri)==service.MIME){"Choose a new readable and writable APNG document."}
                report("Rechecking the original and loop…")
                val exact=service.open(app,pin,selected,signal)
                require(selection(exact)==requested){"The original, loop, or shot changed. Select the destination again."}
                grant.export(app,exact.file,exact.bytes,exact.sha,uri,signal,report)
                require(app.contentResolver.getType(uri)==service.MIME){"The destination changed the file type."}
                exact
            }){ready=it;message="Exported and checked the repeating APNG · "+it.sha.take(12)}
        }
    }
    val idle=enabled&&pending==null&&job==null
    OutlinedCard(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text("Silent repeat · shot "+(index+1),style=MaterialTheme.typography.titleSmall)
            Text("The original and its audio stay unchanged. APNG repeats in compatible players. No sound or new learned frames.")
            for((n,name) in listOf("Keep every picture","Drop an exact duplicate last picture","Dissolve the end into the start").withIndex()){
                if(n<2||maximum>=3)FilterChip(enabled=idle,selected=n==kind,onClick={kind=n},label={Text(name)})
            }
            if(kind==2){
                OutlinedTextField(input,{raw->input=raw.filter{it in '0'..'9'}.take(10)},enabled=idle,
                    isError=overlap==null,singleLine=true,label={Text("Overlap · 3 to "+maximum+" frames")})
                Text("The two ends play together in linear light. The wrap uses two consecutive original pictures. Watch for doubled subjects or mismatched motion.")
            }
            if(edit!=null){
                val clock=E04Repeat(shot.frames,edit.overlap)
                Text("Starts at frame "+(clock.start+1)+" · "+clock.count+" frames · "+fps+
                    " fps · %.3f s".format(clock.count.toDouble()/fps))
                val clip=ready
                if(clip==null)OutlinedButton(enabled=idle,onClick={
                    run({signal,report->service.prepare(app,pin,edit,signal,report)}){ready=it;message=""}
                }){Text("Prepare or resume repeat")}
                else key(clip.sha){
                    val before=clip.receipt.getJSONObject("before")
                    val after=clip.receipt.getJSONObject("after")
                    fun metric(field:String)="%.2f%% → %.2f%%".format(
                        before.getDouble(field)*100,after.getDouble(field)*100)
                    Text("Original → repeat",style=MaterialTheme.typography.labelLarge)
                    Text("Wrap step · "+metric("wrapRms")+"\nChange of motion at wrap · "+metric("wrapBendRms")+
                        "\nLargest internal step · "+metric("largestInteriorStep"))
                    Text("Pixel differences, not a quality score. Inspect the join into frame "+(after.getInt("stepInto")+1)+".",
                        style=MaterialTheme.typography.bodySmall)
                    AnimationPlayback(pin,plan,index,idle,repeatCut=clip)
                    OutlinedButton(enabled=idle,onClick={
                        pending=selection(clip)
                        try{
                            destination.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                .setType(service.MIME).putExtra(Intent.EXTRA_TITLE,"repeat-"+clip.sha.take(10)+".apng"))
                        }catch(_:Exception){pending=null;message="No APNG document destination available."}
                    }){Text("Export repeat · APNG")}
                }
            }
            if(message.isNotBlank())Text(message)
            if(job!=null)TextButton(onClick={job?.cancel()}){Text("Stop")}
        }
    }
}
