package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Ordinary Astra audio is an actual native creation, not a signed task
 * file picker or an advanced arrangement editor. This request is durable;
 * the existing native per-phrase/section journals own the numeric work. */
internal object NexusAudioStudioJob{
    private val p=NexusCorpusProtocol
    fun prefs(c:Context,profile:String,project:String)=c.getSharedPreferences(
        "nexus-audio-studio-"+p.digest("$profile/$project"),Context.MODE_PRIVATE)
    internal fun rows(array:JSONArray?)=if(array==null)emptyList()else List(array.length(),array::getJSONObject)
    fun key(row:JSONObject)=JSONObject().put("namespace",row.getString("namespace")).put("sha",row.getString("sha256"))
    internal fun exact(c:Context,selection:JSONObject,profile:String,project:String):JSONObject=
        NexusKnowledgeFiles.resolve(c,selection.getString("namespace"),selection.getString("sha")).also{row->
            NexusKnowledgeFiles.requireStudySelection(c,row)
            require(row.optString("project").let{it.isBlank()||it==project}&&
                (NexusVisualKnowledge.accepts(row,profile)||profile=="E06"&&NexusVoiceArtists.acceptsOrdinary(row,project))){
                "Selected Knowledge is no longer compatible with this executable."
            }
        }
    fun producer(c:Context,profile:String,signal:CancellationSignal):NexusPrivateReviewSource.Binding=
        requireNotNull(NexusIntegratedExecutables.reopenSavedGeneralEdition(c,profile,signal)){
            "The exact $profile native executable is unavailable."
        }.binding
    private fun pin(c:Context,job:JSONObject,property:String,profile:String,signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        val selected=job.optString(property).takeIf{it.isNotBlank()}
        if(selected==null){
            val current=producer(c,profile,signal)
            job.put(property,NexusPrivateReviewSource.uri(c,current).toString())
            commit(c,job)
            return current
        }
        val exact=NexusPrivateReviewSource.parse(c,Uri.parse(selected))
        require(exact.profile==profile&&NexusControlAssetWork.general(c,profile)==exact){
            "The retained $profile revision is no longer current. Restore its exact working edition to resume."
        }
        return exact
    }
    fun commit(c:Context,job:JSONObject){
        check(prefs(c,job.getString("profile"),job.getString("project")).edit().putString("job",job.toString()).commit())
    }
    private fun lyrics(c:Context,job:JSONObject,signal:CancellationSignal):String{
        val authored=job.optString("lyrics");if(authored.isNotBlank())return authored
        val own=job.optJSONObject("lyricReceipt")
        if(own!=null){
            require(own.getBoolean("complete")&&p.digest(own.getString("text"))==own.getString("literalSha256"))
            return own.getString("text")
        }
        // Optional inter-executable cooperation. A supplied lyric is never
        // routed through Writer and non-song forms never depend on Writer.
        val writer=pin(c,job,"writer","E07",signal)
        val result=NexusPhoneBudget.exclusive(c,signal){
            NexusVisualKnowledge.read(c,writer,signal){native->
                val route=NexusTextSpecialistRouting.plan(native,writer)
                val req=JSONObject().put("method","nativeWritingSection").put("mode","open")
                    .put("expected",writer.revision).put("knowledge",JSONArray())
                    .put("brief","Compose the actual words of a newly invented original song, with an independently developing expressive idea. Use any language appropriate to the performance. No reused lyrics or existing song.")
                    .put("retainNarrativeSemantic",true)
                route?.let{req.put("textSpecialistRoute",it)}
                JSONObject(native.request(req.toString())).also{r->
                    require(r.getString("schema")=="asterion.writing-section/1"&&r.getString("revision")==writer.revision&&r.getString("namespace")==writer.namespace&&
                        !r.getBoolean("canonicalWrite")&&!r.getBoolean("qualityAccepted"))
                    NexusTextSpecialistRouting.writingReceipt(route,r)
                    require(r.getBoolean("complete")&&r.getString("text").isNotBlank()&&p.digest(r.getString("text"))==r.getString("literalSha256")){
                        "The native original lyric did not complete. Enter original lyrics or retry when Writer is ready."
                    }
                }
            }
        }
        job.put("lyricReceipt",result);commit(c,job)
        return result.getString("text")
    }
    /** Wordless singing uses only an acquired vowel inventory and the
     * actual native original singing planner. These are phonetic vocal
     * sounds, never fabricated language or a claim that E05 writes lyrics. */
    private fun vocalise(c:Context,job:JSONObject,voice:NexusPrivateReviewSource.Binding,signal:CancellationSignal,
                         progress:(String)->Unit):Pair<String,String>{
        val inventory=inspectVoice(c,voice,signal)
        require(inventory.automaticSinging){"This Voice revision has no acquired original singing planner."}
        val known="aeiouɑɐɒæɛɜɞəɘɚɝɪɨɯʊʉɤɔœøɵʌɶy"
        val vowels=inventory.phones.filter{it.event==null&&it.symbol.length==1&&it.symbol.lowercase(java.util.Locale.ROOT)[0] in known}
        val byLanguage=vowels.groupBy{it.language}.toList().sortedBy{p.digest(job.getString("id")+"/"+it.first)}
        fun prove(material:String,score:String,allowed:Set<Int>){
            val exact=NexusOriginalSingingPlan.read(score,material,voice.sha,voice.revision)
            require(exact.rows.isNotEmpty()&&exact.rows.all{row->
                val phones=row.getJSONArray("phones")
                phones.length()>0&&(0 until phones.length()).all{phones.getInt(it) in allowed}
            }){"The native planner did not realize the selected acquired vowel sounds."}
        }
        job.optJSONObject("vocalise")?.let{old->
            val material=old.getString("material");val score=old.getJSONObject("score").toString()
            val ids=old.getJSONArray("phones").let{a->List(a.length(),a::getInt).toSet()}
            require(ids.isNotEmpty()&&ids.all{id->vowels.any{it.id==id}})
            prove(material,score,ids);return material to score
        }
        for((_,group) in byLanguage){
            signal.throwIfCanceled()
            // Exact known phone symbols only. A single native form can
            // develop the same vowel into many notes; no fixed melody or
            // fabricated lyric text is inserted. Let the native composer
            // determine pitch, rhythm and articulation.
            val selected=group.distinctBy{it.symbol}.sortedBy{p.digest(job.getString("id")+"/"+it.id)}
            if(selected.isEmpty())continue
            val material=selected.joinToString(" "){it.symbol}
            val allowed=selected.mapTo(hashSetOf()){it.id}
            try{
                progress("Composing original wordless singing…")
                val score=NexusOriginalSingingPlan.compose(c,voice,material,signal,progress)
                prove(material,score,allowed)
                job.put("vocalise",JSONObject().put("material",material).put("phones",JSONArray(allowed.sorted()))
                    .put("score",JSONObject(score)).put("semanticLyrics",false));commit(c,job)
                return material to score
            }catch(e:android.os.OperationCanceledException){throw e}
             catch(_:Exception){signal.throwIfCanceled()}
        }
        error("The current Voice revision could not independently realize an acquired wordless singing score. Supply original lyrics or choose optional Writer cooperation.")
    }
    fun inspectVoice(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal)=
        NexusVisualKnowledge.read(c,pin,signal){native->
            NexusVoiceInventory.read(JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase")
                .put("mode","inspect").put("expected",pin.revision).toString())),pin.revision)
        }
    fun run(c:Context,job:JSONObject,signal:CancellationSignal,progress:(String)->Unit):NexusRegistry.Item{
        val profile=job.getString("profile");val project=job.getString("project")
        val seed=job.getString("id");val form=job.getString("form")
        val producer=pin(c,job,"producer",profile,signal)
        val duration=job.optLong("durationUs",0L).takeIf{it>0}
        val item=if(profile=="E05"){
            val info=NexusSoundEstimate.inspect(c,producer,null,signal);val layout=info.layout
            require(layout.acousticGoal){"The installed Music edition does not have an acquired independent acoustic goal."}
            val artists=rows(job.optJSONArray("artists")).map{exact(c,it,"E05",project)}
            if(form=="Song"){
                val vocal=pin(c,job,"voiceProducer","E06",signal)
                require(NexusControlAssetWork.general(c,"E06")==vocal)
                progress("Composing the song…")
                val wordless=job.optString("lyrics").isBlank()&&!job.optBoolean("writerLyrics")
                val planned=if(wordless)vocalise(c,job,vocal,signal,progress)else null
                val words=planned?.first?:lyrics(c,job,signal)
                val voices=rows(job.optJSONArray("voices")).map{exact(c,it,"E06",project)}
                // Old song journals retain their exact prior K01 envelope
                // work. A new request freezes only explicitly selected K01
                // files with a real signed vocal operation.
                val nativeCharacters=job.optJSONArray("nativeCharacterVoiceShas")?.let{a->List(a.length(),a::getString)}?:
                    (if(job.optString("voiceRoutingVersion")=="nexus.native-knowledge-vocal/1")voices.filter{it.optString("profile")=="K01"&&NexusVoiceArtists.acceptsOrdinary(it,project)}.map{it.getString("sha256")}else emptyList())
                        .also{job.put("nativeCharacterVoiceShas",JSONArray(it));commit(c,job)}
                val plan=NexusOriginalEnsemble.Plan("Original song",listOf("Accompaniment"),120,4,1,seed,
                    artists.firstOrNull()?.getString("sha256"),lyrics=words,additionalArtistShas=artists.drop(1).map{it.getString("sha256")},
                    voiceShas=voices.map{it.getString("sha256")},privateComponents=true,outputDurationUs=duration,vocaliseScore=planned?.second,pairedVoiceComposition=job.optBoolean("pairedVoiceComposition")&&voices.size>1&&planned==null,nativeCharacterVoiceShas=nativeCharacters)
                NexusOriginalEnsemble.run(c,producer,project,plan,signal,verifyOriginalMaster=true,progress=progress).mix.item
            }else{
                val formGoal=when(form){
                    "Instrumental"->"Original instrumental development"
                    "Ambience"->"Original acoustic ambience"
                    "Effects"->"Original sound effects"
                    else->error("Unsupported Music form")
                }
                // Native acquired goals and continuity choose actual sound.
                // This is a form selection, not an owner brief or a source score.
                val micros=duration?:error("Choose the duration for this native acoustic form. Its current acquired planner determines the sound, but does not choose a work extent.")
                val space=NexusSoundEstimate.durationSpace(layout,1,micros,info.oneCopy)
                require(space.peak<=info.spendable){"Not enough available private storage for the selected duration."}
                val saved=NexusArrangement.run(c,producer,formGoal,listOf(formGoal),120,4,1,seed,artists.firstOrNull(),signal,
                    maximumWave=maxOf(1L shl 20,space.minimumMiB shl 20),project=project,durationUs=micros,autoGoal=true,
                    harmonicGoal=layout.harmonicGoal,wholeForm=layout.harmonicGoal&&layout.wholeForm,
                    timbreGoal=layout.harmonicGoal&&layout.wholeForm&&layout.timbreGoal,additionalArtists=artists.drop(1),progress=progress)
                val actual=E04Sound.approve(c,saved,signal,project)
                require(actual.rate==layout.rate&&actual.samples.toLong()==space.frames){"The retained recording did not match its selected sample clock."}
                NexusSoundLibrary.publish(c,saved,signal).item
            }
        }else{
            val inventory=inspectVoice(c,producer,signal)
            val chosen=rows(job.optJSONArray("voices")).map{exact(c,it,"E06",project)}.singleOrNull()
            // Freeze the mode before the first native operation: an old K01
            // envelope job must reopen its original route rather than silently
            // replacing it with a newly discovered vocal operation.
            val owned=if(job.has("ownedVocalRoute"))job.getBoolean("ownedVocalRoute") else{
                val legacy=job.optString("voiceRoutingVersion")!="nexus.native-knowledge-vocal/1"
                (chosen?.let{if(legacy)NexusVoiceArtists.accepts(it,project)else NexusVoiceArtists.acceptsOrdinary(it,project)}==true)
                    .also{job.put("ownedVocalRoute",it);commit(c,job)}
            }
            require(!owned||chosen!=null&&NexusVoiceArtists.acceptsOrdinary(chosen,project)){
                "The exact retained vocal law is unavailable; no substitute voice was selected."
            }
            val pacing=job.optDouble("pace",1.0);val expression=job.optDouble("emphasis",0.0)
            val delivery=NexusVoiceDelivery(pacing,expression).takeIf{it.active()&&form!="Singing"}
            val event=form=="Nonverbal"
            var script=job.optString("material")
            if(event){
                val phones=job.optJSONArray("eventPhones")?.let{a->List(a.length(),a::getInt)}?:
                    (job.optInt("eventPhone").takeIf{it>0}?.let(::listOf)
                        ?:NexusIndependentVoiceExpression.select(inventory,emptyList(),seed,signal::throwIfCanceled)
                        ?:error("No acquired nonverbal vocal events in this Voice revision."))
                script=NexusIndependentVoiceExpression.script(inventory,phones)
                job.put("eventPhones",JSONArray(phones));commit(c,job)
            }else require(script.isNotBlank()){if(form=="Singing")"Enter the lyrics to sing." else "Enter the material to perform."}
            val singing=if(form=="Singing"){
                val old=job.optJSONObject("singingPlan")?.toString()
                old?:NexusOriginalSingingPlan.compose(c,producer,script,signal,progress).also{raw->
                    NexusOriginalSingingPlan.read(raw,script,producer.sha,producer.revision)
                    job.put("singingPlan",JSONObject(raw));commit(c,job)
                }
            }else null
            val prepared=if(event||singing!=null)script else job.optString("preparedMaterial").takeIf{it.isNotBlank()}?:run{
                val exact=NexusVoicePhrases.measuredPlan(c,producer,script,signal,delivery,selectedVoice=chosen,progress=progress)
                job.put("preparedMaterial",exact);commit(c,job);exact
            }
            job.put("preparedMaterial",prepared);commit(c,job)
            val saved=NexusVoicePhrases.produce(c,producer,prepared,seed,0,chosen,false,signal,project=project,literalText=!event,
                singingPlan=singing,delivery=delivery,originalSpeechScript=script.takeIf{!event&&singing==null},
                ownedArtist=owned,privateComponent=duration!=null,progress=progress)
            job.put("nativeVoice",NexusIntegratedResults.uri(c,saved).toString());commit(c,job)
            val actual=E04Sound.approve(c,saved,signal,project)
            require(actual.rate==inventory.rate){"The Voice sample rate changed."}
            if(duration==null)NexusSoundLibrary.publish(c,saved,signal).item else{
                progress("Fitting the native performance to the selected duration…")
                NexusAudioStudioTiming.publish(c,saved,duration,signal)
            }
        }
        require(NexusRegistry(c).retainedOutput(item)&&item.mime=="audio/wav")
        return item
    }
    fun facts(c:Context,item:NexusRegistry.Item):String{
        val registry=NexusRegistry(c)
        require(registry.retainedOutput(item))
        val h=RandomAccessFile(registry.original(item),"r").use{r->ByteArray(44).also(r::readFully)}
        val b=ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val rate=b.getInt(24);val channels=b.getShort(22).toInt() and 65535;val bits=b.getShort(34).toInt() and 65535
        val extent=b.getInt(40).toLong() and 0xffff_ffffL
        require(rate>0&&channels>0&&bits==24&&extent%(channels*3)==0L)
        val frames=extent/(channels*3)
        return "WAV · "+(if(rate%1000==0)"${rate/1000} kHz"else "$rate Hz")+" · "+
            "%.3f s".format(java.util.Locale.ROOT,frames.toDouble()/rate)
    }
}

@Composable private fun AudioChoice(label:String,onClick:()->Unit,selected:Boolean=false,enabled:Boolean=true){
    Column(Modifier.clickable(enabled=enabled,onClick=onClick).padding(horizontal=5.dp,vertical=9.dp)){
        Text(label,color=if(selected)NexusVisual.accent else NexusVisual.muted,fontSize=16.sp, fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal)
        if(selected)Text("•",color=NexusVisual.accent,fontSize=11.sp)
    }
}

@Composable private fun AudioField(value:String,change:(String)->Unit,label:String,minLines:Int=1,enabled:Boolean=true){
    Text(label.uppercase(java.util.Locale.ROOT),color=NexusVisual.muted,fontSize=12.sp,letterSpacing=1.5.sp)
    BasicTextField(value,change,Modifier.fillMaxWidth().padding(vertical=10.dp),enabled=enabled,
        textStyle=TextStyle(color=NexusVisual.text,fontSize=20.sp),cursorBrush=SolidColor(NexusVisual.accent),
        minLines=minLines,decorationBox={field->
            Box(Modifier.fillMaxWidth().heightIn(min=if(minLines>1)100.dp else 40.dp)){
                if(value.isEmpty())Text(when(label){"Lyrics"->"Optional original lyrics";"Search"->"Search compatible Knowledge";"Duration in seconds"->"Seconds";else->"Enter material to perform"},color=NexusVisual.muted,fontSize=16.sp)
                field()
            }
        })
}

@Composable internal fun NexusAudioStudio(activity:Activity,profile:String,project:String?,hostIdle:Boolean,
    requiredProducer:NexusPrivateReviewSource.Binding?=null){
    require(profile=="E05"||profile=="E06")
    val c=activity.applicationContext;val owner=project.orEmpty()
    val prefs=remember(profile,owner){NexusAudioStudioJob.prefs(c,profile,owner)}
    val scope=rememberCoroutineScope()
    val music=profile=="E05"
    val forms=if(music)listOf("Song","Instrumental","Ambience","Effects")else listOf("Speech","Singing","Narration","Nonverbal")
    var form by rememberSaveable(profile,owner){mutableStateOf(prefs.getString("form",forms.first())?.takeIf{it in forms}?:forms.first())}
    var draft by rememberSaveable(profile,owner){mutableStateOf(prefs.getString("draft","{}")?:"{}")}
    fun readForm()=JSONObject(draft).optJSONObject(form)?:JSONObject()
    fun edit(block:(JSONObject)->Unit){
        val all=JSONObject(draft);val next=all.optJSONObject(form)?:JSONObject()
        block(next);all.put(form,next);draft=all.toString()
    }
    val current=readForm()
    var choice by rememberSaveable(profile,owner){mutableStateOf(if(music)"Artists" else "Voice")}
    var surface by rememberSaveable(profile,owner){mutableStateOf("")}
    val contextualChrome=LocalNexusContextualChrome.current
    DisposableEffect(surface.isNotBlank()){contextualChrome(surface.isNotBlank());onDispose{contextualChrome(false)}}
    var outputDraft by rememberSaveable(profile,owner){mutableStateOf("")}
    var query by rememberSaveable(profile,owner){mutableStateOf("")}
    var pending by rememberSaveable(profile,owner){mutableStateOf(prefs.getString("job",null))}
    var completed by rememberSaveable(profile,owner){mutableStateOf(prefs.getString("result",null))}
    var status by rememberSaveable(profile,owner){mutableStateOf(if(pending!=null)"Creation interrupted. Resume its exact native checkpoints." else "")}
    var active by remember(profile,owner){mutableStateOf<CancellationSignal?>(null)}
    val running by rememberUpdatedState(active)
    DisposableEffect(profile,owner){onDispose{running?.cancel()}}
    LaunchedEffect(profile,owner){
        pending=prefs.getString("job",null)
        completed=prefs.getString("result",null)
        if(pending!=null)status="Creation interrupted. Resume its exact native checkpoints."
    }
    LaunchedEffect(form,draft){prefs.edit().putString("form",form).putString("draft",draft).apply()}
    var inspectEpoch by remember { mutableIntStateOf(0) }
    var rate by remember(profile,owner){mutableStateOf<Int?>(null)}
    var songRate by remember(profile,owner){mutableStateOf<Int?>(null)}
    var voiceInventory by remember(profile,owner){mutableStateOf<NexusVoiceInventory.Snapshot?>(null)}
    var producerError by remember(profile,owner){mutableStateOf("")}
    var artistRows by remember(owner){mutableStateOf<List<JSONObject>>(emptyList())}
    var voiceRows by remember(owner){mutableStateOf<List<JSONObject>>(emptyList())}
    var knowledgeError by remember(owner){mutableStateOf("")}
    LaunchedEffect(profile,owner,inspectEpoch){
        val signal=CancellationSignal()
        try{
            val result=runInterruptible(Dispatchers.IO){
                val pin=requiredProducer?.also{require(it.profile==profile&&NexusControlAssetWork.general(c,profile)==it){
                    "The exact opened executable revision is not the active general edition."
                }}?:NexusAudioStudioJob.producer(c,profile,signal)
                if(music)NexusSoundEstimate.inspect(c,pin,null,signal).layout.rate to null
                else NexusAudioStudioJob.inspectVoice(c,pin,signal).let{it.rate to it}
            }
            rate=result.first;voiceInventory=result.second;producerError=""
        }catch(e:CancellationException){signal.cancel();throw e}catch(e:Exception){producerError=e.message?:"Native audio edition unavailable"}
        catch(_:LinkageError){producerError="Matching native audio runtime unavailable"}
    }
    LaunchedEffect(profile,owner,form,inspectEpoch){
        if(!music||form!="Song")return@LaunchedEffect
        val signal=CancellationSignal()
        try{
            songRate=runInterruptible(Dispatchers.IO){
                val pin=NexusAudioStudioJob.producer(c,"E06",signal)
                NexusAudioStudioJob.inspectVoice(c,pin,signal).rate
            }
        }catch(e:CancellationException){signal.cancel();throw e}catch(_:Exception){songRate=null}
    }
    val outputRate=if(music&&form=="Song")rate?.let{a->songRate?.let{b->maxOf(a,b)}}else rate
    LaunchedEffect(owner,inspectEpoch){
        val signal=CancellationSignal()
        try{
            val rows=runInterruptible(Dispatchers.IO){NexusKnowledgeFiles.entries(c,signal).filter{it.optString("project").let{v->v.isBlank()||v==owner}}}
            artistRows=rows.filter{NexusVisualKnowledge.accepts(it,"E05")}
            voiceRows=rows.filter{NexusVisualKnowledge.accepts(it,"E06")||NexusVoiceArtists.acceptsOrdinary(it,owner)}
            knowledgeError=""
        }catch(e:CancellationException){signal.cancel();throw e}catch(e:Exception){knowledgeError=e.message?:"Knowledge unavailable"}
    }
    fun selections(field:String):List<JSONObject>{
        val a=current.optJSONArray(field)?:return emptyList()
        return List(a.length(),a::getJSONObject)
    }
    fun label(selection:JSONObject,rows:List<JSONObject>)=rows.singleOrNull{it.optString("sha256")==selection.optString("sha")&&it.optString("namespace")==selection.optString("namespace")}
        ?.let(NexusVisualKnowledge::label)?:"Unavailable exact revision · "+selection.optString("sha").take(12)
    fun toggle(field:String,row:JSONObject){
        val key=NexusAudioStudioJob.key(row)
        val before=selections(field)
        val has=before.any{NexusCorpusProtocol.same(it,key)}
        val values=if(has)before.filterNot{NexusCorpusProtocol.same(it,key)}
            else if(!music&&field=="voices")listOf(key)else before+key
        edit{it.put(field,JSONArray(values))}
    }
    val idle=hostIdle&&active==null
    fun begin(repeat:Boolean){
        if(!idle)return
        val signal=CancellationSignal();active=signal
        val job=try{
            if(repeat)JSONObject(requireNotNull(pending)).also{r->
                requiredProducer?.let{chosen->require(r.optString("producer")==NexusPrivateReviewSource.uri(c,chosen).toString()){
                    "The resumable request belongs to a different exact producer."
                }}
            } else JSONObject(current.toString()).put("profile",profile).put("project",owner).put("form",form).put("id",UUID.randomUUID().toString()).also{
                requiredProducer?.let{chosen->it.put("producer",NexusPrivateReviewSource.uri(c,chosen).toString())}
                if(music&&form=="Song")it.put("pairedVoiceComposition",true)
                it.put("voiceRoutingVersion","nexus.native-knowledge-vocal/1")
                if(it.optString("timing")=="set"||music&&form!="Song")it.put("durationUs",NexusSoundEstimate.parseDuration(it.optString("seconds")))
            }
        }catch(e:Exception){active=null;status=e.message?:"Check selected duration";return}
        pending=job.toString();status="Preparing exact native creation…"
        scope.launch{
            try{
                val result=runInterruptible(Dispatchers.IO){
                    NexusAudioStudioJob.commit(c,job)
                    val item=NexusAudioStudioJob.run(c,job,signal){message->scope.launch{if(active===signal&&!signal.isCanceled)status=message}}
                    val facts=NexusAudioStudioJob.facts(c,item)
                    JSONObject().put("location",item.locationId).put("sha",item.sha256).put("facts",facts).apply{
                        if(profile=="E06"&&job.has("nativeVoice"))put("voiceSource",JSONObject(job.toString()))
                    }
                }
                signal.throwIfCanceled()
                completed=result.toString()
                check(prefs.edit().putString("result",completed).remove("job").commit())
                pending=null;status="Recording complete. Saved to Gallery."
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=if(signal.isCanceled)"Stopped. Exact native progress retained."else e.message?:"Native audio creation incomplete."}
            catch(_:LinkageError){status="Matching native audio runtime unavailable."}
            finally{if(active===signal){pending=prefs.getString("job",null);active=null}}
        }
    }
    BackHandler(enabled=surface.isNotBlank()){surface=""}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start=22.dp,end=22.dp,top=12.dp,bottom=95.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)){
        if(surface=="retake"){
            val result=completed?.let(::JSONObject)
            val source=result?.optJSONObject("voiceSource")
            if(source==null){Text("The exact native phrase source is no longer available.",color=NexusVisual.muted);AudioChoice("Back",{surface=""})}
            else NexusAudioStudioRetake(activity,source,hostIdle,onClose={surface=""},onSaved={replacement->
                completed=replacement.toString()
                check(prefs.edit().putString("result",completed).commit())
                surface="";status="Selective retake complete. Previous recording preserved."
            })
            return@Column
        }
        if(surface=="output"){
            Text(if(music)"Music output" else "Voice output",color=NexusVisual.text,fontSize=31.sp,fontWeight=FontWeight.SemiBold)
            val trial=JSONObject(outputDraft)
            fun adjust(key:String,value:String){outputDraft=JSONObject(outputDraft).put(key,value).toString()}
            Spacer(Modifier.height(24.dp))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Column{Text("FORMAT",color=NexusVisual.muted,fontSize=12.sp);Text("WAV",color=NexusVisual.text,fontSize=24.sp)}
                Column{Text("SAMPLE RATE",color=NexusVisual.muted,fontSize=12.sp);Text(outputRate?.let{"$it Hz"}?:"From native edition",color=NexusVisual.text,fontSize=20.sp)}
            }
            Text("TIMING",color=NexusVisual.muted,fontSize=12.sp)
            val requiresDuration=music&&form!="Song"
            Row(horizontalArrangement=Arrangement.spacedBy(16.dp)){
                if(!requiresDuration)AudioChoice(if(music)"Automatic"else "Natural",{adjust("timing","auto")},trial.optString("timing")!="set")
                AudioChoice(if(music)"Set duration"else "Fit duration",{adjust("timing","set")},requiresDuration||trial.optString("timing")=="set")
            }
            if(requiresDuration||trial.optString("timing")=="set")AudioField(trial.optString("seconds"),{adjust("seconds",it)},"Duration in seconds")
            else Text(if(form=="Song")"Automatic follows the performed vocal clock. A specified duration fits the synchronized finished mix as one recording." else if(music)"Native acoustic development chooses the automatic extent."else "Preserve the pauses and inflection of the selected delivery.",color=NexusVisual.muted,fontSize=15.sp)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                AudioChoice("Cancel",{surface=""})
                AudioChoice("Apply",{
                    try{
                        if(requiresDuration||trial.optString("timing")=="set")NexusSoundEstimate.parseDuration(trial.optString("seconds"))
                        val all=JSONObject(draft);all.put(form,trial);draft=all.toString();surface="";status=""
                    }catch(e:Exception){status=e.message?:"Enter a positive duration."}
                },true)
            }
            if(status.isNotBlank())Text(status,color=NexusVisual.muted)
            return@Column
        }
        if(surface=="artists"||surface=="voices"){
            val pickingArtists=surface=="artists";val entries=if(pickingArtists)artistRows else voiceRows
            val field=if(pickingArtists)"artists"else "voices"
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(if(pickingArtists)"Artists"else "Voices",color=NexusVisual.text,fontSize=30.sp,modifier=Modifier.weight(1f))
                AudioChoice("Done",{surface="";query=""},true)
            }
            AudioField(query,{query=it},"Search",enabled=idle)
            if(knowledgeError.isNotBlank())Text(knowledgeError,color=NexusVisual.muted)
            if(entries.isEmpty())Text("No compatible retained Knowledge. Independent creation remains available.",color=NexusVisual.muted)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=450.dp)){
                items(entries.filter{NexusVisualKnowledge.label(it).contains(query,true)},key={it.getString("namespace")+":"+it.getString("sha256")}){row->
                    val selected=selections(field).any{NexusCorpusProtocol.same(it,NexusAudioStudioJob.key(row))}
                    AudioChoice(NexusVisualKnowledge.label(row)+(if(pickingArtists)"" else " · "+NexusVoiceArtists.ordinaryLabel(row,owner)),{toggle(field,row)},selected,enabled=idle)
                }
            }
            return@Column
        }
        Text(profile,color=NexusVisual.accent,fontSize=14.sp)
        Text(if(music)"Music"else "Voice",color=NexusVisual.text,fontSize=36.sp,fontWeight=FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(13.dp)){
            for(item in forms)AudioChoice(item,{form=item;choice=if(music)"Artists"else "Voice"},form==item,enabled=idle)
        }
        if(!music&&form!="Nonverbal")AudioField(current.optString("material"),{v->edit{it.put("material",v)}},
            if(form=="Singing")"Lyrics"else if(form=="Narration")"Narration"else "Spoken text",4,idle)
        else Spacer(Modifier.height(24.dp))
        val sections=if(music){if(form=="Song")listOf("Artists","Lyrics","Voices")else listOf("Artists")}else listOf("Voice","Delivery","Timing")
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(20.dp)){
            for(name in sections)AudioChoice(name,{choice=name},choice==name,enabled=idle)
        }
        when(choice){
            "Artists"->{
                for(selected in selections("artists"))Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(label(selected,artistRows),Modifier.weight(1f),color=NexusVisual.text)
                    AudioChoice("Remove",{edit{it.put("artists",JSONArray(selections("artists").filterNot{r->NexusCorpusProtocol.same(r,selected)}))}},enabled=idle)
                }
                AudioChoice("Choose artists",{surface="artists";query=""},enabled=idle)
            }
            "Lyrics"->if(form=="Song"){
                AudioField(current.optString("lyrics"),{v->edit{it.put("lyrics",v)}},"Lyrics",4,idle)
                if(current.optString("lyrics").isBlank()){
                    AudioChoice("Wordless singing",{edit{it.put("writerLyrics",false)}},!current.optBoolean("writerLyrics"),idle)
                    AudioChoice("Original lyrics with Writer",{edit{it.put("writerLyrics",true)}},current.optBoolean("writerLyrics"),idle)
                }
            }
            "Voices","Voice"->{
                for(selected in selections("voices"))Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(label(selected,voiceRows),Modifier.weight(1f),color=NexusVisual.text)
                    AudioChoice("Remove",{edit{it.put("voices",JSONArray(selections("voices").filterNot{r->NexusCorpusProtocol.same(r,selected)}))}},enabled=idle)
                }
                if(selections("voices").isEmpty())Text("Independent voice",color=NexusVisual.text,fontSize=18.sp)
                if(music&&selections("voices").size>1)Text("Simultaneous singing · shared timing",color=NexusVisual.muted,fontSize=13.sp)
                AudioChoice(if(music)"Choose voices"else "Choose voice",{surface="voices";query=""},enabled=idle)
            }
            "Delivery"->{
                if(form!="Singing"&&voiceInventory?.deliveryControl==true){
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        listOf("Gentle" to .85,"Natural" to 1.0,"Brisk" to 1.15).forEach{(n,v)->
                            AudioChoice(n,{edit{it.put("pace",v)}},current.optDouble("pace",1.0)==v,enabled=idle)
                        }
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        listOf("Natural emphasis" to 0.0,"Expressive emphasis" to .65).forEach{(n,v)->
                            AudioChoice(n,{edit{it.put("emphasis",v)}},current.optDouble("emphasis",0.0)==v,enabled=idle)
                        }
                    }
                }else Text("Delivery follows the native performance plan.",color=NexusVisual.muted)
            }
            "Timing"->AudioChoice("Adjust timing",{outputDraft=current.toString();surface="output"},enabled=idle)
        }
        if(!music&&form=="Nonverbal"){
            val events=voiceInventory?.phones.orEmpty().filter{it.event!=null}
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                AudioChoice("Automatic expression",{edit{it.remove("eventPhone")}},current.optInt("eventPhone")==0,enabled=idle)
                for(event in events)AudioChoice(checkNotNull(event.event).label,{edit{it.put("eventPhone",event.id)}},current.optInt("eventPhone")==event.id,enabled=idle)
            }
        }
        Spacer(Modifier.height(20.dp))
        Text("OUTPUT",color=NexusVisual.muted,fontSize=12.sp,letterSpacing=2.sp)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            val sample=outputRate?.let{if(it%1000==0)"${it/1000} kHz"else "$it Hz"}?:"Native sample rate"
            val timing=if(music&&form!="Song"&&current.optString("seconds").isBlank())"Choose duration"
                else if(current.optString("timing")=="set"||music&&form!="Song")current.optString("seconds")+" s"
                else if(music)"Automatic"else "Natural timing"
            Text("WAV · $sample · $timing",Modifier.weight(1f).clickable(enabled=idle){outputDraft=current.toString();surface="output"},fontSize=19.sp,color=NexusVisual.accent)
            NexusFloatingAction("Settings","Adjust audio output"){if(idle){outputDraft=current.toString();surface="output"}}
        }
        if(producerError.isNotBlank()){
            Text(producerError,color=NexusVisual.muted);AudioChoice("Recover executable",{inspectEpoch++},enabled=idle)
        }
        if(active!=null){
            LinearProgressIndicator(Modifier.fillMaxWidth(),color=NexusVisual.accent)
            AudioChoice("Stop",{active?.cancel()})
        }else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
            if(pending!=null){
                AudioChoice("Resume",{begin(true)},enabled=idle)
                AudioChoice("Discard draft",{
                    // Remove the UI request only. Native completed material
                    // and recoverable journals retain their exact provenance.
                    check(prefs.edit().remove("job").commit());pending=null;status=""
                },enabled=idle)
            }else AudioChoice("Create   →",{begin(false)},true,enabled=idle)
        }
        if(status.isNotBlank())Text(status,color=NexusVisual.muted,fontSize=14.sp)
        completed?.let{raw->
            val result=remember(raw){JSONObject(raw)}
            Text(result.getString("facts"),color=NexusVisual.accent,fontSize=13.sp)
            if(!music&&result.has("voiceSource"))
                AudioChoice(if(prefs.contains("retake"))"Resume selective retake"else "Retake a phrase",{surface="retake"},enabled=idle)
            AudioChoice("Open recording",{
                scope.launch{
                    try{
                        val item=runInterruptible(Dispatchers.IO){
                            val registry=NexusRegistry(c)
                            requireNotNull(registry.findLocation(result.getLong("location"),result.getString("sha"))).also{require(registry.retainedOutput(it))}
                        }
                        NexusFileOpen.open(activity,NexusLibraryProvider.uriForItem(c,item),item.mime,item.displayName)
                    }catch(e:CancellationException){throw e}catch(e:Exception){status=e.message?:"Exact Gallery recording unavailable"}
                }
            },true,enabled=idle)
        }
    }
}
