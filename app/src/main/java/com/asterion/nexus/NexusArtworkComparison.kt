package com.asterion.nexus

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.*

/** Actual independent PNG originals, synchronized same-region inspection.
 * Nothing is regenerated, composited into a collage or supplied as a demo. */
@Composable internal fun NexusArtworkComparison(activity:Activity,left:NexusIntegratedResults.Saved,right:NexusIntegratedResults.Saved){
    val app=activity.applicationContext
    var pair by remember(left,right){mutableStateOf<Pair<NexusArtworkLibrary.ComparisonSource,NexusArtworkLibrary.ComparisonSource>?>(null)}
    var error by remember(left,right){mutableStateOf("")}
    var zoom by remember(left,right){mutableFloatStateOf(1f)}
    var x by remember(left,right){mutableFloatStateOf(.5f)}
    var y by remember(left,right){mutableFloatStateOf(.5f)}
    val signal=remember(left,right){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(left,right){
        fun source(saved:NexusIntegratedResults.Saved)=NexusArtworkLibrary.comparisonSource(app,saved,signal)
        try{pair=withContext(Dispatchers.IO){source(left) to source(right)}}catch(cancel:CancellationException){throw cancel}catch(e:Exception){error=e.message?:"Both full-resolution masters must be available"}
    }
    val sources=pair
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("Compare actual originals",style=MaterialTheme.typography.titleLarge)
        if(error.isNotBlank()){Text(error);return@Column}
        if(sources==null){LinearProgressIndicator(Modifier.fillMaxWidth());return@Column}
        val (a,b)=sources
        val crops by produceState<Pair<Bitmap,Bitmap>?>(null,a,b,zoom,x,y){
            @Suppress("DEPRECATION") fun decode(source:NexusArtworkLibrary.ComparisonSource):Bitmap{
                signal.throwIfCanceled()
                val w=max(1,(source.width/zoom).roundToInt());val h=max(1,(source.height/zoom).roundToInt())
                val l=(source.width*x-w/2f).roundToInt().coerceIn(0,source.width-w)
                val t=(source.height*y-h/2f).roundToInt().coerceIn(0,source.height-h)
                var sample=1;while(maxOf(w,h)/sample>1152)sample*=2
                val decoder=checkNotNull(BitmapRegionDecoder.newInstance(source.file.path,false))
                return try{require(decoder.width==source.width&&decoder.height==source.height)
                    checkNotNull(decoder.decodeRegion(Rect(l,t,l+w,t+h),BitmapFactory.Options().apply{inSampleSize=sample;inScaled=false}))
                }finally{decoder.recycle()}
            }
            value=try{withContext(Dispatchers.IO){decode(a) to decode(b)}}catch(cancel:CancellationException){throw cancel}catch(_:Exception){null}
        }
        val images=crops
        Row(Modifier.fillMaxWidth().pointerInput(a,b){detectTransformGestures{_,pan,scale,_->
            zoom=(zoom*scale).coerceIn(1f,32f);x=(x-pan.x/(size.width.toFloat()*zoom)).coerceIn(0f,1f);y=(y-pan.y/(size.height.toFloat()*zoom)).coerceIn(0f,1f)
        }},horizontalArrangement=Arrangement.spacedBy(4.dp)){
            for((name,native,bitmap) in listOf(Triple("A",a,images?.first),Triple("B",b,images?.second))){
                Column(Modifier.weight(1f)){
                    Text("$name · ${native.width} × ${native.height}",style=MaterialTheme.typography.labelLarge)
                    if(bitmap==null)Box(Modifier.fillMaxWidth().height(230.dp)){CircularProgressIndicator()}
                    else Image(bitmap.asImageBitmap(),"$name actual decoded artwork region",Modifier.fillMaxWidth().height(230.dp),contentScale=ContentScale.Fit)
                }
            }
        }
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Text("${String.format(java.util.Locale.ROOT,"%.1f",zoom)}×",style=MaterialTheme.typography.labelLarge)
            Slider(value=ln(zoom),onValueChange={zoom=exp(it)},valueRange=0f..ln(32f),modifier=Modifier.weight(1f))
            TextButton(onClick={zoom=1f;x=.5f;y=.5f}){Text("Reset")}
        }
        fun sourcePins(native:JSONObject):Map<String,Set<String>>?{
            val groups=linkedMapOf<String,MutableSet<String>>();val k=native.optJSONArray("artworkKnowledgeEvidence")?:return null
            for(i in 0 until k.length()){
                val item=k.optJSONObject(i)?:continue;val row=item.optJSONObject("source")?:item
                val profile=row.optString("profile");val id=row.optString("namespace");val rev=row.optString("revision")
                if(profile.isNotBlank()&&id.isNotBlank()&&rev.isNotBlank())groups.getOrPut(profile){linkedSetOf()}.add("$id/$rev")
            };return groups
        }
        val one=sourcePins(a.native);val two=sourcePins(b.native)
        val changed=if(one==null||two==null)emptyList()else (one.keys+two.keys).filter{one[it]!=two[it]}.map{when(it){"K01"->"Character";"K02"->"Methodology";"K03"->"Theme";"K04"->"Art style";else->it}}
        val aa=a.native.optJSONObject("artworkPlan");val bb=b.native.optJSONObject("artworkPlan")
        val controls=buildList{
            if(aa!=null&&bb!=null){
            if(aa.optString("themeVersion")!=bb.optString("themeVersion"))add("Theme version")
            val scoresA=aa?.optJSONObject("themeScores")?:JSONObject();val scoresB=bb?.optJSONObject("themeScores")?:JSONObject()
            for(key in (scoresA.keys().asSequence().toSet()+scoresB.keys().asSequence().toSet()).sorted()){
                if(scoresA.opt(key)!=scoresB.opt(key))add("Theme: "+key.substringAfterLast('/').replace('~',' ').replace('_',' '))
            }
            for((field,label) in listOf("steps" to "Integration steps","candidates" to "Candidate count","renderingProtocol" to "Rendering protocol","outputFormat" to "Export format","preference" to "Owner ranking revision")){
                if(aa?.opt(field)?.toString()!=bb?.opt(field)?.toString())add(label)
            }
            }
            if(a.width!=b.width||a.height!=b.height)add("Canvas size")
            if(a.native.optJSONObject("window")?.optString("artworkHead")!=b.native.optJSONObject("window")?.optString("artworkHead"))add("Acquired rendering head")
            if(a.native.optString("seed")!=b.native.optString("seed"))add("Seed")
            if(left.producer!=right.producer||left.revision!=right.revision)add("Producer revision")
        }
        if(one==null||two==null||aa==null||bb==null)Text("One original is a selective edit or lacks the full retained construction plan.",style=MaterialTheme.typography.bodySmall)
        if(changed.isNotEmpty()||controls.isNotEmpty())Text("Recorded changes: "+(changed+controls).distinct().joinToString(", "),style=MaterialTheme.typography.bodySmall)
        else if(one!=null&&two!=null&&aa!=null&&bb!=null)Text("No recorded Knowledge, seed or producer difference",style=MaterialTheme.typography.bodySmall)
        fun correction(native:JSONObject,base:NexusIntegratedResults.Saved):String?{
            val r=native.optJSONObject("review")?.optJSONObject("regime")?:return null
            if(r.optString("sourceSha256")!=base.sha||!r.optBoolean("referenceFidelityUsed")||r.optString("coverage")!="complete-original-pixels")return null
            return "${r.getLong("protectedPixels")} protected pixels · ${r.getLong("changedProtectedPixels")} changed outside the selected edit"
        }
        correction(a.native,right)?.let{Text("A edited from B: $it",style=MaterialTheme.typography.bodyMedium)}
        correction(b.native,left)?.let{Text("B edited from A: $it",style=MaterialTheme.typography.bodyMedium)}
        Text("Pinch or pan both originals together. The paired visual judgement is yours.",style=MaterialTheme.typography.bodySmall)
    }
}
