package com.asterion.nexus

import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** A scoped result never replaces a whole producer. Each supported action
 * uses the exact zero-seed operation observed by independent qualification.
 * No comparison target, shared operator or Knowledge input is accepted. */
private object ScopedProduction {
    fun input(profile:String,request:String,argument:String,notes:String):JSONObject{
        fun bounded(text:String,limit:Int)=text.trim().also{
            require(it.isNotBlank()&&NexusCorpusProtocol.utf8(it).size<=limit){"Enter 1–$limit UTF-8 bytes"}
        }
        fun words(raw:String)=if(raw.isBlank())emptyList()else raw.trim().split(Regex("\\s+"))
        val row=JSONObject().put("brief",bounded(request,1048576))
        when(profile){
            "E03"->row.put("argument",bounded(argument,1048576))
            "E04"->row.put("argument",argument.trim().toInt().also{require(it in 1..65535)})
            "E05"->row.put("argument",bounded(argument,1048576))
            "E06"->{
                val phones=words(argument).map(String::toInt)
                require(phones.all{it>=0})
                val score=JSONArray()
                for(word in words(notes)){
                    val fields=word.split('/')
                    require(fields.size==2)
                    score.put(JSONObject().put("frequency_hz",fields[0].toDouble().also{require(it in 1.0..4000.0)})
                        .put("samples",fields[1].toInt().also{require(it>0)}))
                }
                require(score.length()==0||score.length()==phones.size)
                row.put("argument",JSONArray(phones)).put("notes",score)
            }
            "E09"->row.put("argument",argument.trim().also{require(it.matches(Regex("K0[1-7]")))})
        }
        return row
    }
    class Result(val text:String,val bitmap:Bitmap?,val pcm:ShortArray?,val rate:Int)
    fun read(value:JSONObject):Result{
        val image=value.optJSONArray("pixels")?.let{data->
            val w=value.getInt("width");val h=value.getInt("height")
            require(w in 1..144&&h in 1..128&&w*h==data.length())
            Bitmap.createBitmap(IntArray(data.length()){data.getLong(it).toInt()},w,h,Bitmap.Config.ARGB_8888)
        }
        val rate=value.optInt("sampleRate",0)
        val samples=value.optJSONArray("pcm")?.let{data->
            require(rate in 4000..192000&&data.length() in 2..2*rate&&data.length()%2==0)
            ShortArray(data.length()){index->data.getInt(index).also{require(it in -32768..32767)}.toShort()}
        }
        return Result(value.getString("route")+"\n"+value.getString("summary"),image,samples,rate)
    }
    suspend fun listen(c:android.content.Context,output:Result){
        val samples=checkNotNull(output.pcm)
        val track=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setSampleRate(output.rate).build())
            .setBufferSizeInBytes(samples.size*2).setTransferMode(AudioTrack.MODE_STATIC).build()
        try{
            check(track.write(samples,0,samples.size)==samples.size)
            check(!com.openlocal.office.core.FgApplicationAudio.muted(c))
            currentCoroutineContext().ensureActive()
            track.play()
            delay(samples.size*500L/output.rate+100L)
        }finally{track.release()}
    }
}

@Composable
internal fun NexusScopedOperationsUi(profile:String,workspace:Boolean=false,project:String?=null){
    val capability=NexusIntegratedExecutables.scopedCapability(profile)?:return
    if(profile=="E07")return
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var expanded by remember(profile){mutableStateOf(workspace)}
    var brief by remember(profile){mutableStateOf("")}
    var argument by remember(profile){mutableStateOf(if(profile=="E04")"24" else "")}
    var notes by remember(profile){mutableStateOf("")}
    var image by remember(profile){mutableStateOf<Uri?>(null)}
    var message by remember(profile){mutableStateOf("")}
    var output by remember(profile){mutableStateOf<ScopedProduction.Result?>(null)}
    var active by remember(profile){mutableStateOf<CancellationSignal?>(null)}
    var playing by remember(profile){mutableStateOf<Job?>(null)}
    var routed by remember(profile){mutableStateOf(false)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){if(it!=null)image=it}
    DisposableEffect(profile){onDispose{active?.cancel();playing?.cancel()}}
    val version=NexusPhoneBudget.version(profile)
    LaunchedEffect(profile,version,message,expanded){
        routed=withContext(Dispatchers.IO){
            try{NexusIntegratedExecutables.scopedRoute(c,profile,capability)!=null}
            catch(e:Exception){false}
        }
    }
    fun produce(restore:Boolean,save:Boolean=false){
        val signal=CancellationSignal()
        active=signal
        playing?.cancel()
        output=null
        val source=image
        val input=brief
        val arg=argument
        val score=notes
        message=if(restore)"Restoring the original operation…" else if(routed)"Checking historical output…" else "Producing…"
        scope.launch{
            try{
                if(restore)message=withContext(Dispatchers.IO){NexusPhoneReview.restore(c,profile)}
                else if(save)message=withContext(Dispatchers.IO){
                    NexusPhoneReview.produce(c,profile,ScopedProduction.input(profile,input,arg,score),source,signal,project)
                }
                else{
                    val result=withContext(Dispatchers.IO){
                        val row=ScopedProduction.input(profile,input,arg,score)
                        ScopedProduction.read(NexusPhoneReview.preview(c,profile,row,source,signal))
                    }
                    output=result
                    message=result.text
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message=if(signal.isCanceled)"Stopped." else e.message?:"Operation unavailable"}
            finally{active=null}
        }
    }
    TextButton(onClick={expanded=!expanded}){
        Text("Create · "+capability.replace('-',' ')+if(routed)" · independently routed" else "")
    }
    if(!expanded)return
    if(profile=="E09"){
        var selected by remember{mutableStateOf<NexusMeasuredProduction.Route?>(null)}
        val available by produceState<NexusMeasuredProduction.Route?>(null,version,message,selected){
            value=if(selected!=null)null else withContext(Dispatchers.IO){
                try{NexusCreatorProposals.current(c)}catch(cancel:CancellationException){throw cancel}catch(_:Exception){null}
            }
        }
        val measured=selected
        if(measured!=null){
            NexusCreatorProposalsUi(measured,project){selected=null}
            return
        }
        available?.let{route->
            OutlinedButton(enabled=active==null,onClick={selected=route}){
                Text("Use reviewed Creator · K01–K07 proposals · "+route.pin.revision.take(12))
            }
        }
    }
    Text("Uses the reviewed fixed seed without additional Knowledge. The full edition remains available for custom work.")
    if(profile=="E09")Text("Saves the complete proposal. Issue Knowledge separately.")
    if(profile=="E08")Text("Saves all foreground mask logits. Identity and taxonomy are unchanged.")
    if(routed){
        Text("Each request first replays one retired case privately. Changed output restores the original edition.")
        TextButton(enabled=active==null,onClick={produce(true)}){Text("Restore original operation")}
    }
    OutlinedTextField(brief,{brief=it},enabled=active==null,label={Text(if(profile=="E08")"What to locate" else "Instruction")})
    val label=when(profile){
        "E03"->"Construction request"
        "E04"->"Frames per second"
        "E05"->"Score"
        "E06"->"Phone IDs · signed inventory"
        else->null
    }
    if(label!=null)OutlinedTextField(argument,{argument=it},enabled=active==null,label={Text(label)})
    if(profile=="E09")NexusCreatorKind(argument,active==null){argument=it}
    if(profile=="E06")OutlinedTextField(notes,{notes=it},enabled=active==null,label={Text("Hz/samples per phone · blank for speech")})
    if(profile=="E08")OutlinedButton(enabled=active==null,onClick={picker.launch(arrayOf("image/*"))}){
        Text(if(image==null)"Choose an opaque image" else "Change image")
    }
    val ready=active==null && brief.isNotBlank() && (profile!="E08"||image!=null) &&
        (profile!="E09"||argument in NexusCreatorReview.kinds)
    Button(enabled=ready,onClick={produce(false,true)}){
        Text(if(routed)"Replay, create and save" else "Create and save")
    }
    OutlinedButton(enabled=ready,onClick={produce(false)}){
        Text(if(routed)"Replay and preview" else "Preview")
    }
    if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
    if(message.isNotEmpty())Text(message)
    output?.let{result->
        result.bitmap?.let{bitmap->
            Image(bitmap.asImageBitmap(),contentDescription=capability,modifier=Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat()/bitmap.height))
        }
        if(result.pcm!=null){
            val audio=rememberNexusPlaybackAudio{playing?.cancel()}
            NexusAudioRecovery(audio)
            OutlinedButton(enabled=playing==null&&audio.audible,onClick={
                playing=scope.launch{
                    try{withContext(Dispatchers.IO){ScopedProduction.listen(c,result)}}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){message="Playback unavailable. Check Nexus audio and try again."}
                    finally{playing=null}
                }
            }){Text("Audition up to one second")}
        }
    }
}
