package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class MotionPose(val key:String,val phase:Float=0.5f,val strength:Float=1f,
                              val x:Float=0.5f,val y:Float=0.5f,val radius:Float=0.25f,val yaw:Float=0f){
    fun centre(t:Float)=radius.toDouble()+(1.0-2.0*radius)*t
}
private data class MotionObservation(val before:Bitmap,val after:Bitmap,val report:JSONObject)

private object MotionInspection {
    private const val FRONT="front-x-right-y-up-z-depth"

    private fun bitmap(text:String,side:Int,signal:CancellationSignal):Bitmap{
        require((side==64||side==160)&&text.length==8*side*side)
        fun octet(i:Int)=text[i].digitToInt(16)*16+text[i+1].digitToInt(16)
        val pixels=IntArray(side*side){i->
            if(i%1024==0)signal.throwIfCanceled()
            val j=i*8
            android.graphics.Color.argb(octet(j+6),octet(j),octet(j+2),octet(j+4))
        }
        return Bitmap.createBitmap(pixels,side,side,Bitmap.Config.ARGB_8888)
    }

    fun target(c:Context,row:JSONObject,uri:Uri,surface:Boolean,signal:CancellationSignal):JSONObject{
        NexusPhoneBudget.ready(c,signal)
        if(surface){
            val pin=NexusKnowledgeFiles.binding(row)
            require(pin.profile=="K06")
            val scope=NexusKnowledgeFiles.admission(c,pin)
            return NexusWrittenStudyAllowance.open(c,scope,JSONArray(),JSONArray(),signal)
                .append(c,uri,signal,mesh=true).put("kind","surface").put("alignment",FRONT)
        }
        val selected=NexusVisualKnowledge.projection(c,uri,signal,detail=true)
        val view=selected.getString("detailRgba")
        return JSONObject().put("kind","artwork").put("sha256",selected.getString("sha256"))
            .put("rgba",view).put("projectionSha256",NexusCorpusProtocol.digest(view))
    }

    fun inspect(c:Context,row:JSONObject,source:JSONObject,pose:MotionPose,
                signal:CancellationSignal):MotionObservation{
        NexusPhoneBudget.ready(c,signal)
        val pin=NexusKnowledgeFiles.binding(row)
        val exact=NexusKnowledgeFiles.metadata(c,pin)
        require(pin.profile=="K06"&&exact.optBoolean("visual"))
        val surface=source.getString("kind")=="surface"
        // Reuse the immutable selected UTF-8 text, not a second JSON encoding
        // of the whole mesh simply to change the inspection camera.
        val target=if(surface)JSONObject().apply{
            for(key in listOf("kind","alignment","text","sha256"))put(key,source.getString(key))
            put("yaw",pose.yaw.toDouble())
        }else source
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val request=JSONObject().put("method","motionStudyPreview").put("namespace",pin.namespace)
                .put("expected",pin.revision).put("manifestChunk",exact.getString("manifestChunk"))
                .put("driver",pose.key).put("phase",pose.phase.toDouble()).put("strength",pose.strength.toDouble())
                .put("radius",pose.radius.toDouble())
                .put("centre",JSONArray().put(pose.centre(pose.x)).put(pose.centre(pose.y)))
                .put("target",target)
            val result=JSONObject(native.request(request.toString()))
            require(result.getString("schema")=="asterion.motion-inspection/1"&&result.getString("scope")=="read-only-preview"&&
                result.getString("namespace")==pin.namespace&&result.getString("revision")==pin.revision&&
                result.getString("driver")==pose.key&&result.getString("targetSha256")==source.getString("sha256")&&
                !result.getBoolean("independentQualification")&&!result.getBoolean("contactVerified"))
            val view=result.getJSONObject("observation")
            val side=if(surface)160 else 64
            require(view.getString("kind")==source.getString("kind")&&result.getInt("side")==side)
            if(surface)require(view.getString("alignment")==FRONT&&view.getDouble("yaw")==pose.yaw.toDouble()&&
                view.getBoolean("depthUnchanged")&&view.getBoolean("localOrientationCheckedAcrossPath")&&
                !view.getBoolean("selfIntersectionVerified")&&view.getString("representation")=="orthographic-wire")
            val before=bitmap(if(surface)result.getString("beforeRgba")else source.getString("rgba"),side,signal)
            val after=bitmap(result.getString("rgba"),side,signal)
            result.remove("rgba");result.remove("beforeRgba")
            MotionObservation(before,after,result)
        }
    }
}

@Composable
internal fun MotionPreviewPane(c:Context,row:JSONObject,paths:JSONObject,enabled:Boolean,
                               busy:(CancellationSignal?)->Unit){
    val keys=remember(paths){paths.keys().asSequence().sorted().filter{key->
        val track=paths.getJSONObject(key).getJSONArray("controls")
        (0 until track.length()).any{i->val p=track.getJSONArray(i);p.getDouble(0)!=0.0||p.getDouble(1)!=0.0}
    }.toList()}
    if(keys.isEmpty()){
        Text("No moving region stayed in view across every frame. No path was guessed.")
        return
    }
    val scope=rememberCoroutineScope()
    var opened by remember{mutableStateOf(false)}
    var pose by remember(keys){mutableStateOf(MotionPose(keys.first()))}
    var source by remember{mutableStateOf<JSONObject?>(null)}
    var result by remember{mutableStateOf<MotionObservation?>(null)}
    var signal by remember{mutableStateOf<CancellationSignal?>(null)}
    var message by remember{mutableStateOf("")}
    DisposableEffect(Unit){onDispose{signal?.cancel()}}
    fun select(value:MotionPose){
        if(signal!=null||!enabled)return
        pose=value;result=null;message=""
    }
    fun preview(uri:Uri?,surface:Boolean=false){
        if(!enabled||signal!=null)return
        val previous=if(uri==null)source else null
        if(uri!=null)source=null
        val selected=pose
        val stop=CancellationSignal()
        signal=stop;busy(stop);message="Checking the signed path and target…"
        result=null
        scope.launch{
            try{
                val target=if(uri!=null)withContext(Dispatchers.IO){MotionInspection.target(c,row,uri,surface,stop)}
                    else checkNotNull(previous)
                stop.throwIfCanceled()
                source=target
                val observed=withContext(Dispatchers.IO){MotionInspection.inspect(c,row,target,selected,stop)}
                stop.throwIfCanceled()
                result=observed
                message=""
            }catch(cancel:CancellationException){throw cancel}
            catch(_:LinkageError){message="Native Motion inspection is unavailable."}
            catch(e:Exception){message=if(stop.isCanceled)"Preview cancelled" else e.message?:"Cannot read this target."}
            finally{signal=null;busy(null)}
        }
    }
    val choose=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)preview(uri)}
    val chooseSurface=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)preview(uri,surface=true)
    }
    if(!opened){
        OutlinedButton(enabled=enabled,onClick={opened=true}){Text("Try a path on an image or 3D surface")}
        return
    }
    Text("Choose a tracked starting area, then place its movement on your target. This read-only study does not train the tool or export an Animation.")
    val index=keys.indexOf(pose.key)
    val origin=paths.getJSONObject(pose.key).getJSONArray("originPixels")
    Text("Row ${origin.getInt(1)/8+1} · column ${origin.getInt(0)/8+1} · path ${index+1} of ${keys.size}")
    if(keys.size>1)Row{
        TextButton(enabled=enabled&&index>0,onClick={select(pose.copy(key=keys[index-1]))}){Text("Previous path")}
        TextButton(enabled=enabled&&index<keys.lastIndex,onClick={select(pose.copy(key=keys[index+1]))}){Text("Next path")}
    }
    Text("Position in the movement · ${(100*pose.phase).toInt()}%")
    Slider(pose.phase,{select(pose.copy(phase=it))},enabled=enabled)
    Text("Strength · ${(100*pose.strength).toInt()}% of the allowed shift")
    Slider(pose.strength,{select(pose.copy(strength=it))},enabled=enabled)
    Text("Target centre · ${(pose.centre(pose.x)*100).toInt()}% across, ${(pose.centre(pose.y)*100).toInt()}% down")
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Column(Modifier.weight(1f)){
            Text("Horizontal")
            Slider(pose.x,{select(pose.copy(x=it))},enabled=enabled)
        }
        Column(Modifier.weight(1f)){
            Text("Vertical")
            Slider(pose.y,{select(pose.copy(y=it))},enabled=enabled)
        }
    }
    Text("Radius · ${(pose.radius*100).toInt()}% of the view")
    Slider(pose.radius,{select(pose.copy(radius=it))},enabled=enabled,valueRange=0.05f..0.5f)
    OutlinedButton(enabled=enabled,onClick={choose.launch(arrayOf("image/*"))}){
        Text("Choose an opaque image · 64 × 64 preview")
    }
    Text("For 3D, use a triangulated OBJ facing forward: +X right, +Y up, Z depth. The selected column moves across all depths. Its centre and radius use the longest axis as the full view.")
    OutlinedButton(enabled=enabled,onClick={chooseSurface.launch(arrayOf("*/*"))}){
        Text("Choose an aligned OBJ")
    }
    if(source?.optString("kind")=="surface"){
        Text("View angle · ${pose.yaw.toInt()}°")
        Slider(pose.yaw,{select(pose.copy(yaw=it))},enabled=enabled,valueRange=-90f..90f)
    }
    if(source!=null)Button(enabled=enabled,onClick={preview(null)}){Text("Show this pose")}
    if(message.isNotBlank())Text(message)
    result?.let{frame->
        val details=frame.report
        val view=details.getJSONObject("observation")
        val surface=view.getString("kind")=="surface"
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Image(frame.before.asImageBitmap(),if(surface)"Starting surface preview" else "Starting 64 × 64 image preview",
                Modifier.weight(1f).aspectRatio(1f))
            Image(frame.after.asImageBitmap(),"Retargeted pose preview",Modifier.weight(1f).aspectRatio(1f))
        }
        Text(String.format("Previewed pose at %.3f s · %.1f%% of the measured shift",
            details.getDouble("time"),100*details.getDouble("gain")))
        if(surface){
            Text("${view.getInt("changedVertices")} of ${view.getInt("positions")} positions moved · ${view.getInt("faces")} triangles")
            Text("Violet edges moved. Both sides are visible. Depth stayed fixed and triangle orientation was checked along the path. No rig, contact or collision check.")
        }else Text("${view.getInt("changedPixels")} pixels changed within the selected area. Outside pixels stay fixed.")
        if(details.getDouble("maximumGain")<1.0)Text("The whole path is scaled to keep the local deformation from folding over itself.")
    }
    TextButton(enabled=enabled,onClick={source=null;result=null;opened=false;message=""}){Text("Close preview")}
}
