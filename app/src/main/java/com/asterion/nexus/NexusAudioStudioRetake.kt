package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Retake one actual phrase from an exact completed native voice result.
 * The donor is a separate private native operation; the existing resumable
 * scoped retake engine retains every other source sample and original pause. */
internal object NexusAudioStudioRetakeJob{
    private val p=NexusCorpusProtocol
    data class Source(val take:NexusVoiceRetake.Take,val inventory:NexusVoiceInventory.Snapshot,
                      val lines:List<JSONObject>,val pin:NexusPrivateReviewSource.Binding)
    fun source(c:Context,source:JSONObject,signal:CancellationSignal):Source{
        val selected=Uri.parse(source.getString("nativeVoice"))
        val saved=NexusIntegratedResults.metadata(c,selected)
        val take=NexusVoiceRetake.inspect(c,saved,signal)
        val pin=NexusControlAssetWork.general(c,"E06")
        require(pin.sha==saved.producer&&pin.revision==saved.revision&&pin.namespace==saved.namespace){
            "The exact Voice revision is no longer current. Restore it to retake this recording."
        }
        val script=source.getString("preparedMaterial")
        val plan=source.optJSONObject("singingPlan")
        val original=if(plan!=null)NexusOriginalSingingPlan.read(plan.toString(),script,pin.sha,pin.revision).rows
            else NexusVoiceScript.rows(script,source.getString("form")!="Nonverbal")
        require(original.size==take.phrases.size){"The actual retained phrase timeline differs from this source."}
        val overrides=source.optJSONObject("retakeTexts")
        val lines=original.mapIndexed{i,row->overrides?.optJSONObject(i.toString())?:row}
        return Source(take,NexusAudioStudioJob.inspectVoice(c,pin,signal),lines,pin)
    }
    fun perform(c:Context,source:JSONObject,request:JSONObject,signal:CancellationSignal,progress:(String)->Unit):JSONObject{
        val exact=NexusAudioStudioRetakeJob.source(c,source,signal)
        val index=request.getInt("index")
        require(index in exact.lines.indices&&request.getString("base")==exact.take.saved.sha)
        val form=source.getString("form")
        val project=source.getString("project")
        val voice=NexusAudioStudioJob.rows(source.optJSONArray("voices")).singleOrNull()?.let{
            NexusAudioStudioJob.exact(c,it,"E06",project)
        }
        // The actual saved native result, not present-day UI availability,
        // determines the retake's voice route.
        val owned=exact.take.data.has("ownedVocalArticulation")
        require(!owned||voice!=null&&NexusVoiceArtists.acceptsOrdinary(voice,project)){
            "The exact original vocal law is unavailable; no substitute was selected."
        }
        if(source.has("ownedVocalRoute"))require(source.getBoolean("ownedVocalRoute")==owned)
        val row=exact.lines[index]
        val text=request.getString("text")
        require(text.isNotBlank())
        val phoneIds=request.optJSONArray("phones")?.let{a->List(a.length(),a::getInt)}.orEmpty()
        val nativeSeed=request.getString("seed")
        val donor: NexusIntegratedResults.Saved
        val donorIndex:Int
        val retainedLine:JSONObject
        if(form=="Singing"){
            // Keep the exact independently authored score and vocal clock.
            // If the signed plan requires cumulative score context, replay it
            // privately and transfer only the selected realized phrase.
            require(text==row.getString("text")&&phoneIds.isEmpty()){"Changing a sung lyric requires a new score. This retake keeps the existing notes."}
            val script=source.getString("preparedMaterial")
            donor=NexusVoicePhrases.produce(c,exact.pin,script,nativeSeed,0,voice,false,signal,project=project,
                literalText=true,singingPlan=source.getJSONObject("singingPlan").toString(),ownedArtist=owned,
                privateComponent=true,progress=progress)
            donorIndex=index;retainedLine=row
        }else{
            val delivery=NexusVoiceDelivery(request.getDouble("pace"),request.getDouble("emphasis")).takeIf{it.active()}
            require(delivery==null||exact.inventory.deliveryControl){"The exact Voice edition does not expose learned delivery controls."}
            val material=if(form=="Nonverbal"){
                // Its identity stays the exact acquired event. No free-text
                // relabeling can create a new performance event.
                require(text==row.getString("text"))
                val ids=row.getJSONArray("phones").let{a->List(a.length(),a::getInt)}
                require(ids.isNotEmpty())
                NexusIndependentVoiceExpression.script(exact.inventory,ids)
            }else if(phoneIds.isNotEmpty()){
                val phones=phoneIds.map{id->requireNotNull(exact.inventory.phones.singleOrNull{it.id==id&&it.event==null}){
                    "The selected pronunciation no longer exists in this Voice revision."
                }}
                NexusVoiceScore.line(exact.inventory,text,phones.map{NexusVoiceScore.Pick(it,null,null)},false)
            }else text
            val literal=form!="Nonverbal"&&phoneIds.isEmpty()
            val prepared=if(literal)NexusVoicePhrases.measuredPlan(c,exact.pin,material,signal,delivery,selectedVoice=voice,progress=progress)else material
            retainedLine=NexusVoiceScript.rows(prepared,literal).singleOrNull()
                ?:error("The corrected phrase needs a longer sequence. Retake one native phrase or start a separate performance.")
            donor=NexusVoicePhrases.produce(c,exact.pin,prepared,nativeSeed,0,voice,false,signal,project=project,
                literalText=literal,delivery=delivery,originalSpeechScript=material.takeIf{literal},ownedArtist=owned,
                privateComponent=true,progress=progress)
            donorIndex=0
        }
        val next=NexusVoiceRetake.render(c,exact.take,NexusVoiceRetake.inspect(c,donor,signal),index,donorIndex,signal,progress)
        val actual=NexusVoiceRetake.inspect(c,next,signal)
        NexusVoiceRetake.verifyScopedEdit(exact.take,actual,index,signal)
        // The native edit intentionally preserves the prior exact takes.
        // Reapply an explicitly requested fitted delivery to the new whole
        // edited performance; unselected native phrase PCM is still exact.
        val duration=source.optLong("durationUs",0L)
        val item=if(duration>0L)NexusAudioStudioTiming.publish(c,next,duration,signal)
            else NexusSoundLibrary.publish(c,next,signal).item
        val successor=JSONObject(source.toString()).put("nativeVoice",NexusIntegratedResults.uri(c,next).toString())
        val overrides=successor.optJSONObject("retakeTexts")?:JSONObject()
        overrides.put(index.toString(),retainedLine);successor.put("retakeTexts",overrides)
        return JSONObject().put("location",item.locationId).put("sha",item.sha256)
            .put("facts",NexusAudioStudioJob.facts(c,item)).put("voiceSource",successor)
    }
}

@Composable internal fun NexusAudioStudioRetake(activity:Activity,source:JSONObject,hostIdle:Boolean,
    onClose:()->Unit,onSaved:(JSONObject)->Unit){
    val app=activity.applicationContext;val scope=rememberCoroutineScope()
    val prefs=remember(source.getString("project")){NexusAudioStudioJob.prefs(app,"E06",source.getString("project"))}
    val exactKey=source.getString("nativeVoice")
    var ready by remember(exactKey){mutableStateOf<NexusAudioStudioRetakeJob.Source?>(null)}
    var status by rememberSaveable(exactKey){mutableStateOf("")}
    var index by rememberSaveable(exactKey){mutableIntStateOf(0)}
    var text by rememberSaveable(exactKey){mutableStateOf("")}
    var phonemes by rememberSaveable(exactKey){mutableStateOf("")}
    var language by rememberSaveable(exactKey){mutableStateOf("")}
    var showPronunciation by rememberSaveable(exactKey){mutableStateOf(false)}
    var pace by rememberSaveable(exactKey){mutableDoubleStateOf(source.optDouble("pace",1.0))}
    var emphasis by rememberSaveable(exactKey){mutableDoubleStateOf(source.optDouble("emphasis",0.0))}
    var active by remember(exactKey){mutableStateOf<CancellationSignal?>(null)}
    var pending by rememberSaveable(exactKey){mutableStateOf(prefs.getString("retake",null))}
    val latest by rememberUpdatedState(active)
    DisposableEffect(exactKey){onDispose{latest?.cancel()}}
    LaunchedEffect(exactKey){
        val signal=CancellationSignal()
        try{
            val exact=runInterruptible(Dispatchers.IO){NexusAudioStudioRetakeJob.source(app,source,signal)}
            ready=exact
            val retained=pending?.let(::JSONObject)?.takeIf{it.optString("base")==exact.take.saved.sha}
            if(retained!=null){
                index=retained.getInt("index");text=retained.getString("text");pace=retained.getDouble("pace");emphasis=retained.getDouble("emphasis")
                val ids=retained.getJSONArray("phones");phonemes=List(ids.length(),ids::getInt).joinToString(",")
                language=retained.optString("language")
                status="Selective retake interrupted. Resume its private donor and verified phrase edit."
            }else{
                pending=null
                index=index.coerceIn(exact.lines.indices)
                if(text.isBlank())text=exact.lines[index].getString("text")
            }
        }catch(e:CancellationException){signal.cancel();throw e}catch(e:Exception){status=e.message?:"Exact phrase timeline unavailable."}
    }
    val idle=hostIdle&&active==null
    fun page(i:Int){
        val exact=ready?:return
        index=i.coerceIn(exact.lines.indices);text=exact.lines[index].getString("text");phonemes="";language="";showPronunciation=false
    }
    val ids=phonemes.split(",").mapNotNull{it.toIntOrNull()}
    fun launch(resume:Boolean){
        val exact=ready?:return
        if(!idle)return
        val signal=CancellationSignal()
        val request=if(resume)JSONObject(requireNotNull(pending))else JSONObject()
            .put("base",exact.take.saved.sha).put("index",index).put("text",text)
            .put("pace",pace).put("emphasis",emphasis).put("phones",JSONArray(ids))
            .put("language",language).put("seed",UUID.randomUUID().toString())
        pending=request.toString();active=signal
        check(prefs.edit().putString("retake",pending).commit())
        scope.launch{
            try{
                val replacement=runInterruptible(Dispatchers.IO){NexusAudioStudioRetakeJob.perform(app,source,request,signal){step->
                    scope.launch{if(active===signal&&!signal.isCanceled)status=step}
                }}
                signal.throwIfCanceled()
                onSaved(replacement)
                check(prefs.edit().remove("retake").commit());pending=null
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=if(signal.isCanceled)"Stopped. Exact retake progress retained."else e.message?:"Selective retake incomplete."}
            finally{if(active===signal)active=null}
        }
    }
    BackHandler(enabled=showPronunciation){showPronunciation=false}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        NexusFloatingAction("Back","Back to Voice"){if(active==null)onClose()}
        Text("Selective retake",fontSize=28.sp,color=NexusVisual.text)
    }
    val exact=ready
    if(exact!=null){
        val form=source.getString("form");val editable=form!="Singing"&&form!="Nonverbal"&&pending==null&&idle
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("Phrase ${index+1} of ${exact.lines.size}",color=NexusVisual.muted,modifier=Modifier.padding(8.dp))
            Row{
                Text("‹",Modifier.clickable(enabled=idle&&pending==null&&index>0){page(index-1)}.padding(9.dp),color=NexusVisual.accent,fontSize=22.sp)
                Text("›",Modifier.clickable(enabled=idle&&pending==null&&index+1<exact.lines.size){page(index+1)}.padding(9.dp),color=NexusVisual.accent,fontSize=22.sp)
            }
        }
        BasicTextField(text,{text=it},Modifier.fillMaxWidth().padding(vertical=10.dp),enabled=editable,
            textStyle=TextStyle(color=NexusVisual.text,fontSize=20.sp),cursorBrush=SolidColor(NexusVisual.accent))
        if(form!="Singing"&&exact.inventory.deliveryControl){
            Text("DICTION",color=NexusVisual.muted,fontSize=12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState())){
                listOf("Gentle" to .85,"Natural" to 1.0,"Brisk" to 1.15).forEach{(n,v)->
                    Text(n,Modifier.clickable(enabled=idle&&pending==null){pace=v}.padding(10.dp),color=if(pace==v)NexusVisual.accent else NexusVisual.muted)
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())){
                listOf("Natural emphasis" to 0.0,"Expressive emphasis" to .65).forEach{(n,v)->
                    Text(n,Modifier.clickable(enabled=idle&&pending==null){emphasis=v}.padding(10.dp),color=if(emphasis==v)NexusVisual.accent else NexusVisual.muted)
                }
            }
        }
        if(editable){
            Text(if(showPronunciation)"Close pronunciation"else "Correct pronunciation",Modifier.clickable{showPronunciation=!showPronunciation}.padding(8.dp),color=NexusVisual.accent)
            if(showPronunciation){
                val phones=exact.inventory.phones.filter{it.event==null}
                Text("Choose the acquired spoken sounds in order. Leave empty for automatic pronunciation.",color=NexusVisual.muted)
                Row(Modifier.horizontalScroll(rememberScrollState())){
                    for(lang in phones.map{it.language}.distinct().sorted())
                        Text(lang,Modifier.clickable{if(language!=lang){language=lang;phonemes=""}}.padding(8.dp),color=if(language==lang)NexusVisual.accent else NexusVisual.muted)
                }
                if(ids.isNotEmpty())Text(ids.joinToString(" "){id->phones.single{it.id==id}.symbol},color=NexusVisual.text,fontSize=19.sp)
                Row(Modifier.horizontalScroll(rememberScrollState())){
                    for(phone in phones.filter{it.language==language})Text(phone.symbol,Modifier.clickable{
                        phonemes=(ids+phone.id).joinToString(",")
                    }.padding(9.dp),color=NexusVisual.accent,fontSize=18.sp)
                }
                Row{
                    Text("Undo",Modifier.clickable{phonemes=ids.dropLast(1).joinToString(",")}.padding(10.dp),color=NexusVisual.accent)
                    Text("Automatic",Modifier.clickable{phonemes=""}.padding(10.dp),color=NexusVisual.accent)
                }
            }
        }
        if(form=="Singing")Text("Retake the exact existing notes and words. Other phrases remain unchanged.",color=NexusVisual.muted)
        if(source.optLong("durationUs")>0)Text("The selected fitted delivery will be regenerated from the verified native phrase edit.",color=NexusVisual.muted,fontSize=13.sp)
        if(active!=null){LinearProgressIndicator(Modifier.fillMaxWidth());Text("Stop",Modifier.clickable{active?.cancel()}.padding(10.dp),color=NexusVisual.accent)}
        else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
            if(pending!=null)Text("Discard draft",Modifier.clickable(enabled=idle){
                pending=null;check(prefs.edit().remove("retake").commit());status=""
            }.padding(12.dp),color=NexusVisual.muted)
            Text(if(pending!=null)"Resume retake →"else "Retake →",Modifier.clickable(enabled=idle&&text.isNotBlank()){launch(pending!=null)}.padding(12.dp),color=NexusVisual.accent,fontSize=18.sp)
        }
    }else if(status.isBlank())LinearProgressIndicator(Modifier.fillMaxWidth())
    if(status.isNotBlank())Text(status,color=NexusVisual.muted)
}
