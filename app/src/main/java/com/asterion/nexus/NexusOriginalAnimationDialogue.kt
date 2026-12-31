package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** An actual original project speech take can drive the picture clock.
 * This does not claim phoneme-to-mouth animation or intelligibility. The
 * original performance remains one exact native source, not a new rendition. */
internal object NexusOriginalAnimationDialogue {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.original-project-dialogue-clock/1"
    private fun saved(c:Context,row:JSONObject):NexusIntegratedResults.Saved{
        require(row.getString("profile")=="E06"&&row.getString("mime")=="audio/wav")
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath("E06").appendPath(row.getString("id")).appendPath(row.getString("file")).build()
        val (item,_)=NexusIntegratedResults.resolve(c,uri)
        require(item.sha==row.getString("sha")&&item.bytes==row.getLong("bytes")&&item.project!=null&&
            item.producer==row.getString("producer")&&item.namespace==row.getString("namespace")&&item.revision==row.getString("revision"))
        return item
    }
    fun capture(c:Context,project:String,work:String,literal:String,source:JSONObject,signal:CancellationSignal):JSONObject{
        require(p.uuid.matches(project)&&p.uuid.matches(work)&&literal.isNotBlank())
        val item=saved(c,source);require(item.project==project)
        val take=NexusVoiceRetake.inspect(c,item,signal)
        val data=take.data;val script=p.digest(literal)
        require(data.getString("originalInitiative")==work&&data.getString("scriptDigest")==script&&
            data.getString("productionProject")==project&&!data.has("nativeRetakeSources")&&!data.has("originalSingingPlanDigest")&&
            !data.has("listeningReference")&&!data.has("signedTask"))
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,item.id))
        val receiptSha=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
        require(p.same(NexusIntegratedResults.evolutionReceipt(c,item.id,receiptSha,signal).getJSONObject("nativeResult"),data))
        val lines=NexusVoiceScript.rows(literal,true);require(lines.size==take.phrases.size)
        val rows=JSONArray()
        for(i in lines.indices){
            signal.throwIfCanceled()
            val phrase=take.phrases[i];val row=phrase.row;val from=row.getInt("startFrame");val through=Math.addExact(from,phrase.frames)
            val pcm=NexusOriginalVoiceCorrection.measure(take.wave,Math.addExact(phrase.offset,3L*take.channels*phrase.pause),phrase.frames.toLong(),take.channels,signal::throwIfCanceled)
            require(pcm.nonzero>0&&pcm.clipped==0L){"Original dialogue contains a silent or clipped unresolved phrase"}
            rows.put(JSONObject().put("first",from).put("end",through).put("text",lines[i].getString("text"))
                .put("phraseReceipt",p.digest(row)).put("pcmSha256",row.getString("pcmDigest")))
        }
        val sound=E04Sound.approve(c,item,signal,project)
        require(sound.samples==take.frames&&sound.rate==take.rate&&sound.channels==take.channels)
        return JSONObject().put("schema",SCHEMA).put("project",project).put("work",work).put("original",source)
            .put("script",literal).put("scriptSha256",script).put("receiptSha256",receiptSha).put("sound",sound.json())
            .put("phrases",rows).put("ownerApproved",false).put("independentQualityAccepted",false)
            .also(::validate)
    }
    /** A completed ordinary native multi-actor dialogue is a distinct
     * verified source. The visual clock follows its actual turn boundaries
     * (whose labels are native-attributed fictional characters). */
    fun captureScene(c:Context,project:String,work:String,scene:JSONObject,source:JSONObject,signal:CancellationSignal):JSONObject{
        NexusOriginalSceneDialogue.validate(scene);require(scene.getString("project")==project&&p.uuid.matches(work))
        val item=saved(c,source);require(item.project==project)
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,item.id));val digest=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
        val data=NexusIntegratedResults.evolutionReceipt(c,item.id,digest,signal).getJSONObject("nativeResult")
        val qualified=NexusOriginalSceneDialogue.verified(data,scene);require(data.getString("waveSha256")==item.sha&&data.getString("originalInitiative")==work)
        val sound=E04Sound.approve(c,item,signal,project);val file=sound.source(c,signal,project)
        require(sound.samples.toLong()==qualified.getLong("frames")&&sound.rate==qualified.getInt("sampleRate")&&sound.channels==qualified.getInt("channels"))
        val clock=data.getJSONObject("dialogueTimeline");val dialogue=data.getString("dialogueWork")
        val dir=java.io.File(c.noBackupFilesDir.canonicalFile,"nexus-voice-dialogue/$dialogue")
        val reader=NexusVoiceTimeline.openDirectory(dir,JSONObject().put("audioWork",dialogue).put("chain",data.getString("chain")).put("phraseTimeline",clock),signal::throwIfCanceled)
        val script=NexusOriginalSceneDialogue.script(scene);val lines=NexusVoiceScript.rows(script,true)
        val observed=qualified.getJSONArray("observedTurns");require(observed.length()==lines.size)
        val rows=JSONArray();var fragment=0;var chain=dialogue
        for(i in lines.indices){
            signal.throwIfCanceled()
            val turn=observed.getJSONObject(i);val first=turn.getInt("first");val end=turn.getInt("end")
            val hash=MessageDigest.getInstance("SHA-256");var previous=first.toLong()
            repeat(turn.getInt("fragments")){n->
                val row=reader.row(fragment++);val start=row.getLong("startFrame");val frames=row.getJSONObject("timeline").getLong("end")
                require(row.getInt("turn")==i&&row.getString("speaker")==turn.getString("speaker")&&row.getString("previous")==chain&&
                    start>=previous&&frames>0L&&(n!=0||start==first.toLong()))
                val pcm=NexusOriginalVoiceCorrection.measure(file,Math.addExact(44L,Math.multiplyExact(start,3L*sound.channels)),frames,sound.channels,signal::throwIfCanceled)
                require(pcm.nonzero>0&&pcm.clipped==0L)
                hash.update(p.utf8(p.digest(row)));chain=p.digest(row);previous=Math.addExact(start,frames)
            }
            require(previous==end.toLong())
            // Hash the actual entire turn range, not a guessed duration or
            // an invented per-turn WAV. Any internal pauses stay in it.
            val pcmDigest=MessageDigest.getInstance("SHA-256")
            java.io.RandomAccessFile(file,"r").use{wave->wave.seek(44L+3L*sound.channels*first)
                val scratch=ByteArray(65536);var left=3L*sound.channels*(end-first)
                while(left>0){signal.throwIfCanceled();val n=minOf(left,scratch.size.toLong()).toInt();wave.readFully(scratch,0,n);pcmDigest.update(scratch,0,n);left-=n}}
            rows.put(JSONObject().put("first",first).put("end",end).put("text",lines[i].getString("text"))
                .put("phraseReceipt",p.hex(hash.digest())).put("pcmSha256",p.hex(pcmDigest.digest())))
        }
        require(fragment==reader.size&&chain==data.getString("chain"))
        return JSONObject().put("schema",SCHEMA).put("project",project).put("work",work).put("original",source)
            .put("script",script).put("scriptSha256",p.digest(script)).put("receiptSha256",digest).put("sound",sound.json())
            .put("phrases",rows).put("originalScene",p.digest(scene)).put("sceneQualification",p.digest(qualified))
            .put("ownerApproved",false).put("independentQualityAccepted",false).also(::validate)
    }
    fun validate(value:JSONObject){
        require(value.getString("schema")==SCHEMA&&p.uuid.matches(value.getString("project"))&&p.uuid.matches(value.getString("work"))&&
            p.sha.matches(value.getString("receiptSha256"))&&p.digest(value.getString("script"))==value.getString("scriptSha256")&&
            value.get("ownerApproved")==false&&value.get("independentQualityAccepted")==false)
        val original=value.getJSONObject("original");val sound=E04Sound.read(value.getJSONObject("sound"))
        require(original.getString("profile")=="E06"&&original.getString("mime")=="audio/wav"&&sound.profile=="E06"&&sound.sha==original.getString("sha")&&sound.result==original.getString("id")&&
            sound.file==original.getString("file")&&sound.namespace==original.getString("namespace")&&sound.revision==original.getString("revision")&&
            sound.producer==original.getString("producer")&&sound.bytes==original.getLong("bytes"))
        val lines=NexusVoiceScript.rows(value.getString("script"),true);val rows=value.getJSONArray("phrases")
        require(lines.size==rows.length()&&lines.isNotEmpty());var end=0
        for(i in lines.indices){val row=rows.getJSONObject(i);val start=row.getInt("first");val through=row.getInt("end")
            require(start>=end&&through>start&&through<=sound.samples&&row.getString("text")==lines[i].getString("text")&&
                p.sha.matches(row.getString("phraseReceipt"))&&p.sha.matches(row.getString("pcmSha256")));end=through}
        require(end==sound.samples)
        require(value.has("originalScene")==value.has("sceneQualification"))
        if(value.has("originalScene"))require(p.sha.matches(value.getString("originalScene"))&&p.sha.matches(value.getString("sceneQualification")))
    }
    fun current(c:Context,clock:JSONObject){
        validate(clock);val exact=saved(c,clock.getJSONObject("original"))
        require(exact.project==clock.getString("project"))
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,exact.id))
        require(p.hex(MessageDigest.getInstance("SHA-256").digest(raw))==clock.getString("receiptSha256"))
    }
    fun direction(clock:JSONObject):String{
        validate(clock)
        return "Create a coherent original animated scene from this project's exact independently authored spoken performance. Interpret the developing situation visually, retaining the same source dialogue and its timing; do not generate or replace its words or audio.\n"+clock.getString("script")
    }
    /** Exact covering frame count, not an arbitrary minimum duration or
     * per-phrase rounded time. A final fractional frame gets its full audio. */
    fun frames(samples:Int,rate:Int,fps:Int):Int{
        require(samples>0&&rate>0&&fps>0)
        return Math.toIntExact(E04Cue.tick(samples,rate,fps))
    }
    fun frames(clock:JSONObject,fps:Int):Int{validate(clock);val sound=E04Sound.read(clock.getJSONObject("sound"));return frames(sound.samples,sound.rate,fps)}
    fun seconds(clock:JSONObject,fps:Int):Int=Math.toIntExact((frames(clock,fps).toLong()+fps-1L)/fps)
    data class Shot(val instruction:String,val frames:Int)
    /** Cut only at the actual source phrase boundaries, merging adjacent
     * intervals when the admitted text context needs more physical frames.
     * Every authored phrase is retained, no invented speaking rate. */
    fun shots(clock:JSONObject,fps:Int,minimum:(String)->Int):List<Shot>{
        validate(clock);val sound=E04Sound.read(clock.getJSONObject("sound"));val total=frames(sound.samples,sound.rate,fps)
        val rows=clock.getJSONArray("phrases");val grouped=ArrayList<Pair<Int,MutableList<String>>>()
        var first=0;var words=mutableListOf<String>()
        fun instruction(lines:List<String>)="Visualize the developing original scene continuously during this exact spoken passage (do not render captions or invent additional dialogue): "+lines.joinToString("\n")
        for(i in 0 until rows.length()){
            words+=rows.getJSONObject(i).getString("text")
            val next=if(i==rows.length()-1)total else Math.toIntExact(E04Cue.tick(rows.getJSONObject(i+1).getInt("first"),sound.rate,fps))
            if(next-first>=minimum(instruction(words))){grouped+=first to words;first=next;words=mutableListOf()}
        }
        if(words.isNotEmpty()){
            var start=first
            while(grouped.isNotEmpty()&&total-start<minimum(instruction(words))){val prior=grouped.removeAt(grouped.lastIndex);start=prior.first;words=(prior.second+words).toMutableList()}
            require(total-start>=minimum(instruction(words))){"Acquired Animation context cannot represent the actual dialogue clock"}
            grouped+=start to words
        }
        require(grouped.isNotEmpty()&&grouped.first().first==0)
        return grouped.mapIndexed{i,(start,lines)->Shot(instruction(lines),(grouped.getOrNull(i+1)?.first?:total)-start)}
            .also{require(it.all{shot->shot.frames>=minimum(shot.instruction)}&&it.sumOf{shot->shot.frames.toLong()}==total.toLong())}
    }
    fun cue(clock:JSONObject):E04Cue{
        validate(clock);val sound=E04Sound.read(clock.getJSONObject("sound"))
        val id=UUID.nameUUIDFromBytes(p.utf8("dialogue/"+p.digest(clock))).toString()
        return E04Cue(sound,0,gain=1.0,role="dialogue",id=id)
    }
    /** One exact streaming quantizer readback; testable without Android or
     * synthesizing a voice. Includes silent tail caused by the frame clock. */
    internal fun measure(clock:JSONObject,file:java.io.File,fps:Int,rate:Int,check:()->Unit):JSONObject=measureGain(clock,file,fps,rate,1.0,check)
    private fun measureGain(clock:JSONObject,file:java.io.File,fps:Int,rate:Int,gain:Double,check:()->Unit):JSONObject{
        validate(clock);val source=E04Sound.read(clock.getJSONObject("sound"));val total=E04Cue.tick(frames(clock,fps),fps,rate)
        val placement=cue(clock).copy(gain=gain).place(frames(clock,fps),fps,rate)
        val phrases=clock.getJSONArray("phrases");var index=0;var frame=0L;var active=0L;val counts=JSONArray()
        val starts=LongArray(phrases.length()){E04Cue.tick(phrases.getJSONObject(it).getInt("first"),source.rate,rate)}
        val ends=LongArray(phrases.length()){E04Cue.tick(phrases.getJSONObject(it).getInt("end"),source.rate,rate)}
        val sha=NexusAnimationSound.render(listOf(placement),mapOf(source to file),rate,total,check){bytes,length->
            require(length%4==0)
            for(at in 0 until length step 4){
                while(index<phrases.length()&&frame>=ends[index]){
                    require(active>0){"An original dialogue phrase has no actual audible PCM in the final movie"};counts.put(active);active=0;index++
                }
                if(index<phrases.length()&&frame>=starts[index]&&
                    (bytes[at].toInt()!=0||bytes[at+1].toInt()!=0||bytes[at+2].toInt()!=0||bytes[at+3].toInt()!=0))active++
                frame++
            }
        }
        if(index<phrases.length()&&frame>=ends[index]){
            require(active>0);counts.put(active);index++
        }
        require(index==phrases.length()&&frame==total)
        return JSONObject().put("pcmSha256",sha).put("audibleFramesByPhrase",counts).put("audioFrames",total)
    }
    /** Actual complete movie, exact source audio re-render through the same
     * rational sample quantizer, and audible PCM for every original phrase.
     * A digest and nonempty placement alone cannot establish sound. */
    fun consume(c:Context,pin:NexusPrivateReviewSource.Binding,clock:JSONObject,admitted:E04Take,result:NexusAnimationResult,signal:CancellationSignal):JSONObject{
        current(c,clock);val source=E04Sound.read(clock.getJSONObject("sound"));val take=result.take;val exact=cue(clock)
        val own=take.cues.single{it.id==exact.id};require(own.copy(gain=exact.gain)==exact)
        require(take.project==clock.getString("project")&&take.fps==admitted.fps&&take.check()==frames(clock,take.fps)&&
            take.shots.map{it.frames}==admitted.shots.map{it.frames}&&admitted.cues==take.cues&&
            take.studioBrief==direction(clock)&&admitted.studioBrief==take.studioBrief)
        val phrases=clock.getJSONArray("phrases");val boundaries=(0 until phrases.length()).map{
            Math.toIntExact(E04Cue.tick(phrases.getJSONObject(it).getInt("first"),source.rate,take.fps))
        }.toSet()+0
        var cut=0;for(shot in take.shots){require(cut in boundaries);cut=Math.addExact(cut,shot.frames)}
        require(cut==take.check())
        val dir=NexusAnimationTakes.base(c,pin);NexusAnimationMovie.verified(dir,result,signal)
        val movie=result.record.getJSONObject("movie");val rate=take.mixRate;val total=E04Cue.tick(take.check(),take.fps,rate)
        val placement=own.place(take.check(),take.fps,rate);require(placement.first==0L&&placement.until==E04Cue.tick(source.samples,source.rate,rate)&&placement.until<=total)
        val file=source.source(c,signal,take.project)
        val measured=measureGain(clock,file,take.fps,rate,own.gain,signal::throwIfCanceled)
        val dialogueSha=measured.getString("pcmSha256");val counts=measured.getJSONArray("audibleFramesByPhrase")
        val sha=if(take.cues.size==1)dialogueSha else {
            val placements=take.cues.map{it.place(take.check(),take.fps,rate)}
            val inputs=take.cues.map{it.sound}.distinct().associateWith{it.source(c,signal,take.project)}
            NexusAnimationSound.render(placements,inputs,rate,total,signal::throwIfCanceled){_,_->}
        }
        require(sha==movie.getString("pcmSha256")&&movie.getLong("audioFrames")==total)
        return JSONObject().put("schema","nexus.original-project-dialogue-use/1").put("clock",p.digest(clock))
            .put("source",source.sha).put("movie",movie.getString("sha256")).put("picture",result.saved.sha).put("audioFrames",total)
            .put("sourceEndMixFrame",placement.until).put("mixRate",rate).put("observedPhrases",counts.length())
            .put("audibleFramesByPhrase",counts).put("pcmSha256",sha).put("dialogueStemPcmSha256",dialogueSha).put("additionalCues",take.cues.size-1).put("lipSyncEstablished",false).put("independentQualityAccepted",false)
    }
}
