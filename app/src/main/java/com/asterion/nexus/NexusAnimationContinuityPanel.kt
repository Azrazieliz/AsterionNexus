package com.asterion.nexus

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import org.json.JSONObject

/** The observer is opt-in and for the final saved picture, never run
 * while opening a cut, building a preview or changing a review decision. */
@Composable internal fun AnimationContinuityPanel(
    pin:NexusPrivateReviewSource.Binding,plan:String,take:NexusAnimationEditorial.Take,cut:Int,
    busy:Boolean,setBusy:(Boolean)->Unit
){
    if(take.file.project.isNullOrBlank())return
    var open by remember(take.scope){mutableStateOf(false)}
    TextButton(enabled=!busy,onClick={open=!open}){
        Text(if(open)"Close continuity review" else "Check changes with Identification")
    }
    if(!open)return
    val context=LocalContext.current.applicationContext
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    val engine=NexusAnimationContinuity
    var version by remember(take.scope){mutableIntStateOf(0)}
    var message by remember(take.scope){mutableStateOf("")}
    var offer by remember(take.scope,version,cut){mutableStateOf<NexusAnimationContinuity.Offer?>(null)}
    var report by remember(take.scope,version,cut){mutableStateOf<NexusAnimationContinuity.Report?>(null)}
    var work by remember(take.scope){mutableStateOf<CancellationSignal?>(null)}
    var next by remember(take.scope){mutableIntStateOf(0)}
    val running=work
    DisposableEffect(lifecycle,take.scope){
        val watcher=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)work?.cancel()}
        lifecycle.addObserver(watcher)
        onDispose{lifecycle.removeObserver(watcher);work?.cancel()}
    }
    LaunchedEffect(take.scope,version,cut){
        try{
            val state=readResultWindow{
                val result=NexusIntegratedResults.sequence(context,pin,plan)
                require(result.saved==take.file&&result.take.brief==null){
                    "A Control brief does not authorize a separate observation. Use an owner-authored project take."
                }
                val chosen=engine.offer(context,take)
                chosen to engine.report(context,chosen,take,cut)
            }
            offer=state.first;report=state.second;next=state.second.next
        }catch(e:CancellationException){throw e}
        catch(e:Exception){message=e.message?.take(168)?:"The matching observer or cut record is unavailable."}
    }
    val active=offer
    val saved=report
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        Text("Continuity · private",style=MaterialTheme.typography.titleSmall)
        if(active!=null&&saved!=null){
            Text("Identification "+active.observer.revision.take(10)+" · "+active.characters+" project Character references"+
                if(active.catalog)" · approved read-only taxonomy" else "",style=MaterialTheme.typography.bodySmall)
            if(saved.complete){
                Text("Checked all "+active.total+" saved pictures in order.")
                ContinuityFindings(pin,plan,take,cut,checkNotNull(saved.row),busy)
            }else{
                Text("Compare every full frame in this saved take, including across cuts. Nothing is regenerated. This uses battery and stops when you leave. No training, identity decision, qualification or sharing.")
                Text(next.toString()+" of "+active.total+" frames checked")
                if(running!=null){
                    LinearProgressIndicator()
                    TextButton(onClick={running.cancel()}){Text("Pause after current work")}
                }else OutlinedButton(enabled=!busy,onClick={
                    val signal=CancellationSignal()
                    work=signal;message="";setBusy(true)
                    scope.launch{
                        try{
                            withContext(Dispatchers.IO){
                                var last=0L
                                engine.run(context,pin,plan,take,active,signal){frame->
                                    val now=SystemClock.elapsedRealtime()
                                    if(now-last>=500L||frame==active.total){
                                        scope.launch{if(work===signal)next=frame}
                                        last=now
                                    }
                                }
                            }
                        }catch(e:CancellationException){throw e}
                        catch(_:OperationCanceledException){message="Paused. The signed checkpoint will reopen here."}
                        catch(_:OutOfMemoryError){message="Paused for memory. The saved take is unchanged."}
                        catch(e:Exception){message=if(signal.isCanceled)"Paused at the last saved frame."
                            else "Incomplete check. "+(e.message?.take(158)?:"Restore the input or observer.")}
                        finally{setBusy(false);work=null;version++}
                    }
                }){Text(if(next==0)"Approve this private check" else "Resume this private check")}
            }
        }else if(message.isBlank())LinearProgressIndicator()
        if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
        if(active==null&&message.isNotBlank())TextButton(enabled=!busy,onClick={message="";version++}){Text("Check availability")}
    }
}

@Composable private fun ContinuityFindings(
    pin:NexusPrivateReviewSource.Binding,plan:String,take:NexusAnimationEditorial.Take,cut:Int,row:JSONObject,busy:Boolean
){
    val host=LocalContext.current
    val current=take.cuts[cut]
    fun pct(v:Double)="%.1f%%".format(100*v)
    val measured=row.getInt("measured")
    val weak=row.optJSONObject("weak")
    var chosen by remember(row){mutableStateOf<List<Int>>(emptyList())}
    var failed by remember(row){mutableStateOf(false)}
    if(current.frames>1){
        Text("Cut "+(cut+1)+" · "+measured+" / "+(current.frames-1)+" adjacent pairs with some region evidence")
        if(measured>0)Text("Average support "+pct(row.getDouble("sum")/measured)+" · "+row.getLong("links")+
            " matches · "+row.getLong("new")+" new · "+row.getLong("lost")+" no longer matched")
    }
    if(row.getInt("gaps")>0)Text(row.getInt("gaps").toString()+" frames had no positive region.")
    if(row.getInt("appearance")>0)Text("Some approved appearance support in "+row.getInt("appearance")+" frames. This does not establish identity.")
    val first=take.cuts.take(cut).sumOf{it.frames}
    if(weak!=null){
        val edge=row.getInt("edge")
        TextButton(enabled=!busy,onClick={chosen=listOf(first+edge-1,first+edge)}){
            Text("Lowest support "+pct(weak.getDouble("support"))+" · view frames "+edge+" and "+(edge+1))
        }
        weak.optJSONObject("weakest")?.let{match->
            Text("Weakest link there: mask overlap "+pct(match.getDouble("iou"))+
                " · visual cosine %.3f".format(match.getDouble("cosine")),style=MaterialTheme.typography.bodySmall)
        }
    }
    if(row.has("variation")){
        val center=row.getInt("at")
        TextButton(enabled=!busy,onClick={chosen=(first+center-1..first+center+1).toList()}){
            Text("Largest three-frame change · around frame "+(center+1))
        }
    }
    row.optJSONObject("cutBoundary")?.let{boundary->
        TextButton(enabled=!busy,onClick={chosen=listOf(first-1,first)}){
            Text("Previous cut → this one · "+if(boundary.isNull("support"))"no region evidence" else pct(boundary.getDouble("support"))+" support")
        }
    }
    if(chosen.isNotEmpty()){
        ContinuityPictures(pin,plan,take,chosen)
        TextButton(onClick={chosen=emptyList()}){Text("Hide these frames")}
    }
    Text("Uncalibrated regions, not character counts. Links require both overlap and positive visual similarity. The three-frame change measures changes in displayed pixels, not a flicker verdict. Cuts, camera moves and deliberate effects can explain both.",
        style=MaterialTheme.typography.bodySmall)
    TextButton(enabled=!busy,onClick={
        try{
            host.startActivity(Intent(host,NexusAnimationSequenceActivity::class.java)
                .setData(NexusPrivateReviewSource.uri(host,pin)).putExtra("project",take.file.project)
                .putExtra("plan",plan).putExtra("reviewShot",current.id))
        }catch(_:Exception){failed=true}
    }){Text("Inspect cut "+(cut+1)+" in Director")}
    if(failed)Text("Could not reopen this exact revision.")
}

@Composable private fun ContinuityPictures(pin:NexusPrivateReviewSource.Binding,plan:String,
                                          take:NexusAnimationEditorial.Take,frames:List<Int>){
    val c=LocalContext.current.applicationContext
    val width=(LocalConfiguration.current.screenWidthDp*LocalDensity.current.density/frames.size).toInt().coerceAtLeast(1)
    var pictures by remember(frames,take.scope,width){mutableStateOf<List<Bitmap>?>(null)}
    var failed by remember(frames,take.scope,width){mutableStateOf(false)}
    val signal=remember(frames,take.scope,width){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        try{
            pictures=readResultWindow{
                val result=NexusIntegratedResults.sequence(c,pin,plan)
                require(result.saved==take.file)
                NexusIntegratedResults.verify(result.file,result.saved,signal)
                val codec=result.codec
                val available=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
                require(codec.stride*16L<available/2)
                val chosen=mutableListOf<Bitmap>()
                codec.open(result.file,result.digest).use{reader->
                    repeat(codec.count){ordinal->
                        signal.throwIfCanceled()
                        if(ordinal !in frames)reader.next()
                        else reader.next{png->
                            val options=BitmapFactory.Options().apply{
                                inSampleSize=1;inScaled=false
                                while(maxOf(codec.h,codec.w)/inSampleSize>width*2)inSampleSize*=2
                            }
                            chosen.add(checkNotNull(BitmapFactory.decodeByteArray(png,0,png.size,options)))
                        }
                    }
                    reader.finish()
                }
                require(chosen.size==frames.size)
                chosen.toList()
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true}
        catch(_:OutOfMemoryError){failed=true}
    }
    val shown=pictures
    if(failed)Text("These saved pictures could not be verified.")
    else if(shown==null)LinearProgressIndicator()
    else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
        for((i,image) in shown.withIndex()){
            Column(Modifier.weight(1f)){
                Image(image.asImageBitmap(),"Sequence frame "+(frames[i]+1),Modifier.fillMaxWidth().heightIn(max=180.dp))
                Text("#"+(frames[i]+1),style=MaterialTheme.typography.labelSmall)
            }
        }
    }
}
