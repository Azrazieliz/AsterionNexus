package com.asterion.nexus

import android.graphics.BitmapFactory
import android.graphics.Rect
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
import org.json.JSONObject

class NexusCanvasActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))
        require(pin.kind=="integrated"&&pin.profile in setOf("E01","E02"))
        setContent{NexusSkin{CanvasForm(pin)}}
    }
    @Composable private fun CanvasForm(pin:NexusPrivateReviewSource.Binding){
        val scope=rememberCoroutineScope()
        var brief by remember{mutableStateOf("")}
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        var seed by remember{mutableStateOf(if(permit==null)"1" else "0")}
        var width by remember{mutableStateOf(if(permit==null)"512" else "1536")}
        var height by remember{mutableStateOf(if(permit==null)"512" else "1024")}
        var source by remember{mutableStateOf<Uri?>(null)}
        var box by remember{mutableStateOf("0 0 0 0")}
        var status by remember{mutableStateOf("")}
        var selected by remember{mutableStateOf(emptyList<JSONObject>())}
        var available by remember{mutableStateOf(emptyList<JSONObject>())}
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        var grid by remember(pin.sha){mutableStateOf<NexusCanvasCapacity.Grid?>(null)}
        var opening by remember{mutableStateOf(false)}
        val idle=job==null&&!opening
        val oneCopy=remember{NexusCanvasCapacity.samePrivateVolume(applicationContext)}
        val extended=(width.toIntOrNull()?:0)>4096||(height.toIntOrNull()?:0)>4096
        val plan=if(extended)grid?.let{tile->runCatching{
            NexusCanvasCapacity.Plan(tile,width.toInt(),height.toInt(),source!=null)
        }.getOrNull()}else null
        DisposableEffect(Unit){onDispose{job?.cancel()}}
        LaunchedEffect(Unit){
            if(permit==null)available=withContext(Dispatchers.IO){NexusVisualKnowledge.list(applicationContext,pin.profile)}
        }
        fun openOriginal(uri:Uri?){
            if(uri!=null&&idle)scope.launch{
                opening=true
                try{
                    val bounds=withContext(Dispatchers.IO){
                        val b=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                        contentResolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,b)}
                        NexusCanvasCapacity.pixels(b.outWidth,b.outHeight)
                        b
                    }
                    source=uri;width=bounds.outWidth.toString();height=bounds.outHeight.toString()
                    box="0 0 $width $height"
                    selected=selected.filter{it.getString("profile") in setOf("K02","K04")}
                }catch(e:CancellationException){throw e}
                catch(e:Exception){status=e.message?:"Image unavailable"}
                finally{opening=false}
            }
        }
        val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){openOriginal(it)}
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                TextButton(onClick={finish()}){Text("‹  Workspace")}
                Text("Progressive canvas",style=MaterialTheme.typography.headlineSmall)
                if(permit==null)NexusAssetBriefPanel(this@NexusCanvasActivity,pin,idle,
                    useDirection=if(brief.isBlank())({text:String->brief=text})else null,
                    useSize=if(source==null)({w:Int,h:Int->width=w.toString();height=h.toString()})else null,
                    usePrevious=if(source==null)({prior:NexusControlAssets.Selected->
                        openOriginal(NexusIntegratedResults.uri(this@NexusCanvasActivity,prior.saved))
                    })else null)
                Text("Each enlargement runs the acquired source encoder, flow and decoder. Large canvases can require thousands of windows. Repeat the same settings to resume.")
                OutlinedTextField(brief,{brief=it},enabled=idle,label={Text("Visual brief")})
                if(permit==null)Text(NexusSceneGoals.help)
                else Text("Reviewed canvas · plain instructions, opaque images of at least one megapixel and partial rectangular edits only. Seed 0 and pinned Knowledge. No scene markup or calibrated reference work.")
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedTextField(width,{width=it.take(8)},Modifier.weight(1f),enabled=idle&&source==null,label={Text("Width")})
                    OutlinedTextField(height,{height=it.take(8)},Modifier.weight(1f),enabled=idle&&source==null,label={Text("Height")})
                }
                OutlinedTextField(seed,{seed=it.take(128)},enabled=idle&&permit==null,label={Text("Seed")})
                OutlinedButton(enabled=idle,onClick={pick.launch(arrayOf("image/*"))}){Text("Edit an original at its own dimensions")}
                if(source!=null){
                    Text("Outside this rectangle, decoded RGBA values remain unchanged. The right and bottom edges are exclusive.")
                    OutlinedTextField(box,{box=it},enabled=idle,label={Text("Left  top  right  bottom")})
                    TextButton(enabled=idle,onClick={source=null}){Text("Return to generation")}
                }
                for(row in available.filter{source==null||it.getString("profile") in setOf("K02","K04")}){
                    Row{
                        Checkbox(row in selected,{on->selected=if(on)selected.filter{it.getString("profile")!=row.getString("profile")}+row else selected-row},enabled=idle)
                        Text(NexusVisualKnowledge.label(row))
                    }
                }
                if(extended&&grid==null){
                    OutlinedButton(enabled=idle,onClick={
                        val signal=CancellationSignal()
                        job=signal
                        status="Reading the signed window dimensions"
                        scope.launch{
                            try{
                                grid=withContext(Dispatchers.IO){NexusCanvasCapacity.inspect(applicationContext,pin,signal)}
                                status=""
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){status=e.message?:"Window dimensions unavailable"}
                            catch(_:LinkageError){status="Native runtime unavailable"}
                            finally{job=null}
                        }
                    }){Text("Calculate large canvas requirements")}
                }
                if(extended&&grid!=null&&plan==null)Text("Use at least 16 pixels per side and no more than 536,870,911 pixels in total.")
                if(plan!=null){
                    fun mib(bytes:Long)=(bytes+1048575)/1048576
                    Text("Up to ${plan.windows} windows of ${plan.grid.w} × ${plan.grid.h} pixels. Allow ${mib(plan.peakFor(oneCopy))} MiB for layers, journal and the verified PNG${if(oneCopy)"" else " plus its retained copy"}. Up to ${mib(plan.output)} MiB per PNG. Scanline workspace estimate · ${mib(plan.band)} MiB.")
                    if(plan.edit)Text("Retain up to ${mib(plan.original)} MiB more for the selected original.")
                    Text("The phone may pause between windows for heat, power or memory. A larger frame does not establish finer learned detail.")
                }
                if(idle)Button(enabled=brief.isNotBlank()&&seed.isNotBlank()&&(!extended||plan!=null),onClick={
                    val signal=CancellationSignal()
                    job=signal;status="Opening the signed image intelligence"
                    val uri=source
                    var findings=""
                    scope.launch{
                        try{
                            val rect=if(uri==null)null else{
                                val q=box.trim().split(Regex("\\s+")).map{it.toInt()}
                                require(q.size==4)
                                Rect(q[0],q[1],q[2],q[3])
                            }
                            val w=width.toInt();val h=height.toInt()
                            NexusCanvasCapacity.pixels(w,h)
                            withContext(Dispatchers.IO){
                                NexusProgressiveCanvas.run(applicationContext,pin,brief,w,h,seed,selected,uri,rect,signal,review={findings=NexusSceneGoals.summary(it)},approved=plan,project=intent.getStringExtra("project"),permit=permit){step->
                                    scope.launch(Dispatchers.Main){if(job===signal)status=step}
                                }
                            }
                            status="PNG retained. $findings"
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed windows retained." else e.message?:"Canvas incomplete"}
                        catch(_:LinkageError){status="Native runtime unavailable"}
                        finally{job=null}
                    }
                }){Text(if(extended)"Authorize this canvas and generate or resume" else "Generate or resume")}
                else{
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick={job?.cancel()}){Text("Stop and keep progress")}
                }
                Text(status)
                TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusCanvasActivity,pin.profile,intent.getStringExtra("project").orEmpty()))}){Text("Open results and export")}
            }
        }
    }
}
