package com.asterion.nexus

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runInterruptible

private data class AssemblyObservation(val job:WorkInfo?)

/** Only the user action submits a new job. Rotation, return from playback
 * and a restored task all reconnect to the admitted WorkManager UUID. */
@Composable
internal fun NexusEpisodeRun(selection:NexusAssemblyRequest,recreated:Boolean,onClose:()->Unit){
    val app=LocalContext.current.applicationContext
    var proposed by rememberSaveable{mutableStateOf(UUID.randomUUID().toString())}
    var submitted by rememberSaveable{mutableStateOf<String?>(null)}
    var enqueue by rememberSaveable{mutableStateOf(!recreated)}
    var problem by remember{mutableStateOf("")}
    var check by remember{mutableIntStateOf(0)}
    fun retry(){
        problem=""
        submitted=null
        proposed=UUID.randomUUID().toString()
        enqueue=true
    }
    LaunchedEffect(proposed,check){
        val issue=enqueue
        enqueue=false
        problem=""
        val target=UUID.fromString(submitted?:proposed)
        try{
            submitted=runInterruptible(Dispatchers.IO){
                NexusEpisodeAssemblyWorker.submit(app,selection,target,issue)
            }.toString()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){problem=e.cause?.message?:e.message?:"Cannot confirm the assembly job."}
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Episode assembly",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            TextButton(onClick=onClose){Text("Back")}
        }
        val id=submitted
        if(problem.isNotBlank()){
            Text(problem,color=MaterialTheme.colorScheme.error)
            TextButton(onClick={check++}){Text("Check job again")}
            TextButton(onClick={retry()}){Text("Submit this order")}
        }else if(id==null){
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Confirming ${selection.count} episodes…")
        }else key(id){
            EpisodeObserver(UUID.fromString(id),null,selection.title,
                onMissing={retry()},onRetry={retained->if(retained==selection)retry()})
        }
    }
}

/** Read the exact live/terminal job. Opening the notification, including
 * after task death, cannot submit a job or silently follow a replacement. */
@Composable
internal fun NexusEpisodeReturn(id:UUID,pin:String,onClose:()->Unit){
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Episode assembly",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            TextButton(onClick=onClose){Text("Back")}
        }
        EpisodeObserver(id,pin,"Assembled episodes")
    }
}

@Composable
private fun EpisodeObserver(id:UUID,pin:String?,title:String,onMissing:(()->Unit)?=null,
                            onRetry:((NexusAssemblyRequest)->Unit)?=null){
    val activity=LocalContext.current as Activity
    val app=activity.applicationContext
    val manager=remember(app){WorkManager.getInstance(app)}
    val observed by produceState<AssemblyObservation?>(null,id){
        manager.getWorkInfoByIdFlow(id).collect{value=AssemblyObservation(it)}
    }
    val job=observed?.job
    when {
        observed==null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        job==null -> {
            Text("This job is no longer retained. Check Library for an existing output before submitting again.")
            if(onMissing!=null)TextButton(onClick=onMissing){Text("Submit this order")}
        }
        pin!=null && !NexusAssemblyAdmission.matchesNotice(id,pin,NexusAssemblyAdmission.Seen(
            job.id,NexusEpisodeAssemblyWorker.requestPin(job.tags),job.state.isFinished)) ->
            Text("This notification no longer matches its episode order.",color=MaterialTheme.colorScheme.error)
        else -> AssemblyStatus(job,onStop={manager.cancelWorkById(job.id)},onOpen={sha->
            NexusFileOpen.open(activity,NexusLibraryProvider.uriFor(activity,sha),"video/mp4",title)
        },onReview={episodes,reviewTitle,automatic,locations->
            NexusVideoEditActivity.openSelection(activity,episodes,reviewTitle,locations,automatic)
        },onRetry=onRetry)
    }
}

private data class EpisodePoster(val item:NexusFileOpen.PlaybackItem?,val bitmap:Bitmap?)

/** Only visible clips load posters. Never open a second cloud original
 * alongside the worker; opening the verified source is an explicit tap. */
@Composable
internal fun NexusEpisodeStrip(selection:NexusAssemblyRequest,episode:Int){
    val activity=LocalContext.current as Activity
    val app=activity.applicationContext
    val state=rememberLazyListState()
    LaunchedEffect(episode){
        if(episode in 1..selection.count)state.scrollToItem(episode-1)
    }
    LazyRow(Modifier.fillMaxWidth(),state=state,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        items(selection.count,key={index->selection.ids.getOrNull(index)?:selection.cloud[index].uri}){index->
            val clip=selection.cloud.getOrNull(index)
            val sha=selection.ids.getOrNull(index)
            val current=index+1==episode
            val location=selection.locations.getOrNull(index)
            val frame by key(sha,location,clip){produceState<EpisodePoster?>(null,clip,sha,location){
                var item:NexusFileOpen.PlaybackItem?=null
                try{
                    val pixels=if(clip!=null){
                        val uri=Uri.parse(clip.uri)
                        item=NexusFileOpen.PlaybackItem(uri,clip.mime,clip.name,clip.identity)
                        value=EpisodePoster(item,null)
                        NexusMediaPreviews.cachedSelection(app,uri)?:NexusMediaPreviews.thumbnailOnly(app,uri)
                    }else{
                        val source=runInterruptible(Dispatchers.IO){
                            val registry=NexusRegistry(app)
                            val found=if(location==null)registry.find(requireNotNull(sha))
                                else registry.findLocation(location,requireNotNull(sha))
                            if(found!=null&&found.mime.startsWith("video/"))found to registry.localPresent(found) else null
                        }
                        if(source!=null){
                            val entry=source.first
                            item=NexusFileOpen.PlaybackItem(NexusLibraryProvider.uriForItem(app,entry),
                                entry.mime,entry.displayName,entry.sha256)
                            value=EpisodePoster(item,null)
                            if(source.second)runInterruptible(Dispatchers.IO){NexusContentThumbnail.load(app,entry)}
                            else null
                        }else null
                    }
                    value=EpisodePoster(item,pixels)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){value=EpisodePoster(item,null)}
                catch(_:OutOfMemoryError){value=EpisodePoster(item,null)}
            }}
            val playable=frame?.item
            val title=playable?.name()?:clip?.name?:if(frame==null)"Checking…" else "Unavailable"
            val image=frame?.bitmap
            Surface(modifier=Modifier.width(144.dp).clickable(enabled=playable!=null,onClickLabel="Preview $title"){
                playable?.let{NexusFileOpen.openPlaybackQueue(activity,listOf(it),0,0L)}
            },shape=MaterialTheme.shapes.small,
                color=if(current)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface){
                Column{
                    Box(Modifier.fillMaxWidth().aspectRatio(16f/9f),contentAlignment=Alignment.Center){
                        if(image!=null)Image(image.asImageBitmap(),title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                        else Text(if(playable!=null)"Play clip" else if(frame==null)"Loading…" else "Unavailable",
                            style=MaterialTheme.typography.labelLarge)
                    }
                    Text("${index+1}. $title",Modifier.padding(6.dp),style=MaterialTheme.typography.labelLarge,
                        maxLines=if(current)Int.MAX_VALUE else 2,overflow=TextOverflow.Ellipsis)
                }
            }
        }
    }
}
