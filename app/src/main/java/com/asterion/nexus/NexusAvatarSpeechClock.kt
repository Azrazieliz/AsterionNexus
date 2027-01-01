package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/** Exact E06 pronunciation timing for declared avatar vowel expressions.
 * This does not claim semantic localization of an undeclared mouth. An
 * unidentified multi-actor voice track must not animate every model alike.
 */
internal object NexusAvatarSpeechClock {
    const val SCHEMA="asterion.e04-avatar-speech/1"
    private val p=NexusCorpusProtocol
    // Linguistic correspondence to the five VRM vowel families. Other
    // phones are explicitly unsupported, not guessed from their sound.
    internal fun family(symbol:String):Int?{
        val s=Normalizer.normalize(symbol,Normalizer.Form.NFD)
            .filterNot{Character.getType(it)==Character.NON_SPACING_MARK.toInt()||it=='ː'||it=='ˑ'}
        return when(s){
            "a","ɑ","æ","ɐ","ʌ" -> 0
            "i","ɪ","ɨ","ɯ" -> 1
            "u","ʊ","y","ʏ" -> 2
            "e","ɛ","ə","ɜ","ɘ" -> 3
            "o","ɔ","ɒ","ɵ","ø","œ" -> 4
            else -> null
        }
    }
    fun prepare(c:Context,take:E04Take,signal:CancellationSignal):JSONObject?{
        if(take.studioLoop)return null
        val cues=take.cues.filter{it.sound.profile=="E06"}
        if(cues.isEmpty()||cues.any{it.gain<=0.0})return null
        // Cuts of one exact recording retain one actor's correspondence.
        // Arbitrary unrelated voices or overlapping speech must not be
        // attributed to a single avatar merely by a repeated display name.
        if(cues.map{it.sound}.distinct().size!=1)return null
        return cutClock(cues.map{NexusSpeechShape.study(c,take.project,it,signal)},take.check(),take.fps,take.mixRate,signal::throwIfCanceled)
    }
    internal fun cutClock(studies:List<NexusSpeechShape.Study>,frames:Int,fps:Int,rate:Int,check:()->Unit):JSONObject?{
        if(studies.isEmpty()||studies.map{it.cue.sound}.distinct().size!=1)return null
        val exact=studies.sortedBy{it.cue.place(frames,fps,rate).first}
        val placements=exact.map{it.cue.place(frames,fps,rate)}
        if(placements.zipWithNext().any{(a,b)->a.until>b.first})return null
        val speakers=exact.flatMap{study->study.spans.filter{it.end>study.cue.start&&it.first<study.cue.end}.map{it.speaker}}.distinct()
        val speaker=speakers.singleOrNull()?:return null
        val clocks=exact.mapNotNull{clock(it,speaker,frames,fps,rate,check)}
        if(clocks.isEmpty())return null
        if(exact.size==1)return clocks.single()
        // Join only sparse nonzero interval boundaries. At sub-frame cut
        // boundaries the exact apportioned frame weights are additive,
        // because source cue sample placements have proved disjoint.
        val events=java.util.TreeMap<Int,DoubleArray>()
        fun change(frame:Int,values:JSONArray,sign:Double){
            val target=events.getOrPut(frame){DoubleArray(5)}
            for(i in 0..4)target[i]+=sign*values.getDouble(i)
        }
        for(row in clocks){
            val runs=row.getJSONArray("runs")
            for(i in 0 until runs.length()){
                check();val run=runs.getJSONObject(i);val w=run.getJSONArray("weights")
                if((0..4).all{w.getDouble(it)==0.0})continue
                change(run.getInt("first"),w,1.0);change(run.getInt("end"),w,-1.0)
            }
        }
        events.putIfAbsent(0,DoubleArray(5));events.putIfAbsent(frames,DoubleArray(5))
        val active=DoubleArray(5);var previous=0;val merged=JSONArray()
        for((frame,delta) in events){
            check();require(frame in previous..frames)
            if(frame>previous){
                require(active.all{it in -1e-6..(1.0+1e-6)}&&active.sum()<=1.0+1e-6)
                merged.put(JSONObject().put("first",previous).put("end",frame).put("weights",JSONArray(active.map{it.coerceIn(0.0,1.0)})))
            }
            for(i in 0..4)active[i]+=delta[i]
            previous=frame
        }
        require(previous==frames&&active.all{kotlin.math.abs(it)<=1e-6})
        var observed=0L;var unmapped=0L
        for(study in exact){
            val mapping=study.inventory.associate{it.id to family(it.symbol)}
            for(span in study.spans)if(span.speaker==speaker&&span.end>study.cue.start&&span.first<study.cue.end){
                check();observed=Math.addExact(observed,1L);if(mapping[span.phone]==null)unmapped=Math.addExact(unmapped,1L)
            }
        }
        return JSONObject().put("schema",SCHEMA).put("frames",frames).put("fps",fps).put("speaker",speaker)
            .put("actualPronunciationSourceSha256",p.digest(JSONObject().put("cuts",JSONArray(exact.map{it.cue.json().apply{remove("id")}}))
                .put("clockDigests",JSONArray(clocks.map{it.getString("actualPronunciationSourceSha256")}))))
            .put("observedPhoneIntervals",observed).put("unmappedPhoneIntervals",unmapped).put("runs",merged)
    }
    internal fun clock(study:NexusSpeechShape.Study,speaker:String,frames:Int,fps:Int,rate:Int,check:()->Unit):JSONObject?{
        if(frames<2)return null
        val cue=study.cue;val mapping=study.inventory.associate{it.id to family(it.symbol)}
        val byFamily=List(5){group->mapping.mapValues{(_,value)->if(value==group)1.0 else 0.0}}
        val placement=cue.place(frames,fps,rate)
        val phoneSpans=study.spans.filter{it.speaker==speaker&&it.end>cue.start&&it.first<cue.end}
        if(phoneSpans.none{mapping[it.phone]!=null})return null
        val runs=JSONArray();val zeros=List(5){0.0};var prior:List<Double>?=zeros;var start=0;var frame=cue.frame;var nonzero=false
        val through=cue.neededFrames(fps,rate).toInt().coerceAtMost(frames)
        fun flush(end:Int){if(end>start)prior?.let{runs.put(JSONObject().put("first",start).put("end",end).put("weights",JSONArray(it)))}}
        while(frame<through){
            check();val n=minOf(4096,through-frame)
            val samples=E04Pulse.power(placement,study.file,frame,n,fps,rate,check)
            val weights=byFamily.map{NexusSpeechShape.weights(study.spans,placement,speaker,it,frame,n,fps,rate)}
            for(i in 0 until n){
                val value=if(samples[i]==0L)List(5){0.0}else List(5){weights[it][i].coerceIn(0.0,1.0).toFloat().toDouble()}
                if(prior!=value){flush(frame+i);prior=value;start=frame+i}
                nonzero=nonzero||value.any{it>0.0}
            }
            frame+=n
        }
        if(frame<frames&&prior!=zeros){flush(frame);prior=zeros;start=frame}
        flush(frames);if(!nonzero)return null
        // The deterministic identity excludes the editor's random cue UUID,
        // but includes actual source bytes, exact placement, speaker and
        // ordered observed phone intervals. Retries reuse their immutable job.
        val exact=JSONObject().put("source",cue.sound.json()).put("cue",cue.json().apply{remove("id")})
            .put("inventory",JSONArray(study.inventory.map{it.json()}))
            .put("spans",JSONArray(study.spans.map{JSONObject().put("speaker",it.speaker).put("phone",it.phone).put("first",it.first).put("end",it.end)}))
        return JSONObject().put("schema",SCHEMA).put("frames",frames).put("fps",fps).put("speaker",speaker)
            .put("actualPronunciationSourceSha256",p.digest(exact)).put("observedPhoneIntervals",phoneSpans.size)
            .put("unmappedPhoneIntervals",phoneSpans.count{mapping[it.phone]==null}).put("runs",runs)
    }
}
