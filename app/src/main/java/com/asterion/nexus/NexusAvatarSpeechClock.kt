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
        val cue=take.cues.singleOrNull{it.sound.profile=="E06"}?:return null
        if(cue.gain<=0.0)return null
        val study=NexusSpeechShape.study(c,take.project,cue,signal)
        val speaker=study.spans.filter{it.end>cue.start&&it.first<cue.end}.map{it.speaker}.distinct().singleOrNull()?:return null
        return clock(study,speaker,take.check(),take.fps,take.mixRate,signal::throwIfCanceled)
    }
    internal fun clock(study:NexusSpeechShape.Study,speaker:String,frames:Int,fps:Int,rate:Int,check:()->Unit):JSONObject?{
        if(frames<2)return null
        val cue=study.cue;val mapping=study.inventory.associate{it.id to family(it.symbol)}
        val byFamily=List(5){group->mapping.mapValues{(_,value)->if(value==group)1.0 else 0.0}}
        val placement=cue.place(frames,fps,rate)
        val phoneSpans=study.spans.filter{it.speaker==speaker&&it.end>cue.start&&it.first<cue.end}
        if(phoneSpans.none{mapping[it.phone]!=null})return null
        val runs=JSONArray();var prior:List<Double>?=null;var start=0;var frame=0;var nonzero=false
        fun flush(end:Int){prior?.let{runs.put(JSONObject().put("first",start).put("end",end).put("weights",JSONArray(it)))}}
        while(frame<frames){
            check();val n=minOf(4096,frames-frame)
            val samples=E04Pulse.power(placement,study.file,frame,n,fps,rate,check)
            val weights=byFamily.map{NexusSpeechShape.weights(study.spans,placement,speaker,it,frame,n,fps,rate)}
            for(i in 0 until n){
                val value=if(samples[i]==0L)List(5){0.0}else List(5){weights[it][i].coerceIn(0.0,1.0).toFloat().toDouble()}
                if(prior!=value){flush(frame+i);prior=value;start=frame+i}
                nonzero=nonzero||value.any{it>0.0}
            }
            frame+=n
        }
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
