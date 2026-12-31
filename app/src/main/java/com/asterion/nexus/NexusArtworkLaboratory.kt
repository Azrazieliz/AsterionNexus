package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.CancellationSignal
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import org.json.JSONObject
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
internal fun NexusArtworkLaboratory(activity:Activity,project:String?,recent:NexusIntegratedResults.Saved?,profile:String="E01",onVary:(NexusIntegratedResults.Saved)->Unit={}){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    var page by remember(project){mutableStateOf<NexusResultIndex.Page?>(null)}
    var cursor by remember(project){mutableStateOf<NexusResultIndex.Cursor?>(null)}
    var selected by remember(project,recent){mutableStateOf(recent)}
    var review by remember(selected){mutableStateOf<NexusArtworkLibrary.Review?>(null)}
    var failure by remember(selected){mutableStateOf(false)}
    var raw by remember(selected){mutableStateOf(false)}
    var report by remember(selected){mutableStateOf(false)}
    var map by remember(selected){mutableStateOf(false)}
    var selectedRegion by remember(selected){mutableStateOf<String?>(null)}
    var compareMode by remember(selected){mutableStateOf(false)}
    var comparison by remember(selected){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var rating by remember(selected){mutableFloatStateOf(PersonalRating.UNRATED.toFloat())}
    var ratingEdit by remember(selected){mutableStateOf(false)}
    var status by remember(selected){mutableStateOf("")}
    LaunchedEffect(cursor,project){
        page=withContext(Dispatchers.IO){NexusResultIndex.page(app,NexusResultIndex.Filter(project=project,profile=profile,mediaOnly=true,mime="image/png"),cursor,12)}
        if(selected==null)selected=page?.items?.firstOrNull()?.media
    }
    val exact=selected
    val signal=remember(exact){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(exact){
        if(exact!=null){
            try{
                review=withContext(Dispatchers.IO){NexusArtworkLibrary.review(app,exact,signal)}
                rating=withContext(Dispatchers.IO){NexusRegistry(app).fileRating(NexusArtworkLibrary.ratingIdentity(app,exact,review?.native)).toFloat()}
            }catch(cancel:CancellationException){throw cancel}catch(_:Exception){
                failure=true
                rating=withContext(Dispatchers.IO){runCatching{NexusRegistry(app).fileRating(NexusArtworkLibrary.ratingIdentity(app,exact)).toFloat()}.getOrDefault(PersonalRating.UNRATED.toFloat())}
            }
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
        val regions=observed?.native?.let(::artworkReviewRegions).orEmpty()
        Box(Modifier.fillMaxWidth().height(315.dp)){
            if(raw&&observed?.raw!=null)RawArtworkPreview(observed.raw,Modifier.fillMaxSize())
            else NexusSharedArtworkPreview(uri.toString(),exact.name,Modifier.fillMaxSize().clickable(enabled=!map,onClick=::open),ContentScale.Fit,true,null)
            if(map&&!raw&&observed!=null)ArtworkReviewOverlay(observed.native.getInt("width"),observed.native.getInt("height"),regions,
                selectedRegion,{selectedRegion=it},Modifier.matchParentSize())
        }
        if(map&&!raw){
            val chosen=regions.firstOrNull{it.id==selectedRegion}
            if(chosen!=null){Text(chosen.label,style=MaterialTheme.typography.titleSmall);Text(chosen.explanation,style=MaterialTheme.typography.bodySmall)}
            else Text(if(regions.isEmpty())"No localized observation retained" else "Tap a mapped observation",style=MaterialTheme.typography.bodySmall)
            Text("Observed support, not a canonical identity or artistic verdict.",style=MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(selected=!raw,onClick={raw=false},label={Text("Finished")})
            if(observed?.raw!=null)FilterChip(selected=raw,onClick={raw=true;map=false},label={Text("Historical intermediate")})
            FilterChip(selected=map,enabled=observed!=null,onClick={map=!map;raw=false},label={Text("Review map")})
            TextButton(onClick=::open){Text("Full size")}
            FilterChip(selected=compareMode,onClick={compareMode=!compareMode;if(!compareMode)comparison=null},label={Text("Compare another")})
            TextButton(onClick={onVary(exact)}){Text("Vary artwork")}
        }
        if(compareMode){
            comparison?.let{NexusArtworkComparison(activity,exact,it)}?:Text("Choose another retained artwork below to compare the actual originals.")
        }
        if(observed!=null){
            val native=observed.native
            Text("${native.getInt("width")} × ${native.getInt("height")} · ${NexusArtworkPlan.Format.fromWire(native.getJSONObject("artworkPlan").optString("outputFormat","png")).title} · five internal phases",style=MaterialTheme.typography.titleMedium)
            if(native.optJSONObject("artworkFullRaster")!=null)Text("Full-resolution pixels independently read back",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={report=!report}){Text(if(report)"Hide construction review" else "Construction review")}
            if(report){
                native.optJSONObject("artworkFoundationFrame")?.let{frame->
                    val source=frame.getJSONArray("nativeResolution");val crop=frame.getJSONObject("crop")
                    Text("Foundation framing: ${source.getInt(0)} × ${source.getInt(1)} native → ${crop.getInt("width")} × ${crop.getInt("height")} undistorted composition · ${frame.optJSONArray("alternatives")?.length()?:1} framing observations",style=MaterialTheme.typography.bodySmall)
                }
                val phases=native.getJSONArray("artworkPhases")
                for(i in 0 until phases.length()){
                    val phase=phases.getJSONObject(i)
                    val label=NexusArtworkPlan.Phase.entries.getOrNull(i)?.label?:phase.getString("phase")
                    val current=phase.optJSONObject("construction")
                    val legacy=phase.optJSONArray("candidates")
                    val actual=if(current!=null)listOf(current)else (0 until (legacy?.length()?:0)).map{checkNotNull(legacy).getJSONObject(it)}
                    Text("${i+1}. $label · "+if(phase.optString("state")=="retained-preceding-state"||phase.optString("selection")=="retained-parent")"preceding state preserved" else "construction retained")
                    val fused=actual.sumOf{it.optLong("actualFusedWindows")}
                    val winning=current?.takeIf{it.optString("rasterSha256")==phase.optString("rasterSha256")}?:actual.firstOrNull{
                        phase.optString("winnerSeed").isNotBlank()&&it.optString("seed")==phase.optString("winnerSeed")}
                    if(fused>0)Text("Wider composition fused with local field in $fused windows",style=MaterialTheme.typography.bodySmall)
                    winning?.optJSONObject("integratedTexture")?.let{Text("Acquired texture integrated during fine construction",style=MaterialTheme.typography.bodySmall)}
                    winning?.optJSONObject("fullRaster")?.optJSONObject("nativeWindowOverlap")?.let{overlap->
                        val rms=overlap.optDouble("linearRgbDisagreementRms",Double.NaN)
                        if(rms.isFinite())Text("Native overlap disagreement: "+String.format(java.util.Locale.ROOT,"%.3f",rms)+
                            " · ${overlap.getLong("visibleOverlapContributions")} actual visible overlaps",style=MaterialTheme.typography.bodySmall)
                    }
                }
                native.optJSONObject("artworkFoundationFrame")?.optJSONObject("sharedLattice")?.let{lattice->
                    Text("Shared global latent · ${lattice.getInt("completedSteps")} synchronized steps · ${lattice.getInt("decodedWindows")} learned windows",style=MaterialTheme.typography.bodySmall)
                }
                native.optJSONObject("artworkFoundationFrame")?.optJSONObject("analyticConstruction")?.let{drawing->
                    Text("Acquired analytic foundation · ${drawing.optInt("curves")} planar curves · ${drawing.optInt("patches")} anatomical patches · ${drawing.optInt("joints")} joints",style=MaterialTheme.typography.bodySmall)
                    if(drawing.optBoolean("structuredStateRetained"))Text("Actual native drawing construction preserved in this result",style=MaterialTheme.typography.bodySmall)
                }
                val enhancement=native.optJSONObject("artworkEnhancement")
                val texture=native.optJSONObject("artworkTextureCodec")
                val packedTexture=native.optJSONObject("artworkPackedTextureDetail")
                if(packedTexture?.optBoolean("selected")==true)Text("Acquired multilevel fine-detail reconstruction selected",style=MaterialTheme.typography.bodySmall)
                if(texture?.optBoolean("selected")==true)Text("Acquired texture reconstruction selected")
                else if(enhancement!=null)Text(if(enhancement.optBoolean("selected"))"Enhanced version selected" else "Raw version retained after comparison")
                if(texture!=null&&!texture.optBoolean("selected"))Text(if(texture.optString("status")=="temporarily-unavailable")"Acquired texture alternative was temporarily unavailable" else "Acquired texture alternative compared and not selected",style=MaterialTheme.typography.bodySmall)
                Text("Artistic appreciation: "+if(!PersonalRating.isScore(rating.toInt()))"not rated" else "${rating.toInt()}/100 (your rating)",style=MaterialTheme.typography.bodyMedium)
            }
        }else if(failure)Text("This is an earlier artwork or its detailed receipt is unavailable.")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton(onClick={
                scope.launch{
                    try{
                        val intent=withContext(Dispatchers.IO){
                            NexusIntegratedResults.resolve(app,uri).also{(current,file)->require(current==exact);NexusIntegratedResults.verify(file,current,signal)}
                            val receiver=NexusIntegratedExecutables.retainedBinding(app,profile,exact.producer)
                            require(receiver.revision==exact.revision&&receiver.namespace==exact.namespace&&!NexusIntegratedExecutables.retained(app,receiver).candidate)
                            NexusMeasuredProduction.current(app,receiver,null)
                            val observation=NexusArtworkLibrary.comparisonSource(app,exact,signal).native
                            Intent(activity,NexusCanvasActivity::class.java).setData(NexusPrivateReviewSource.uri(app,receiver))
                                .putExtra(NexusCanvasActivity.ARTWORK_HEAD,observation.optString("artworkHead").takeIf{it.isNotBlank()})
                                .putExtra("project",project).putExtra(NexusCanvasActivity.ARTWORK_RESULT,NexusResultReference.save(app,exact))
                        }
                        activity.startActivity(intent)
                    }catch(_:Exception){status="The retained image or the approved editor is unavailable."}
                }
            }){Text("Correct region")}
            OutlinedButton(onClick={ratingEdit=!ratingEdit}){Text(if(!PersonalRating.isScore(rating.toInt()))"Rate" else "${rating.toInt()}/100")}
        }
        if(ratingEdit){
            Text(if(!PersonalRating.isScore(rating.toInt()))"Not rated" else "Your rating: ${rating.toInt()}/100")
            fun saveRating(score:Int){
                require(PersonalRating.isInput(score));rating=score.toFloat()
                scope.launch(Dispatchers.IO){
                    NexusRegistry(app).setFileRating(NexusArtworkLibrary.ratingIdentity(app,exact,review?.native),score)
                    review?.native?.let{NexusArtworkPreference.record(app,exact,it)}
                }
            }
            Slider(value=if(!PersonalRating.isScore(rating.toInt()))0f else rating,onValueChange={rating=it},
                valueRange=PersonalRating.MIN.toFloat()..PersonalRating.MAX.toFloat(),
                onValueChangeFinished={if(PersonalRating.isScore(rating.toInt()))saveRating(rating.toInt())})
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                TextButton(onClick={saveRating(0)}){Text("Neutral 0")}
                TextButton(enabled=PersonalRating.isScore(rating.toInt()),onClick={saveRating(PersonalRating.UNRATED)}){Text("Clear rating")}
            }
        }
        if(status.isNotBlank())Text(status)
        Text("Recent artwork",style=MaterialTheme.typography.titleMedium)
        // Bounded keyset page; media previews are existing Library previews,
        // not copies of full-resolution images stored in a second catalogue.
        for(item in page?.items.orEmpty().chunked(2))Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            for(entry in item){val image=entry.media?:continue
                Column(Modifier.weight(1f).clickable{if(compareMode){if(image!=exact)comparison=image}else{selected=image;raw=false;report=false}}){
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
private data class ArtworkRegion(val id:String,val label:String,val explanation:String,val bounds:List<Float>,val correction:Boolean)
/** Convert only explicitly reported native coordinates. Parts are in the
 * observer's projected raster, planned subject supports are normalized.
 * Neither is a guessed face detector or proof of canonical identity. */
private fun artworkReviewRegions(native:JSONObject):List<ArtworkRegion>{
    val review=native.optJSONObject("review")?:return emptyList()
    val result=mutableListOf<ArtworkRegion>()
    val resolution=review.optJSONArray("observedResolution")
    val w=resolution?.optInt(0)?:0;val h=resolution?.optInt(1)?:0
    fun bounds(values:List<Double>):List<Float>?=values.takeIf{it.size==4&&it.all{v->v.isFinite()&&v in 0.0..1.0}&&it[2]>it[0]&&it[3]>it[1]}?.map{it.toFloat()}
    val characters=native.optJSONObject("artworkConstruction")?.optJSONArray("characters")
    val names=buildMap<String,String>{if(characters!=null)for(i in 0 until characters.length()){
        val row=characters.optJSONObject(i)?:continue;put(row.optString("id"),row.optString("name"))}}
    val subjects=review.optJSONArray("subjectObservations")
    if(subjects!=null)for(i in 0 until subjects.length()){
        val row=subjects.optJSONObject(i)?:continue;val box=row.optJSONArray("bounds")?:continue
        val support=bounds((0..3).map{box.optDouble(it)})?:continue
        val id=row.getString("identity");val state=row.optString("state")
        val message=when(state){
            "bounded-appearance-observed"->"Measured appearance within this explicitly bound subject region."
            "ambiguous-appearance"->"A competing selected character explains this observed appearance at least as well."
            "no-measured-appearance"->"Planned subject support is known; no acquired appearance evidence was available."
            else->"Subject appearance is unresolved on the observed raster."
        }
        result.add(ArtworkRegion("subject/$i",names[id]?.takeIf{it.isNotBlank()}?:"Subject ${i+1}",message,support,state!="bounded-appearance-observed"))
    }
    val corrections=review.optJSONArray("correctionRegions")
    if(corrections!=null&&w>0&&h>0)for(i in 0 until corrections.length()){
        val row=corrections.optJSONObject(i)?:continue;val box=row.optJSONArray("box")?:continue
        val lo=box.optJSONArray(0)?:continue;val hi=box.optJSONArray(1)?:continue
        val support=bounds(listOf(lo.optDouble(0)/w,lo.optDouble(1)/h,(hi.optDouble(0)+1)/w,(hi.optDouble(1)+1)/h))?:continue
        val causes=row.optJSONArray("causes")?:continue
        val reasons=(0 until causes.length()).mapNotNull{j->causes.optJSONObject(j)?.optString("measurement")?.substringBefore('/')}
            .distinct().map{when(it){"shape"->"shape mismatch";"fragmentation"->"fragmented support";"absent"->"missing support";else->it}}
        result.add(ArtworkRegion("part/$i","Construction region ${row.optInt("part",i)+1}",reasons.joinToString(", ").replaceFirstChar{it.uppercase()},support,true))
    }
    return result
}
private fun artworkFrame(w:Float,h:Float,imageW:Int,imageH:Int):Pair<Offset,Size>{
    val scale=minOf(w/imageW,h/imageH);val size=Size(imageW*scale,imageH*scale)
    return Offset((w-size.width)/2,(h-size.height)/2) to size
}
@Composable private fun ArtworkReviewOverlay(w:Int,h:Int,regions:List<ArtworkRegion>,chosen:String?,select:(String?)->Unit,modifier:Modifier){
    Canvas(modifier.pointerInput(w,h,regions){detectTapGestures{point->
        val (origin,frame)=artworkFrame(size.width.toFloat(),size.height.toFloat(),w,h)
        val x=(point.x-origin.x)/frame.width;val y=(point.y-origin.y)/frame.height
        select(regions.filter{r->x in r.bounds[0]..r.bounds[2]&&y in r.bounds[1]..r.bounds[3]}
            .minByOrNull{r->(r.bounds[2]-r.bounds[0])*(r.bounds[3]-r.bounds[1])}?.id)
    }}){
        val (origin,frame)=artworkFrame(size.width,size.height,w,h)
        for(region in regions){val b=region.bounds;val top=origin+Offset(b[0]*frame.width,b[1]*frame.height)
            val area=Size((b[2]-b[0])*frame.width,(b[3]-b[1])*frame.height)
            val color=if(region.correction)Color(0xFFFFB85C) else Color(0xFF66D9D0)
            if(region.id==chosen)drawRect(color.copy(alpha=.22f),topLeft=top,size=area)
            drawRect(color,topLeft=top,size=area,style=Stroke(width=if(region.id==chosen)3.dp.toPx() else 1.5.dp.toPx()))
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

@Composable internal fun NexusArtworkIntelligence(activity:Activity,profile:String="E01"){
    val app=activity.applicationContext
    var editions by remember{mutableStateOf<List<NexusIntegratedExecutables.Revision>>(emptyList())}
    var selected by remember{mutableStateOf<String?>(null)}
    var ready by remember{mutableStateOf<String?>(null)}
    var capacity by remember{mutableStateOf<NexusCanvasCapacity.Grid?>(null)}
    var status by remember{mutableStateOf("Opening actual Artwork edition")}
    val signal=remember{CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(Unit){
        try{
            val result=withContext(Dispatchers.IO){
                val active=try{NexusOrdinaryVisualEdition.open(app,profile,signal)}
                catch(cancel:CancellationException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();null}
                val retained=NexusIntegratedExecutables.editions(app,profile).mapNotNull{row->
                    runCatching{NexusIntegratedExecutables.retained(app,
                        NexusIntegratedExecutables.retainedBinding(app,profile,row.sha))}.getOrNull()
                }+NexusIntegratedExecutables.candidates(app,profile)
                val activeRevision=active?.let{NexusIntegratedExecutables.retained(app,it)}
                (listOfNotNull(activeRevision)+retained).distinctBy{it.binding.sha} to active?.sha
            }
            editions=result.first;ready=result.second;selected=editions.firstOrNull()?.binding?.sha
            status=if(editions.isEmpty())"No retained Artwork edition or candidate is available." else ""
        }catch(cancel:CancellationException){throw cancel}
        catch(e:Exception){status=e.message?:"No acquired Artwork edition is available"}
    }
    val edition=editions.firstOrNull{it.binding.sha==selected}
    LaunchedEffect(edition,ready){
        capacity=null
        if(edition!=null&&edition.binding.sha==ready){
            try{capacity=withContext(Dispatchers.IO){NexusCanvasCapacity.inspect(app,edition.binding,signal,artwork=true)}}
            catch(cancel:CancellationException){throw cancel}catch(_:Exception){signal.throwIfCanceled()}
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("Artwork intelligence",style=MaterialTheme.typography.titleLarge)
        if(editions.size>1)Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            for(row in editions)FilterChip(selected=row.binding.sha==selected,onClick={selected=row.binding.sha},
                label={Text(if(row.binding.sha==ready)"Current edition" else (if(row.candidate)"Candidate " else "Retained ")+row.binding.revision.take(8))})
        }
        capacity?.let{Text("Acquired native window: ${it.w} × ${it.h}")}
        edition?.let{current->
            Text(when{current.binding.sha==ready->"Current acquired edition";current.candidate->"Private candidate · independent review pending";else->"Retained revision · review only"},style=MaterialTheme.typography.titleSmall)
            Text("Native revision ${current.binding.revision.take(12)}",style=MaterialTheme.typography.labelMedium)
            key(current.binding.sha){NexusArtworkStudies(activity,current)}
            Button(onClick={NexusPrivateReviewSource.launch(activity,current.binding,current.admission.trust)}){Text("Explore its visual studies")}
        }
        Text("Native studies, construction geometry, rendering and observed revisions are owned by this exact $profile file. A ready edition is not proof of artistic competence.",style=MaterialTheme.typography.bodyMedium)
        if(status.isNotBlank())Text(status)
    }
}
