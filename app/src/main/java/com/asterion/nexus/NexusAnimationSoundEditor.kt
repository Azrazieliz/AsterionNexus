package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

@Composable internal fun AnimationSoundEditor(take:E04Take,selected:Int,enabled:Boolean,onEdit:(E04Take)->Unit){
    var expanded by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val app=LocalContext.current.applicationContext
    val current by rememberUpdatedState(take)
    val available by rememberUpdatedState(enabled)
    val edit by rememberUpdatedState(onEdit)
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var focus by remember{mutableStateOf<String?>(null)}
    val signal=remember{CancellationSignal()}
    DisposableEffect(Unit){onDispose{signal.cancel()}}
    OutlinedButton(enabled=enabled&&!busy,onClick={expanded=!expanded}){
        Text(if(expanded)"Hide sound cues" else "Sound cues · "+take.cues.size)
    }
    if(!expanded)return
    Text("Use only authorized scores and vocal performances. Cue positions are absolute frames from zero; reordering a shot does not retime the sound. No learning or voice imitation.")
    val startFrame=take.shots.take(selected).sumOf{it.frames.toLong()}
    val total=take.shots.sumOf{it.frames.toLong()}
    Text("Add at shot ${selected+1} · frame $startFrame",style=MaterialTheme.typography.titleSmall)
    val idle=enabled&&!busy
    CreativeResultPicker(listOf("E05","E06"),"audio/wav",idle&&total in 1..Int.MAX_VALUE.toLong(),
        take.project.takeIf{it.isNotBlank()},personalRelevance=true){sound->
            busy=true;error=""
            val before=take
            scope.launch{
                try{
                    val media=withContext(Dispatchers.IO){E04Sound.forAssembly(app,sound,signal,before.project.takeIf{it.isNotBlank()})}
                    if(available&&current==before){
                        val added=E04Cue(media,startFrame.toInt(),role=if(sound.profile=="E06")"dialogue" else "score")
                        edit(before.copy(cues=before.cues+added))
                        focus=added.id
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error="Select an exact retained Sound or Voice recording."}
                finally{busy=false}
            }
    }
    if(busy)Text("Checking the retained audio…")
    if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
    if(take.cues.isEmpty())return
    Row(Modifier.horizontalScroll(rememberScrollState())){
        for(cue in take.cues)FilterChip(selected=focus==cue.id,onClick={focus=cue.id},enabled=idle,label={Text(cue.role+" · "+cue.frame)})
    }
    val cue=take.cues.firstOrNull{it.id==focus}?:take.cues.first()
    fun update(next:E04Cue){onEdit(take.copy(cues=take.cues.map{if(it.id==next.id)next else it}))}
    val sound=cue.sound
    Text(sound.profile+" · "+sound.sha.take(12)+" · "+sound.rate+" Hz · "+sound.channels+" ch · "+sound.samples+" samples per channel")
    Row(Modifier.horizontalScroll(rememberScrollState())){
        for(role in if(sound.profile=="E06")listOf("dialogue","singing") else listOf("score","effect","ambience")){
            FilterChip(selected=cue.role==role,onClick={update(cue.copy(role=role))},label={Text(role)},enabled=idle)
        }
    }
    fun number(value:Int)=if(value<0)"" else value.toString()
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        OutlinedTextField(number(cue.frame),{update(cue.copy(frame=it.toIntOrNull()?:-1))},Modifier.weight(1f),
            enabled=idle,label={Text("Frame")},singleLine=true)
        OutlinedTextField(number(cue.start),{update(cue.copy(start=it.toIntOrNull()?:-1))},Modifier.weight(1f),
            enabled=idle,label={Text("Sample in")},singleLine=true)
        OutlinedTextField(number(cue.end),{update(cue.copy(end=it.toIntOrNull()?:-1))},Modifier.weight(1f),
            enabled=idle,label={Text("End excl.")},singleLine=true)
    }
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        OutlinedTextField(number(cue.fadeIn),{update(cue.copy(fadeIn=it.toIntOrNull()?:-1))},Modifier.weight(1f),
            enabled=idle,label={Text("Fade in · samples")},singleLine=true)
        OutlinedTextField(number(cue.fadeOut),{update(cue.copy(fadeOut=it.toIntOrNull()?:-1))},Modifier.weight(1f),
            enabled=idle,label={Text("Fade out · samples")},singleLine=true)
    }
    Text("Overlapping cues can fade into each other without changing their original recordings.")
    if(cue.start>=0&&cue.end>cue.start){
        val short=minOf(sound.rate/20,(cue.end-cue.start)/2)
        if(short>=2)TextButton(enabled=idle,onClick={update(cue.copy(fadeIn=short,fadeOut=short))}){
            Text("Set short edge fades")
        }
    }
    Text("Gain · ${(cue.gain*100).toInt()}%")
    Slider(cue.gain.toFloat(),{update(cue.copy(gain=it.toDouble()))},valueRange=0.01f..1f,enabled=idle)
    if(total in 1..Int.MAX_VALUE.toLong()&&take.fps in 1..65535){
        val rate=take.mixRate
        val valid=runCatching{cue.place(total.toInt(),take.fps,rate)}.getOrNull()
        if(valid!=null)Text("Mix · ${valid.first} to ${valid.until} samples at $rate Hz · stereo")
        else Text("Set an in-range frame, trim and fades within this cue.",color=MaterialTheme.colorScheme.error)
        if(cue.frame>=0&&cue.frame<total&&cue.start in 0 until sound.samples){
            val limit=cue.fittingEnd(total.toInt(),take.fps,rate)
            if(limit>cue.start&&limit!=cue.end){
                val fadesFit=cue.fadeIn.toLong()+cue.fadeOut<=limit-cue.start
                TextButton(enabled=idle&&fadesFit,onClick={update(cue.copy(end=limit))}){
                    Text(if(limit<cue.end)"Trim cue to fit · end at sample $limit" else "Use up to sample $limit")
                }
                if(!fadesFit)Text("Reduce the fades before shortening this cue.")
            }
            if(cue.end>limit&&cue.end<=sound.samples){
                val needed=cue.neededFrames(take.fps,rate)
                val last=take.shots.last()
                if(needed in (total+1)..Int.MAX_VALUE.toLong()&&E04Cue.tick(needed.toInt(),take.fps,rate)<=0xffff_ffffL){
                    val length=(last.frames+needed-total).toInt()
                    Text("To keep the selected audio, extend the last shot. This retimes its movement, not the recording.")
                    OutlinedButton(enabled=idle,onClick={
                        onEdit(take.copy(shots=take.shots.dropLast(1)+last.copy(frames=length)))
                    }){Text("Extend shot "+take.shots.size+" to $length frames")}
                }
            }
        }
    }
    val linked=take.shots.mapIndexedNotNull{n,shot->(n+1).takeIf{
        shot.layers.any{it.pulse?.cue==cue.id}||shot.surface?.skin?.morph?.response?.cue==cue.id
    }}
    if(linked.isNotEmpty())Text("Linked to shot "+linked.joinToString()+". Unlink the stage responses before removing this cue.")
    else Text("In Stage subjects & effects you can link this sound to a hinge, opacity or a rig’s blend shape.")
    TextButton(enabled=idle&&linked.isEmpty(),onClick={onEdit(take.copy(cues=take.cues.filterNot{it.id==cue.id}))}){Text("Remove cue")}
}

private enum class AnimationDocument(val type:String,val suffix:String){
    PICTURES("image/apng","apng"),MOVIE("video/quicktime","mov"),AVC_SOUND("video/quicktime","mov"),
    COMPATIBLE("video/mp4","mp4"),EDIT("application/json","json")
}

/** Only an explicit owner-selected, empty destination gets a copy. No Control
 * grant is involved. The editable JSON references exact sources, never the
 * source recordings, generated text, raw file paths or Keystore material. */
@Composable internal fun AnimationExport(pin:NexusPrivateReviewSource.Binding,plan:String,movie:Boolean,enabled:Boolean,
                                            expectedSelection:NexusDirectorResultOpen.Selection?=null){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val requestScope=pin.sha+":"+plan+":"+(expectedSelection?.identity(app)?:"")+":"
    var request by rememberSaveable(requestScope){mutableStateOf<String?>(null)}
    var job by remember{mutableStateOf<CancellationSignal?>(null)}
    var message by remember{mutableStateOf("")}
    DisposableEffect(Unit){onDispose{job?.cancel()}}
    val destination=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){response->
        val selected=AnimationDocument.values().singleOrNull{request==requestScope+it.name}
        request=null
        val uri=response.data?.data
        if(response.resultCode==Activity.RESULT_OK&&uri!=null&&selected!=null){
            val signal=CancellationSignal()
            job=signal;message="Checking retained revision…"
            scope.launch{
                try{
                    withContext(Dispatchers.IO){
                        val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        require(NexusNativeOutputGrant.admitted(response.data?.flags?:0,flags,
                            NexusNativeOutputGrant.identity(app,uri),emptyList())){"Choose a new readable and writable document"}
                        val saved=NexusIntegratedResults.sequence(app,pin,plan)
                        expectedSelection?.requireExact(saved)
                        val base=NexusAnimationTakes.base(app,pin)
                        NexusIntegratedResults.verify(saved.file,saved.saved,signal)
                        fun copy(file:File,sha:String)=NexusNativeOutputGrant.export(app,file,file.length(),sha,uri,signal){step->
                            scope.launch{if(job===signal)message=step}
                        }
                        if(selected==AnimationDocument.PICTURES){
                            saved.codec.readback(saved.file,saved.digest){signal.throwIfCanceled()}
                            copy(saved.file,saved.saved.sha)
                        }else if(selected==AnimationDocument.MOVIE){
                            require(movie&&saved.take.cues.isNotEmpty())
                            val file=NexusAnimationMovie.verified(base,saved,signal)
                            copy(file,saved.record.getJSONObject("movie").getString("sha256"))
                        }else if(selected==AnimationDocument.AVC_SOUND){
                            require(movie&&saved.take.cues.isNotEmpty())
                            scope.launch{if(job===signal)message="Checking the AVC picture clock and exact native soundtrack…"}
                            NexusE04RetainedMp4.exportWithSound(app,pin,saved,signal){stage->
                                NexusNativeOutputGrant.export(app,stage.file,stage.bytes,stage.sha256,uri,signal){step->
                                    scope.launch{if(job===signal)message=step}
                                }
                            }
                        }else if(selected==AnimationDocument.COMPATIBLE){
                            scope.launch{if(job===signal)message="Encoding the exact saved picture timing…"}
                            NexusE04RetainedMp4.export(app,pin,saved,signal){stage->
                                NexusNativeOutputGrant.export(app,stage.file,stage.bytes,stage.sha256,uri,signal){step->
                                    scope.launch{if(job===signal)message=step}
                                }
                            }
                        }else{
                            val p=NexusCorpusProtocol
                            val edit=JSONObject().put("schema","nexus.e04-shot-list/1").put("take",saved.take.json())
                                .put("plan",plan).put("producerNamespace",pin.namespace).put("production",saved.record)
                                .put("apngSha256",saved.saved.sha).put("trainingAuthorized",false)
                            val temp=File.createTempFile("shot-list-",null,app.cacheDir)
                            try{
                                val bytes=p.utf8(p.canonical(edit))
                                temp.outputStream().use{it.write(bytes);it.fd.sync()}
                                copy(temp,NexusAnimationSequence.sha(bytes))
                            }finally{temp.delete()}
                        }
                    }
                    message="Exported and checked the "+selected.suffix.uppercase()+" copy."
                }catch(e:CancellationException){throw e}
                catch(e:Exception){message=if(signal.isCanceled)"Stopped. The destination may be incomplete." else e.message?:"Export unavailable"}
                finally{job=null}
            }
        }
    }
    fun export(document:AnimationDocument){
        request=requestScope+document.name
        try{
            destination.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                .setType(document.type)
                .putExtra(Intent.EXTRA_TITLE,"animation-"+plan.take(10)+
                    (if(document==AnimationDocument.AVC_SOUND)"-avc" else "")+"."+document.suffix))
        }catch(_:Exception){request=null;message="No document destination available."}
    }
    val idle=enabled&&job==null&&request==null
    if(movie){
        OutlinedButton(enabled=idle,onClick={export(AnimationDocument.MOVIE)}){Text("Export original timed movie · MOV")}
        OutlinedButton(enabled=idle,onClick={export(AnimationDocument.AVC_SOUND)}){Text("Try AVC movie with sound · MOV")}
        Text("Nexus copies the AVC version only if this phone can read both tracks and all pictures are opaque. The original timed movie stays unchanged.")
    }else OutlinedButton(enabled=idle,onClick={export(AnimationDocument.COMPATIBLE)}){Text("Export compatible video · MP4")}
    OutlinedButton(enabled=idle,onClick={export(AnimationDocument.PICTURES)}){Text("Export silent animation · APNG")}
    TextButton(enabled=idle,onClick={export(AnimationDocument.EDIT)}){Text("Export editable shot list · JSON")}
    Text("The list includes directions, timing, project and source identifiers. Keep the referenced originals in Nexus.")
    if(message.isNotBlank())Text(message)
    if(job!=null)TextButton(onClick={job?.cancel()}){Text("Stop export")}
}
