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
        setContent{MaterialTheme{CanvasForm(pin)}}
    }
    @Composable private fun CanvasForm(pin:NexusPrivateReviewSource.Binding){
        val scope=rememberCoroutineScope()
        var brief by remember{mutableStateOf("")}
        var seed by remember{mutableStateOf("1")}
        var width by remember{mutableStateOf("512")}
        var height by remember{mutableStateOf("512")}
        var source by remember{mutableStateOf<Uri?>(null)}
        var box by remember{mutableStateOf("0 0 0 0")}
        var status by remember{mutableStateOf("")}
        var selected by remember{mutableStateOf(emptyList<JSONObject>())}
        var available by remember{mutableStateOf(emptyList<JSONObject>())}
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        val idle=job==null
        DisposableEffect(Unit){onDispose{job?.cancel()}}
        LaunchedEffect(Unit){
            available=withContext(Dispatchers.IO){NexusVisualKnowledge.list(applicationContext,pin.profile)}
        }
        val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null)scope.launch{
                try{
                    val bounds=withContext(Dispatchers.IO){
                        val b=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                        contentResolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,b)}
                        require(b.outWidth in 16..4096&&b.outHeight in 16..4096){"Choose an image between 16 and 4096 pixels per side"}
                        b
                    }
                    source=uri;width=bounds.outWidth.toString();height=bounds.outHeight.toString()
                    box="0 0 $width $height"
                    selected=selected.filter{it.getString("profile") in setOf("K02","K04")}
                }catch(e:Exception){status=e.message?:"Image unavailable"}
            }
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                TextButton(onClick={finish()}){Text("‹  Workspace")}
                Text("Progressive canvas",style=MaterialTheme.typography.headlineSmall)
                Text("Each enlargement runs the acquired source encoder, flow and decoder. Large canvases can require thousands of windows. Repeat the same settings to resume.")
                OutlinedTextField(brief,{brief=it},enabled=idle,label={Text("Visual brief")})
                Text(NexusSceneGoals.help)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedTextField(width,{width=it.take(4)},Modifier.weight(1f),enabled=idle&&source==null,label={Text("Width")})
                    OutlinedTextField(height,{height=it.take(4)},Modifier.weight(1f),enabled=idle&&source==null,label={Text("Height")})
                }
                OutlinedTextField(seed,{seed=it.take(128)},enabled=idle,label={Text("Seed")})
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
                if(idle)Button(enabled=brief.isNotBlank()&&seed.isNotBlank(),onClick={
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
                            require(w in 16..4096&&h in 16..4096){"Use 16–4096 pixels per side"}
                            withContext(Dispatchers.IO){
                                NexusProgressiveCanvas.run(applicationContext,pin,brief,w,h,seed,selected,uri,rect,signal,review={findings=NexusSceneGoals.summary(it)}){step->
                                    scope.launch(Dispatchers.Main){if(job===signal)status=step}
                                }
                            }
                            status="PNG retained. $findings"
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed windows retained." else e.message?:"Canvas incomplete"}
                        catch(_:LinkageError){status="Native runtime unavailable"}
                        finally{job=null}
                    }
                }){Text("Generate or resume")}
                else{
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick={job?.cancel()}){Text("Stop and keep progress")}
                }
                Text(status)
                TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusCanvasActivity,pin.profile))}){Text("Open results and export")}
            }
        }
    }
}
