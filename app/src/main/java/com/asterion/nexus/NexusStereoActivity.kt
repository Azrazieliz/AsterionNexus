package com.asterion.nexus

import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

class NexusStereoActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))
        require(pin.kind=="integrated"&&pin.profile in setOf("E02","E03"))
        val projection=pin.profile=="E02"
        setContent{NexusSkin{Surface(Modifier.fillMaxSize()){
            val scope=rememberCoroutineScope()
            var left by remember{mutableStateOf<Uri?>(null)}
            var right by remember{mutableStateOf<Uri?>(null)}
            var running by remember{mutableStateOf<CancellationSignal?>(null)}
            var fraction by remember{mutableStateOf("0.5")}
            var witness by remember{mutableStateOf<Uri?>(null)}
            val third=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let{u->witness=u}}
            var status by remember{mutableStateOf("")}
            var spacing by remember{mutableStateOf("8")}
            var maximum by remember{mutableStateOf("256")}
            val fields=remember{mutableStateListOf("","","","","","","")}
            val labels=listOf("Focal length in pixels","Camera separation in metres","Principal point X","Principal point Y",
                "Nearest search depth in metres","Farthest search depth in metres","Maximum triangle edge in metres")
            val a=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let{u->left=u}}
            val b=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let{u->right=u}}
            DisposableEffect(Unit){onDispose{running?.cancel()}}
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                TextButton(onClick={finish()}){Text("‹  Workspace")}
                Text(if(projection)"New camera view" else "Stereo reconstruction",style=MaterialTheme.typography.headlineSmall)
                if(!projection)NexusAssetBriefPanel(this@NexusStereoActivity,pin,running==null)
                Text("Use a calibrated, rectified pair with identical intrinsics and horizontal baseline. Coordinates start at the top left pixel centre of the stored raster.")
                if(projection)Text("Place a parallel camera between the two captures. Geometry controls visibility and projection. Unresolved regions stay transparent.")
                else Text("The export embeds the entire left image as a display texture.")
                OutlinedButton(enabled=running==null,onClick={a.launch(arrayOf("image/*"))}){Text(if(left==null)"Choose left view" else "Change left view")}
                OutlinedButton(enabled=running==null,onClick={b.launch(arrayOf("image/*"))}){Text(if(right==null)"Choose right view" else "Change right view")}
                if(projection){
                    OutlinedTextField(fraction,{fraction=it.take(12)},enabled=running==null,label={Text("Baseline fraction · between 0 and 1")})
                    OutlinedButton(enabled=running==null,onClick={third.launch(arrayOf("image/*"))}){
                        Text(if(witness==null)"Compare with a real view at this position" else "Change held-out camera")
                    }
                    if(witness!=null)TextButton(enabled=running==null,onClick={witness=null}){Text("Remove held-out view")}
                }
                for(i in labels.indices)OutlinedTextField(fields[i],{fields[i]=it.take(24)},enabled=running==null,label={Text(labels[i])})
                OutlinedTextField(spacing,{spacing=it.take(2)},enabled=running==null,label={Text("Sample spacing · 2–32 px")})
                val ceiling=maximum.toLongOrNull()?.takeIf{it in 1L..4096L}
                OutlinedTextField(maximum,{maximum=it.take(4)},enabled=running==null,
                    label={Text((if(projection)"PNG" else "GLB")+" limit in MiB · 1–4096")})
                Text("The working files and retained copy share available storage. You can raise the output limit when resuming verified regions.")
                Text("Smaller spacing increases surface density and work. Repeat the same pair and settings to resume. Calibration is supplied by you. Hidden surfaces and rigging remain unresolved.")
                if(running==null)Button(enabled=ceiling!=null&&left!=null&&right!=null&&fields.none{it.isBlank()},onClick={
                    val signal=CancellationSignal()
                    running=signal
                    status="Reading original views"
                    scope.launch{
                        try{
                            val pair=listOf(checkNotNull(left),checkNotNull(right))
                            val calibration=fields.map{it.trim().toDouble()}
                            val step=spacing.toInt()
                            val camera=if(projection)fraction.toDouble() else null
                            val reference=witness
                            status=withContext(Dispatchers.IO){
                                NexusStereoSurface.reconstruct(applicationContext,pin,pair,calibration,step,camera,reference,signal,checkNotNull(ceiling) shl 20,project=intent.getStringExtra("project")){detail->
                                    scope.launch(Dispatchers.Main){if(running===signal)status=detail}
                                }
                            }
                        }catch(e:CancellationException){throw e}
                        catch(_:android.os.OperationCanceledException){status="Interrupted. Completed regions retained."}
                        catch(e:Exception){status=e.message?:"Unable to reconstruct this pair"}
                        catch(_:LinkageError){status="Native runtime unavailable"}
                        finally{running=null}
                    }
                }){Text(if(projection)"Construct camera view" else "Reconstruct visible surface")}
                else OutlinedButton(onClick={running?.cancel()}){Text("Pause")}
                Text(status)
                TextButton(enabled=running==null,onClick={startActivity(NexusExecutableResultsActivity.intent(
                    this@NexusStereoActivity,pin.profile,intent.getStringExtra("project").orEmpty()))}){Text("Results and export")}
            }
        }}}
    }
}
