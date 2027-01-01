package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Explicitly mapped articulation of one authored mouth blend shape.
 * The phone clock is from the exact retained Voice render, not a transcript
 * estimate or an envelope substituted for pronunciation. */
internal data class E04PhoneWeight(val id:Long,val language:String,val symbol:String,val weight:Double){
    init{require(id>0&&language.isNotBlank()&&symbol.isNotBlank()&&weight in 0.0..1.0)}
    fun json()=JSONObject().put("id",id).put("language",language).put("symbol",symbol).put("weight",weight)
    companion object{
        fun read(row:JSONObject)=E04PhoneWeight(row.getLong("id"),row.getString("language"),row.getString("symbol"),row.getDouble("weight"))
    }
}
internal data class E04SpeechShape(val cue:String,val source:String,val clock:String,val geometry:String,
                                  val first:Int,val frames:Int,val fps:Int,val rate:Int,val speaker:String,
                                  val mapping:List<E04PhoneWeight>,val keys:String){
    init{
        val p=NexusCorpusProtocol
        require(p.uuid.matches(cue)&&listOf(source,clock,geometry,keys).all{p.sha.matches(it)})
        require(first>=0&&frames>0&&fps>0&&rate>0&&speaker.isNotBlank()&&mapping.isNotEmpty())
        require(mapping.zipWithNext().all{(a,b)->a.id<b.id})
    }
    fun json()=JSONObject().put("schema","e04.speech-shape/1").put("cue",cue).put("source",source)
        .put("clock",clock).put("geometry",geometry).put("first",first).put("frames",frames)
        .put("fps",fps).put("rate",rate).put("speaker",speaker).put("mapping",JSONArray(mapping.map{it.json()})).put("keys",keys)
    val start get()=NexusCorpusProtocol.digest(json())
    companion object{
        fun read(row:JSONObject):E04SpeechShape{
            val m=row.getJSONArray("mapping")
            return E04SpeechShape(row.getString("cue"),row.getString("source"),row.getString("clock"),row.getString("geometry"),
                row.getInt("first"),row.getInt("frames"),row.getInt("fps"),row.getInt("rate"),row.getString("speaker"),
                List(m.length()){E04PhoneWeight.read(m.getJSONObject(it))},row.getString("keys")).also{
                require(NexusCorpusProtocol.same(it.json(),row))
            }
        }
    }
}
internal object NexusSpeechShape{
    private val p=NexusCorpusProtocol
    data class Span(val speaker:String,val phone:Long,val first:Int,val end:Int)
    data class Study(val cue:E04Cue,val file:File,val digest:String,val inventory:List<E04PhoneWeight>,val spans:List<Span>)
    fun geometry(mesh:E04Surface,shape:E04Sculpt)=p.digest(JSONObject().put("mesh",mesh.sha)
        .put("palette",checkNotNull(mesh.skin).palette).put("vertex",shape.vertex)
        .put("radius",shape.radius).put("offset",JSONArray(shape.offset)))
    fun keyDigest(keys:List<E04ShapeKey>)=p.digest(p.canonical(JSONArray(keys.map{it.json()})))

    fun study(c:Context,project:String,cue:E04Cue,signal:CancellationSignal):Study{
        require(cue.sound.profile=="E06")
        val audio=cue.sound;val file=audio.source(c,signal,project)
        val files=NexusIntegratedResults
        val (item,_)=files.resolve(c,files.uri(c,NexusIntegratedResults.Saved(audio.result,"E06","","audio/wav",audio.file,audio.bytes,audio.sha,0L)))
        val pin=NexusIntegratedExecutables.retainedBinding(c,"E06",audio.producer)
        require(pin.revision==audio.revision&&pin.namespace==audio.namespace)
        val info=NexusVisualKnowledge.read(c,pin,signal){native->
            JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect").put("expected",pin.revision).toString()))
        }
        require(info.getString("revision")==audio.revision&&info.getInt("sampleRate")==audio.rate)
        val inventory=info.getJSONArray("inventory")
        val mapping=List(inventory.length()){i->
            val row=inventory.getJSONObject(i)
            E04PhoneWeight(row.getLong("id"),row.getString("language"),row.getString("symbol"),0.0)
        }.associateBy{it.id}
        val root=JSONObject(File(file.parentFile,"receipt.json").readText()).getJSONObject("nativeResult")
        val spans=mutableListOf<Span>()
        fun add(row:JSONObject,speaker:String){
            signal.throwIfCanceled()
            val start=row.getInt("startFrame")
            val timeline=row.getJSONObject("timeline");val length=timeline.getInt("end")
            require(start>=0&&length>0&&start<=audio.samples-length)
            val a=timeline.getJSONArray("segments");var end=0
            for(i in 0 until a.length()){
                val segment=a.getJSONObject(i);val phone=segment.getLong("phone")
                val first=segment.getInt("start");val last=segment.getInt("end")
                require(first==end&&last>first&&last<=length&&phone in mapping)
                spans.add(Span(speaker,phone,start+first,start+last));end=last
            }
            require(end==length)
        }
        val chain=if(root.getString("schema")=="nexus.vocal-phrases/1"){
            val take=NexusVoiceRetake.inspect(c,item,signal)
            for(phrase in take.phrases)add(phrase.row,"Voice")
            take.data.getString("chain")
        }else{
            require(root.getString("schema")==NexusVoiceDialoguePlan.POLICY)
            val receipt=checkNotNull(files.observationReceipt(c,item.id))
            val digest=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(receipt))
            require(p.same(files.evolutionReceipt(c,item.id,digest,signal).getJSONObject("nativeResult"),root))
            val work=root.getString("dialogueWork")
            val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-dialogue/$work")
            val reader=NexusVoiceTimeline.openDirectory(dir,JSONObject().put("audioWork",work).put("chain",root.getString("chain"))
                .put("phraseTimeline",root.getJSONObject("dialogueTimeline")),signal::throwIfCanceled)
            var previous=work;var end=0
            for(i in 0 until reader.size){
                val row=reader.row(i)
                require(row.getString("previous")==previous&&row.getInt("startFrame")>=end)
                add(row,row.getString("speaker"));end=row.getInt("startFrame")+row.getJSONObject("timeline").getInt("end")
                previous=p.digest(row)
            }
            require(previous==root.getString("chain")&&end==audio.samples)
            previous
        }
        require(spans.isNotEmpty()&&spans.zipWithNext().all{(a,b)->a.end<=b.first})
        val used=spans.filter{it.end>cue.start&&it.first<cue.end}.map{it.phone}.toSet()
        require(used.isNotEmpty())
        return Study(cue,file,p.digest(JSONObject().put("chain",chain).put("source",audio.sha)
            .put("inventory",inventory).put("cue",cue.json())),used.map{mapping.getValue(it)}.sortedBy{it.id},spans)
    }

    /** Exact sample intersection and explicit weights. Untargeted actors,
     * pauses, and cue-trimmed samples contribute zero, not guessed phones. */
    fun weights(spans:List<Span>,item:E04Cue.Placement,speaker:String,mapping:Map<Long,Double>,
                first:Int,n:Int,fps:Int,rate:Int):DoubleArray{
        val result=DoubleArray(n)
        val cue=item.cue
        val a=E04Cue.tick(first,fps,rate);val z=E04Cue.tick(Math.addExact(first,n),fps,rate)
        var scan=spans.binarySearchBy(a){item.first+E04Cue.tick((it.end-cue.start).coerceAtLeast(0),cue.sound.rate,rate)}
        scan=if(scan>=0)scan+1 else -scan-1
        while(scan<spans.size){
            val s=spans[scan++]
            if(s.first>=cue.end||item.first+E04Cue.tick((s.first-cue.start).coerceAtLeast(0),cue.sound.rate,rate)>=z)break
            if(s.speaker!=speaker||s.end<=cue.start||s.first>=cue.end)continue
            val begin=maxOf(a,item.first+E04Cue.tick(maxOf(s.first,cue.start)-cue.start,cue.sound.rate,rate))
            val end=minOf(z,item.first+E04Cue.tick(minOf(s.end,cue.end)-cue.start,cue.sound.rate,rate))
            if(begin>=end)continue
            val weight=mapping.getValue(s.phone)
            val left=(begin*fps/rate-first).toInt().coerceAtLeast(0)
            val right=((end-1)*fps/rate-first).toInt().coerceAtMost(n-1)
            for(i in left..right){
                val lo=E04Cue.tick(first+i,fps,rate);val hi=E04Cue.tick(first+i+1,fps,rate)
                val overlap=(minOf(hi,end)-maxOf(lo,begin)).coerceAtLeast(0)
                if(hi>lo)result[i]+=weight*overlap/(hi-lo)
            }
        }
        return result
    }
    fun apply(study:Study,mesh:E04Surface,target:E04Sculpt,speaker:String,mapping:List<E04PhoneWeight>,
              first:Int,frames:Int,total:Int,fps:Int,rate:Int,signal:CancellationSignal):E04Sculpt=
        applyRetained(study,mesh,target,speaker,mapping,first,frames,total,fps,rate,signal::throwIfCanceled)
    internal fun applyRetained(study:Study,mesh:E04Surface,target:E04Sculpt,speaker:String,mapping:List<E04PhoneWeight>,
              first:Int,frames:Int,total:Int,fps:Int,rate:Int,check:()->Unit):E04Sculpt{
        require(mapping.map{it.copy(weight=0.0)}==study.inventory&&study.spans.any{it.speaker==speaker})
        val keys=speechKeys(study,speaker,mapping,first,frames,total,fps,rate,check)
        val proof=E04SpeechShape(study.cue.id,study.cue.sound.sha,study.digest,geometry(mesh,target),first,frames,fps,rate,speaker,mapping,keyDigest(keys))
        return target.copy(keys=keys,response=null,speech=proof)
    }
    internal fun speechKeys(study:Study,speaker:String,mapping:List<E04PhoneWeight>,first:Int,frames:Int,total:Int,
                            fps:Int,rate:Int,check:()->Unit):List<E04ShapeKey>{
        require(first>=0&&frames>0&&first<=total-frames)
        val item=study.cue.place(total,fps,rate);val byId=mapping.associate{it.id to it.weight}
        val keys=mutableListOf<E04ShapeKey>()
        require(study.spans.any{it.speaker==speaker&&it.first<study.cue.end&&it.end>study.cue.start&&
            (byId[it.phone]?:0.0)>0.0}){"Map at least one actually pronounced phone of this speaker to the mouth deformation."}
        var last:Double?=null;var at=0
        while(at<frames){
            check()
            val n=minOf(4096,frames-at)
            val values=weights(study.spans,item,speaker,byId,first+at,n,fps,rate)
            val heard=E04Pulse.power(item,study.file,first+at,n,fps,rate,check)
            for(i in 0 until n){
                val weight=if(heard[i]==0L)0.0 else values[i].coerceIn(0.0,1.0).toFloat().toDouble()
                val frame=at+i
                if(last!=weight){
                    if(last!=null&&keys.last().frame<frame-1)keys.add(E04ShapeKey(frame-1,last))
                    keys.add(E04ShapeKey(frame,weight));last=weight
                }
            }
            at+=n
        }
        // A speaker may be silent during a cut or hold the same phone for
        // its complete duration. Keep the actual all-zero or constant
        // articulation as a legitimate time-bound observation, rather than
        // inventing motion just to satisfy a varying-key requirement.
        if(keys.last().frame<frames-1)keys.add(E04ShapeKey(frames-1,checkNotNull(last)))
        return keys
    }
    /** Carry the previously authored, exact speaker-to-mouth association to a
     * later shot of the same model. Keep its geometry and actual phone weights;
     * recompute keys against the new cut from retained E06 samples. This is not
     * a detector for an unfamiliar face, nor a guess from an actor's name. */
    fun carry(c:Context,take:E04Take,selected:Int,previous:E04Surface,signal:CancellationSignal):E04Surface=
        carryRetained(take,selected,previous,signal::throwIfCanceled){cue->study(c,take.project,cue,signal)}
    internal fun carryRetained(take:E04Take,selected:Int,previous:E04Surface,check:()->Unit,open:(E04Cue)->Study):E04Surface{
        require(selected in take.shots.indices)
        val shot=take.shots[selected]
        val carried=previous.copy(from=previous.to,keys=emptyList(),skin=previous.skin?.carry(),
            followVertex=previous.followVertex.takeIf{shot.focus==null},phaseBindings=emptyList())
        val prior=previous.skin?:return carried
        val next=checkNotNull(carried.skin)
        if(prior.shapes.none{it.speech!=null})return carried
        val total=take.shots.fold(0){n,it->Math.addExact(n,it.frames)}
        val first=take.shots.take(selected).fold(0){n,it->Math.addExact(n,it.frames)}
        require(shot.frames>0&&take.fps>0)
        val studies=mutableMapOf<String,Study>()
        val shapes=prior.shapes.zip(next.shapes).map{(source,target)->
            check()
            val exact=source.speech?:return@map target
            require(exact.geometry==geometry(previous,source)&&exact.geometry==geometry(carried,target)){
                "The prior mouth binding belongs to a different geometry."
            }
            val cue=take.cues.singleOrNull{it.id==exact.cue&&it.sound.sha==exact.source}
                ?:error("The retained speaking actor's exact Voice cue is missing. Restore it before carrying this articulation.")
            val current=studies.getOrPut(cue.id){open(cue)}
            require(current.cue==cue)
            require(exact.mapping.map{it.copy(weight=0.0)}==current.inventory){
                "The retained phone inventory changed; the prior mapping cannot identify the new pronunciation."
            }
            applyRetained(current,carried,target,exact.speaker,exact.mapping,first,shot.frames,total,take.fps,take.mixRate,check)
        }
        val primary=if(prior.morph!=null)shapes.first() else null
        return carried.copy(skin=next.copy(morph=primary,additionalMorphs=shapes.drop(if(primary!=null)1 else 0)))
    }
    fun verify(c:Context,take:E04Take,shot:E04Shot,first:Int,total:Int,signal:CancellationSignal){
        val mesh=shot.surface?:return
        val shapes=mesh.skin?.shapes.orEmpty().filter{it.speech!=null}
        if(shapes.isEmpty())return
        val studies=mutableMapOf<String,Study>()
        for(target in shapes){
            signal.throwIfCanceled()
            val speech=checkNotNull(target.speech)
            require(speech.first==first&&speech.frames==shot.frames&&speech.fps==take.fps&&speech.rate==take.mixRate)
            val cue=take.cues.single{it.id==speech.cue}
            val study=studies.getOrPut(cue.id){study(c,take.project,cue,signal)}
            require(apply(study,mesh,target,speech.speaker,speech.mapping,first,shot.frames,total,take.fps,take.mixRate,signal)==target){
                "The exact speech or mapped mouth shape changed. Reapply this articulation."
            }
        }
    }
}
