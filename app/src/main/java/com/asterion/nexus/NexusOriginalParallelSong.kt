package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.round

/** Existing narrow a-cappella admission and a separately acquired, native
 * ensemble-context route. Both preserve unchanged decoder-authored scores.
 * The newer route conditions before decoding and uses actual E05 backing of
 * both delivered voices; neither claims general polyphonic competence. */
internal object NexusOriginalParallelSong {
    const val POLICY="asterion.voice-native-original-paired-score/1"
    const val ACQUIRED_POLICY="asterion.voice-acquired-ensemble-context/1"
    const val SCHEMA="nexus.original-parallel-voice-song/1"
    private val p=NexusCorpusProtocol
    fun request(scene:JSONObject):String=NexusOriginalDuet.request(scene).replace(
        "alternating-voice call-and-response song", "simultaneous two-voice a-cappella song").replace(
        "The roles must respond to each other; no unlabelled lyrics, no copied melodies or lyrics, no simultaneous harmony.",
        "Write paired simultaneous sections: each Voice A line must be immediately followed by its corresponding distinct Voice B line to be sung over the same section time, with no unpaired lines. Each section must contain concise singable phrases; no unlabelled lyrics, no copied melodies or lyrics.")
    fun source(scene:JSONObject,writer:JSONObject,pin:NexusPrivateReviewSource.Binding):JSONObject=JSONObject()
        .put("schema",SCHEMA).put("roleSource",NexusOriginalDuet.proof(scene,writer,pin)).also(::pairs)
    private fun pairs(source:JSONObject):List<Pair<String,String>>{
        require(source.getString("schema")==SCHEMA)
        val role=source.getJSONObject("roleSource");NexusOriginalDuet.validate(role)
        val turns=NexusVoiceDialoguePlan.parse(role.getString("script"))
        require(turns.size%2==0)
        return turns.chunked(2).map{(a,b)->require(a.speaker=="Voice A"&&b.speaker=="Voice B"&&a.text!=b.text);a.text to b.text}
    }
    private fun lyrics(pairs:List<Pair<String,String>>,lane:Int)=pairs.joinToString("\n"){if(lane==0)it.first else it.second}
    private data class Plans(val wire:List<String>,val plans:List<NexusOriginalSingingPlan.Plan>,val frames:LongArray,val pairProof:JSONArray)
    private data class Note(val first:Long,val end:Long,val hz:Double)
    private fun notes(entry:JSONObject):List<Note>{
        val rate=entry.getInt("sampleRate").toLong();fun sample(v:JSONObject):Long{
            val d=v.getLong("denominator");val n=Math.multiplyExact(v.getLong("numerator"),rate)
            require(d>0&&n>=0&&n%d==0L);return n/d
        }
        val rows=entry.getJSONObject("originalScore").getJSONArray("notes")
        return List(rows.length()){i->val row=rows.getJSONObject(i);val start=sample(row.getJSONObject("start"));Note(start,Math.addExact(start,sample(row.getJSONObject("duration"))),row.getDouble("frequency_hz"))}
    }
    private fun projection(entry:JSONObject):JSONObject {
        val notes=notes(entry);val original=entry.getJSONObject("originalScore").getJSONArray("notes")
        val events=JSONArray(notes.mapIndexed{i,n->val row=original.getJSONObject(i)
            JSONArray(listOf(n.first,n.end,n.hz,row.getDouble("effort"),row.getDouble("dynamics")))})
        return JSONObject().put("sampleRate",entry.getInt("sampleRate")).put("frames",notes.last().end)
            .put("tracks",JSONArray(listOf(JSONObject().put("role","vocal").put("events",events))))
    }
    internal fun validatePair(a:JSONObject,b:JSONObject,proof:JSONObject){
        val conditioned=proof.getString("policy")==ACQUIRED_POLICY
        if(conditioned){
            val q=b.getJSONObject("originalEnsembleContext")
            require(q.getString("policy")==ACQUIRED_POLICY&&q.getBoolean("actualInput")&&
                p.sha.matches(q.getString("enrolledAnnotation"))&&p.sha.matches(q.getString("encoderInput"))&&
                p.same(q.getJSONObject("context"),projection(a)))
        }else require(!b.has("originalEnsembleContext"))
        val first=notes(a);val second=notes(b);require(first.isNotEmpty()&&second.isNotEmpty()&&first.last().end==second.last().end&&first.last().end==proof.getLong("frames"))
        val expected=proof.getJSONArray("intervals");var i=0;var j=0;var k=0;var overlap=0L;var distinct=0L
        while(i<first.size&&j<second.size){val x=first[i];val y=second[j];val u=maxOf(x.first,y.first);val v=minOf(x.end,y.end)
            if(u<v){val semitones=abs(12*log2(y.hz/x.hz));val pc=round(semitones).toInt()%12
                require(conditioned||pc in setOf(0,3,4,5,7,8,9)&&abs(semitones-round(semitones))<=0.35)
                val row=expected.getJSONObject(k++);require(row.getLong("first")==u&&row.getLong("end")==v&&row.getDouble("aHz")==x.hz&&row.getDouble("bHz")==y.hz&&row.getInt("pitchClass")==pc)
                overlap=Math.addExact(overlap,v-u);if(if(conditioned)semitones>1e-7 else pc!=0)distinct=Math.addExact(distinct,v-u)
            }
            if(x.end<=y.end)i++;if(y.end<=x.end)j++
        }
        require(k==expected.length()&&overlap==proof.getLong("overlapFrames")&&distinct==proof.getLong("distinctFrames")&&distinct>0)
    }
    private fun read(source:JSONObject,wire:JSONObject,pin:NexusPrivateReviewSource.Binding):Plans{
        val pairs=pairs(source);require(wire.getString("source")==p.digest(source)&&wire.getString("producer")==pin.sha&&wire.getString("revision")==pin.revision)
        val raw=listOf(p.canonical(wire.getJSONObject("first")),p.canonical(wire.getJSONObject("second")))
        val plans=raw.mapIndexed{i,text->NexusOriginalSingingPlan.read(text,lyrics(pairs,i),pin.sha,pin.revision)}
        val a=wire.getJSONObject("first").getJSONArray("phrases");val b=wire.getJSONObject("second").getJSONArray("phrases")
        require(a.length()==pairs.size&&b.length()==pairs.size)
        val ends=LongArray(pairs.size);val proofs=JSONArray();var end=0L
        for(i in pairs.indices){val x=a.getJSONObject(i);val y=b.getJSONObject(i);val peer=y.getJSONObject("originalPairedScore")
            require(x.getString("text")==pairs[i].first&&y.getString("text")==pairs[i].second&&x.getInt("sampleRate")==y.getInt("sampleRate")&&
                x.getLong("frames")==y.getLong("frames")&&peer.getString("policy") in setOf(POLICY,ACQUIRED_POLICY)&&peer.getLong("frames")==x.getLong("frames")&&
                peer.getInt("sampleRate")==x.getInt("sampleRate")&&peer.getLong("distinctFrames")>0&&peer.getLong("overlapFrames")>=peer.getLong("distinctFrames")&&
                !peer.getBoolean("learnedPolyphonicComposer")&&!peer.getBoolean("independentMusicalQualityAccepted")&&p.sha.matches(peer.getString("firstScore"))&&p.sha.matches(peer.getString("secondScore")))
            validatePair(x,y,peer)
            end=Math.addExact(end,x.getLong("frames"));ends[i]=end
            proofs.put(JSONObject().put("section",i).put("first",p.digest(x)).put("second",p.digest(y)).put("pair",peer).put("end",end))
        }
        return Plans(raw,plans,ends,proofs)
    }
    private fun compose(c:Context,source:JSONObject,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject=NexusVisualKnowledge.read(c,pin,signal){native->
        val pairs=pairs(source);val role=source.getJSONObject("roleSource")
        val info=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","inspect").toString()))
        require(info.optString("originalPairedScorePolicy")==POLICY&&info.optString("originalFormPolicy").isNotBlank()){"The acquired native paired-score admission is unavailable"}
        val acquired=info.optJSONObject("originalEnsembleContext")
        val conditioned=acquired?.optString("policy")==ACQUIRED_POLICY
        if(conditioned)require(p.sha.matches(checkNotNull(acquired).getString("enrolledAnnotation"))&&!acquired.getBoolean("independentMusicalQualityAccepted"))
        val pairPolicy=if(conditioned)ACQUIRED_POLICY else POLICY
        val form=info.getString("originalFormPolicy");val rows=listOf(ArrayList<JSONObject>(),ArrayList<JSONObject>())
        for(i in pairs.indices){for(lane in 0..1){signal.throwIfCanceled();val text=if(lane==0)pairs[i].first else pairs[i].second
            val request=JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","plan-singing").put("text",text)
                .put("instruction",NexusOriginalDuet.instruction(role,i*2+lane)+" Parallel original paired section ${i+1}, independently sing this role's literal phrase.")
                .put("originalForm",JSONObject().put("policy",form).put("ordinal",i).put("previous",rows[lane].lastOrNull()?.getJSONObject("originalForm")?.getJSONObject("next")?:JSONObject.NULL))
            if(lane==1)request.put("originalPairedScore",p.copy(rows[0][i]).put("policy",pairPolicy))
            val result=JSONObject(native.request(request.toString())).put("text",text)
            require(result.getString("revision")==pin.revision&&result.getString("policy")==NexusOriginalSingingPlan.POLICY&&
                result.getString("scoreConditioningPolicy")=="asterion.voice-source-score-conditioned-performance/1")
            if(lane==1&&conditioned)require(result.getJSONObject("originalEnsembleContext").getString("enrolledAnnotation")==checkNotNull(acquired).getString("enrolledAnnotation"))
            rows[lane]+=result
        }}
        val result=JSONObject().put("source",p.digest(source)).put("producer",pin.sha).put("revision",pin.revision)
        for(lane in 0..1)result.put(if(lane==0)"first" else "second",JSONObject().put("schema","nexus.original-singing-plan/1").put("policy",NexusOriginalSingingPlan.POLICY)
            .put("producer",pin.sha).put("revision",pin.revision).put("scriptDigest",p.digest(lyrics(pairs,lane))).put("phrases",JSONArray(rows[lane])).put("originalFormPolicy",form))
        read(source,result,pin);result
    }
    internal fun actualIntervals(a:NexusSingingDeliverySelection.Evidence,b:NexusSingingDeliverySelection.Evidence,ends:LongArray,conditioned:BooleanArray=BooleanArray(ends.size)):JSONArray{
        require(conditioned.size==ends.size&&a.rate==b.rate&&a.frames==b.frames&&a.frames==ends.last()&&a.silent==0&&a.clipped==0&&a.mistuned==0&&b.silent==0&&b.clipped==0&&b.mistuned==0)
        val first=a.pitch.filter{it.observed!=null};val second=b.pitch.filter{it.observed!=null};val support=LongArray(ends.size)
        val intervals=JSONArray();var i=0;var j=0
        while(i<first.size&&j<second.size){val x=first[i];val y=second[j];val u=maxOf(checkNotNull(x.observedFirst),checkNotNull(y.observedFirst));val v=minOf(checkNotNull(x.observedEnd),checkNotNull(y.observedEnd))
            if(u<v){val expected=12*log2(y.target/x.target);val observed=12*log2(checkNotNull(y.observed)/checkNotNull(x.observed));val pc=java.lang.Math.floorMod(round(expected).toInt(),12)
                val k=ends.indexOfFirst{u<it};require(k>=0&&v<=ends[k])
                require((conditioned[k]||pc in setOf(0,3,4,5,7,8,9)&&abs(expected-round(expected))<=0.35)&&abs(observed-expected)<=0.75)
                // Independently measured pitches may be microtonal or
                // dissonant by design. Match the acquired target interval;
                // do not adjudicate artistic harmony. Distinct support must
                // be observable above numerical equality, not merely planned.
                val distinct=if(conditioned[k])abs(expected)>1e-7&&abs(observed)>1e-7 else pc!=0
                if(distinct){support[k]=Math.addExact(support[k],v-u)
                    intervals.put(JSONObject().put("section",k).put("first",u).put("end",v).put("firstPitch",x.wire()).put("secondPitch",y.wire()))}}
            if(checkNotNull(x.observedEnd)<=checkNotNull(y.observedEnd))i++
            if(checkNotNull(y.observedEnd)<=checkNotNull(x.observedEnd))j++
        }
        require(support.all{it>0L}){"Every simultaneous section needs independently measured distinct overlapping source-pitch support"}
        return intervals
    }
    data class Delivered(val stems:List<NexusIntegratedResults.Saved>,val mix:NexusRetainedSoundMix.Saved,val evidence:JSONObject)
    fun produce(c:Context,source:JSONObject,initiative:String,project:String,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):Delivered{
        require(p.uuid.matches(initiative)&&source.getJSONObject("roleSource").getString("project")==project&&pin.profile=="E05")
        val role=source.getJSONObject("roleSource");val voices=NexusOriginalDuet.voices(c,role,signal);val voice=NexusControlAssetWork.general(c,"E06")
        fun current(){signal.throwIfCanceled();require(NexusControlAssetWork.general(c,"E06")==voice&&NexusControlAssetWork.general(c,"E05")==pin)}
        current();val key=p.digest(JSONObject().put("source",p.digest(source)).put("initiative",initiative).put("voice",voice.sha))
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-original-parallel-song/$key");require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()))
        val file=AtomicFile(File(dir,"score.signed"));val wire=NexusPhoneReview.load(file,Int.MAX_VALUE.toLong(),true)?:compose(c,source,voice,signal).also{v->
            val bytes=p.utf8(v.toString()).size;require(NexusJournalWire.admitLocal(bytes.toLong(),3));current();NexusPhoneReview.save(file,v,Math.addExact(Math.multiplyExact(bytes,2),4096))}
        val plans=read(source,wire,voice);val pairs=pairs(source);val stems=ArrayList<NexusIntegratedResults.Saved>();val observations=ArrayList<NexusSingingDeliverySelection.Evidence>();val models=ArrayList<String>();val receipts=JSONArray();val layers=ArrayList<NexusRetainedSoundMix.Layer>()
        for(lane in 0..1){current();val name=if(lane==0)"Voice A" else "Voice B";val row=checkNotNull(voices[name]);val k=NexusKnowledgeFiles.requireStudySelection(c,row)
            val script=lyrics(pairs,lane);val saved=NexusVoicePhrases.produce(c,voice,script,p.digest("$key/$lane"),0,row,false,signal,project=project,literalText=true,
                singingPlan=plans.wire[lane],originalInitiative=initiative,privateOriginalSinging=true){}
            val take=NexusVoiceRetake.inspect(c,saved,signal);val knowledge=NexusVisualKnowledge.production(c,"E06",listOf(row),signal)
            val vocalSource=NexusAudioTaskContract.Source(k.profile,k.namespace,k.revision,k.sha,k.bytes,row.getString("manifestChunk")).json()
            val exactModels=take.phrases.map{phrase->val fit=checkNotNull(NexusVoiceArtistEnvelope.verify(phrase.row,vocalSource,knowledge));require(fit.getBoolean("verifiedPositiveUse")&&!fit.getBoolean("diagnosticFailure"));fit.getString("modelDigest")}.toSet()
            require(exactModels.size==1);models+=exactModels.single()
            val actual=NexusSingingDeliveryReadback.observe(c,saved,plans.plans[lane],p.digest(script),signal);observations+=actual
            val sound=E04Sound.approve(c,saved,signal,project);require(sound.samples.toLong()==plans.frames.last())
            val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id));val digest=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
            require(p.same(NexusIntegratedResults.evolutionReceipt(c,saved.id,digest,signal).getJSONObject("nativeResult"),take.data))
            receipts.put(JSONObject().put("role",name).put("voice",k.sha).put("manifest",row.getString("manifestChunk")).put("score",plans.plans[lane].digest)
                .put("output",saved.sha).put("receipt",digest).put("model",exactModels.single()).put("delivery",actual.summary()))
            stems+=saved;layers+=NexusRetainedSoundMix.Layer(sound,0L,1.0/kotlin.math.sqrt(2.0))
        }
        require(models.distinct().size==2&&stems.map{it.sha}.distinct().size==2)
        val conditioned=BooleanArray(plans.frames.size){plans.pairProof.getJSONObject(it).getJSONObject("pair").getString("policy")==ACQUIRED_POLICY}
        require(conditioned.all{it}||conditioned.none{it})
        val intervals=actualIntervals(observations[0],observations[1],plans.frames,conditioned);current()
        // The acquired conditioned route also realizes the authored
        // instrumental roles using both actually performed voice stems.
        // Old editions retain their a-cappella production semantics.
        val backing=if(conditioned.all{it})NexusOriginalParallelBacking.produce(c,pin,project,source,layers,plans.frames,signal,key)else null
        current()
        val finalLayers=backing?.layers?:layers
        val clock=NexusRetainedSoundMix.timeline(finalLayers)
        val sourceRate=layers.first().sound.rate
        require(clock.frames==NexusOriginalSongClock.project(plans.frames.last(),sourceRate,clock.rate))
        val spans=List(intervals.length()){i->val row=intervals.getJSONObject(i)
            NexusOriginalSongClock.project(row.getLong("first"),sourceRate,clock.rate) to
                NexusOriginalSongClock.project(row.getLong("end"),sourceRate,clock.rate)}
        val mix=NexusRetainedSoundMix.publish(c,finalLayers,project,signal,voiceBalance=backing!=null,
            automaticMaster=true,verifyOriginalMaster=true,requireCleanOriginal=true,requiredAudibleSpans=spans)
        require(mix.item.length==Math.addExact(44L,Math.multiplyExact(clock.frames,6L)))
        return Delivered(stems+backing?.stems.orEmpty(),mix,JSONObject().put("schema",SCHEMA).put("source",p.digest(source)).put("pairedScore",plans.pairProof).put("performedRoles",receipts)
            .put("sameClockFrames",clock.frames).put("sampleRate",clock.rate).apply{backing?.let{put("backing",it.proof)}}.put("actualIntervalSupport",p.digest(JSONObject().put("intervals",intervals)))
            .put("actualOverlaps",intervals.length()).put("mixedOverlapPcm",checkNotNull(mix.overlapProof)).put("mixSha256",mix.item.sha256).put("simultaneousHarmony",conditioned.none{it}).put("simultaneousPerformance",true).put("acquiredEnsembleConditioningUsed",conditioned.all{it}).put("learnedPolyphonicComposer",false).put("independentQualityAccepted",false))
    }
}
