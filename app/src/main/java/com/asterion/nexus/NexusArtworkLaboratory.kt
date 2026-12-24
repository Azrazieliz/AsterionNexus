package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.CancellationSignal
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File

/** Artwork-specific laboratory over actual retained native images, not a
 * generic report card. Raw and chosen render have separate authenticated
 * identities and can be compared without regenerating either. */
@Composable
internal fun NexusArtworkLaboratory(activity:Activity,project:String?,recent:NexusIntegratedResults.Saved?){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    var page by remember(project){mutableStateOf<NexusResultIndex.Page?>(null)}
    var cursor by remember(project){mutableStateOf<NexusResultIndex.Cursor?>(null)}
    var selected by remember(project,recent){mutableStateOf(recent)}
    var review by remember(selected){mutableStateOf<NexusArtworkLibrary.Review?>(null)}
    var failure by remember(selected){mutableStateOf(false)}
    var raw by remember(selected){mutableStateOf(false)}
    var report by remember(selected){mutableStateOf(false)}
    var rating by remember(selected){mutableFloatStateOf(-1f)}
    var ratingEdit by remember(selected){mutableStateOf(false)}
    var status by remember(selected){mutableStateOf("")}
    LaunchedEffect(cursor,project){
        page=withContext(Dispatchers.IO){NexusResultIndex.page(app,NexusResultIndex.Filter(project=project,profile="E01",mediaOnly=true,mime="image/png"),cursor,12)}
        if(selected==null)selected=page?.items?.firstOrNull()?.media
    }
    val exact=selected
    val signal=remember(exact){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(exact){
        if(exact!=null){
            try{
                review=withContext(Dispatchers.IO){NexusArtworkLibrary.review(app,exact,signal)}
                rating=withContext(Dispatchers.IO){NexusRegistry(app).fileRating(exact.sha).toFloat()}
            }catch(cancel:CancellationException){throw cancel}catch(_:Exception){failure=true}
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)){
        if(exact==null){Text("No retained artwork yet.");return@Column}
        val uri=NexusIntegratedResults.uri(app,exact)
        fun open(){
            runCatching{check(NexusFileOpen.openNative(activity,uri,exact.mime,exact.name+".png",-1L))}
                .onFailure{activity.startActivity(NexusExecutableResultsActivity.focus(activity,NexusResultIndex.media(exact)))}
        }
        val observed=review
        if(raw&&observed?.raw!=null)RawArtworkPreview(observed.raw,Modifier.fillMaxWidth().height(315.dp))
        else NexusSharedArtworkPreview(uri.toString(),exact.name,Modifier.fillMaxWidth().height(315.dp).clickable(onClick=::open),ContentScale.Fit,true,null)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(selected=!raw,onClick={raw=false},label={Text("Finished")})
            FilterChip(selected=raw,enabled=observed?.raw!=null,onClick={raw=true},label={Text("Raw winner")})
            TextButton(onClick=::open){Text("Full size")}
        }
        if(observed!=null){
            val native=observed.native
            Text("${native.getInt("width")} × ${native.getInt("height")} · five internal phases",style=MaterialTheme.typography.titleMedium)
            if(native.optJSONObject("artworkFullRaster")!=null)Text("Full-resolution pixels independently read back",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={report=!report}){Text(if(report)"Hide construction review" else "Construction review")}
            if(report){
                val phases=native.getJSONArray("artworkPhases")
                for(i in 0 until phases.length()){
                    val phase=phases.getJSONObject(i)
                    val label=NexusArtworkPlan.Phase.entries.getOrNull(i)?.label?:phase.getString("phase")
                    Text("${i+1}. $label · ${phase.getJSONArray("candidates").length()} candidates · "+
                        (if(phase.optString("selection")=="retained-parent")"previous construction preserved" else "winner retained"))
                }
                val enhancement=native.optJSONObject("artworkEnhancement")
                if(enhancement!=null)Text(if(enhancement.optBoolean("selected"))"Enhanced version selected" else "Raw version retained after comparison")
                Text("Artistic appreciation: "+if(rating<0)"not rated" else "${rating.toInt()}/100 (your rating)",style=MaterialTheme.typography.bodyMedium)
            }
        }else if(failure)Text("This is an earlier artwork or its detailed receipt is unavailable.")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton(onClick={
                scope.launch{
                    try{
                        val intent=withContext(Dispatchers.IO){
                            NexusIntegratedResults.resolve(app,uri).also{(current,file)->require(current==exact);NexusIntegratedResults.verify(file,current,signal)}
                            val receiver=NexusOrdinaryVisualEdition.open(app,"E01",signal)
                            Intent(activity,NexusCanvasActivity::class.java).setData(NexusPrivateReviewSource.uri(app,receiver))
                                .putExtra("project",project).putExtra(NexusCanvasActivity.ARTWORK_RESULT,NexusResultReference.save(app,exact))
                        }
                        activity.startActivity(intent)
                    }catch(_:Exception){status="The retained image or the approved editor is unavailable."}
                }
            }){Text("Correct region")}
            OutlinedButton(onClick={ratingEdit=!ratingEdit}){Text(if(rating<0)"Rate" else "${rating.toInt()}/100")}
        }
        if(ratingEdit){
            Text(if(rating<0)"Not rated" else "Your rating: ${rating.toInt()}/100")
            Slider(value=if(rating<0)50f else rating,onValueChange={rating=it},valueRange=0f..100f,
                onValueChangeFinished={if(rating>=0){val score=rating.toInt();scope.launch(Dispatchers.IO){
                    NexusRegistry(app).setFileRating(exact.sha,score)
                    review?.native?.let{NexusArtworkPreference.record(app,exact,it)}
                }}})
        }
        if(status.isNotBlank())Text(status)
        Text("Recent artwork",style=MaterialTheme.typography.titleMedium)
        // Bounded keyset page; media previews are existing Library previews,
        // not copies of full-resolution images stored in a second catalogue.
        for(item in page?.items.orEmpty().chunked(2))Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            for(entry in item){val image=entry.media?:continue
                Column(Modifier.weight(1f).clickable{selected=image;raw=false;report=false}){
                    NexusSharedArtworkPreview(NexusIntegratedResults.uri(app,image).toString(),image.name,Modifier.fillMaxWidth().height(130.dp),ContentScale.Fit,false,null)
                    Text(image.name,style=MaterialTheme.typography.labelMedium,maxLines=1)
                }
            }
            if(item.size==1)Spacer(Modifier.weight(1f))
        }
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
            page?.previous?.let{TextButton(onClick={cursor=it}){Text("Newer")}}
            page?.next?.let{TextButton(onClick={cursor=it}){Text("Older")}}
        }
    }
}
@Composable private fun RawArtworkPreview(file:File,modifier:Modifier){
    val preview by produceState<Bitmap?>(null,file){
        value=withContext(Dispatchers.IO){
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeFile(file.path,bounds)
            var sample=1
            while(maxOf(bounds.outWidth,bounds.outHeight)/sample>1024)sample*=2
            BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inSampleSize=sample})
        }
    }
    preview?.let{Image(it.asImageBitmap(),"Verified raw artwork",modifier,contentScale=ContentScale.Fit)}?:Box(modifier){CircularProgressIndicator()}
}

@Composable internal fun NexusArtworkIntelligence(activity:Activity){
    val app=activity.applicationContext;val scope=rememberCoroutineScope()
    var edition by remember{mutableStateOf<NexusIntegratedExecutables.Revision?>(null)}
    var capacity by remember{mutableStateOf<NexusCanvasCapacity.Grid?>(null)}
    var status by remember{mutableStateOf("Opening actual Artwork edition")}
    val signal=remember{CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(Unit){
        try{val result=withContext(Dispatchers.IO){val pin=NexusOrdinaryVisualEdition.open(app,"E01",signal)
            NexusIntegratedExecutables.retained(app,pin) to NexusCanvasCapacity.inspect(app,pin,signal,artwork=true)}
            edition=result.first;capacity=result.second;status=""
        }catch(e:Exception){status=e.message?:"No acquired Artwork edition is available"}
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("Artwork intelligence",style=MaterialTheme.typography.titleLarge)
        capacity?.let{Text("Acquired native window: ${it.w} × ${it.h}")}
        edition?.let{current->
            Text("Native revision ${current.binding.revision.take(12)}",style=MaterialTheme.typography.labelMedium)
            Button(onClick={NexusPrivateReviewSource.launch(activity,current.binding,current.admission.trust)}){Text("Explore its visual studies")}
        }
        Text("Native studies, construction geometry, rendering and observed revisions are owned by this exact E01 file. A ready edition is not proof of artistic competence.",style=MaterialTheme.typography.bodyMedium)
        if(status.isNotBlank())Text(status)
    }
}
